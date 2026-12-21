"""Аккаунт YouTube Music для QML (этап 7.3, имя в QML — Account).

* вход во встроенном окне браузера (отдельный процесс app.youtube.login_window) или запасной способ —
  вставить заголовки / cookies из своего браузера;
* данные входа — в системном хранилище (keyring) — см. youtube/account.py;
* «Моя медиатека»: понравившиеся, плейлисты, альбомы, подписки, история YouTube Music;
* ♡ в программе ставит лайк и на YouTube Music, треки можно добавлять в свои плейлисты YouTube Music.
"""

from __future__ import annotations

import importlib.util
import json
import logging
import os
import sys
import time
import uuid
from typing import Any, Callable, Dict, Optional

from PySide6.QtCore import Property, QObject, QProcess, QProcessEnvironment, QTimer, Signal, Slot

from ...paths import base_dir, data_dir
from ...utils.async_runner import run_async
from ...youtube.account import AccountStore, build_headers, describe_backend, parse_pasted
from ...youtube.catalog import Catalog, CatalogError
from .playlists import _plain, _plain_list
from ...i18n import language, tr

log = logging.getLogger(__name__)

LIBRARY_TTL = 10 * 60
VERIFY_RETRY_MS = 60_000


def webengine_available() -> bool:
    try:
        return importlib.util.find_spec("PySide6.QtWebEngineWidgets") is not None
    except (ImportError, ValueError):
        return False


def _yt_video(video_id: str) -> bool:
    return bool(video_id) and len(video_id) == 11 and ":" not in video_id


class AccountController(QObject):
    changed = Signal()
    libraryChanged = Signal()
    signedInChanged = Signal(bool)
    _authFailed = Signal()                 # из рабочего потока → главный

    def __init__(self, catalog: Catalog, settings, app, parent=None, store: Optional[AccountStore] = None,
                 launcher: Optional[Callable[[str], Any]] = None) -> None:
        super().__init__(parent)
        self._cat = catalog
        self._settings = settings
        self._app = app
        self._store = store or AccountStore()
        self._launcher = launcher
        self._data: Optional[Dict[str, Any]] = None
        self._signed = False
        self._busy = False
        self._status = ""
        self._error = ""
        self._proc: Optional[QProcess] = None
        self._cancelled = False
        self._out = ""
        self._web: Optional[bool] = None
        self._lib: Dict[str, Any] = {}
        self._lib_at = 0.0
        self._lib_loading = False
        self._lib_error = ""
        self._lib_token = 0
        self._verified = False
        self._authFailed.connect(self._on_auth_failed)
        catalog.on_auth_failed = self._authFailed.emit
        QTimer.singleShot(0, self._restore)

    # ---------- свойства ----------
    signedIn = Property(bool, lambda self: self._signed, notify=changed)
    busy = Property(bool, lambda self: self._busy, notify=changed)
    status = Property(str, lambda self: self._status, notify=changed)
    error = Property(str, lambda self: self._error, notify=changed)
    name = Property(str, lambda self: (self._data or {}).get("name", ""), notify=changed)
    handle = Property(str, lambda self: (self._data or {}).get("handle", ""), notify=changed)
    photo = Property(str, lambda self: (self._data or {}).get("photo", ""), notify=changed)
    storage = Property(str, lambda self: describe_backend(self._store.backend), notify=changed)

    def _get_web(self) -> bool:
        if self._web is None:
            self._web = webengine_available()
        return self._web

    webEngine = Property(bool, _get_web, notify=changed)
    library = Property("QVariantMap", lambda self: self._lib, notify=libraryChanged)
    libraryLoading = Property(bool, lambda self: self._lib_loading, notify=libraryChanged)
    libraryError = Property(str, lambda self: self._lib_error, notify=libraryChanged)
    myPlaylists = Property("QVariantList", lambda self: [p for p in self._lib.get("playlists") or [] if p.get("editable")],
                           notify=libraryChanged)

    def _set(self, **kw) -> None:
        for k, v in kw.items():
            setattr(self, "_" + k, v)
        self.changed.emit()

    # ---------- запуск: восстановить вход ----------
    def _restore(self) -> None:
        def done(data, err) -> None:
            if err or not data:
                return
            self._apply(data, verify=True)

        run_async(self._store.load, done)

    def _apply(self, data: Dict[str, Any], verify: bool) -> None:
        self._data = data
        self._cat.set_auth(build_headers(data))
        was = self._signed
        self._signed = True
        self._error = ""
        self._verified = False
        self.changed.emit()
        if not was:
            self.signedInChanged.emit(True)
        if verify:
            self._verify()

    def _verify(self) -> None:
        if not self._signed:
            return

        def done(info, err) -> None:
            if not self._signed:
                return
            if err:
                if isinstance(err, CatalogError) and err.auth:
                    return                     # _on_auth_failed уже сработал
                log.info("Не удалось проверить вход в YouTube Music: %s", err)
                QTimer.singleShot(VERIFY_RETRY_MS, self._verify)
                return
            self._verified = True
            changed = any(self._data.get(k) != info.get(k) for k in ("name", "handle", "photo"))
            self._data.update(info)
            self._status = ""
            self.changed.emit()
            if changed:
                run_async(self._store.save, lambda _r, _e: self.changed.emit(), dict(self._data))
            self.loadLibrary()                 # для меню «Добавить в плейлист» и страницы YouTube

        run_async(self._cat.account_info, done)

    def _on_auth_failed(self) -> None:
        if not self._signed:
            return
        log.warning("Вход в YouTube Music истёк — выходим из аккаунта")
        name = (self._data or {}).get("name", "")
        self._sign_out(clear=True)
        self._status = tr("Вход в аккаунт истёк") + (f" ({name})" if name else "") + tr(" — войдите снова.")
        self.changed.emit()
        self._app.toast(tr("YouTube Music: вход в аккаунт истёк — войдите снова в настройках"))

    # ---------- вход ----------
    @Slot()
    def signIn(self) -> None:  # noqa: N802
        if self._proc is not None:
            return
        if not self._get_web():
            if getattr(sys, "frozen", False):
                self._set(error=tr("Встроенный браузер (QtWebEngine) не загружается. Переустановите программу "
                                "или войдите «вручную» — кнопкой ниже."))
            else:
                self._set(error=tr("Встроенный браузер (QtWebEngine) не установлен. Запустите setup.bat ещё раз "
                                "или войдите «вручную» — кнопкой ниже."))
            return
        self._out = str(data_dir() / f"login-{uuid.uuid4().hex[:8]}.json")
        if self._launcher:                          # тесты
            self._launcher(self._out)
            return
        proc = QProcess(self)
        proc.setWorkingDirectory(str(base_dir()))
        proc.setProcessChannelMode(QProcess.ProcessChannelMode.ForwardedChannels)
        env = QProcessEnvironment.systemEnvironment()
        env.insert("RADIOFILL_LANG", language())      # окно входа — на языке запущенной программы
        proc.setProcessEnvironment(env)
        proc.finished.connect(self._on_login_finished)
        proc.errorOccurred.connect(self._on_login_error)
        self._proc = proc
        self._set(busy=True, error="", status=tr("Открыто окно входа…"))
        from ...frozen import login_window_command

        program, args = login_window_command(self._out)
        log.info("Окно входа в YouTube Music: %s %s", program, " ".join(args[:2]))
        proc.start(program, args)

    @Slot()
    def cancelSignIn(self) -> None:  # noqa: N802
        if self._proc is not None:
            self._cancelled = True
            self._proc.kill()

    def _on_login_error(self, err) -> None:
        if err == QProcess.ProcessError.FailedToStart:
            self._proc = None
            self._set(busy=False, status="", error=tr("Не удалось открыть окно входа."))

    def _on_login_finished(self, code: int = 0, _status=None) -> None:
        self._proc = None
        res = self._read_out()
        if self._cancelled:
            res = {"ok": False, "error": "cancelled"}
        self._cancelled = False
        self.login_result(res, code)

    def _read_out(self) -> Dict[str, Any]:
        try:
            with open(self._out, encoding="utf-8") as f:
                return json.load(f)
        except (OSError, ValueError):
            return {"ok": False, "error": "crash"}
        finally:
            try:
                os.remove(self._out)
            except OSError:
                pass

    def login_result(self, res: Dict[str, Any], code: int = 0) -> None:
        """Результат окна входа (отдельный метод — для тестов)."""
        if not res.get("ok"):
            err = res.get("error")
            msg = {"cancelled": "", "webengine": tr("Встроенный браузер (QtWebEngine) не запустился. Войдите «вручную» — "
                                                 "кнопкой ниже."),
                   "crash": tr("Окно входа закрылось с ошибкой. Попробуйте ещё раз или войдите «вручную».")}.get(err, str(err))
            if err == "webengine":
                self._web = False
                log.warning("QtWebEngine недоступен: %s", res.get("detail"))
            self._set(busy=False, status="", error=msg)
            return
        self._finish_login({"cookie": res["cookie"], "authuser": res.get("authuser") or "0",
                            "userAgent": res.get("userAgent") or ""})

    def _finish_login(self, data: Dict[str, Any]) -> None:
        self._set(busy=True, error="", status=tr("Проверяю вход…"))
        headers = build_headers(data)

        def check() -> Dict[str, Any]:
            probe = Catalog(self._cat.ui_language, self._cat.location)
            probe.set_auth(headers)
            info = probe.account_info()
            full = {**data, **info, "savedAt": int(time.time())}
            backend = self._store.save(full)
            return {"data": full, "backend": backend}

        def done(res, err) -> None:
            if err:
                text = str(err) if isinstance(err, CatalogError) else tr("Не удалось проверить вход")
                if isinstance(err, CatalogError) and err.auth:
                    text = tr("YouTube Music не принял вход. Попробуйте войти ещё раз.")
                self._set(busy=False, status="", error=text)
                return
            self._busy = False
            self._status = ""
            self._apply(res["data"], verify=False)
            self._verified = True
            self.changed.emit()
            self._app.toast(tr("Вы вошли в YouTube Music") + (tr(" как {v1}").format(v1=res['data'].get('name')) if res["data"].get("name") else ""))
            self.reloadLibrary()

        run_async(check, done)

    @Slot(str, result=bool)
    def signInWithText(self, text: str) -> bool:  # noqa: N802
        data = parse_pasted(text)
        if not data:
            self._set(error=tr("Не нашёл нужных cookies (__Secure-3PAPISID). Скопируйте заголовки запроса к "
                            "music.youtube.com целиком — см. подсказку."))
            return False
        self._finish_login(data)
        return True

    @Slot()
    def signOut(self) -> None:  # noqa: N802
        self._sign_out(clear=True)
        self._status = ""
        self.changed.emit()
        self._app.toast(tr("Вы вышли из аккаунта YouTube Music"))

    def _sign_out(self, clear: bool) -> None:
        was = self._signed
        self._signed = False
        self._data = None
        self._verified = False
        self._cat.set_auth(None)
        self._lib, self._lib_at, self._lib_error, self._lib_loading = {}, 0.0, "", False
        self._lib_token += 1
        if clear:
            run_async(self._store.clear, None)
        self.libraryChanged.emit()
        if was:
            self.signedInChanged.emit(False)

    @Slot()
    def clearError(self) -> None:  # noqa: N802
        self._set(error="")

    # ---------- медиатека ----------
    @Slot()
    def loadLibrary(self) -> None:  # noqa: N802
        if not self._signed or self._lib_loading or (self._lib and time.time() - self._lib_at < LIBRARY_TTL):
            return
        self._lib_loading = True
        self._lib_error = ""
        self._lib_token += 1
        token = self._lib_token
        self.libraryChanged.emit()

        def done(res, err) -> None:
            if token != self._lib_token:
                return
            self._lib_loading = False
            if err:
                self._lib_error = str(err) if isinstance(err, CatalogError) else tr("Не удалось загрузить медиатеку")
            else:
                self._lib = res
                self._lib_at = time.time()
            self.libraryChanged.emit()

        run_async(self._cat.library, done)

    @Slot()
    def reloadLibrary(self) -> None:  # noqa: N802
        self._lib_at = 0.0
        self._lib_loading = False
        self.loadLibrary()

    # ---------- лайки и плейлисты ----------
    def on_like(self, track: Dict[str, Any], liked: bool) -> None:
        """♡ в программе → лайк на YouTube Music (если вошли и включено в настройках)."""
        vid = str(track.get("videoId") or "")
        if not self._signed or not _yt_video(vid) or not self._settings.get("ytSyncLikes"):
            return

        def done(_r, err) -> None:
            if err:
                if not (isinstance(err, CatalogError) and err.auth):
                    self._app.toast(tr("YouTube Music: не удалось ") + (tr("поставить") if liked else tr("снять")) + tr(" лайк"))
                return
            if self._lib.get("liked"):
                self._lib_at = 0.0                 # «Понравившиеся» обновятся при следующем показе

        run_async(self._cat.rate, done, vid, liked)

    @Slot(str, str, "QVariant")
    def addToPlaylist(self, playlist_id: str, title: str, tracks) -> None:  # noqa: N802
        ids = [t.get("videoId") for t in _plain_list(tracks) if _yt_video(str(t.get("videoId") or ""))]
        if not ids:
            self._app.toast(tr("Эти треки нельзя добавить в YouTube Music"))
            return

        def done(_r, err) -> None:
            if err:
                self._app.toast(str(err) if isinstance(err, CatalogError) else tr("Не удалось добавить в плейлист"))
                return
            self._app.toast(tr("Добавлено в «{title}» на YouTube Music").format(title=title))
            self._lib_at = 0.0

        run_async(self._cat.add_to_playlist, done, playlist_id, ids)

    @Slot(str, "QVariant")
    def createPlaylist(self, title: str, tracks) -> None:  # noqa: N802
        title = (title or "").strip()
        if not title:
            return
        ids = [t.get("videoId") for t in _plain_list(tracks) if _yt_video(str(t.get("videoId") or ""))]

        def done(_r, err) -> None:
            if err:
                self._app.toast(str(err) if isinstance(err, CatalogError) else tr("Не удалось создать плейлист"))
                return
            self._app.toast(tr("Плейлист «{title}» создан на YouTube Music").format(title=title))
            self.reloadLibrary()

        run_async(self._cat.create_playlist, done, title, ids)

    @Slot("QVariant", result=bool)
    def isYouTubeTrack(self, track) -> bool:  # noqa: N802
        return _yt_video(str(_plain(track).get("videoId") or ""))

    def shutdown(self) -> None:
        if self._proc is not None:
            self._proc.kill()
            self._proc.waitForFinished(2000)
