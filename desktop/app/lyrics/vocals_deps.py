"""Компоненты для «За голосом»: numpy (расчёты) и PyAV (декодирование звука, внутри — FFmpeg).

Обычно их ставит setup.bat (requirements.txt). Если их нет — программа скачивает готовые wheel-пакеты
с PyPI под свою версию Python и систему (≈ 40 МБ) и распаковывает в %LOCALAPPDATA%\\RadioFillDL\\deps\\vocals\\.
pip для этого не нужен (будет работать и в собранной программе). Папка ставится в sys.path при запуске.
"""

from __future__ import annotations

import importlib
import io
import logging
import platform
import shutil
import sys
import time
import zipfile
from pathlib import Path
from typing import Callable, List, Optional

from ..paths import deps_dir
from ..i18n import tr

log = logging.getLogger(__name__)

PACKAGES = ("numpy", "av")
PYPI_JSON = "https://pypi.org/pypi/{name}/json"
SUBDIR = "vocals"

Progress = Callable[[str, float], None]     # (текст, доля 0…1)

_activated = False


def target_dir() -> Path:
    return deps_dir() / SUBDIR


def activate() -> None:
    """Поставить скачанные пакеты в sys.path (если они есть). Безопасно вызывать много раз."""
    global _activated
    if _activated:
        return
    _activated = True
    d = target_dir()
    if (d / "numpy").is_dir() or (d / "av").is_dir():
        if str(d) not in sys.path:
            sys.path.append(str(d))       # в конец: установленные через pip/setup.bat — важнее
        if sys.platform == "win32":
            for libs in d.glob("*.libs"):
                try:
                    import os

                    os.add_dll_directory(str(libs))
                except (OSError, AttributeError):
                    pass


def missing() -> List[str]:
    activate()
    out = []
    for name in PACKAGES:
        try:
            importlib.import_module(name)
        except Exception:  # noqa: BLE001 — ImportError, ошибки загрузки DLL
            out.append(name)
    return out


def available() -> bool:
    return not missing()


# ---------------------------------------------------------------- выбор wheel
def _platform_tags() -> List[str]:
    machine = platform.machine().lower()
    if sys.platform == "win32":
        return ["win_amd64"] if machine in ("amd64", "x86_64") else ["win_arm64"] if "arm" in machine else ["win32"]
    if sys.platform.startswith("linux"):
        arch = "x86_64" if machine in ("x86_64", "amd64") else machine
        return [f"manylinux_2_{v}_{arch}" for v in (28, 27, 24, 17)] + [f"manylinux2014_{arch}"]
    if sys.platform == "darwin":
        arch = "arm64" if machine == "arm64" else "x86_64"
        return [f"macosx_{v}_{arch}" for v in ("14_0", "13_0", "12_0", "11_0", "10_13", "10_9")] + \
               ["macosx_10_9_universal2", "macosx_11_0_universal2"]
    return []


def pick_wheel(files: List[dict], py: tuple = None, plats: List[str] = None) -> Optional[dict]:
    """Подходящий wheel из списка файлов релиза PyPI: cpXY-cpXY-<платформа> или cp3N-abi3-<платформа> (N ≤ Y)."""
    py = py or sys.version_info[:2]
    plats = plats if plats is not None else _platform_tags()
    cp = f"cp{py[0]}{py[1]}"
    best, best_rank = None, None
    for f in files:
        name = f.get("filename", "")
        if f.get("packagetype") != "bdist_wheel" or not name.endswith(".whl"):
            continue
        parts = name[:-4].split("-")
        if len(parts) < 5:
            continue
        pytag, abitag, plattag = parts[-3], parts[-2], parts[-1]
        plat_ok = [p for p in plattag.split(".") if p in plats]
        if not plat_ok:
            continue
        rank = None
        if cp in pytag.split(".") and abitag == cp:
            rank = 0
        elif abitag == "abi3":
            vers = [t for t in pytag.split(".") if t.startswith("cp3")]
            if vers and all(int(v[3:]) <= py[1] for v in vers):
                rank = 1
        if rank is None:
            continue
        rank = (rank, plats.index(plat_ok[0]))
        if best_rank is None or rank < best_rank:
            best, best_rank = f, rank
    return best


# ---------------------------------------------------------------- установка
def install(progress: Optional[Progress] = None, cancelled: Callable[[], bool] = lambda: False) -> None:
    """Скачать и распаковать недостающие пакеты. Бросает RuntimeError с понятным текстом."""
    import requests

    need = missing()
    if not need:
        return
    from .. import APP_NAME, VERSION

    s = requests.Session()
    s.headers["User-Agent"] = f"{APP_NAME.replace(' ', '')}/{VERSION}"
    plan = []
    for name in need:
        try:
            meta = s.get(PYPI_JSON.format(name=name), timeout=15).json()
        except Exception as exc:  # noqa: BLE001
            raise RuntimeError(tr("PyPI недоступен: {exc}").format(exc=exc)) from exc
        w = pick_wheel(meta.get("urls") or [])
        if w is None:
            raise RuntimeError(tr("Нет готового пакета {name} для Python {v3}.{v5} на этой системе — запустите setup.bat").format(name=name, v3=sys.version_info[0], v5=sys.version_info[1]))
        plan.append((name, w))
    total = sum(int(w.get("size") or 0) for _, w in plan) or 1
    done = 0
    tmp = deps_dir() / f"{SUBDIR}-new-{int(time.time())}"
    tmp.mkdir(parents=True, exist_ok=True)
    try:
        for name, w in plan:
            buf = io.BytesIO()
            with s.get(w["url"], stream=True, timeout=(10, 60)) as r:
                r.raise_for_status()
                for chunk in r.iter_content(256 * 1024):
                    if cancelled():
                        raise InterruptedError
                    buf.write(chunk)
                    if progress:
                        progress(tr("Скачиваем {name}").format(name=name), min(0.99, (done + buf.tell()) / total))
            done += buf.tell()
            with zipfile.ZipFile(buf) as z:
                z.extractall(tmp)
            log.info("«За голосом»: скачан %s (%s)", name, w["filename"])
        # к уже скачанному ранее (например, numpy есть, av — нет) — добавить
        dst = target_dir()
        dst.mkdir(parents=True, exist_ok=True)
        for item in tmp.iterdir():
            to = dst / item.name
            if to.exists():
                shutil.rmtree(to, ignore_errors=True) if to.is_dir() else to.unlink()
            shutil.move(str(item), str(to))
    finally:
        shutil.rmtree(tmp, ignore_errors=True)
    global _activated
    _activated = False
    activate()
    importlib.invalidate_caches()
    left = missing()
    if left:
        raise RuntimeError(tr("Пакеты скачаны, но не загружаются: ") + ", ".join(left) + tr(". Попробуйте setup.bat"))
