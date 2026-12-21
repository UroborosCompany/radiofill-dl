"""Значок в области уведомлений: простое меню и подсказка с тем, что играет.
Уведомления о песнях — свои, в углу экрана (notify_controller.py, этап 6).

ВАЖНО (Windows, Qt 6.7+): меню значка в трее капризно. Если после setContextMenu() менять пункты (добавлять,
удалять, переименовывать) или ставить другое меню, на Windows меню может мигнуть и пропасть, перестать открываться
или вовсе подвесить главный поток. Поэтому меню здесь собирается ОДИН раз, до показа значка, и больше никогда не
меняется: ни состав, ни тексты, ни доступность пунктов. Все пункты всегда активны — если делать нечего (например,
«Следующая», а станций в «Моих станциях» нет), нажатие просто ничего не делает.
"""

from __future__ import annotations

from typing import Callable, Optional

from PySide6.QtCore import QObject
from PySide6.QtGui import QAction, QIcon
from PySide6.QtWidgets import QMenu, QSystemTrayIcon

from .. import APP_NAME
from ..i18n import tr

MENU_ITEMS = (tr("Открыть RadioFill DL"), tr("Пауза / воспроизвести"), tr("Следующая"), tr("Предыдущая"), tr("Выход"))


class Tray(QObject):
    def __init__(self, icon: QIcon, player, library, settings, app, show_window: Callable[[], None],
                 toggle_window: Callable[[], None], quit_app: Callable[[], None], parent=None,
                 notify: Optional[Callable[[str, str], bool]] = None) -> None:
        super().__init__(parent)
        self._player = player
        self._settings = settings
        self._show_window = show_window
        self._toggle_window = toggle_window
        self._quit_app = quit_app
        self._hint_shown = False
        self._notify = notify

        self.tray = QSystemTrayIcon(icon, self)
        self.tray.setToolTip(APP_NAME)
        self._menu = self._build_menu()
        self.tray.setContextMenu(self._menu)       # один раз и навсегда

        def on_activated(reason) -> None:
            if reason == QSystemTrayIcon.ActivationReason.Trigger:
                toggle_window()
            elif reason == QSystemTrayIcon.ActivationReason.MiddleClick:
                self._toggle_play()

        self.tray.activated.connect(on_activated)
        player.stateChanged.connect(self._update)
        player.songChanged.connect(self._update)
        player.stationChanged.connect(self._update)
        player.modeChanged.connect(self._update)
        app.windowHiddenToTray.connect(self._hidden_hint)
        self._update()
        self.tray.show()

    @staticmethod
    def available() -> bool:
        return QSystemTrayIcon.isSystemTrayAvailable()

    def _build_menu(self) -> QMenu:
        menu = QMenu()
        handlers = (self._show_window, self._toggle_play, self._player.next, self._player.prev, self._quit_app)
        self.actions = []
        for i, (text, fn) in enumerate(zip(MENU_ITEMS, handlers)):
            if i in (1, 4):
                menu.addSeparator()
            act = QAction(text, menu)
            act.triggered.connect(lambda _=False, f=fn: f())
            menu.addAction(act)
            self.actions.append(act)
        return menu

    def _toggle_play(self) -> None:
        p = self._player
        if p.isPlaying or getattr(p, "state", "") == "paused":
            p.toggle()
        else:
            p.playLast()

    def _update(self) -> None:
        # меняется только подсказка значка — меню не трогаем
        p = self._player
        st = p.station or {}
        lines = [APP_NAME]
        if p.isTrack:
            lines.append("YouTube")
        elif st:
            lines.append(st.get("name", ""))
        if p.hasSong:
            lines.append(f"{p.songArtist} — {p.songTitle}" if p.songArtist else p.songTitle)
        self.tray.setToolTip("\n".join(lines)[:120])

    def _hidden_hint(self) -> None:
        if not self._hint_shown:
            self._hint_shown = True
            if self._notify is not None and self._notify(tr("Программа работает в трее"),
                                                         tr("Открыть — щелчок по значку, выход — через его меню")):
                return
            self.tray.showMessage(APP_NAME, tr("Программа продолжает работать в трее. Выход — через меню значка."),
                                  QSystemTrayIcon.MessageIcon.Information, 3500)

    def hide(self) -> None:
        self.tray.hide()
