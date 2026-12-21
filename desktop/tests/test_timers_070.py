"""Этап 5.3 (0.7.x): будильник, мини-плеер, связь с Windows (SMTC, панель задач). Таймер сна убран в 0.7.1."""

import os
import sqlite3
import sys
import tempfile
import unittest
from datetime import datetime, timedelta
from pathlib import Path

from PySide6.QtCore import QCoreApplication, QObject, Signal

from app.core import alarms as al
from app.core.db import SCHEMA_VERSION, Database
from app.services import media_integration as mi
from app.services import wake, win_taskbar

_app = QCoreApplication.instance() or QCoreApplication(sys.argv)


# ====================================================================== чистая логика
class AlarmLogicTest(unittest.TestCase):
    def test_parse_and_format(self):
        self.assertEqual(al.parse_hhmm("7:05"), 425)
        self.assertEqual(al.parse_hhmm("23:59"), 1439)
        self.assertIsNone(al.parse_hhmm("24:00"))
        self.assertIsNone(al.parse_hhmm("  :  "))
        self.assertIsNone(al.parse_hhmm("abc"))
        self.assertEqual(al.hhmm(425), "07:05")

    def test_next_ring_weekdays(self):
        a = {"time_min": 7 * 60, "days": al.WEEKDAYS, "enabled": 1}
        fri_evening = datetime(2026, 12, 4, 20, 0)        # пятница
        self.assertEqual(al.next_ring(a, fri_evening), datetime(2026, 12, 7, 7, 0))   # понедельник
        mon_early = datetime(2026, 12, 7, 6, 0)
        self.assertEqual(al.next_ring(a, mon_early), datetime(2026, 12, 7, 7, 0))
        self.assertIsNone(al.next_ring(dict(a, enabled=0), mon_early))

    def test_next_ring_once(self):
        now = datetime(2026, 11, 30, 22, 0)
        d = al.default_once_date(7 * 60, now)
        self.assertEqual(d, "2026-12-01")
        a = {"time_min": 7 * 60, "days": 0, "once_date": d, "enabled": 1}
        self.assertEqual(al.next_ring(a, now), datetime(2026, 12, 1, 7, 0))
        self.assertEqual(al.default_once_date(23 * 60, now), "2026-11-30")

    def test_due_grace_and_last_run(self):
        a = {"time_min": 7 * 60, "days": al.ALL_DAYS, "enabled": 1}
        t = datetime(2026, 12, 1, 7, 0)
        self.assertIsNone(al.due(a, t - timedelta(seconds=1)))
        self.assertEqual(al.due(a, t + timedelta(seconds=3)), t)
        self.assertEqual(al.due(a, t + timedelta(minutes=10)), t)          # проснулись с опозданием
        self.assertIsNone(al.due(a, t + timedelta(minutes=20)))            # слишком поздно
        a["last_run"] = al.run_key(t)
        self.assertIsNone(al.due(a, t + timedelta(seconds=30)))            # уже звонил

    def test_due_around_midnight(self):
        a = {"time_min": 23 * 60 + 58, "days": 1 << 0, "enabled": 1}       # только понедельник 23:58
        now = datetime(2026, 12, 8, 0, 3)                                   # вторник 00:03
        self.assertEqual(al.due(a, now), datetime(2026, 12, 7, 23, 58))

    def test_texts(self):
        self.assertEqual(al.days_text(al.ALL_DAYS), "каждый день")
        self.assertEqual(al.days_text(al.WEEKDAYS), "по будням")
        self.assertEqual(al.days_text(al.WEEKEND), "по выходным")
        self.assertEqual(al.days_text(0b0000101), "Пн, Ср")
        now = datetime(2026, 11, 30, 22, 0)
        self.assertEqual(al.until_text(now + timedelta(hours=9, minutes=15), now), "через 9 ч 15 мин")
        self.assertEqual(al.until_text(now + timedelta(seconds=20), now), "через 1 мин")
        self.assertEqual(al.when_text(datetime(2026, 12, 1, 7, 0), now), "завтра в 07:00")

    def test_volume_curves(self):
        self.assertAlmostEqual(al.alarm_factor(0, 180), 0.08)
        self.assertEqual(al.alarm_factor(180, 180), 1.0)
        self.assertEqual(al.alarm_factor(5, 0), 1.0)
        ramp = [al.alarm_factor(t, 180) for t in range(0, 181, 30)]
        self.assertTrue(all(a < b for a, b in zip(ramp, ramp[1:])))


class WindowsHelpersTest(unittest.TestCase):
    def test_filetime(self):
        self.assertEqual(wake.to_filetime(0), 116444736000000000)

    def test_wake_timer_noop_off_windows(self):
        w = wake.WakeTimer()
        if sys.platform != "win32":
            self.assertFalse(w.available)
            self.assertFalse(w.set(9e9))
        w.close()

    def test_thumb_command(self):
        self.assertEqual(win_taskbar.parse_command((0x1800 << 16) | win_taskbar.BTN_NEXT), win_taskbar.BTN_NEXT)
        self.assertIsNone(win_taskbar.parse_command(win_taskbar.BTN_NEXT))          # обычное меню
        self.assertIsNone(win_taskbar.parse_command((0x1800 << 16) | 5))

    def test_progress_state(self):
        ps = win_taskbar.progress_state
        self.assertEqual(ps("radio", "playing", True), (win_taskbar.TBPF_NOPROGRESS, 0.0))
        self.assertEqual(ps("track", "playing", True, 30, 120), (win_taskbar.TBPF_NORMAL, 0.25))
        self.assertEqual(ps("track", "paused", True, 60, 120), (win_taskbar.TBPF_PAUSED, 0.5))
        self.assertEqual(ps("radio", "error", True)[0], win_taskbar.TBPF_ERROR)
        self.assertEqual(ps("track", "playing", False, 1, 2)[0], win_taskbar.TBPF_NOPROGRESS)

    def test_taskbar_noop(self):
        if sys.platform == "win32":
            self.skipTest("Windows")
        tb = win_taskbar.TaskbarButtons()
        self.assertFalse(tb.available)
        tb.set_buttons(True, True, True, True)
        tb.set_progress(win_taskbar.TBPF_NORMAL, 0.5)
        tb.on_button_created(1)
        tb.close()

    def test_media_text(self):
        st = {"name": "Groove Salad", "favicon": "https://x/y.png"}
        self.assertEqual(mi.media_text("radio", "Song", "Artist", {}, st), ("Song", "Artist", "Groove Salad"))
        self.assertEqual(mi.media_text("radio", "", "", {}, st), ("Groove Salad", "Радио", ""))
        tr = {"title": "T", "artist": "A", "album": "Al", "thumb": "https://t"}
        self.assertEqual(mi.media_text("track", "", "", tr, {}), ("T", "A", "Al"))
        self.assertEqual(mi.cover_url("track", tr, st), "https://t")
        self.assertEqual(mi.cover_url("radio", tr, st), "https://x/y.png")
        self.assertEqual(mi.smtc_status("buffering", True), "playing")
        self.assertEqual(mi.smtc_status("paused", True), "paused")
        self.assertEqual(mi.smtc_status("playing", False), "closed")


# ====================================================================== база
class AlarmDbTest(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.path = Path(self.tmp.name) / "t.db"

    def tearDown(self):
        self.tmp.cleanup()

    def test_crud(self):
        db = Database(self.path)
        aid = db.add_alarm(label="Подъём", time_min=420, days=31, source={"kind": "liked"}, volume=30, wake=True)
        rows = db.list_alarms()
        self.assertEqual(len(rows), 1)
        self.assertEqual(rows[0]["source"], {"kind": "liked"})
        self.assertEqual(rows[0]["wake"], 1)
        db.update_alarm(aid, enabled=False, last_run="2026-12-01 07:00")
        r = db.list_alarms()[0]
        self.assertEqual((r["enabled"], r["last_run"]), (0, "2026-12-01 07:00"))
        db.delete_alarm(aid)
        self.assertEqual(db.list_alarms(), [])
        db.close()

    def test_migration_from_v6(self):
        conn = sqlite3.connect(self.path)
        conn.execute("CREATE TABLE settings(key TEXT PRIMARY KEY, value TEXT)")
        conn.execute("PRAGMA user_version=6")
        conn.commit()
        conn.close()
        db = Database(self.path)
        self.assertEqual(db.conn.execute("PRAGMA user_version").fetchone()[0], SCHEMA_VERSION)
        self.assertGreaterEqual(SCHEMA_VERSION, 7)
        db.add_alarm(time_min=1, days=0, source={})
        self.assertEqual(len(db.list_alarms()), 1)
        db.close()


# ====================================================================== контроллер
class FakePlayer(QObject):
    trackChanged = Signal()
    stateChanged = Signal()

    def __init__(self):
        super().__init__()
        self.state = "playing"
        self.isTrack = False
        self.track = {}
        self.duration = 0.0
        self.position = 0.0
        self.masters = []
        self.calls = []
        self.volume = 40.0

    @property
    def isPlaying(self):
        return self.state in ("playing", "buffering", "connecting")

    def set_master_volume(self, f):
        self.masters.append(round(f, 4))

    def soft_stop(self):
        self.calls.append("soft_stop")
        self.state = "paused" if self.isTrack else "stopped"

    def setVolume(self, v):
        self.volume = v
        self.calls.append(("volume", v))

    def playStation(self, st):
        self.calls.append(("station", st.get("name")))
        self.state = "connecting"

    def playTracks(self, tracks, index, shuffle):
        self.calls.append(("tracks", len(tracks), shuffle))
        self.state = "connecting"

    def playLast(self):
        self.calls.append("last")


class FakeWake:
    available = True

    def __init__(self):
        self.due = None

    def set(self, ts):
        self.due = ts
        return ts is not None

    def close(self):
        pass


class FakePlaylists:
    def playlists(self):
        return [{"id": 5, "name": "Утро", "count": 3}]

    def tracks(self, pid):
        return [{"videoId": f"v{i}"} for i in range(3)] if pid == 5 else []

    def likedTracks(self):
        return [{"videoId": "liked1"}]


class Clock:
    def __init__(self, wall: datetime):
        self.wall = wall
        self.mono = 1000.0

    def now(self):
        return self.wall

    def monotonic(self):
        return self.mono

    def advance(self, sec: float):
        self.wall += timedelta(seconds=sec)
        self.mono += sec


class TimersControllerTest(unittest.TestCase):
    def setUp(self):
        from app.ui.bridge.timers_controller import TimersController
        self.tmp = tempfile.TemporaryDirectory()
        self.db = Database(Path(self.tmp.name) / "t.db")
        self.clock = Clock(datetime(2026, 11, 30, 6, 50, 0))
        self.player = FakePlayer()
        self.wake = FakeWake()
        self.t = TimersController(self.db, self.player, FakePlaylists(), None, None, None,
                                  now=self.clock.now, mono=self.clock.monotonic, wake=self.wake)
        self.t._tick.stop()
        self.t._check.stop()

    def tearDown(self):
        self.t.shutdown()
        self.db.close()
        self.tmp.cleanup()

    def run_for(self, sec, step=0.2):
        n = int(round(sec / step))
        for _ in range(n):
            self.clock.advance(step)
            self.t._on_tick()

    # ---------- будильник ----------
    def _add(self, **kw):
        data = {"time": "07:00", "repeat": "daily", "source": {"kind": "station", "station": {"name": "Soma", "url": "http://s"}},
                "volume": 30, "fadeMin": 1, "wake": True}
        data.update(kw)
        err = self.t.saveAlarm(data)
        self.assertEqual(err, "")

    def test_save_validation(self):
        self.assertTrue(self.t.saveAlarm({"time": "25:00", "source": {"kind": "liked"}}))
        self.assertTrue(self.t.saveAlarm({"time": "07:00", "repeat": "days", "days": 0, "source": {"kind": "liked"}}))
        self.assertTrue(self.t.saveAlarm({"time": "07:00"}))
        self.assertEqual(self.t.saveAlarm({"time": "07:00", "source": {"kind": "liked"}}), "")

    def test_wake_timer_and_next_text(self):
        self._add()
        self.assertEqual(self.t.nextAlarmText, "Будильник: сегодня в 07:00")
        expected = datetime(2026, 11, 30, 7, 0).timestamp() - 75
        self.assertAlmostEqual(self.wake.due, expected, delta=1)
        self.t.setAlarmEnabled(self.t.alarms[0]["id"], False)
        self.assertIsNone(self.wake.due)

    def test_ring_ramp_and_dismiss(self):
        self._add()
        self.clock.advance(10 * 60 + 2)        # 07:00:02
        self.t.check_alarms()
        self.assertTrue(self.t.ringing)
        self.assertIn(("station", "Soma"), self.player.calls)
        self.assertIn(("volume", 30.0), self.player.calls)
        self.assertAlmostEqual(self.player.masters[-1], 0.08, places=3)
        self.run_for(3)                         # ещё подключается — громкость не растёт
        self.assertAlmostEqual(self.player.masters[-1], 0.08, places=3)
        self.player.state = "playing"
        self.run_for(30)
        mid = self.player.masters[-1]
        self.assertGreater(mid, 0.2)
        self.assertLess(mid, 0.6)
        self.run_for(31)
        self.assertEqual(self.player.masters[-1], 1.0)
        # повторно в ту же минуту не звонит
        self.t.dismiss()
        self.assertFalse(self.t.ringing)
        self.t.check_alarms()
        self.assertFalse(self.t.ringing)

    def test_snooze(self):
        self._add()
        self.clock.advance(10 * 60)
        self.t.check_alarms()
        self.assertTrue(self.t.ringing)
        self.t.snooze()
        self.assertFalse(self.t.ringing)
        self.assertTrue(self.t.snoozed)
        self.assertIn("soft_stop", self.player.calls)
        self.assertEqual(self.t.nextAlarmText, "Будильник отложен до 07:10")
        self.clock.advance(9 * 60)
        self.t.check_alarms()
        self.assertFalse(self.t.ringing)
        self.clock.advance(61)
        self.t.check_alarms()
        self.assertTrue(self.t.ringing)
        self.assertFalse(self.t.snoozed)

    def test_once_alarm_disables_itself(self):
        self._add(repeat="once")
        self.clock.advance(10 * 60)
        self.t.check_alarms()
        self.assertTrue(self.t.ringing)
        self.assertFalse(self.t.alarms[0]["enabled"])

    def test_missed_before_start_not_rung(self):
        from app.ui.bridge.timers_controller import TimersController
        self._add(time="06:45")                   # уже прошло (сейчас 06:50) до «запуска»
        t2 = TimersController(self.db, self.player, FakePlaylists(), None, None, None,
                              now=self.clock.now, mono=self.clock.monotonic, wake=FakeWake())
        t2.check_alarms()
        self.assertFalse(t2.ringing)
        t2.shutdown()

    def test_playlist_source_and_retry(self):
        self._add(source={"kind": "playlist", "id": 5, "name": "Утро"}, shuffle=True)
        self.clock.advance(10 * 60)
        self.t.check_alarms()
        self.assertIn(("tracks", 3, True), self.player.calls)
        self.assertEqual(self.t.ringInfo["sourceName"], "Плейлист «Утро»")
        n = self.player.calls.count(("tracks", 3, True))
        self.run_for(41)                           # звук так и не пошёл — повтор
        self.assertEqual(self.player.calls.count(("tracks", 3, True)), n + 1)

class MediaKeysTest(unittest.TestCase):
    def test_dedupe(self):
        class P(QObject):
            stateChanged = Signal()
            songChanged = Signal()
            trackChanged = Signal()
            stationChanged = Signal()
            modeChanged = Signal()
            navChanged = Signal()
            positionChanged = Signal()
            mode, track, station, hasMedia, songTitle, songArtist = "radio", {}, {}, False, "", ""
            state, isPlaying, hasPrev, hasNext, canSeek, duration, position = "stopped", False, False, False, False, 0, 0
            n = 0

            def toggle(self):
                self.n += 1

            def next(self):
                self.n += 10

        p = P()
        m = mi.MediaIntegration(p)
        m.mediaKey("toggle")
        m.mediaKey("play")           # то же нажатие пришло второй раз (SMTC) — игнор
        self.assertEqual(p.n, 1)
        m.mediaKey("next")
        self.assertEqual(p.n, 11)
        m.shutdown()


if __name__ == "__main__":
    os.environ.setdefault("RADIOFILL_AO", "null")
    unittest.main()
