# -*- mode: python ; coding: utf-8 -*-
"""PyInstaller: сборка «RadioFill DL» в папку (onedir). Запускает scripts/build.py:

    pyinstaller --noconfirm --clean --distpath dist --workpath build installer/radiofill_dl.spec

Устройство сборки (dist/RadioFill DL/):
    RadioFill DL.exe              — программа (и окно входа, и самопроверка — см. app/frozen.py)
    _internal/                    — Python, Qt, библиотеки
    _internal/app/ui/qml/         — интерфейс
    _internal/resources/          — значки, перевод
    _internal/vendor/             — libmpv-2.dll, deno.exe, ffmpeg.exe
    _internal/pylib/              — yt-dlp, yt-dlp-ejs, ytmusicapi обычными .py: их обновления из
                                    %LOCALAPPDATA%\\RadioFillDL\\deps важнее встроенных версий
"""

import os
import sys
from pathlib import Path

from PyInstaller.utils.hooks import collect_data_files, collect_dynamic_libs, collect_submodules, copy_metadata

ROOT = Path(SPECPATH).resolve().parent  # noqa: F821 — SPECPATH задаёт PyInstaller
sys.path.insert(0, str(ROOT))
from app import APP_NAME  # noqa: E402

IS_WIN = sys.platform == "win32"
TRIM = os.environ.get("RADIOFILL_NO_TRIM") != "1"

# Пакеты, которые обновляются автоматически (deps.py) — не в архив PyInstaller, а папкой pylib
UPDATABLE = ("yt_dlp", "yt_dlp_ejs", "ytmusicapi")
UPDATABLE_DIST = ("yt_dlp", "yt_dlp_ejs", "ytmusicapi")  # имена папок *.dist-info


def _pkg_dir(name: str) -> Path:
    import importlib.util

    spec = importlib.util.find_spec(name)
    if spec is None or not spec.submodule_search_locations:
        raise SystemExit(f"Пакет {name} не установлен в окружении сборки")
    return Path(list(spec.submodule_search_locations)[0])


datas = [
    (str(ROOT / "app" / "ui" / "qml"), "app/ui/qml"),
    (str(ROOT / "resources"), "resources"),
]
vendor = ROOT / "vendor"
need = ["libmpv-2.dll", "deno.exe", "ffmpeg.exe"] if IS_WIN else []
missing = [n for n in need if not (vendor / n).exists()]
if missing:
    raise SystemExit("В vendor\\ не хватает: " + ", ".join(missing) + " — запустите scripts/fetch_vendor.py")
for f in vendor.iterdir():
    if f.is_file() and f.name != ".gitkeep":
        datas.append((str(f), "vendor"))

# yt-dlp / ejs / ytmusicapi — исходниками в pylib (+ метаданные, чтобы importlib.metadata.version работал)
site = _pkg_dir("yt_dlp").parent
for name in UPDATABLE:
    datas.append((str(_pkg_dir(name)), f"pylib/{name}"))
for dist in site.glob("*.dist-info"):
    base = dist.name.split("-")[0].lower().replace(".", "_")
    if base in UPDATABLE_DIST:
        datas.append((str(dist), f"pylib/{dist.name}"))

hiddenimports = [
    "app.youtube.login_window",
    "PySide6.QtWebEngineCore", "PySide6.QtWebEngineWidgets", "PySide6.QtSvg", "PySide6.QtNetwork",
    "PySide6.QtQuick", "PySide6.QtQml",
    "mpv", "requests", "certifi", "keyring", "numpy", "av",
]
# Чтобы yt-dlp / ytmusicapi (в т. ч. их будущие версии из папки обновлений) нашли нужные им модули
# стандартной библиотеки — анализируем их зависимости, а в архив кладём почти всю stdlib.
hiddenimports += collect_submodules("yt_dlp") + collect_submodules("ytmusicapi") + ["yt_dlp_ejs"]
STDLIB_SKIP = {"tkinter", "turtle", "turtledemo", "idlelib", "test", "lib2to3", "ensurepip", "venv", "pydoc_data",
               "antigravity", "this", "__phello__", "_tkinter", "curses", "_curses", "readline", "msilib"}
for mod in sorted(getattr(sys, "stdlib_module_names", ())):
    if mod in STDLIB_SKIP or mod.startswith("_test") or (not IS_WIN and mod in ("winreg", "winsound", "msvcrt", "_winapi", "nt", "_overlapped", "_msi", "_wmi")):
        continue
    hiddenimports.append(mod)
for pkg in ("email", "http", "xml", "json", "urllib", "html", "concurrent", "asyncio", "sqlite3", "ctypes", "importlib",
            "encodings", "logging", "multiprocessing", "xmlrpc", "unittest", "zoneinfo", "wsgiref", "dbm"):
    try:
        hiddenimports += [m for m in collect_submodules(pkg) if ".test" not in m]
    except Exception:  # noqa: BLE001
        pass

binaries = []
if IS_WIN:
    # системная панель мультимедиа (winrt — namespace-пакеты, их надо собрать явно)
    hiddenimports += collect_submodules("winrt")
    binaries += collect_dynamic_libs("winrt")
    datas += collect_data_files("winrt")
    hiddenimports += ["keyring.backends.Windows", "win32ctypes.core"]
for meta in ("keyring", "requests", "numpy"):
    try:
        datas += copy_metadata(meta)
    except Exception:  # noqa: BLE001
        pass

excludes = ["tkinter", "_tkinter", "PySide6.Qt3DCore", "PySide6.Qt3DRender", "PySide6.Qt3DInput", "PySide6.Qt3DLogic",
            "PySide6.Qt3DAnimation", "PySide6.Qt3DExtras", "PySide6.QtCharts", "PySide6.QtDataVisualization",
            "PySide6.QtGraphs", "PySide6.QtQuick3D", "PySide6.QtMultimedia", "PySide6.QtMultimediaWidgets",
            "PySide6.QtBluetooth", "PySide6.QtNfc", "PySide6.QtSensors", "PySide6.QtSerialPort", "PySide6.QtSerialBus",
            "PySide6.QtTest", "PySide6.QtDesigner", "PySide6.QtUiTools", "PySide6.QtHelp", "PySide6.QtScxml",
            "PySide6.QtRemoteObjects", "PySide6.QtLocation", "PySide6.QtPositioning", "PySide6.QtTextToSpeech",
            "PySide6.QtSpatialAudio", "PySide6.QtHttpServer", "PySide6.QtAxContainer",
            "matplotlib", "scipy", "pandas", "IPython", "PIL", "pytest"]

a = Analysis(  # noqa: F821
    [str(ROOT / "run.py")],
    pathex=[str(ROOT)],
    binaries=binaries,
    datas=datas,
    hiddenimports=hiddenimports,
    excludes=excludes,
    noarchive=False,
)

# обновляемые пакеты — только в pylib, не в архиве (иначе встроенная версия «перекроет» обновление)
a.pure = [e for e in a.pure if e[0].split(".")[0] not in UPDATABLE]

# Лишние модули Qt (3D, графики, мультимедиа…) — интерфейс их не использует; экономит ~150 МБ.
# Сравнение по нижнему регистру с путём внутри сборки. Positioning, WebChannel, PrintSupport, QuickWidgets
# НЕ трогать — от них зависит Qt6WebEngineCore / Widgets (окно входа). Проверка — app/frozen.py --self-test.
TRIM_PARTS = ("qt63d", "/qt3d", "qt6quick3d", "qtquick3d", "charts", "datavisualization", "qt6graphs", "/qtgraphs",
              "multimedia", "qt6location", "/qtlocation", "sensors", "scxml", "remoteobjects", "qt6test", "/qttest",
              "texttospeech", "spatialaudio", "webview", "virtualkeyboard", "lottie", "qt6pdf", "/qtpdf", "designer",
              "qt6help", "bluetooth", "qt6nfc", "serialport", "serialbus", "shadertools", "fluentwinui3",
              "quickultralite", "qt6httpserver", "qt6websockets", "/qtwebsockets", "qt6labswavefrontmesh")


def _keep(entry) -> bool:
    if not TRIM:
        return True
    dest = "/" + entry[0].replace("\\", "/").lower()
    if dest.startswith(("/pylib/", "/app/", "/resources/", "/vendor/")):
        return True   # свои файлы и yt-dlp/ytmusicapi не трогаем (у ytmusicapi есть mixins/charts.py)
    return not any(p in dest for p in TRIM_PARTS)


a.binaries = [e for e in a.binaries if _keep(e)]
a.datas = [e for e in a.datas if _keep(e)]

pyz = PYZ(a.pure)  # noqa: F821

version_file = os.environ.get("RADIOFILL_VERSION_FILE") or None
exe = EXE(  # noqa: F821
    pyz,
    a.scripts,
    [],
    exclude_binaries=True,
    name=APP_NAME,
    icon=str(ROOT / "resources" / "icon.ico"),
    version=version_file,
    console=False,
    disable_windowed_traceback=False,
    upx=False,
    contents_directory="_internal",
)
coll = COLLECT(  # noqa: F821
    exe,
    a.binaries,
    a.datas,
    strip=False,
    upx=False,
    name=APP_NAME,
)
