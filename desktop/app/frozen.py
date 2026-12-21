"""Запуск из собранной программы (PyInstaller, этап 8) и самопроверка сборки.

Один файл «RadioFill DL.exe» работает в нескольких режимах:
* без ключей — сама программа;
* ``--login-window --out <файл>`` — окно входа в YouTube Music (отдельный процесс, см. account_controller);
* ``--self-test <файл.json>`` — проверка, что в сборку попало всё нужное (запускает scripts/build.py);
* ``--self-test-ui <файл.json>`` — то же для интерфейса: QML грузится без ошибок (окно не показывается).

yt-dlp, yt-dlp-ejs и ytmusicapi лежат в сборке обычными .py-файлами в папке ``pylib`` (а не внутри
архива PyInstaller): так их свежие версии, скачанные автообновлением в %LOCALAPPDATA%\\RadioFillDL\\deps,
по-прежнему важнее встроенных.
"""

from __future__ import annotations

import importlib
import json
import os
import sys
import time
import traceback
from pathlib import Path
from typing import Any, Callable, Dict, List, Optional

PYLIB = "pylib"


def is_frozen() -> bool:
    return bool(getattr(sys, "frozen", False))


def setup_paths() -> None:
    """Собранная программа: подключить встроенные yt-dlp / ytmusicapi (после папки обновлений)."""
    if not is_frozen():
        return
    root = Path(getattr(sys, "_MEIPASS", Path(sys.executable).parent))
    lib = root / PYLIB
    if lib.is_dir() and str(lib) not in sys.path:
        sys.path.append(str(lib))


def login_window_command(out: str) -> tuple:
    """(программа, аргументы) для окна входа: в сборке — сам exe с ключом, из исходников — python -m."""
    if is_frozen():
        return sys.executable, ["--login-window", "--out", out]
    return sys.executable, ["-m", "app.youtube.login_window", "--out", out]


# ---------------------------------------------------------------- самопроверка
def _check(results: List[Dict[str, Any]], name: str, fn: Callable[[], Any], critical: bool = True) -> None:
    t0 = time.monotonic()
    try:
        info = fn()
        results.append({"name": name, "ok": True, "info": str(info or "")[:300], "critical": critical,
                        "sec": round(time.monotonic() - t0, 2)})
    except BaseException as exc:  # noqa: BLE001 — нужен любой сбой, включая SystemExit из библиотек
        results.append({"name": name, "ok": False, "info": f"{type(exc).__name__}: {exc}"[:600],
                        "trace": traceback.format_exc()[-1500:], "critical": critical,
                        "sec": round(time.monotonic() - t0, 2)})


def _libmpv() -> str:
    from .core.player import load_mpv_module

    mpv = load_mpv_module()
    player = mpv.MPV(vo="null", ao="null", video=False)
    try:
        return f"mpv {player.mpv_version}"
    finally:
        player.terminate()


def _ytdlp() -> str:
    from .youtube import deps

    deps.activate()
    import yt_dlp

    importlib.import_module("yt_dlp_ejs")

    return f"{yt_dlp.version.__version__} из {Path(yt_dlp.__file__).parent.parent}"


def _ytmusic() -> str:
    import ytmusicapi

    return f"{getattr(ytmusicapi, '__version__', '?')} из {Path(ytmusicapi.__file__).parent.parent}"


def _deno() -> str:
    from .youtube import deps

    path = deps.find_deno()
    if not path:
        raise RuntimeError("deno не найден")
    ver = deps.deno_version(path)
    if not ver:
        raise RuntimeError(f"deno не запускается: {path}")
    return f"{ver} ({path})"


def _ffmpeg() -> str:
    from .recorder import ffmpeg

    path = ffmpeg.find()
    if not path:
        raise RuntimeError("ffmpeg не найден")
    ver = ffmpeg.version(path)
    if not ver:
        raise RuntimeError(f"ffmpeg не запускается: {path}")
    return f"{ver} ({path})"


def _vocals() -> str:
    from .lyrics import vocals_deps

    miss = vocals_deps.missing()
    if miss:
        raise RuntimeError("нет: " + ", ".join(miss))
    import av
    import numpy

    return f"numpy {numpy.__version__}, av {av.__version__}"


def _winrt() -> str:
    if sys.platform != "win32":
        return "не Windows"
    for mod in ("winrt.windows.media", "winrt.windows.media.playback", "winrt.windows.storage.streams"):
        importlib.import_module(mod)

    return "ok"


def _keyring() -> str:
    import keyring

    return type(keyring.get_keyring()).__name__


def _webengine() -> str:
    importlib.import_module("PySide6.QtWebEngineCore")
    importlib.import_module("PySide6.QtWebEngineWidgets")

    if is_frozen() and sys.platform == "win32":
        root = Path(getattr(sys, "_MEIPASS", ""))
        found = list(root.rglob("QtWebEngineProcess.exe"))
        if not found:
            raise RuntimeError("нет QtWebEngineProcess.exe")
        return str(found[0].relative_to(root))
    return "ok"


def _resources() -> str:
    from . import i18n
    from .paths import base_dir, qml_dir

    need = [qml_dir() / "Main.qml", base_dir() / "resources" / "icon.ico", i18n.dict_path()]
    miss = [str(p) for p in need if not p.exists()]
    if miss:
        raise RuntimeError("нет файлов: " + "; ".join(miss))
    i18n.set_language("en")
    n = len(i18n._en)
    i18n.set_language("ru")
    if n < 500:
        raise RuntimeError(f"словарь перевода: {n} строк")
    return f"словарь {n} строк"


def _requests_tls() -> str:
    import certifi

    importlib.import_module("requests")

    if not Path(certifi.where()).exists():
        raise RuntimeError("нет cacert.pem")
    return certifi.where()


def self_test(out: str) -> int:
    from . import VERSION

    results: List[Dict[str, Any]] = []
    _check(results, "Файлы интерфейса и перевод", _resources)
    _check(results, "libmpv (звук)", _libmpv)
    _check(results, "yt-dlp", _ytdlp)
    _check(results, "ytmusicapi", _ytmusic)
    _check(results, "Deno", _deno)
    _check(results, "Сертификаты HTTPS", _requests_tls)
    _check(results, "numpy + PyAV («За голосом», распознавание)", _vocals)
    _check(results, "FFmpeg (конвертация записей)", _ffmpeg)
    _check(results, "Встроенный браузер (вход в YouTube Music)", _webengine)
    _check(results, "Системная панель мультимедиа (winrt)", _winrt, critical=False)
    _check(results, "Хранилище паролей (keyring)", _keyring, critical=False)
    return _write(out, VERSION, results)


def self_test_ui(out: str) -> int:
    """Поднять программу целиком без окна на экране (offscreen) и проверить, что QML загрузился."""
    import tempfile

    from . import VERSION

    os.environ.setdefault("QT_QPA_PLATFORM", "offscreen")
    os.environ["RADIOFILL_DATA_DIR"] = tempfile.mkdtemp(prefix="rfdl-test-")
    os.environ["RADIOFILL_CACHE_DIR"] = tempfile.mkdtemp(prefix="rfdl-cache-")
    os.environ["RADIOFILL_ALLOW_MULTI"] = "1"
    os.environ.setdefault("RADIOFILL_AO", "null")
    os.environ["QT_QUICK_CONTROLS_STYLE"] = "Basic"
    results: List[Dict[str, Any]] = []
    warnings: List[str] = []

    def run() -> str:
        import logging

        from PySide6.QtCore import QTimer
        from PySide6.QtWidgets import QApplication

        class Catch(logging.Handler):
            def emit(self, record: logging.LogRecord) -> None:
                msg = record.getMessage()
                if (record.levelno >= logging.WARNING and msg.startswith("QML:")) or record.levelno >= logging.CRITICAL:
                    warnings.append(msg)

        logging.getLogger().addHandler(Catch())
        from .main import Application
        from .utils import async_runner

        app = QApplication.instance() or QApplication(sys.argv[:1])
        async_runner.init()
        application = Application(app)
        pages = ["home", "search", "settings", "youtube", "recordings", "heard", "playlists"]

        def step(i: int = 0) -> None:
            if i < len(pages):
                application.window.setProperty("page", pages[i])
                QTimer.singleShot(400, lambda: step(i + 1))
            else:
                application.quit()

        QTimer.singleShot(1500, step)
        QTimer.singleShot(30000, app.quit)
        app.exec()
        try:
            application.shutdown()
        except Exception:  # noqa: BLE001
            pass
        bad = [w for w in warnings if "QQuickImage" not in w]
        if bad:
            raise RuntimeError(f"{len(bad)} ошибок QML: " + " | ".join(bad[:5]))
        return f"страниц открыто: {len(pages)}"

    _check(results, "Интерфейс (QML) загружается", run)
    return _write(out, VERSION, results)


def _write(out: str, version: str, results: List[Dict[str, Any]]) -> int:
    data = {"version": version, "frozen": is_frozen(), "python": sys.version.split()[0], "results": results}
    Path(out).write_text(json.dumps(data, ensure_ascii=False, indent=1), encoding="utf-8")
    return 0 if all(r["ok"] or not r["critical"] for r in results) else 1


def dispatch(argv: Optional[List[str]] = None) -> int:
    """Точка входа run.py / RadioFill DL.exe."""
    argv = list(sys.argv[1:] if argv is None else argv)
    setup_paths()
    if "--login-window" in argv:
        argv.remove("--login-window")
        from .youtube import login_window

        return login_window.main(argv)
    for flag, fn in (("--self-test", self_test), ("--self-test-ui", self_test_ui)):
        if flag in argv:
            i = argv.index(flag)
            out = argv[i + 1] if i + 1 < len(argv) else "selftest.json"
            return fn(out)
    from .main import main

    return main()
