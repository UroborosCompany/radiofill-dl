"""Свои уведомления в углу экрана (этап 6). В QML доступно как `Notify`.

Окна — components/NotificationWindow.qml: три заранее созданных окна-«слота». Здесь — что показывать, когда
показывать (настройки), куда ставить (угол, экран, обход мини-плеера) и как складывать в стопку.

Виды уведомлений:
  radio  — новая песня в эфире (обложка-логотип станции, ⭐, пауза);
  track  — новый трек YouTube (обложка, ♡, следующий);
  record — песня сохранена из записи эфира (папка, щелчок — «Записи»);
  info   — служебное сообщение программы (например, «работает в трее»).
radio и track делят ключ «now» — новое «сейчас играет» заменяет старое, а не копится стопкой.
"""

from __future__ import annotations

import logging
import time
from typing import Any, Callable, Dict, List, Optional

from PySide6.QtCore import Property, QObject, QRect, QTimer, Signal, Slot

from ...services import windows
from ...i18n import tr

log = logging.getLogger(__name__)

SLOTS = 3
CARD_W, CARD_H = 360, 92
PAD = 14          # прозрачное поле вокруг карточки внутри окна (тень и сдвиг при появлении)
MARGIN = 12       # от края рабочей области экрана до карточки
GAP = 10          # между карточками в стопке

RADIO_DEBOUNCE_MS = 1500     # ICY иногда шлёт «название → пусто → название»; ждём, пока устоится
TRACK_DEBOUNCE_MS = 700      # быстро листают очередь — показать только последний
RADIO_REPEAT_SEC = 600       # та же песня той же станции (переподключение) — не повторять 10 минут

KIND_SETTING = {"radio": "notifyRadio", "track": "notifyTrack", "record": "notifyRecord"}
CORNERS = ("br", "bl", "tr", "tl")
WHEN = ("always", "inactive", "hidden")


class NotifyController(QObject):
    slotsChanged = Signal()

    def __init__(self, settings, player=None, app=None, parent=None) -> None:
        super().__init__(parent)
        self._settings = settings
        self._player = player
        self._app = app
        self._slots: List[Dict[str, Any]] = [{} for _ in range(SLOTS)]
        self._seq = 0
        self._stamp = 0
        self._closing = False
        # окружение задаёт main.py; по умолчанию — «окно спрятано», мини-плеера нет, основной экран
        self._window_state: Callable[[], str] = lambda: "hidden"
        self._mini_active: Callable[[], bool] = lambda: False
        self._mini_rect: Callable[[], Optional[QRect]] = lambda: None
        self._screen_rect: Callable[[], QRect] = _primary_rect
        self._on_activate: Callable[[Dict[str, Any]], None] = lambda d: None
        self._blocked: Callable[[], bool] = windows.notifications_blocked

        self._radio_pending: Optional[tuple] = None
        self._radio_seen: Dict[tuple, float] = {}
        self._track_pending = ""
        self._track_last = ""
        self._radio_timer = QTimer(self, singleShot=True, interval=RADIO_DEBOUNCE_MS)
        self._radio_timer.timeout.connect(self._fire_radio)
        self._track_timer = QTimer(self, singleShot=True, interval=TRACK_DEBOUNCE_MS)
        self._track_timer.timeout.connect(self._fire_track)

        if player is not None:
            player.songChanged.connect(self._on_song)
            player.trackChanged.connect(self._on_track)
            if player.isTrack and player.track:
                self._track_last = str(player.track.get("videoId") or "")   # восстановленный сеанс — не объявлять
        settings.changed.connect(self._on_setting)

    # ---------- окружение ----------
    def set_env(self, *, window_state=None, mini_active=None, mini_rect=None, screen_rect=None, on_activate=None,
                blocked=None) -> None:
        if window_state is not None:
            self._window_state = window_state
        if mini_active is not None:
            self._mini_active = mini_active
        if mini_rect is not None:
            self._mini_rect = mini_rect
        if screen_rect is not None:
            self._screen_rect = screen_rect
        if on_activate is not None:
            self._on_activate = on_activate
        if blocked is not None:
            self._blocked = blocked

    # ---------- свойства для QML ----------
    slots = Property("QVariantList", lambda self: [dict(s) for s in self._slots], notify=slotsChanged)
    slotCount = Property(int, lambda self: SLOTS, constant=True)
    cardWidth = Property(int, lambda self: CARD_W, constant=True)
    cardHeight = Property(int, lambda self: CARD_H, constant=True)
    pad = Property(int, lambda self: PAD, constant=True)
    windowWidth = Property(int, lambda self: CARD_W + 2 * PAD, constant=True)
    windowHeight = Property(int, lambda self: CARD_H + 2 * PAD, constant=True)

    def visible_count(self) -> int:
        return sum(1 for s in self._slots if s)

    def items(self) -> List[Dict[str, Any]]:
        """Показанные уведомления по порядку стопки (0 — у самого угла)."""
        return sorted((dict(s) for s in self._slots if s), key=lambda s: s["pos"])

    # ---------- правила показа ----------
    def allowed(self, kind: str) -> bool:
        g = self._settings.get
        if self._closing or not g("notifyEnabled"):
            return False
        if kind in KIND_SETTING and not g(KIND_SETTING[kind]):
            return False
        if kind != "info":
            state = self._safe(self._window_state, "hidden")
            when = g("notifyWhen") or "inactive"
            if when == "inactive" and state == "active":
                return False
            if when == "hidden" and state != "hidden":
                return False
            if g("notifyHideWithMini") and self._safe(self._mini_active, False):
                return False
        if g("notifyQuiet") and self._safe(self._blocked, False):
            return False
        return True

    @staticmethod
    def _safe(fn, default):
        try:
            return fn()
        except Exception:  # noqa: BLE001
            log.debug("Уведомления: ошибка окружения", exc_info=True)
            return default

    # ---------- показ ----------
    def post(self, kind: str, data: Dict[str, Any], key: str = "", force: bool = False) -> bool:
        """Показать уведомление. key — одинаковый ключ заменяет уже показанное, а не добавляет новое."""
        if self._closing or (not force and not self.allowed(kind)):
            return False
        self._stamp += 1
        key = key or f"{kind}:{self._stamp}"
        item = dict(data)
        item.update(kind=kind, key=key, stamp=self._stamp)
        idx = next((i for i, s in enumerate(self._slots) if s and s.get("key") == key), None)
        if idx is not None:                         # заменить на месте: та же позиция, таймер заново
            old = self._slots[idx]
            item.update(id=old["id"], pos=old["pos"])
            self._slots[idx] = item
        else:
            idx = next((i for i, s in enumerate(self._slots) if not s), None)
            if idx is None:                         # все заняты — убрать самое старое (дальнее от угла)
                idx = max(range(SLOTS), key=lambda i: self._slots[i]["pos"])
                self._slots[idx] = {}
            for s in self._slots:
                if s:
                    s["pos"] += 1
            self._seq += 1
            item.update(id=self._seq, pos=0)
            self._slots[idx] = item
        self._layout()
        self.slotsChanged.emit()
        return True

    def info(self, title: str, text: str = "") -> bool:
        return self.post("info", {"header": "RadioFill DL", "title": title, "subtitle": text, "art": "",
                                  "artName": "", "artKind": "icon", "icon": "logo"}, key="info")

    @Slot(int)
    def dismiss(self, nid: int) -> None:
        """Окно доиграло исчезновение (или нажали ✕) — освободить слот и сдвинуть стопку."""
        for i, s in enumerate(self._slots):
            if s and s.get("id") == nid:
                self._slots[i] = {}
                break
        else:
            return
        for pos, s in enumerate(sorted((s for s in self._slots if s), key=lambda s: s["pos"])):
            s["pos"] = pos
        self._layout()
        self.slotsChanged.emit()

    @Slot()
    def clear(self) -> None:
        if any(self._slots):
            self._slots = [{} for _ in range(SLOTS)]
            self.slotsChanged.emit()

    @Slot(int)
    def activate(self, nid: int) -> None:
        """Щелчок по карточке: открыть программу (для записи — раздел «Записи»)."""
        d = next((dict(s) for s in self._slots if s and s.get("id") == nid), None)
        if d is None:
            return
        try:
            self._on_activate(d)
        except Exception:  # noqa: BLE001
            log.exception("Уведомление: не удалось открыть окно")

    @Slot(QObject)
    def registerWindow(self, win) -> None:  # noqa: N802
        """Окна уведомлений показываются, не забирая фокус у текущей программы (Windows: SW_SHOWNOACTIVATE)."""
        try:
            win.setProperty("_q_showWithoutActivating", True)
        except Exception:  # noqa: BLE001
            pass

    @Slot()
    def test(self) -> None:
        """«Показать пример» в настройках — без проверки условий, по текущему воспроизведению."""
        p = self._player
        if p is not None and p.isTrack and p.track:
            self.post("track", self._track_data(), key="now", force=True)
        elif p is not None and p.hasSong and not p.isTrack:
            self.post("radio", self._radio_data(), key="now", force=True)
        else:
            self.post("radio", {"header": tr("В эфире · RadioFill FM"), "title": tr("Пример уведомления"),
                                "subtitle": tr("Здесь будет исполнитель"), "art": "", "artName": "RadioFill FM",
                                "artKind": "station", "artist": "", "station": "RadioFill FM", "stationUuid": "",
                                "sample": True}, key="now", force=True)

    # ---------- раскладка ----------
    def _layout(self) -> None:
        try:
            area = self._screen_rect()
        except Exception:  # noqa: BLE001
            area = QRect(0, 0, 1280, 720)
        corner = self._settings.get("notifyCorner") or "br"
        if corner not in CORNERS:
            corner = "br"
        mini = self._safe(self._mini_rect, None) if self._safe(self._mini_active, False) else None
        pts = layout_positions(area, corner, self.visible_count(), mini)
        for s in self._slots:
            if s:
                cx, cy = pts[s["pos"]]
                s["x"], s["y"] = cx - PAD, cy - PAD

    def relayout(self) -> None:
        if any(self._slots):
            self._layout()
            self.slotsChanged.emit()

    def _on_setting(self, name: str) -> None:
        if name in ("notifyCorner", "notifyScreen"):
            self.relayout()
        elif name == "notifyEnabled" and not self._settings.get("notifyEnabled"):
            self.clear()

    # ---------- события плеера ----------
    def _on_song(self) -> None:
        p = self._player
        if p.isTrack or not p.hasSong:
            self._radio_pending = None
            return
        st = p.station or {}
        self._radio_pending = (st.get("uuid") or st.get("url") or "", p.songArtist, p.songTitle)
        self._radio_timer.start()

    def _fire_radio(self) -> None:
        p = self._player
        pend, self._radio_pending = self._radio_pending, None
        if not pend or p.isTrack or not p.hasSong or not p.isPlaying:
            return
        st = p.station or {}
        if pend != (st.get("uuid") or st.get("url") or "", p.songArtist, p.songTitle):
            return                                  # пока ждали, песня снова сменилась — ждём следующую
        now = time.time()
        self._radio_seen = {k: t for k, t in self._radio_seen.items() if now - t < RADIO_REPEAT_SEC}
        if pend in self._radio_seen:
            return
        if self.post("radio", self._radio_data(), key="now"):
            self._radio_seen[pend] = now

    def _radio_data(self) -> Dict[str, Any]:
        p = self._player
        st = p.station or {}
        name = st.get("name") or tr("Радио")
        return {"header": tr("В эфире · {name}").format(name=name), "title": p.songTitle, "subtitle": p.songArtist,
                "art": st.get("favicon") or "", "artName": name, "artKind": "station",
                "artist": p.songArtist, "station": name, "stationUuid": st.get("uuid") or ""}

    def _on_track(self) -> None:
        p = self._player
        if not p.isTrack or not p.track:
            return
        vid = str(p.track.get("videoId") or "")
        if not vid or vid == self._track_last:
            return                                  # тот же трек (уточнилась длительность и т. п.)
        self._track_last = vid
        self._track_pending = vid
        self._track_timer.start()

    def _fire_track(self) -> None:
        p = self._player
        vid, self._track_pending = self._track_pending, ""
        if not vid or not p.isTrack or str((p.track or {}).get("videoId") or "") != vid or not p.isPlaying:
            return
        self.post("track", self._track_data(), key="now")

    def _track_data(self) -> Dict[str, Any]:
        p = self._player
        t = p.track or {}
        local = bool(t.get("local")) or str(t.get("videoId", "")).startswith("rec:")
        qt = (p.queueTitle or "").strip()
        header = tr("Запись эфира") if local else (f"YouTube · {qt}" if qt else "YouTube Music")
        sub = " · ".join(x for x in (t.get("artist") or "", t.get("album") or "") if x)
        return {"header": header, "title": t.get("title") or "", "subtitle": sub, "art": t.get("thumb") or "",
                "artName": t.get("title") or "", "artKind": "cover", "videoId": t.get("videoId") or "",
                "local": local}

    # ---------- запись эфира ----------
    def on_song_saved(self, info: Dict[str, Any]) -> None:
        st = info.get("station") or {}
        name = st.get("name") or info.get("stationName") or tr("Радио")
        sub = info.get("artist") or ""
        if info.get("incomplete"):
            sub = " · ".join(x for x in (sub, tr("неполная")) if x)
        self.post("record", {"header": tr("Записано · {name}").format(name=name), "title": info.get("title") or "", "subtitle": sub,
                             "art": st.get("favicon") or "", "artName": name, "artKind": "station",
                             "recId": int(info.get("id") or 0)}, key="record")

    def shutdown(self) -> None:
        self._closing = True
        self._radio_timer.stop()
        self._track_timer.stop()


def _primary_rect() -> QRect:
    from PySide6.QtGui import QGuiApplication

    scr = QGuiApplication.primaryScreen()
    return scr.availableGeometry() if scr else QRect(0, 0, 1280, 720)


def layout_positions(area: QRect, corner: str, count: int, avoid: Optional[QRect] = None) -> List[tuple]:
    """Левый верхний угол каждой карточки (по позиции в стопке). Стопка растёт от угла к центру экрана;
    если на пути мини-плеер — карточка перепрыгивает через него."""
    ax, ay, aw, ah = area.x(), area.y(), area.width(), area.height()
    left = corner.endswith("l")
    bottom = corner.startswith("b")
    x = ax + MARGIN if left else ax + aw - MARGIN - CARD_W
    out: List[tuple] = []
    edge = ay + ah - MARGIN if bottom else ay + MARGIN       # следующая карточка прилегает к этой линии
    for _ in range(count):
        y = edge - CARD_H if bottom else edge
        if avoid is not None and avoid.intersects(QRect(x, y, CARD_W, CARD_H)):
            y = avoid.y() - GAP - CARD_H if bottom else avoid.y() + avoid.height() + GAP
        out.append((x, y))
        edge = y - GAP if bottom else y + CARD_H + GAP
    return out
