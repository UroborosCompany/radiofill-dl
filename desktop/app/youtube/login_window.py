"""Окно входа в YouTube Music (этап 7.3) — встроенный браузер QtWebEngine.

Запускается ОТДЕЛЬНЫМ процессом:  python -m app.youtube.login_window --out <файл>
Так браузерный движок (~150 МБ памяти) загружается только на время входа и не остаётся в программе.

Как работает: открывается страница входа Google с переходом на music.youtube.com. Пароль, код и
подтверждения пользователь вводит на сайте Google — программа их не видит. Когда YouTube Music открылся
и браузер получил cookies входа (__Secure-3PAPISID и др.), окно записывает cookies в --out и закрывается.
Профиль браузера — «без следа» (только в памяти): после закрытия окна в нём ничего не остаётся.

Результат (JSON в --out): {"ok": true, "cookie": "...", "userAgent": "...", "authuser": "0"}
или {"ok": false, "error": "cancelled" | "webengine" | "<текст>"}.
Коды выхода: 0 — вошли, 1 — окно закрыли, 2 — нет QtWebEngine, 3 — ошибка.
"""

from __future__ import annotations

import argparse
import json
import os
import sys
from pathlib import Path
from typing import Any, Dict, List, Optional
from urllib.parse import parse_qs, quote, urlparse

from ..i18n import is_en, tr

_HL = "en" if is_en() else "ru"
LOGIN_URL = (f"https://accounts.google.com/ServiceLogin?service=youtube&uilel=3&passive=true&hl={_HL}&continue="
             + quote(f"https://www.youtube.com/signin?action_handle_signin=true&app=desktop&hl={_HL}&next="
                     + quote("https://music.youtube.com/", safe=""), safe=""))
DONE_HOST = "music.youtube.com"
SETTLE_MS = 2500           # после входа ждём, пока браузер получит все cookies


def _write(path: Optional[str], data: Dict[str, Any]) -> None:
    text = json.dumps(data, ensure_ascii=False)
    if not path:
        sys.stdout.write(text + "\n")
        sys.stdout.flush()
        return
    p = Path(path)
    tmp = p.with_suffix(p.suffix + ".tmp")
    fd = os.open(str(tmp), os.O_WRONLY | os.O_CREAT | os.O_TRUNC, 0o600)
    with os.fdopen(fd, "w", encoding="utf-8") as f:
        f.write(text)
    os.replace(tmp, p)


def chrome_user_agent(default_ua: str) -> str:
    """Убрать из User-Agent пометку «QtWebEngine/x.y»: с ней Google может счесть браузер небезопасным
    и не пустить на страницу входа."""
    parts = [p for p in default_ua.split() if not p.startswith("QtWebEngine/")]
    return " ".join(parts)


def main(argv: Optional[List[str]] = None) -> int:
    ap = argparse.ArgumentParser()
    ap.add_argument("--out", default="")
    ap.add_argument("--url", default=LOGIN_URL)
    ap.add_argument("--test-cookies", default="", help="для проверки: JSON-список cookies, вход «как будто»")
    args = ap.parse_args(argv)

    if sys.platform.startswith("linux") and hasattr(os, "geteuid") and os.geteuid() == 0:
        os.environ.setdefault("QTWEBENGINE_DISABLE_SANDBOX", "1")
    os.environ.setdefault("QTWEBENGINE_CHROMIUM_FLAGS", "--disable-logging")
    try:
        from ..services import qt_dlls

        qt_dlls.prepare()
    except Exception:  # noqa: BLE001
        pass
    try:
        from PySide6.QtCore import QCoreApplication, Qt, QTimer, QUrl
        from PySide6.QtGui import QIcon
        from PySide6.QtNetwork import QNetworkCookie
        from PySide6.QtWebEngineCore import QWebEnginePage, QWebEngineProfile
        from PySide6.QtWebEngineWidgets import QWebEngineView
        from PySide6.QtWidgets import (QApplication, QHBoxLayout, QLabel, QProgressBar, QPushButton, QVBoxLayout,
                                       QWidget)
    except Exception as exc:  # noqa: BLE001
        _write(args.out, {"ok": False, "error": "webengine", "detail": f"{type(exc).__name__}: {exc}"})
        return 2

    QCoreApplication.setAttribute(Qt.ApplicationAttribute.AA_ShareOpenGLContexts)
    app = QApplication(sys.argv[:1])
    app.setApplicationName("RadioFill DL")
    try:
        ico = Path(__file__).resolve().parents[2] / "resources" / "icon.png"
        if ico.exists():
            app.setWindowIcon(QIcon(str(ico)))
    except Exception:  # noqa: BLE001
        pass

    state: Dict[str, Any] = {"cookies": {}, "done": False, "result": None}

    win = QWidget()
    win.setWindowTitle(tr("Вход в YouTube Music — RadioFill DL"))
    win.resize(520, 720)
    lay = QVBoxLayout(win)
    lay.setContentsMargins(0, 0, 0, 0)
    lay.setSpacing(0)
    bar = QWidget()
    bar.setStyleSheet("background:#17171c; color:#e8e8ee;")
    bl = QHBoxLayout(bar)
    bl.setContentsMargins(14, 10, 10, 10)
    info = QLabel(tr("Войдите в аккаунт Google. Пароль вводится на сайте Google — программа его не видит "
                     "и не сохраняет."))
    info.setWordWrap(True)
    info.setStyleSheet("color:#c9c9d3; font-size:12px;")
    cancel = QPushButton(tr("Отмена"))
    cancel.setStyleSheet("QPushButton{background:#2a2a33;color:#e8e8ee;border:none;border-radius:6px;padding:6px 14px}"
                         "QPushButton:hover{background:#363642}")
    bl.addWidget(info, 1)
    bl.addWidget(cancel)
    lay.addWidget(bar)
    progress = QProgressBar()
    progress.setMaximumHeight(3)
    progress.setTextVisible(False)
    progress.setStyleSheet("QProgressBar{border:none;background:#17171c}QProgressBar::chunk{background:#ff4e45}")
    lay.addWidget(progress)

    profile = QWebEngineProfile(win)                   # без имени → «без следа», только в памяти
    profile.setHttpUserAgent(chrome_user_agent(profile.httpUserAgent()))
    profile.setHttpAcceptLanguage("ru-RU,ru;q=0.9,en;q=0.8")
    page = QWebEnginePage(profile, win)
    view = QWebEngineView(win)
    view.setPage(page)
    lay.addWidget(view, 1)

    store = profile.cookieStore()

    def key(c) -> tuple:
        return bytes(c.name()).decode("latin-1"), c.domain(), c.path()

    def added(c) -> None:
        state["cookies"][key(c)] = {"name": bytes(c.name()).decode("latin-1"),
                                    "value": bytes(c.value()).decode("latin-1"), "domain": c.domain()}

    def removed(c) -> None:
        state["cookies"].pop(key(c), None)

    store.cookieAdded.connect(added)
    store.cookieRemoved.connect(removed)

    from .account import cookie_header, has_required

    def finish(result: Dict[str, Any]) -> None:
        if state["done"]:
            return
        state["done"] = True
        state["result"] = result
        _write(args.out, result)
        win.close()
        QTimer.singleShot(0, app.quit)

    def harvest() -> None:
        if state["done"]:
            return
        cookie = cookie_header(state["cookies"].values())
        if not has_required(cookie):
            info.setText(tr("Почти готово… Если окно не закрывается, откройте music.youtube.com в этом окне."))
            return
        q = parse_qs(urlparse(page.url().toString()).query)
        finish({"ok": True, "cookie": cookie, "userAgent": profile.httpUserAgent(),
                "authuser": (q.get("authuser") or ["0"])[0]})

    def check(url: QUrl) -> None:
        if state["done"]:
            return
        if url.host() == DONE_HOST:
            info.setText(tr("Вход выполнен, сохраняю…"))
            QTimer.singleShot(SETTLE_MS, harvest)

    page.loadProgress.connect(progress.setValue)
    page.loadStarted.connect(lambda: progress.show())
    page.loadFinished.connect(lambda ok: (progress.hide(), check(page.url())))
    page.urlChanged.connect(check)
    cancel.clicked.connect(lambda: finish({"ok": False, "error": "cancelled"}))

    orig_close = win.closeEvent

    def on_close(ev) -> None:
        if not state["done"]:
            state["done"] = True
            state["result"] = {"ok": False, "error": "cancelled"}
            _write(args.out, state["result"])
            QTimer.singleShot(0, app.quit)
        orig_close(ev)

    win.closeEvent = on_close

    if args.test_cookies:                               # проверка без настоящего Google
        def fake() -> None:
            for c in json.loads(args.test_cookies):
                nc = QNetworkCookie(c["name"].encode(), c["value"].encode())
                nc.setDomain(c.get("domain", ".youtube.com"))
                nc.setPath("/")
                nc.setSecure(True)
                store.setCookie(nc, QUrl("https://www.youtube.com"))
            QTimer.singleShot(300, lambda: check(QUrl("https://music.youtube.com/")))
        QTimer.singleShot(200, fake)
    else:
        store.loadAllCookies()
    view.setUrl(QUrl(args.url))
    win.show()
    win.raise_()
    win.activateWindow()
    try:
        app.exec()
    except Exception as exc:  # noqa: BLE001
        _write(args.out, {"ok": False, "error": f"{type(exc).__name__}: {exc}"})
        return 3
    # страницу удаляем раньше профиля, а оба — до QApplication (иначе QtWebEngine ругается при выходе)
    try:
        import shiboken6

        view.setPage(None)
        shiboken6.delete(page)
        shiboken6.delete(profile)
    except Exception:  # noqa: BLE001
        pass
    res = state["result"] or {"ok": False, "error": "cancelled"}
    if not state["result"]:
        _write(args.out, res)
    return 0 if res.get("ok") else 1


if __name__ == "__main__":
    sys.exit(main())
