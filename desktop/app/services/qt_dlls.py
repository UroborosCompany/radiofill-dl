"""Надёжная загрузка библиотек Qt на Windows и диагностика, если что-то не так.

Почему это нужно. Модули QML (QtQuick.Controls, QtQuick.Layouts…) — это плагины-DLL
в папке PySide6\\qml\\…, а их зависимости (Qt6QuickControls2.dll и т. п.) лежат в корне
PySide6. Qt ищет зависимости стандартным поиском Windows через PATH. В ряде случаев
PATH не используется — например, у Python из Microsoft Store (это «упакованное»
приложение, ему Windows PATH для поиска DLL не даёт), — и тогда импорт
QtQuick.Controls падает с ошибкой «Не найден указанный модуль».

Решение: заранее загрузить нужные Qt-библиотеки по полному пути. Уже загруженную DLL
Windows находит по имени без всякого поиска, и плагины подключаются нормально.
"""

from __future__ import annotations

import ctypes
import logging
import os
import struct
import sys
from pathlib import Path
from typing import Dict, List, Optional

log = logging.getLogger(__name__)

# Всё, что нужно плагинам QML, которые использует интерфейс (порядок не важен:
# зависимости из той же папки Windows подхватит сама благодаря флагу DLL_LOAD_DIR)
QT_PRELOAD = [
    "Qt6Core", "Qt6Gui", "Qt6Network", "Qt6OpenGL", "Qt6Widgets", "Qt6Svg",
    "Qt6Qml", "Qt6QmlMeta", "Qt6QmlModels", "Qt6QmlWorkerScript",
    "Qt6Quick", "Qt6QuickTemplates2", "Qt6QuickControls2Impl", "Qt6QuickControls2",
    "Qt6QuickControls2Basic", "Qt6QuickControls2BasicStyleImpl", "Qt6QuickLayouts",
]

# Плагины QML, без которых интерфейс не загрузится (путь относительно PySide6\qml)
QML_PLUGINS = [
    "QtQuick/qtquick2plugin.dll",
    "QtQuick/Controls/qtquickcontrols2plugin.dll",
    "QtQuick/Controls/impl/qtquickcontrols2implplugin.dll",
    "QtQuick/Controls/Basic/qtquickcontrols2basicstyleplugin.dll",
    "QtQuick/Controls/Basic/impl/qtquickcontrols2basicstyleimplplugin.dll",
    "QtQuick/Templates/qtquicktemplates2plugin.dll",
    "QtQuick/Layouts/qquicklayoutsplugin.dll",
    "QtQuick/Window/quickwindowplugin.dll",
    "QtQml/qmlplugin.dll",
    "QtQml/Models/modelsplugin.dll",
    "QtQml/WorkerScript/workerscriptplugin.dll",
]

LOAD_LIBRARY_SEARCH_DLL_LOAD_DIR = 0x00000100
LOAD_LIBRARY_SEARCH_DEFAULT_DIRS = 0x00001000

_handles: List[object] = []   # держим ссылки, чтобы DLL не выгрузились
_preload_errors: Dict[str, str] = {}


def pyside_dir() -> Path:
    import PySide6

    return Path(PySide6.__file__).resolve().parent


def is_store_python() -> bool:
    base = (getattr(sys, "base_prefix", "") or "") + "|" + (sys.executable or "")
    return "WindowsApps" in base or "PythonSoftwareFoundation.Python" in base


def prepare() -> List[str]:
    """Подготовить Qt к работе. Вызывать до создания QApplication и до загрузки libmpv.

    Возвращает список проблем (пустой — всё хорошо). На других ОС ничего не делает.
    """
    if sys.platform != "win32" or getattr(sys, "frozen", False):
        return []
    problems: List[str] = []
    try:
        pdir = pyside_dir()
    except Exception as exc:  # noqa: BLE001
        return [f"PySide6 не импортируется: {exc}"]

    for d in (pdir, pdir.parent / "shiboken6"):
        if d.is_dir():
            try:
                os.add_dll_directory(str(d))
            except OSError:
                pass
    if str(pdir) not in os.environ.get("PATH", ""):
        os.environ["PATH"] = str(pdir) + os.pathsep + os.environ.get("PATH", "")

    flags = LOAD_LIBRARY_SEARCH_DLL_LOAD_DIR | LOAD_LIBRARY_SEARCH_DEFAULT_DIRS
    for name in QT_PRELOAD:
        path = pdir / f"{name}.dll"
        if not path.exists():
            msg = f"нет файла {path.name}"
            _preload_errors[name] = msg
            problems.append(msg)
            continue
        try:
            _handles.append(ctypes.WinDLL(str(path), winmode=flags))
        except OSError as exc:
            msg = f"{path.name}: {exc}"
            _preload_errors[name] = msg
            problems.append(msg)
    if problems:
        log.warning("Не все библиотеки Qt загрузились заранее: %s", "; ".join(problems))
    else:
        log.info("Библиотеки Qt подготовлены (%d шт.)", len(_handles))
    return problems


# ---------------------------------------------------------------------------
# Диагностика
# ---------------------------------------------------------------------------

def pe_imports(path: Path) -> List[str]:
    """Список DLL, которые импортирует файл (обычный и отложенный импорт). Без сторонних пакетов."""
    data = Path(path).read_bytes()
    if data[:2] != b"MZ":
        return []
    pe = struct.unpack_from("<I", data, 0x3C)[0]
    if data[pe:pe + 4] != b"PE\0\0":
        return []
    nsec = struct.unpack_from("<H", data, pe + 6)[0]
    opt_size = struct.unpack_from("<H", data, pe + 20)[0]
    opt = pe + 24
    magic = struct.unpack_from("<H", data, opt)[0]
    ddir = opt + (112 if magic == 0x20B else 96)
    sections = []
    for i in range(nsec):
        off = opt + opt_size + 40 * i
        vsize, va, raw_size, raw_ptr = struct.unpack_from("<IIII", data, off + 8)
        sections.append((va, max(vsize, raw_size), raw_ptr))

    def rva2off(rva: int) -> Optional[int]:
        for va, size, raw in sections:
            if va <= rva < va + size:
                return rva - va + raw
        return None

    def cstr(rva: int) -> str:
        o = rva2off(rva)
        if o is None:
            return ""
        return data[o:data.index(b"\0", o)].decode("ascii", "replace")

    names: List[str] = []
    for index, size, name_field in ((1, 20, 3), (13, 32, 1)):
        rva = struct.unpack_from("<I", data, ddir + 8 * index)[0]
        if not rva:
            continue
        o = rva2off(rva)
        while o is not None and o + size <= len(data):
            fields = struct.unpack_from("<" + "I" * (size // 4), data, o)
            if not any(fields):
                break
            n = cstr(fields[name_field])
            if n:
                names.append(n)
            o += size
    return names


def _search_dirs(owner_dir: Path) -> List[Path]:
    dirs = [owner_dir]
    try:
        pdir = pyside_dir()
        dirs += [pdir, pdir.parent / "shiboken6"]
    except Exception:  # noqa: BLE001
        pass
    dirs.append(Path(sys.base_prefix))
    dirs.append(Path(sys.executable).parent)
    root = os.environ.get("SystemRoot", r"C:\Windows")
    dirs += [Path(root) / "System32", Path(root)]
    dirs += [Path(p) for p in os.environ.get("PATH", "").split(os.pathsep) if p]
    return dirs


def _is_loaded(name: str) -> bool:
    if sys.platform != "win32":
        return False
    try:
        return bool(ctypes.windll.kernel32.GetModuleHandleW(name))
    except Exception:  # noqa: BLE001
        return False


def find_missing(dll: Path, _seen: Optional[set] = None) -> List[str]:
    """Рекурсивно найти зависимости DLL, которых нет ни в одной из папок поиска."""
    seen = _seen if _seen is not None else set()
    missing: List[str] = []
    try:
        imports = pe_imports(dll)
    except Exception as exc:  # noqa: BLE001
        return [f"{dll.name}: не читается ({exc})"]
    for name in imports:
        low = name.lower()
        if low in seen or low.startswith(("api-ms-", "ext-ms-")):
            continue
        seen.add(low)
        found = next((d / name for d in _search_dirs(dll.parent) if (d / name).is_file()), None)
        if found is None:
            if not _is_loaded(name):
                missing.append(f"{name} (нужна для {dll.name})")
            continue
        try:
            if found.resolve().parent == Path(os.environ.get("SystemRoot", r"C:\Windows")).resolve() / "System32":
                continue  # системные библиотеки не разбираем глубже
        except OSError:
            pass
        missing += find_missing(found, seen)
    return missing


def report() -> str:
    """Текстовый отчёт о состоянии Qt/PySide6 — для журнала и для пользователя."""
    lines = ["===== Диагностика Qt ====="]
    lines.append(f"Python {sys.version.split()[0]} · {sys.executable}")
    lines.append(f"base_prefix: {sys.base_prefix}")
    if is_store_python():
        lines.append("ВНИМАНИЕ: это Python из Microsoft Store — с PySide6/QML он работает ненадёжно.")
    try:
        import PySide6

        pdir = pyside_dir()
        lines.append(f"PySide6 {PySide6.__version__} · {pdir}")
    except Exception as exc:  # noqa: BLE001
        lines.append(f"PySide6 не импортируется: {exc}")
        return "\n".join(lines)

    for name, err in _preload_errors.items():
        lines.append(f"Предзагрузка {name}: {err}")

    missing_files: List[str] = []
    if sys.platform == "win32":
        missing_files = [n + ".dll" for n in QT_PRELOAD if not (pdir / f"{n}.dll").exists()]
        missing_files += [p for p in QML_PLUGINS if not (pdir / "qml" / p).exists()]
    if missing_files:
        lines.append("Отсутствуют файлы PySide6 (установка повреждена или их удалил антивирус):")
        lines += [f"  - {m}" for m in missing_files]

    if sys.platform == "win32":
        flags = LOAD_LIBRARY_SEARCH_DLL_LOAD_DIR | LOAD_LIBRARY_SEARCH_DEFAULT_DIRS
        for rel in QML_PLUGINS:
            path = pdir / "qml" / rel
            if not path.exists():
                continue
            try:
                ctypes.WinDLL(str(path), winmode=flags)
            except OSError as exc:
                lines.append(f"Плагин {rel} не загружается: {exc}")
                miss = find_missing(path)
                if miss:
                    lines.append("  Не найдены зависимости:")
                    lines += [f"    - {m}" for m in miss]
    lines.append("===== конец диагностики =====")
    return "\n".join(lines)


def advice() -> str:
    """Короткий совет пользователю по итогам диагностики."""
    tips = []
    if getattr(sys, "frozen", False):
        return ("• Переустановите программу (установщик RadioFill DL).\n"
                "• Если стоит антивирус — проверьте карантин (могли удалить файлы Qt6*.dll).\n"
                "• Обновите драйвер видеокарты.")
    if is_store_python():
        tips.append("• Установите Python с python.org (не из Microsoft Store), удалите папку .venv "
                    "и снова запустите setup.bat.")
    tips.append("• Переустановите PySide6:  .venv\\Scripts\\python -m pip install --force-reinstall PySide6")
    tips.append("• Если стоит антивирус — проверьте карантин (могли удалить файлы Qt6*.dll).")
    tips.append("• Запустите diagnose.bat и пришлите файл diagnose.txt.")
    return "\n".join(tips)
