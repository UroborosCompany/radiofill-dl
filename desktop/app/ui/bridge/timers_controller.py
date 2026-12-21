"""Будильник (этап 5.3). В QML доступно как `Timers`.

Будильник: в заданное время включает станцию, плейлист YouTube или «Любимые треки», громкость нарастает за
несколько минут. Дни недели, «Отложить на 10 мин». Может разбудить компьютер из сна (services/wake.py).
Громкость пользователя не меняется — нарастание идёт отдельным множителем движка (AudioEngine.set_master).
(Таймер сна был в 0.7.0 и убран в 0.7.1 по просьбе пользователя.)
"""

from __future__ import annotations

import logging
import random
import time
from datetime import datetime, timedelta
from typing import Any, Callable, Dict, List, Optional

from PySide6.QtCore import Property, QObject, QTimer, Signal, Slot

from ...core import alarms as al
from ...core.db import Database
from ...services import windows
from ...services.wake import WakeTimer
from .library import plain_station
from ...i18n import tr

log = logging.getLogger(__name__)

TICK_MS = 200
CHECK_MS = 5000
SNOOZE_MIN = 10
WAKE_AHEAD_SEC = 75          # будим компьютер чуть раньше — успеет подняться сеть
AWAKE_AHEAD_SEC = 150        # и не даём ему снова уснуть до звонка
RETRY_AFTER_SEC = 40         # звук так и не пошёл — пробуем включить ещё раз (сеть после сна)


def _plain(v: Any) -> Any:
    if hasattr(v, "toVariant"):
        v = v.toVariant()
    return v


class TimersController(QObject):
    alarmsChanged = Signal()
    ringChanged = Signal()
    showRequested = Signal()          # будильник зазвонил — показать окно

    def __init__(self, db: Database, player, playlists=None, rec=None, app=None, parent=None,
                 now: Callable[[], datetime] = datetime.now, mono: Callable[[], float] = time.monotonic,
                 wake: Optional[WakeTimer] = None) -> None:
        super().__init__(parent)
        self._db = db
        self._p = player
        self._playlists = playlists
        self._rec = rec
        self._app = app
        self._now = now
        self._mono = mono
        self._wake = wake if wake is not None else WakeTimer()
        self._started_at = now()

        self._master = 1.0

        # будильник
        self._alarms: List[Dict[str, Any]] = []
        self._ring: Optional[Dict[str, Any]] = None    # что звенит (видно оверлей)
        self._ramp: Optional[Dict[str, Any]] = None    # нарастание громкости {t0, fade, started, retried}
        self._snooze_at: Optional[datetime] = None
        self._snooze_src: Optional[Dict[str, Any]] = None
        self._next_text = ""
        self._awake = False

        self._tick = QTimer(self, interval=TICK_MS)
        self._tick.timeout.connect(self._on_tick)
        self._check = QTimer(self, interval=CHECK_MS)
        self._check.timeout.connect(self.check_alarms)

        self._reload()
        self._check.start()
        QTimer.singleShot(1500, self.check_alarms)

    # ================================================================ общая громкость
    def _set_master(self, f: float) -> None:
        self._master = max(0.0, min(1.0, f))
        self._p.set_master_volume(self._master)

    def _ensure_tick(self) -> None:
        if not self._tick.isActive():
            self._tick.start()

    def _on_tick(self) -> None:
        if self._ramp is not None:
            self._ramp_step(self._mono())
        else:
            self._tick.stop()

    # ================================================================ будильник: список
    def _reload(self) -> None:
        self._alarms = self._db.list_alarms()
        self._update_next(force=True)

    def _source_name(self, src: Dict[str, Any]) -> str:
        kind = (src or {}).get("kind")
        if kind == "station":
            return str((src.get("station") or {}).get("name") or src.get("name") or tr("Станция"))
        if kind == "liked":
            return tr("Любимые треки")
        if kind == "playlist":
            name = src.get("name") or ""
            if self._playlists is not None:
                for p in self._playlists.playlists():
                    if int(p.get("id") or 0) == int(src.get("id") or 0):
                        name = p.get("name") or name
            return tr("Плейлист «{name}»").format(name=name) if name else tr("Плейлист")
        return tr("Последняя станция")

    def _alarm_view(self, a: Dict[str, Any], now: datetime) -> Dict[str, Any]:
        nxt = al.next_ring(a, now)
        src = a.get("source") or {}
        return {
            "id": int(a["id"]), "label": a.get("label") or "", "time": al.hhmm(a.get("time_min") or 0),
            "timeMin": int(a.get("time_min") or 0), "days": int(a.get("days") or 0),
            "once": int(a.get("days") or 0) == 0, "onceDate": a.get("once_date") or "",
            "daysText": al.days_text(a.get("days") or 0, a.get("once_date") or ""),
            "source": src, "sourceKey": self._source_key(src), "sourceName": self._source_name(src),
            "volume": float(a.get("volume") or 35), "fadeMin": int(a.get("fade_min") or 0),
            "wake": bool(a.get("wake")), "shuffle": bool(a.get("shuffle")), "enabled": bool(a.get("enabled")),
            "nextText": (al.when_text(nxt, now) + " · " + al.until_text(nxt, now)) if nxt else "",
        }

    def _alarm_list(self) -> List[Dict[str, Any]]:
        now = self._now()
        return [self._alarm_view(a, now) for a in self._alarms]

    def _nearest(self, now: datetime, wake_only: bool = False):
        best = None
        for a in self._alarms:
            if wake_only and not a.get("wake"):
                continue
            w = al.next_ring(a, now)
            if w and (best is None or w < best[0]):
                best = (w, a)
        if self._snooze_at and self._snooze_at > now and (best is None or self._snooze_at < best[0]):
            best = (self._snooze_at, self._snooze_src or {})
        return best

    def _update_next(self, force: bool = False) -> None:
        now = self._now()
        best = self._nearest(now)
        if self._snooze_at and best and best[0] == self._snooze_at:
            text = tr("Будильник отложен до {v1}").format(v1=self._snooze_at.strftime('%H:%M'))
        elif best:
            text = tr("Будильник: {v1}").format(v1=al.when_text(best[0], now))
        else:
            text = ""
        if force or text != self._next_text:
            self._next_text = text
            self.alarmsChanged.emit()

    def _source_key(self, src: Dict[str, Any]) -> str:
        kind = (src or {}).get("kind")
        if kind == "station":
            st = src.get("station") or {}
            return "st:" + str(st.get("uuid") or st.get("url") or "")
        if kind == "playlist":
            return f"pl:{int(src.get('id') or 0)}"
        if kind == "liked":
            return "liked"
        return ""

    alarms = Property("QVariantList", _alarm_list, notify=alarmsChanged)
    nextAlarmText = Property(str, lambda self: self._next_text, notify=alarmsChanged)
    hasNextAlarm = Property(bool, lambda self: bool(self._next_text), notify=alarmsChanged)
    wakeAvailable = Property(bool, lambda self: self._wake.available, constant=True)
    snoozed = Property(bool, lambda self: self._snooze_at is not None, notify=alarmsChanged)

    @Slot(result="QVariantList")
    def sourceChoices(self) -> List[Dict[str, Any]]:  # noqa: N802
        out: List[Dict[str, Any]] = []
        stations = self._rec.stationChoices() if self._rec is not None else []
        for st in stations:
            src = {"kind": "station", "station": plain_station(st), "name": st.get("name") or ""}
            out.append({"value": self._source_key(src), "label": st.get("name") or st.get("url"),
                        "section": tr("Радиостанции"), "src": src})
        liked = {"kind": "liked", "name": tr("Любимые треки")}
        out.append({"value": "liked", "label": tr("Любимые треки"), "section": "YouTube", "src": liked})
        if self._playlists is not None:
            for p in self._playlists.playlists():
                if int(p.get("count") or 0) <= 0:
                    continue
                src = {"kind": "playlist", "id": int(p["id"]), "name": p.get("name") or ""}
                out.append({"value": self._source_key(src), "label": p.get("name") or tr("Плейлист"),
                            "section": "YouTube", "src": src})
        return out

    @Slot(int, result="QVariantMap")
    def alarm(self, aid: int) -> Dict[str, Any]:
        for a in self._alarms:
            if int(a["id"]) == int(aid):
                return self._alarm_view(a, self._now())
        return {}

    @Slot("QVariant", result=str)
    def saveAlarm(self, data) -> str:  # noqa: N802
        """data: {id, label, time 'HH:MM', repeat once|daily|days, days, source, volume, fadeMin, wake, shuffle}.
        Возвращает текст ошибки или ''."""
        d = _plain(data) or {}
        t = al.parse_hhmm(d.get("time") or "")
        if t is None:
            return tr("Укажите время в формате ЧЧ:ММ")
        repeat = d.get("repeat") or "once"
        days = al.ALL_DAYS if repeat == "daily" else int(d.get("days") or 0) if repeat == "days" else 0
        if repeat == "days" and days == 0:
            return tr("Отметьте хотя бы один день")
        src = _plain(d.get("source")) or {}
        if not isinstance(src, dict) or not src.get("kind"):
            return tr("Выберите, что включить")
        if src.get("kind") == "station":
            src = {"kind": "station", "station": plain_station(src.get("station") or {}),
                   "name": (src.get("station") or {}).get("name") or src.get("name") or ""}
            if not src["station"].get("url"):
                return tr("У станции нет адреса потока")
        now = self._now()
        fields = dict(label=str(d.get("label") or "").strip()[:60], time_min=t, days=days,
                      once_date=al.default_once_date(t, now) if days == 0 else None, source=src,
                      volume=max(1.0, min(100.0, float(d.get("volume") or 35))),
                      fade_min=max(0, min(30, int(d.get("fadeMin") or 0))), wake=bool(d.get("wake", True)),
                      shuffle=bool(d.get("shuffle")), enabled=True, last_run=None)
        aid = int(d.get("id") or 0)
        if aid:
            self._db.update_alarm(aid, **fields)
        else:
            aid = self._db.add_alarm(**fields)
        self._reload()
        self.check_alarms()
        a = next((x for x in self._alarms if int(x["id"]) == aid), None)
        if a and self._app:
            nxt = al.next_ring(a, self._now())
            if nxt:
                self._app.toast(tr("Будильник: {v1} ({v3})").format(v1=al.when_text(nxt, self._now()), v3=al.until_text(nxt, self._now())))
        return ""

    @Slot(int, bool)
    def setAlarmEnabled(self, aid: int, on: bool) -> None:  # noqa: N802
        a = next((x for x in self._alarms if int(x["id"]) == int(aid)), None)
        if not a:
            return
        fields: Dict[str, Any] = {"enabled": bool(on)}
        if on and int(a.get("days") or 0) == 0:
            # разовый будильник снова включили — на ближайшее такое время
            fields["once_date"] = al.default_once_date(int(a.get("time_min") or 0), self._now())
            fields["last_run"] = None
        self._db.update_alarm(int(aid), **fields)
        self._reload()
        self.check_alarms()

    @Slot(int)
    def removeAlarm(self, aid: int) -> None:  # noqa: N802
        self._db.delete_alarm(int(aid))
        self._reload()
        self.check_alarms()

    @Slot("QVariant")
    def testAlarm(self, data) -> None:  # noqa: N802
        """«Проверить»: позвонить прямо сейчас (нарастание за 15 с), ничего не сохраняя."""
        d = _plain(data) or {}
        src = _plain(d.get("source")) or {}
        fake = {"id": 0, "label": d.get("label") or tr("Проверка будильника"), "time_min": 0, "days": 0,
                "source": src, "volume": float(d.get("volume") or 35), "fade_min": 0,
                "shuffle": bool(d.get("shuffle"))}
        self._ring_now(fake, self._now(), test=True)

    # ================================================================ будильник: срабатывание
    @Slot()
    def check_alarms(self) -> None:
        now = self._now()
        if self._snooze_at and now >= self._snooze_at:
            src = self._snooze_src or {}
            self._snooze_at = None
            self._snooze_src = None
            self._ring_now(src, now, snooze=True)
        else:
            for a in self._alarms:
                when = al.due(a, now)
                if when is None:
                    continue
                if when.timestamp() < self._started_at.timestamp() - 5:
                    # время прошло ещё до запуска программы — не звоним задним числом
                    self._db.update_alarm(int(a["id"]), last_run=al.run_key(when),
                                          **({"enabled": False} if int(a.get("days") or 0) == 0 else {}))
                    self._reload()
                    continue
                self._db.update_alarm(int(a["id"]), last_run=al.run_key(when),
                                      **({"enabled": False} if int(a.get("days") or 0) == 0 else {}))
                self._reload()
                self._ring_now(a, now)
                break
        # пробуждение компьютера и запрет сна перед звонком
        wake = self._nearest(now, wake_only=True)
        if wake and self._snooze_at and wake[0] == self._snooze_at and not (self._snooze_src or {}).get("wake", 1):
            wake = None
        self._wake.set(wake[0].timestamp() - WAKE_AHEAD_SEC if wake else None)
        soon = self._nearest(now)
        need_awake = bool(soon and (soon[0] - now).total_seconds() <= AWAKE_AHEAD_SEC) or self._ring is not None
        if need_awake != self._awake:
            self._awake = need_awake
            windows.keep_awake(need_awake, "alarm")
        self._update_next()

    def _ring_now(self, a: Dict[str, Any], now: datetime, snooze: bool = False, test: bool = False) -> None:
        log.info("Будильник: %s (%s)%s", a.get("label") or al.hhmm(a.get("time_min") or 0),
                 self._source_name(a.get("source") or {}), " — после «Отложить»" if snooze else "")
        fade = 15.0 if test else max(0, int(a.get("fade_min") or 0)) * 60.0
        self._ring = {
            "id": int(a.get("id") or 0), "label": a.get("label") or (tr("Проверка будильника") if test else tr("Будильник")),
            "time": now.strftime("%H:%M"), "sourceName": self._source_name(a.get("source") or {}),
            "source": a.get("source") or {}, "volume": float(a.get("volume") or 35), "fade_min": a.get("fade_min"),
            "shuffle": bool(a.get("shuffle")), "wake": a.get("wake", 1), "test": test,
        }
        self._ramp = {"t0": None, "fade": fade, "rang": self._mono(), "retried": False}
        self._set_master(al.alarm_factor(0, fade) if fade > 0 else 1.0)
        vol = float(a.get("volume") or 0)
        if vol > 0:
            self._p.setVolume(vol)
        self._start_source(self._ring["source"], self._ring["shuffle"])
        self._ensure_tick()
        if not self._awake:
            self._awake = True
            windows.keep_awake(True, "alarm")
        windows.wake_display()
        self.ringChanged.emit()
        self.showRequested.emit()

    def _start_source(self, src: Dict[str, Any], shuffle: bool) -> None:
        kind = (src or {}).get("kind")
        p = self._p
        if kind == "station" and (src.get("station") or {}).get("url"):
            p.playStation(dict(src["station"]))
            return
        tracks: List[Dict[str, Any]] = []
        if self._playlists is not None:
            try:
                if kind == "playlist":
                    tracks = self._playlists.tracks(int(src.get("id") or 0))
                elif kind == "liked":
                    tracks = self._playlists.likedTracks()
            except Exception as e:  # noqa: BLE001
                log.warning("Будильник: не удалось получить треки: %s", e)
        if tracks:
            start = random.randrange(len(tracks)) if shuffle else 0
            p.playTracks(tracks, start, bool(shuffle))
            return
        if kind in ("playlist", "liked") and self._app:
            self._app.toast(tr("Будильник: плейлист пуст — включаю последнюю станцию"))
        p.playLast()

    def _ramp_step(self, now: float) -> None:
        r = self._ramp
        if r is None:
            return
        playing = self._p.state == "playing"
        if r["t0"] is None:
            if playing:
                r["t0"] = now                     # нарастание считаем с момента, когда пошёл звук
            elif not r["retried"] and now - r["rang"] > RETRY_AFTER_SEC and self._ring is not None:
                r["retried"] = True
                log.info("Будильник: звук так и не пошёл — пробую ещё раз")
                self._start_source(self._ring["source"], self._ring["shuffle"])
            return
        f = al.alarm_factor(now - r["t0"], r["fade"])
        self._set_master(f)
        if f >= 1.0:
            self._ramp = None

    @Slot()
    def snooze(self) -> None:
        if self._ring is None:
            return
        src = dict(self._ring)
        self._ring = None
        self._ramp = None
        self._p.soft_stop()
        QTimer.singleShot(900, lambda: self._ramp or self._set_master(1.0))
        if not src.get("test"):
            self._snooze_at = self._now().replace(microsecond=0) + timedelta(minutes=SNOOZE_MIN)
            self._snooze_src = {"id": src["id"], "label": src["label"], "time_min": 0, "source": src["source"],
                                "volume": src["volume"], "fade_min": src.get("fade_min") or 0,
                                "shuffle": src["shuffle"], "wake": src.get("wake", 1)}
            if self._app:
                self._app.toast(tr("Будильник отложен на {SNOOZE_MIN} мин — до {v3}").format(SNOOZE_MIN=SNOOZE_MIN, v3=self._snooze_at.strftime('%H:%M')))
        self.ringChanged.emit()
        self.check_alarms()

    @Slot()
    def dismiss(self) -> None:
        """«Выключить»: остановить музыку будильника."""
        if self._ring is None and self._ramp is None:
            return
        self._ring = None
        self._ramp = None
        self._p.soft_stop()
        QTimer.singleShot(900, lambda: self._ramp or self._set_master(1.0))
        self.ringChanged.emit()
        self.check_alarms()

    @Slot()
    def keepPlaying(self) -> None:  # noqa: N802
        """«Слушать дальше»: убрать окно будильника, музыка продолжает играть (нарастание громкости доводится)."""
        if self._ring is None:
            return
        self._ring = None
        self.ringChanged.emit()
        self.check_alarms()

    @Slot()
    def cancelSnooze(self) -> None:  # noqa: N802
        if self._snooze_at is None:
            return
        self._snooze_at = None
        self._snooze_src = None
        self.check_alarms()
        self._update_next(force=True)

    ringing = Property(bool, lambda self: self._ring is not None, notify=ringChanged)
    ringInfo = Property("QVariantMap", lambda self: dict(self._ring or {}), notify=ringChanged)
    snoozeMinutes = Property(int, lambda self: SNOOZE_MIN, constant=True)

    def shutdown(self) -> None:
        self._tick.stop()
        self._check.stop()
        self._wake.close()
        if self._awake:
            windows.keep_awake(False, "alarm")
            self._awake = False
        try:
            self._p.set_master_volume(1.0)
        except Exception:  # noqa: BLE001
            pass
