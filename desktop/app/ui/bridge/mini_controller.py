"""Мини-плеер (этап 5.3): маленькое окно поверх остальных — карточка 380×110 или полоска 320×48.
В QML доступно как `Mini`. Само окно — components/MiniPlayer.qml; здесь — состояние и его сохранение."""

from __future__ import annotations

from typing import Optional

from PySide6.QtCore import Property, QObject, Signal, Slot

from ...core.db import Database

CARD_SIZE = (380, 110)
STRIP_SIZE = (320, 48)


class MiniController(QObject):
    activeChanged = Signal()
    compactChanged = Signal()
    onTopChanged = Signal()
    showMainRequested = Signal()       # вернуться в главное окно
    hideMainRequested = Signal()
    closeRequested = Signal()          # ✕ на мини-плеере: в трей (или выход, если трея нет)

    def __init__(self, db: Database, parent=None) -> None:
        super().__init__(parent)
        self._db = db
        self._active = False
        self._compact = bool(db.get_setting("mini.compact", False))
        self._on_top = bool(db.get_setting("mini.onTop", True))
        pos = db.get_setting("mini.pos")
        self._pos: Optional[tuple] = (int(pos[0]), int(pos[1])) if isinstance(pos, list) and len(pos) == 2 else None

    def _get_pos_x(self) -> int:
        return self._pos[0] if self._pos else -1

    def _get_pos_y(self) -> int:
        return self._pos[1] if self._pos else -1

    active = Property(bool, lambda self: self._active, notify=activeChanged)
    compact = Property(bool, lambda self: self._compact, notify=compactChanged)
    onTop = Property(bool, lambda self: self._on_top, notify=onTopChanged)
    savedX = Property(int, _get_pos_x, constant=True)    # -1 — ещё не двигали: поставить в угол экрана
    savedY = Property(int, _get_pos_y, constant=True)
    cardWidth = Property(int, lambda self: CARD_SIZE[0], constant=True)
    cardHeight = Property(int, lambda self: CARD_SIZE[1], constant=True)
    stripWidth = Property(int, lambda self: STRIP_SIZE[0], constant=True)
    stripHeight = Property(int, lambda self: STRIP_SIZE[1], constant=True)

    @Slot()
    def open(self) -> None:
        if not self._active:
            self._active = True
            self.activeChanged.emit()
            self.hideMainRequested.emit()

    @Slot()
    def close(self) -> None:
        """Закрыть мини-плеер и вернуть главное окно."""
        if self._active:
            self._active = False
            self.activeChanged.emit()
        self.showMainRequested.emit()

    def dismiss(self) -> None:
        """Скрыть мини-плеер, не трогая главное окно (главное окно показали другим путём)."""
        if self._active:
            self._active = False
            self.activeChanged.emit()

    @Slot()
    def requestClose(self) -> None:  # noqa: N802
        self.closeRequested.emit()

    @Slot()
    def toggle(self) -> None:
        self.close() if self._active else self.open()

    @Slot(bool)
    def setCompact(self, value: bool) -> None:  # noqa: N802
        value = bool(value)
        if value != self._compact:
            self._compact = value
            self._db.set_setting("mini.compact", value)
            self.compactChanged.emit()

    @Slot(bool)
    def setOnTop(self, value: bool) -> None:  # noqa: N802
        value = bool(value)
        if value != self._on_top:
            self._on_top = value
            self._db.set_setting("mini.onTop", value)
            self.onTopChanged.emit()

    @Slot(int, int)
    def savePos(self, x: int, y: int) -> None:  # noqa: N802
        self._pos = (int(x), int(y))
        self._db.set_setting("mini.pos", [int(x), int(y)])
