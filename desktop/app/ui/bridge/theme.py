"""Темы «Графит» (тёмная, серый градиент) и «Платина» (светлая)."""

from __future__ import annotations

from PySide6.QtCore import Property, QObject, Qt, Signal, Slot
from PySide6.QtGui import QGuiApplication

from .settings import SettingsController

# Цвета в формате #RRGGBB или #AARRGGBB (так их понимает QML)
DARK = {
    "bg1": "#3A3D42", "bg2": "#1C1D20",
    "panel": "#D1151618", "bar": "#121314",
    "card": "#26282C", "cardHover": "#313439",
    "text": "#F2F3F5", "text2": "#A5AAB2", "dim": "#52F2F3F5",
    "btn": "#E6E8EB", "btnIcon": "#1C1D20",
    "track": "#4A4D53", "fill1": "#9EA3AB", "fill2": "#E6E8EB",
    "line": "#14FFFFFF", "hl": "#17FFFFFF",
    "popup": "#2A2C30", "input": "#26282C",
    "red": "#E5484D", "shadow": "#80000000",
}
LIGHT = {
    "bg1": "#F7F8FA", "bg2": "#DADDE2",
    "panel": "#D9ECEEF1", "bar": "#E4E7EB",
    "card": "#FFFFFF", "cardHover": "#F1F2F4",
    "text": "#1D1F22", "text2": "#5F646B", "dim": "#4D1D1F22",
    "btn": "#2B2D31", "btnIcon": "#F7F8FA",
    "track": "#C4C8CE", "fill1": "#6B7078", "fill2": "#2B2D31",
    "line": "#14000000", "hl": "#12000000",
    "popup": "#FFFFFF", "input": "#FFFFFF",
    "red": "#D93036", "shadow": "#40000000",
}


class ThemeController(QObject):
    changed = Signal()

    def __init__(self, settings: SettingsController, parent=None) -> None:
        super().__init__(parent)
        self._settings = settings
        self._dark = True
        self._p = DARK
        settings.themeChanged.connect(self._update)
        hints = QGuiApplication.styleHints()
        if hasattr(hints, "colorSchemeChanged"):
            hints.colorSchemeChanged.connect(lambda *_: self._update())
        self._update(force=True)

    @staticmethod
    def system_is_dark() -> bool:
        try:
            return QGuiApplication.styleHints().colorScheme() != Qt.ColorScheme.Light
        except Exception:  # noqa: BLE001
            return True

    def _update(self, force: bool = False) -> None:
        mode = self._settings.get("theme")
        dark = mode == "dark" or (mode == "system" and self.system_is_dark())
        if force or dark != self._dark:
            self._dark = dark
            self._p = DARK if dark else LIGHT
            self.changed.emit()

    @Slot()
    def toggle(self) -> None:
        self._settings.theme = "light" if self._dark else "dark"

    def color(self, key: str) -> str:
        return self._p[key]

    def _is_dark(self) -> bool:
        return self._dark

    isDark = Property(bool, _is_dark, notify=changed)

    def _c(key, notify=changed):  # noqa: N805 — помощник на время создания класса
        return Property(str, lambda self: self._p[key], notify=notify)

    bg1 = _c("bg1"); bg2 = _c("bg2"); panel = _c("panel"); bar = _c("bar")  # noqa: E702
    card = _c("card"); cardHover = _c("cardHover")  # noqa: E702
    text = _c("text"); text2 = _c("text2"); dim = _c("dim")  # noqa: E702
    btn = _c("btn"); btnIcon = _c("btnIcon")  # noqa: E702
    track = _c("track"); fill1 = _c("fill1"); fill2 = _c("fill2")  # noqa: E702
    line = _c("line"); hl = _c("hl"); popup = _c("popup"); input = _c("input")  # noqa: E702
    red = _c("red"); shadow = _c("shadow")  # noqa: E702
    del _c
