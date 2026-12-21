"""Этап 6 (0.8.0): свои уведомления в углу экрана — раскладка, стопка, замена, условия показа, события плеера."""

import sys
import unittest

from PySide6.QtCore import QCoreApplication, QObject, QRect, Signal

from app.services import windows
from app.ui.bridge import notify_controller as nc

_app = QCoreApplication.instance() or QCoreApplication(sys.argv)

AREA = QRect(0, 0, 1920, 1040)     # рабочая область (без панели задач)


class _Settings(QObject):
    changed = Signal(str)

    def __init__(self, **kw):
        super().__init__()
        self.v = {"notifyEnabled": True, "notifyRadio": True, "notifyTrack": True, "notifyRecord": True,
                  "notifyWhen": "inactive", "notifyCorner": "br", "notifyScreen": "primary", "notifyDuration": 6,
                  "notifyQuiet": True, "notifyHideWithMini": False}
        self.v.update(kw)

    def get(self, k):
        return self.v.get(k)

    def set(self, k, val):
        self.v[k] = val
        self.changed.emit(k)


class _Player(QObject):
    songChanged = Signal()
    trackChanged = Signal()

    def __init__(self):
        super().__init__()
        self.isTrack = False
        self.track = {}
        self.station = {"uuid": "u1", "name": "Groove Salad", "favicon": "http://x/icon.png"}
        self.songArtist = ""
        self.songTitle = ""
        self.isPlaying = True
        self.queueTitle = ""

    @property
    def hasSong(self):
        return bool(self.songTitle)

    def song(self, artist, title):
        self.songArtist, self.songTitle = artist, title
        self.songChanged.emit()

    def play_track(self, vid, title="T", artist="A"):
        self.isTrack = True
        self.track = {"videoId": vid, "title": title, "artist": artist, "thumb": "http://x/t.jpg"}
        self.songTitle, self.songArtist = title, artist
        self.trackChanged.emit()
        self.songChanged.emit()


def _make(state="inactive", mini=False, mini_rect=None, blocked=False, player=None, **kw):
    s = _Settings(**kw)
    n = nc.NotifyController(s, player)
    env = {"state": state, "mini": mini, "blocked": blocked}
    n.set_env(window_state=lambda: env["state"], mini_active=lambda: env["mini"], mini_rect=lambda: mini_rect,
              screen_rect=lambda: AREA, blocked=lambda: env["blocked"])
    return n, s, env


def _data(title="Song"):
    return {"header": "h", "title": title, "subtitle": "a", "art": "", "artName": "", "artKind": "station"}


class LayoutTest(unittest.TestCase):
    def test_corners(self):
        W, H, M = nc.CARD_W, nc.CARD_H, nc.MARGIN
        self.assertEqual(nc.layout_positions(AREA, "br", 1), [(1920 - M - W, 1040 - M - H)])
        self.assertEqual(nc.layout_positions(AREA, "bl", 1), [(M, 1040 - M - H)])
        self.assertEqual(nc.layout_positions(AREA, "tr", 1), [(1920 - M - W, M)])
        self.assertEqual(nc.layout_positions(AREA, "tl", 1), [(M, M)])

    def test_stack_grows_away_from_corner(self):
        b = nc.layout_positions(AREA, "br", 3)
        self.assertEqual([y for _, y in b], [b[0][1] - i * (nc.CARD_H + nc.GAP) for i in range(3)])
        t = nc.layout_positions(AREA, "tl", 3)
        self.assertEqual([y for _, y in t], [nc.MARGIN + i * (nc.CARD_H + nc.GAP) for i in range(3)])

    def test_second_monitor_offset(self):
        area = QRect(1920, -200, 1280, 984)
        (x, y), = nc.layout_positions(area, "tl", 1)
        self.assertEqual((x, y), (1920 + nc.MARGIN, -200 + nc.MARGIN))

    def test_jumps_over_mini_player(self):
        mini = QRect(1920 - 24 - 380, 1040 - 24 - 110, 380, 110)        # мини-плеер в своём углу по умолчанию
        pts = nc.layout_positions(AREA, "br", 2, mini)
        for x, y in pts:
            self.assertFalse(mini.intersects(QRect(x, y, nc.CARD_W, nc.CARD_H)))
        self.assertEqual(pts[0][1], mini.y() - nc.GAP - nc.CARD_H)
        self.assertEqual(pts[1][1], pts[0][1] - nc.GAP - nc.CARD_H)
        # мини-плеер в другом углу — не мешает
        far = QRect(20, 20, 380, 110)
        self.assertEqual(nc.layout_positions(AREA, "br", 1, far), nc.layout_positions(AREA, "br", 1))


class StackTest(unittest.TestCase):
    def test_post_positions_and_window_offset(self):
        n, s, _ = _make()
        self.assertTrue(n.post("record", _data("one")))
        it = n.items()[0]
        cx, cy = nc.layout_positions(AREA, "br", 1)[0]
        self.assertEqual((it["x"], it["y"]), (cx - nc.PAD, cy - nc.PAD))
        self.assertEqual(it["pos"], 0)

    def test_newest_at_corner_and_eviction(self):
        n, s, _ = _make()
        for t in ("a", "b", "c", "d"):
            n.post("record", _data(t))
        items = n.items()
        self.assertEqual(len(items), nc.SLOTS)
        self.assertEqual([i["title"] for i in items], ["d", "c", "b"])     # «a» — самое старое — ушло
        self.assertEqual([i["pos"] for i in items], [0, 1, 2])

    def test_same_key_replaces_in_place(self):
        n, s, _ = _make()
        n.post("radio", _data("first"), key="now")
        n.post("record", _data("rec"))
        now = next(i for i in n.items() if i["key"] == "now")
        n.post("track", _data("second"), key="now")
        items = n.items()
        self.assertEqual(len(items), 2)
        rep = next(i for i in items if i["key"] == "now")
        self.assertEqual(rep["title"], "second")
        self.assertEqual(rep["kind"], "track")
        self.assertEqual((rep["id"], rep["pos"]), (now["id"], now["pos"]))
        self.assertGreater(rep["stamp"], now["stamp"])

    def test_dismiss_compacts_stack(self):
        n, s, _ = _make()
        for t in ("a", "b", "c"):
            n.post("record", _data(t))
        nearest = n.items()[0]
        n.dismiss(nearest["id"])
        items = n.items()
        self.assertEqual([i["title"] for i in items], ["b", "a"])
        self.assertEqual([i["pos"] for i in items], [0, 1])
        self.assertEqual(items[0]["y"], nc.layout_positions(AREA, "br", 1)[0][1] - nc.PAD)
        n.dismiss(9999)                     # неизвестный id — ничего не ломает
        self.assertEqual(len(n.items()), 2)

    def test_corner_change_relayouts(self):
        n, s, _ = _make()
        n.post("record", _data())
        s.set("notifyCorner", "tl")
        it = n.items()[0]
        self.assertEqual((it["x"], it["y"]), (nc.MARGIN - nc.PAD, nc.MARGIN - nc.PAD))

    def test_disable_clears(self):
        n, s, _ = _make()
        n.post("record", _data())
        s.set("notifyEnabled", False)
        self.assertEqual(n.items(), [])

    def test_qml_slots_shape(self):
        n, s, _ = _make()
        n.post("record", _data())
        slots = n.slots
        self.assertEqual(len(slots), nc.SLOTS)
        self.assertEqual(sum(1 for x in slots if x), 1)


class RulesTest(unittest.TestCase):
    def test_when_modes(self):
        n, s, env = _make(state="active")
        self.assertFalse(n.allowed("radio"))           # inactive: смотрят в окно — не мешаем
        env["state"] = "inactive"
        self.assertTrue(n.allowed("radio"))
        s.v["notifyWhen"] = "hidden"
        self.assertFalse(n.allowed("radio"))
        env["state"] = "hidden"
        self.assertTrue(n.allowed("radio"))
        s.v["notifyWhen"] = "always"
        env["state"] = "active"
        self.assertTrue(n.allowed("radio"))

    def test_kinds_master_quiet_mini(self):
        n, s, env = _make()
        s.v["notifyTrack"] = False
        self.assertFalse(n.allowed("track"))
        self.assertTrue(n.allowed("radio"))
        env["blocked"] = True                           # игра на весь экран
        self.assertFalse(n.allowed("radio"))
        s.v["notifyQuiet"] = False
        self.assertTrue(n.allowed("radio"))
        env["mini"] = True
        self.assertTrue(n.allowed("radio"))
        s.v["notifyHideWithMini"] = True
        self.assertFalse(n.allowed("radio"))
        s.v["notifyEnabled"] = False
        self.assertFalse(n.allowed("info"))

    def test_info_ignores_when(self):
        n, s, env = _make(state="active", notifyWhen="hidden")
        self.assertTrue(n.info("Программа работает в трее", "…"))
        self.assertEqual(n.items()[0]["kind"], "info")

    def test_force_and_blocked_post(self):
        n, s, env = _make(state="active")
        self.assertFalse(n.post("radio", _data()))
        self.assertTrue(n.post("radio", _data(), force=True))

    def test_shutdown_stops_posting(self):
        n, s, env = _make()
        n.shutdown()
        self.assertFalse(n.post("record", _data(), force=True))

    def test_windows_state_helper_safe_elsewhere(self):
        if not windows.IS_WINDOWS:
            self.assertEqual(windows.notification_state(), 0)
            self.assertFalse(windows.notifications_blocked())


class PlayerEventsTest(unittest.TestCase):
    def setUp(self):
        self.p = _Player()
        self.n, self.s, self.env = _make(player=self.p)

    def test_radio_debounced_and_deduped(self):
        p, n = self.p, self.n
        p.song("Artist", "Title")
        self.assertTrue(n._radio_timer.isActive())
        self.assertEqual(n.items(), [])                 # ещё ждём
        n._radio_timer.stop()
        n._fire_radio()
        it = n.items()[0]
        self.assertEqual((it["kind"], it["title"], it["subtitle"], it["key"]), ("radio", "Title", "Artist", "now"))
        self.assertEqual(it["header"], "В эфире · Groove Salad")
        self.assertEqual(it["stationUuid"], "u1")
        n.dismiss(it["id"])
        p.song("", "")                                  # реклама без названия
        p.song("Artist", "Title")                       # переподключились — та же песня
        n._radio_timer.stop()
        n._fire_radio()
        self.assertEqual(n.items(), [])

    def test_radio_changed_while_waiting(self):
        p, n = self.p, self.n
        p.song("A", "One")
        pend = n._radio_pending
        p.song("B", "Two")
        n._radio_pending = pend                         # старый таймер сработал после новой смены
        n._fire_radio()
        self.assertEqual(n.items(), [])

    def test_radio_not_when_paused_or_inactive_window(self):
        p, n = self.p, self.n
        p.isPlaying = False
        p.song("A", "One")
        n._fire_radio()
        self.assertEqual(n.items(), [])
        p.isPlaying = True
        self.env["state"] = "active"
        p.song("A", "Two")
        n._fire_radio()
        self.assertEqual(n.items(), [])
        self.env["state"] = "inactive"                 # и не запомнили как «уже показано»
        p.song("x", "y")
        p.song("A", "Two")
        n._fire_radio()
        self.assertEqual(n.items()[0]["title"], "Two")

    def test_track_once_per_video(self):
        p, n = self.p, self.n
        p.play_track("v1", "Song 1", "Band")
        self.assertTrue(n._track_timer.isActive())
        n._track_timer.stop()
        n._fire_track()
        it = n.items()[0]
        self.assertEqual((it["kind"], it["title"], it["artKind"], it["art"]), ("track", "Song 1", "cover", "http://x/t.jpg"))
        p.trackChanged.emit()                           # уточнилась длительность — тот же трек
        self.assertFalse(n._track_timer.isActive())
        p.play_track("v2", "Song 2")
        p.play_track("v3", "Song 3")                    # быстро пролистали
        n._track_timer.stop()
        n._fire_track()
        items = n.items()
        self.assertEqual(len(items), 1)                 # «сейчас играет» заменилось, а не накопилось
        self.assertEqual(items[0]["title"], "Song 3")

    def test_restored_session_not_announced(self):
        p = _Player()
        p.isTrack = True
        p.track = {"videoId": "v9", "title": "Old"}
        n, s, env = _make(player=p)
        p.trackChanged.emit()
        self.assertFalse(n._track_timer.isActive())

    def test_record_saved(self):
        n = self.n
        n.on_song_saved({"id": 5, "artist": "A", "title": "T", "incomplete": True,
                         "station": {"name": "Groove Salad", "favicon": "f"}})
        it = n.items()[0]
        self.assertEqual((it["kind"], it["recId"], it["subtitle"]), ("record", 5, "A · неполная"))
        self.assertEqual(it["header"], "Записано · Groove Salad")

    def test_example_without_playback(self):
        p = _Player()
        p.station = {}
        n, s, env = _make(state="active", player=p)
        n.test()                                        # «Показать пример» — даже когда окно активно
        self.assertTrue(n.items()[0].get("sample"))


class RecorderSignalTest(unittest.TestCase):
    def test_save_song_returns_details(self):
        import inspect

        from app.ui.bridge import recorder_controller as rc

        src = inspect.getsource(rc.save_song)
        self.assertIn('"incomplete": not complete', src)
        self.assertTrue(hasattr(rc.RecorderController, "songSaved"))


class TrayHintTest(unittest.TestCase):
    def test_tray_has_no_song_balloons(self):
        from app.services import tray

        self.assertFalse(hasattr(tray.Tray, "_notify_song"))


if __name__ == "__main__":
    unittest.main()
