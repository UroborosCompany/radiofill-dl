"""Связь плеера с Windows (этап 5.3): системная панель мультимедиа (SMTC), медиаклавиши, кнопки ⏮ ⏯ ⏭ под
эскизом окна на панели задач и прогресс трека на значке. В QML доступно как `Media`.

На других ОС работает только «склейка» (mediaKey, свойства) — всё Windows-специфичное отключено.
"""

from __future__ import annotations

import logging
import sys
import time
from typing import Any, Dict, Optional

from PySide6.QtCore import QAbstractNativeEventFilter, QObject, Property, QTimer, Signal, Slot

from . import win_taskbar
from .smtc import Smtc
from ..i18n import tr

log = logging.getLogger(__name__)
IS_WINDOWS = sys.platform == "win32"

WM_HOTKEY = 0x0312
MOD_NOREPEAT = 0x4000
VK_MEDIA = {0xB0: "next", 0xB1: "prev", 0xB2: "stop", 0xB3: "toggle"}
HOTKEY_BASE = 0x5246      # «RF»

DEDUP_SEC = 0.35          # одно нажатие может прийти дважды (окно в фокусе + SMTC) — второе игнорируем


def cover_url(mode: str, track: Dict[str, Any], station: Dict[str, Any]) -> str:
    if mode == "track":
        return str(track.get("cover") or track.get("thumb") or "")
    return str((station or {}).get("favicon") or "")


def media_text(mode: str, title: str, artist: str, track: Dict[str, Any], station: Dict[str, Any]):
    """(название, исполнитель, альбом) для плитки SMTC."""
    if mode == "track":
        return (track.get("title") or title or "", track.get("artist") or artist or "", track.get("album") or "")
    name = (station or {}).get("name") or ""
    if title:
        return title, artist or name, name
    return name or "RadioFill DL", tr("Радио"), ""


def smtc_status(state: str, has_media: bool) -> str:
    if not has_media:
        return "closed"
    if state in ("playing", "buffering", "reconnecting"):
        return "playing"
    if state == "connecting":
        return "changing"
    if state == "paused":
        return "paused"
    return "stopped"


class _NativeFilter(QAbstractNativeEventFilter):
    def __init__(self, owner: "MediaIntegration") -> None:
        super().__init__()
        self._owner = owner

    def nativeEventFilter(self, event_type, message):  # noqa: N802
        try:
            et = event_type.data() if hasattr(event_type, "data") else bytes(event_type)
            if et not in (b"windows_generic_MSG", b"windows_dispatcher_MSG"):
                return False, 0
            from ctypes import wintypes
            msg = wintypes.MSG.from_address(int(message))
            if self._owner.handle_native(int(msg.hWnd or 0), int(msg.message), int(msg.wParam or 0)):
                return True, 0
        except Exception as e:  # noqa: BLE001
            log.debug("nativeEventFilter: %s", e)
        return False, 0


class MediaIntegration(QObject):
    stateChanged = Signal()

    def __init__(self, player, heard=None, parent=None) -> None:
        super().__init__(parent)
        self._p = player
        self._heard = heard
        self._hwnd = 0
        self._last_key: Dict[str, float] = {}
        self._hotkeys = []
        self._filter: Optional[_NativeFilter] = None
        self._smtc = Smtc(self)
        self._taskbar = win_taskbar.TaskbarButtons() if IS_WINDOWS else None
        self._smtc.buttonPressed.connect(self._on_smtc_button)
        self._smtc.seekRequested.connect(self._on_smtc_seek)

        self._meta_timer = QTimer(self, singleShot=True, interval=150)      # склеиваем всплеск сигналов
        self._meta_timer.timeout.connect(self._push_meta)
        for sig in (player.stateChanged, player.songChanged, player.trackChanged, player.stationChanged,
                    player.modeChanged, player.navChanged):
            sig.connect(self._meta_timer.start)
        self._pos_sent = (0.0, 0.0, 0.0)          # (позиция, длительность, monotonic) последней отправки в SMTC
        player.positionChanged.connect(self._on_position)
        self._push_meta()

    # ---------- подключение к окну ----------
    def attach(self, qapp, window) -> None:
        """После создания главного окна: фильтр сообщений Windows, медиаклавиши (если нет SMTC)."""
        if not IS_WINDOWS:
            return
        try:
            self._hwnd = int(window.winId())
        except Exception:  # noqa: BLE001
            self._hwnd = 0
        self._filter = _NativeFilter(self)
        qapp.installNativeEventFilter(self._filter)
        if not self._smtc.available:
            self._register_hotkeys()
        # окно уже показано — TaskbarButtonCreated могло прийти раньше фильтра
        QTimer.singleShot(800, lambda: self._taskbar and self._hwnd and self._taskbar.on_button_created(self._hwnd))
        self.stateChanged.emit()

    def _register_hotkeys(self) -> None:
        try:
            import ctypes
            user32 = ctypes.WinDLL("user32", use_last_error=True)
            for i, vk in enumerate(VK_MEDIA):
                if user32.RegisterHotKey(ctypes.c_void_p(self._hwnd), HOTKEY_BASE + i, MOD_NOREPEAT, vk):
                    self._hotkeys.append(HOTKEY_BASE + i)
                else:
                    log.info("Медиаклавиша 0x%X занята другой программой", vk)
            log.info("Медиаклавиши через RegisterHotKey: %d из %d", len(self._hotkeys), len(VK_MEDIA))
        except Exception as e:  # noqa: BLE001
            log.warning("RegisterHotKey: %s", e)

    def handle_native(self, hwnd: int, message: int, wparam: int) -> bool:
        tb = self._taskbar
        if tb and tb.msg_button_created and message == tb.msg_button_created and hwnd == self._hwnd:
            tb.on_button_created(hwnd)
            self._push_meta()
            return False
        if message == win_taskbar.WM_COMMAND and hwnd == self._hwnd:
            bid = win_taskbar.parse_command(wparam)
            if bid is not None:
                QTimer.singleShot(0, lambda: self._on_thumb(bid))
                return True
        if message == WM_HOTKEY and wparam in self._hotkeys:
            vk = list(VK_MEDIA)[wparam - HOTKEY_BASE]
            name = VK_MEDIA[vk]
            QTimer.singleShot(0, lambda: self.mediaKey(name))
            return True
        return False

    # ---------- команды ----------
    @Slot(str)
    def mediaKey(self, name: str) -> None:  # noqa: N802
        """Медиаклавиша / кнопка: toggle | play | pause | stop | next | prev. Повтор в течение 0,35 с игнорируется."""
        group = "toggle" if name in ("toggle", "play", "pause") else name
        now = time.monotonic()
        if now - self._last_key.get(group, 0.0) < DEDUP_SEC:
            return
        self._last_key[group] = now
        p = self._p
        if name == "toggle":
            p.toggle()
        elif name == "play":
            if not p.isPlaying:
                p.toggle() if p.state == "paused" else p.playLast()
        elif name == "pause":
            if p.isPlaying:
                p.toggle()
        elif name == "stop":
            p.stop()
        elif name == "next":
            p.next()
        elif name == "prev":
            p.prev()

    def _on_smtc_button(self, name: str) -> None:
        self.mediaKey(name)

    def _on_smtc_seek(self, sec: float) -> None:
        if self._p.canSeek:
            self._p.seek(sec)

    def _on_thumb(self, bid: int) -> None:
        if bid == win_taskbar.BTN_PREV:
            self._p.prev()
        elif bid == win_taskbar.BTN_NEXT:
            self._p.next()
        elif bid == win_taskbar.BTN_TOGGLE:
            p = self._p
            p.toggle() if (p.isPlaying or p.state == "paused") else p.playLast()

    # ---------- состояние → Windows ----------
    def _push_meta(self) -> None:
        p = self._p
        mode = p.mode
        track = dict(p.track or {})
        station = dict(p.station or {})
        has_media = bool(p.hasMedia)
        title, artist, album = media_text(mode, p.songTitle, p.songArtist, track, station)
        s = self._smtc
        if s.available:
            s.set_status(smtc_status(p.state, has_media))
            s.set_buttons(bool(p.hasPrev), bool(p.hasNext))
            if has_media:
                s.set_metadata(title, artist, album, cover_url(mode, track, station))
            self._send_timeline(force=True)
        if self._taskbar:
            self._taskbar.set_buttons(bool(p.isPlaying), bool(p.hasPrev), bool(p.hasNext), has_media)
            self._update_progress()

    def _send_timeline(self, force: bool = False) -> None:
        p = self._p
        dur = float(p.duration) if p.canSeek else 0.0
        pos = float(p.position) if dur else 0.0
        last_pos, last_dur, last_t = self._pos_sent
        now = time.monotonic()
        # Windows сам ведёт позицию между обновлениями; шлём при перемотке, смене трека и раз в 5 с
        expected = last_pos + (now - last_t if self._p.state == "playing" else 0.0)
        if not force and dur == last_dur and abs(pos - expected) < 2.0 and now - last_t < 5.0:
            return
        self._pos_sent = (pos, dur, now)
        self._smtc.set_timeline(pos, dur)

    def _update_progress(self) -> None:
        p = self._p
        flag, frac = win_taskbar.progress_state(p.mode, p.state, bool(p.hasMedia), float(p.position),
                                                float(p.duration) if p.canSeek else 0.0)
        self._taskbar.set_progress(flag, frac)

    def _on_position(self) -> None:
        if self._smtc.available:
            self._send_timeline()
        if self._taskbar:
            self._update_progress()

    # ---------- для QML / настроек ----------
    def _status_text(self) -> str:
        if not IS_WINDOWS:
            return tr("Доступно только в Windows")
        parts = []
        if self._smtc.available:
            parts.append(tr("системная панель мультимедиа подключена"))
        elif self._hotkeys:
            if getattr(sys, "frozen", False):
                parts.append(tr("медиаклавиши перехвачены ({v1} из 4); плитка с обложкой недоступна").format(v1=len(self._hotkeys)))
            else:
                parts.append(tr("медиаклавиши перехвачены ({v1} из 4); для плитки с обложкой установите пакеты winrt (setup.bat)").format(v1=len(self._hotkeys)))
        else:
            parts.append(tr("системная панель недоступна: ") + (self._smtc.error or tr("нет пакетов winrt")))
        if self._taskbar and self._taskbar.available:
            parts.append(tr("кнопки на панели задач включены"))
        return "; ".join(parts).capitalize()

    smtcActive = Property(bool, lambda self: self._smtc.available, notify=stateChanged)
    statusText = Property(str, _status_text, notify=stateChanged)

    def shutdown(self) -> None:
        if IS_WINDOWS and self._hotkeys:
            try:
                import ctypes
                user32 = ctypes.WinDLL("user32")
                for hid in self._hotkeys:
                    user32.UnregisterHotKey(ctypes.c_void_p(self._hwnd), hid)
            except Exception:  # noqa: BLE001
                pass
            self._hotkeys.clear()
        self._smtc.clear()
        self._smtc.close()
        if self._taskbar:
            self._taskbar.close()
