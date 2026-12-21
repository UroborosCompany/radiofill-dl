"""Общие функции программы для QML: уведомления, ссылки, буфер обмена, выход."""

from __future__ import annotations

import sys
from typing import Callable, Optional

from PySide6.QtCore import Property, QObject, QUrl, Signal, Slot
from PySide6.QtGui import QDesktopServices, QGuiApplication

from ... import VERSION
from ...paths import data_dir
from ...i18n import tr


class AppController(QObject):
    toastRequested = Signal(str)
    showWindowRequested = Signal()
    stationMenuRequested = Signal("QVariant")
    trackMenuRequested = Signal("QVariant", "QVariant")   # трек, контекст {queuePos, localId, rowId}
    mediaMenuRequested = Signal("QVariant")               # альбом / плейлист / исполнитель
    songMenuRequested = Signal("QVariant")                # песня из эфира {artist, title, text, station, stationUuid}
    windowHiddenToTray = Signal()
    pageRequested = Signal(str)

    def __init__(self, tray_available: bool, parent=None) -> None:
        super().__init__(parent)
        self._tray_available = tray_available
        self._quit_handler: Optional[Callable[[], None]] = None

    def set_quit_handler(self, fn: Callable[[], None]) -> None:
        self._quit_handler = fn

    def set_tray_available(self, value: bool) -> None:
        self._tray_available = value

    # --- свойства ---
    def _version(self) -> str:
        return VERSION

    def _data_dir(self) -> str:
        return str(data_dir())

    def _tray(self) -> bool:
        return self._tray_available

    def _font(self) -> str:
        if sys.platform == "win32":
            return "Segoe UI"
        return QGuiApplication.font().family()

    version = Property(str, _version, constant=True)
    dataDir = Property(str, _data_dir, constant=True)
    trayAvailable = Property(bool, _tray, constant=True)
    fontFamily = Property(str, _font, constant=True)

    # --- действия ---
    @Slot(str)
    def toast(self, text: str) -> None:
        self.toastRequested.emit(text)

    @Slot(str)
    def openUrl(self, url: str) -> None:  # noqa: N802
        if url:
            if "://" not in url:
                url = "https://" + url
            QDesktopServices.openUrl(QUrl(url))

    @Slot(str)
    def copyText(self, text: str) -> None:  # noqa: N802
        QGuiApplication.clipboard().setText(text or "")
        self.toast(tr("Скопировано в буфер обмена"))

    @Slot()
    def openDataDir(self) -> None:  # noqa: N802
        QDesktopServices.openUrl(QUrl.fromLocalFile(str(data_dir())))

    @Slot("QVariant")
    def stationMenu(self, station) -> None:  # noqa: N802
        if station:
            self.stationMenuRequested.emit(station)

    @Slot("QVariant", "QVariant")
    def trackMenu(self, track, context=None) -> None:  # noqa: N802
        if track:
            self.trackMenuRequested.emit(track, context or {})

    @Slot(str)
    def openPage(self, page: str) -> None:  # noqa: N802
        self.pageRequested.emit(page)

    @Slot("QVariant")
    def songMenu(self, item) -> None:  # noqa: N802
        """Меню песни из эфира (история, «Недавно в эфире», «Услышано на радио»)."""
        if item:
            self.songMenuRequested.emit(item)

    @Slot("QVariant")
    def mediaMenu(self, item) -> None:  # noqa: N802
        if item:
            self.mediaMenuRequested.emit(item)

    @Slot()
    def windowHidden(self) -> None:  # noqa: N802
        self.windowHiddenToTray.emit()

    @Slot()
    def quit(self) -> None:
        if self._quit_handler:
            self._quit_handler()

    restartRequested = False

    @Slot()
    def restart(self) -> None:
        """Закрыть программу и сразу запустить снова (смена языка)."""
        self.restartRequested = True
        self.quit()
