"""Пути программы: ресурсы, пользовательские данные, кэш, сторонние библиотеки."""

import os
import sys
from pathlib import Path

from . import APP_ID


def base_dir() -> Path:
    """Корень программы (папка с main.py или распакованная сборка PyInstaller)."""
    if getattr(sys, "frozen", False):
        return Path(getattr(sys, "_MEIPASS", Path(sys.executable).parent))
    return Path(__file__).resolve().parent.parent


PORTABLE_MARKER = "portable.txt"


def portable_root() -> "Path | None":
    """Портативная версия (ZIP): рядом с RadioFill DL.exe лежит portable.txt → все данные в папке UserData."""
    if not getattr(sys, "frozen", False):
        return None
    exe_dir = Path(sys.executable).resolve().parent
    if (exe_dir / PORTABLE_MARKER).is_file():
        return exe_dir / "UserData"
    return None


def _ensure(p: Path) -> Path:
    p.mkdir(parents=True, exist_ok=True)
    return p


def data_dir() -> Path:
    """%APPDATA%\\RadioFillDL — база данных, настройки, журнал."""
    override = os.environ.get("RADIOFILL_DATA_DIR")
    if override:
        return _ensure(Path(override))
    portable = portable_root()
    if portable is not None:
        return _ensure(portable)
    if os.name == "nt":
        root = Path(os.environ.get("APPDATA", Path.home() / "AppData" / "Roaming"))
    else:
        root = Path(os.environ.get("XDG_DATA_HOME", Path.home() / ".local" / "share"))
    return _ensure(root / APP_ID)


def cache_dir() -> Path:
    """%LOCALAPPDATA%\\RadioFillDL\\cache — кэш, который можно безопасно удалить."""
    override = os.environ.get("RADIOFILL_CACHE_DIR")
    if override:
        return _ensure(Path(override))
    portable = portable_root()
    if portable is not None:
        return _ensure(portable / "cache")
    if os.name == "nt":
        root = Path(os.environ.get("LOCALAPPDATA", Path.home() / "AppData" / "Local"))
    else:
        root = Path(os.environ.get("XDG_CACHE_HOME", Path.home() / ".cache"))
    return _ensure(root / APP_ID / "cache")


def deps_dir() -> Path:
    """%LOCALAPPDATA%\\RadioFillDL\\deps — обновляемые компоненты (yt-dlp, yt-dlp-ejs, Deno).

    Имеют приоритет над встроенными в программу версиями.
    """
    override = os.environ.get("RADIOFILL_DEPS_DIR")
    if override:
        return _ensure(Path(override))
    portable = portable_root()
    if portable is not None:
        return _ensure(portable / "deps")
    if os.name == "nt":
        root = Path(os.environ.get("LOCALAPPDATA", Path.home() / "AppData" / "Local"))
    else:
        root = Path(os.environ.get("XDG_CACHE_HOME", Path.home() / ".cache"))
    return _ensure(root / APP_ID / "deps")


def vendor_dir() -> Path:
    """Папка со сторонними бинарниками (libmpv-2.dll и др.)."""
    return base_dir() / "vendor"


def qml_dir() -> Path:
    return base_dir() / "app" / "ui" / "qml"
