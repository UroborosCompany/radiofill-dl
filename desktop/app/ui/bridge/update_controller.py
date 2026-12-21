from __future__ import annotations

import logging
import time
from typing import Optional

from PySide6.QtCore import Property, QObject, QTimer, Signal, Slot

from ...i18n import tr
from ...services import app_update
from ...utils.async_runner import run_async

log = logging.getLogger(__name__)

CHECK_KEY = "app.lastUpdateCheck"
DAY = 24 * 3600


class UpdateController(QObject):
    changed = Signal()
    _progress = Signal(int)

    def __init__(self, db, settings, app, parent=None) -> None:
        super().__init__(parent)
        self._db = db
        self._settings = settings
        self._app = app
        self._busy = False
        self._status = ""
        self._available = ""
        self._page = app_update.RELEASES_URL
        self._ready_version = ""
        self._progress.connect(self._on_progress)
        self._self_install = app_update.can_self_install()
        app_update.cleanup()
        ready = app_update.ready_installer() if self._self_install else None
        if ready is not None:
            self._ready_version = app_update.SETUP_RE.fullmatch(ready.name).group(1)
            self._status = tr("Версия {v} скачана и установится при выходе из программы").format(v=self._ready_version)
        self._timer = QTimer(self, interval=3 * 3600 * 1000)
        self._timer.timeout.connect(self._auto)

    def start(self, delay_ms: int = 60000) -> None:
        QTimer.singleShot(delay_ms, self._auto)
        self._timer.start()

    def _get_status(self) -> str:
        return self._status

    def _get_busy(self) -> bool:
        return self._busy

    def _get_available(self) -> str:
        return self._available

    def _get_self(self) -> bool:
        return self._self_install

    def _get_page(self) -> str:
        return self._page

    def _company(self) -> str:
        return app_update.COMPANY_URL

    def _repo(self) -> str:
        return app_update.REPO_URL

    status = Property(str, _get_status, notify=changed)
    busy = Property(bool, _get_busy, notify=changed)
    available = Property(str, _get_available, notify=changed)
    canInstall = Property(bool, _get_self, constant=True)
    releasePage = Property(str, _get_page, notify=changed)
    companyUrl = Property(str, _company, constant=True)
    repoUrl = Property(str, _repo, constant=True)

    def _auto(self) -> None:
        if not self._settings.get("autoUpdateApp") or self._busy or self._ready_version:
            return
        last = float(self._db.get_setting(CHECK_KEY, 0) or 0)
        if time.time() - last < DAY:
            return
        self._run(manual=False)

    @Slot()
    def check(self) -> None:
        if not self._busy:
            self._run(manual=True)

    @Slot()
    def openReleases(self) -> None:  # noqa: N802
        self._app.openUrl(self._page)

    def _set(self, status: Optional[str] = None, busy: Optional[bool] = None) -> None:
        if status is not None:
            self._status = status
        if busy is not None:
            self._busy = busy
        self.changed.emit()

    def _on_progress(self, pct: int) -> None:
        self._set(tr("Скачиваю версию {v}… {p} %").format(v=self._available, p=pct))

    def _run(self, manual: bool) -> None:
        self._set(tr("Проверяю обновления…"), True)

        def work():
            rel = app_update.fetch_latest()
            if not app_update.is_newer(rel):
                return rel, None
            self._available = rel["version"]
            self._page = rel["page"]
            if not self._self_install:
                return rel, None
            return rel, app_update.download(rel, self._progress.emit)

        def done(res, err) -> None:
            if err:
                log.warning("Проверка обновлений: %s", err)
                self._set(tr("Не удалось проверить обновления: ") + str(err), False)
                if manual:
                    self._app.toast(tr("Не удалось проверить обновления: ") + str(err))
                return
            self._db.set_setting(CHECK_KEY, time.time())
            rel, path = res
            if not app_update.is_newer(rel):
                self._available = ""
                self._set(tr("Установлена последняя версия"), False)
                if manual:
                    self._app.toast(tr("Установлена последняя версия"))
                return
            if path is not None:
                self._ready_version = rel["version"]
                text = tr("Версия {v} скачана и установится при выходе из программы").format(v=rel["version"])
            else:
                text = tr("Доступна версия {v}. Скачайте её на GitHub").format(v=rel["version"])
            self._set(text, False)
            self._app.toast(text)

        run_async(work, done)

    def apply_on_exit(self, restarting: bool) -> None:
        if restarting or not self._self_install or not self._ready_version:
            return
        if not self._settings.get("autoUpdateApp") and not self._available:
            return
        setup = app_update.ready_installer()
        if setup is not None:
            app_update.launch_installer(setup)
