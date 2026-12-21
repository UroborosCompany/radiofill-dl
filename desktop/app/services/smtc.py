"""Системная панель мультимедиа Windows (SMTC): плитка с обложкой и названием при нажатии медиаклавиш, в
«Быстрых настройках» Windows 11 и на экране блокировки; там же ⏮ ⏯ ⏭ и перемотка трека (ТЗ §9, этап 5.3).

Нужны пакеты pywinrt (winrt-Windows.Media, winrt-Windows.Media.Playback, winrt-Windows.Foundation,
winrt-Windows.Storage.Streams). Если их нет или это не Windows — `Smtc.available` = False, а медиаклавиши
ловит запасной вариант (RegisterHotKey, см. media_integration.py).

SMTC берётся у «пустого» MediaPlayer, у которого отключён CommandManager, — так кнопки панели приходят нам,
а звук по-прежнему играет libmpv. События WinRT приходят в чужом потоке — наружу они отдаются Qt-сигналами
(соединения в главный поток становятся очередью автоматически).
"""

from __future__ import annotations

import logging
import sys
from datetime import timedelta
from typing import Optional

from PySide6.QtCore import QObject, Signal
from ..i18n import tr

log = logging.getLogger(__name__)
IS_WINDOWS = sys.platform == "win32"

_winrt = None
_import_error = ""


def _load():
    global _winrt, _import_error
    if _winrt is not None or _import_error:
        return _winrt
    if not IS_WINDOWS:
        _import_error = tr("не Windows")
        return None
    try:
        from winrt.windows.foundation import Uri  # type: ignore
        from winrt.windows.media import (  # type: ignore
            MediaPlaybackStatus, MediaPlaybackType, SystemMediaTransportControlsButton,
            SystemMediaTransportControlsTimelineProperties)
        from winrt.windows.media.playback import MediaPlayer  # type: ignore
        from winrt.windows.storage.streams import RandomAccessStreamReference  # type: ignore
        _winrt = {
            "Uri": Uri, "Status": MediaPlaybackStatus, "Type": MediaPlaybackType,
            "Button": SystemMediaTransportControlsButton, "Timeline": SystemMediaTransportControlsTimelineProperties,
            "MediaPlayer": MediaPlayer, "StreamRef": RandomAccessStreamReference,
        }
    except Exception as e:  # noqa: BLE001
        _import_error = f"{type(e).__name__}: {e}"
        log.info("SMTC недоступен (%s) — медиаклавиши через RegisterHotKey", _import_error)
    return _winrt


def import_error() -> str:
    _load()
    return _import_error


class Smtc(QObject):
    buttonPressed = Signal(str)          # play | pause | next | prev | stop
    seekRequested = Signal(float)        # секунды

    def __init__(self, parent=None) -> None:
        super().__init__(parent)
        self._mp = None
        self._smtc = None
        self._tokens = []
        self._last_meta = None
        self._last_cover = None
        self._last_status = None
        self._last_buttons = None
        self.error = ""
        w = _load()
        if not w:
            self.error = _import_error
            return
        try:
            self._mp = w["MediaPlayer"]()
            self._mp.command_manager.is_enabled = False
            s = self._mp.system_media_transport_controls
            s.is_enabled = True
            s.is_play_enabled = True
            s.is_pause_enabled = True
            s.is_stop_enabled = True
            s.is_next_enabled = False
            s.is_previous_enabled = False
            s.playback_status = w["Status"].CLOSED
            s.display_updater.type = w["Type"].MUSIC
            self._tokens.append(("button_pressed", s.add_button_pressed(self._on_button)))
            self._tokens.append(("playback_position_change_requested",
                                 s.add_playback_position_change_requested(self._on_seek)))
            self._smtc = s
            log.info("SMTC подключён")
        except Exception as e:  # noqa: BLE001
            self.error = f"{type(e).__name__}: {e}"
            log.warning("SMTC: не удалось подключить: %s", self.error)
            self._smtc = None

    @property
    def available(self) -> bool:
        return self._smtc is not None

    # ---------- события (поток WinRT) ----------
    def _on_button(self, sender, args) -> None:
        try:
            b = _winrt["Button"]
            name = {b.PLAY: "play", b.PAUSE: "pause", b.NEXT: "next", b.PREVIOUS: "prev", b.STOP: "stop"}.get(args.button)
            if name:
                self.buttonPressed.emit(name)
        except Exception as e:  # noqa: BLE001
            log.debug("SMTC button: %s", e)

    def _on_seek(self, sender, args) -> None:
        try:
            pos = args.requested_playback_position
            sec = pos.total_seconds() if isinstance(pos, timedelta) else float(pos) / 1e7
            self.seekRequested.emit(max(0.0, sec))
        except Exception as e:  # noqa: BLE001
            log.debug("SMTC seek: %s", e)

    # ---------- обновление (главный поток) ----------
    def set_status(self, status: str) -> None:
        """status: playing | paused | stopped | closed | changing."""
        if not self._smtc or status == self._last_status:
            return
        self._last_status = status
        try:
            st = _winrt["Status"]
            self._smtc.playback_status = {"playing": st.PLAYING, "paused": st.PAUSED, "stopped": st.STOPPED,
                                          "changing": st.CHANGING}.get(status, st.CLOSED)
        except Exception as e:  # noqa: BLE001
            log.debug("SMTC status: %s", e)

    def set_buttons(self, can_prev: bool, can_next: bool) -> None:
        if not self._smtc or (can_prev, can_next) == self._last_buttons:
            return
        self._last_buttons = (can_prev, can_next)
        try:
            self._smtc.is_previous_enabled = bool(can_prev)
            self._smtc.is_next_enabled = bool(can_next)
        except Exception as e:  # noqa: BLE001
            log.debug("SMTC buttons: %s", e)

    def set_metadata(self, title: str, artist: str, album: str, cover_url: Optional[str]) -> None:
        if not self._smtc:
            return
        meta = (title, artist, album)
        cover = cover_url if cover_url and cover_url.startswith(("http://", "https://")) else None
        if meta == self._last_meta and cover == self._last_cover:
            return
        self._last_meta, self._last_cover = meta, cover
        try:
            du = self._smtc.display_updater
            du.type = _winrt["Type"].MUSIC
            mp = du.music_properties
            mp.title = title or ""
            mp.artist = artist or ""
            mp.album_title = album or ""
            try:
                du.thumbnail = _winrt["StreamRef"].create_from_uri(_winrt["Uri"](cover)) if cover else None
            except Exception as e:  # noqa: BLE001
                log.debug("SMTC thumbnail: %s", e)
            du.update()
        except Exception as e:  # noqa: BLE001
            log.debug("SMTC metadata: %s", e)

    def set_timeline(self, position: float, duration: float) -> None:
        """Перемотка в панели: duration > 0 — трек, иначе (радио) шкалы нет."""
        if not self._smtc:
            return
        try:
            tl = _winrt["Timeline"]()
            dur = max(0.0, duration)
            tl.start_time = timedelta(0)
            tl.min_seek_time = timedelta(0)
            tl.end_time = timedelta(seconds=dur)
            tl.max_seek_time = timedelta(seconds=dur)
            tl.position = timedelta(seconds=max(0.0, min(position, dur)) if dur else 0)
            self._smtc.update_timeline_properties(tl)
        except Exception as e:  # noqa: BLE001
            log.debug("SMTC timeline: %s", e)

    def clear(self) -> None:
        if not self._smtc:
            return
        try:
            self._smtc.display_updater.clear_all()
            self.set_status("closed")
        except Exception:  # noqa: BLE001
            pass
        self._last_meta = self._last_cover = None

    def close(self) -> None:
        if not self._smtc:
            return
        try:
            for name, token in self._tokens:
                getattr(self._smtc, "remove_" + name)(token)
            self._smtc.is_enabled = False
        except Exception:  # noqa: BLE001
            pass
        self._tokens.clear()
        self._smtc = None
        self._mp = None
