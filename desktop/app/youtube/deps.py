"""Компоненты для YouTube и их автообновление.

* **yt-dlp** и **yt-dlp-ejs** — чистые Python-пакеты. Свежие версии скачиваются с PyPI (wheel = zip)
  и распаковываются в %LOCALAPPDATA%\\RadioFillDL\\deps\\py-<время>\\. Эта папка ставится первой в sys.path,
  поэтому имеет приоритет над версией, встроенной в программу.
* **ytmusicapi** — каталог и поиск YouTube Music. Тоже чистый Python: если его нет (не поставился через
  setup.bat) или вышла новая версия, wheel скачивается в deps\\ytm-<время>\\ — поиск начинает работать без
  переустановки программы. YouTube Music меняет ответы так же часто, как YouTube, поэтому обновляем и его.
* **Deno** — JavaScript-движок, который yt-dlp с ноября 2025 использует для расшифровки ссылок YouTube.
  Скачивается в deps\\deno\\ (около 40 МБ, один раз).

Новая версия yt-dlp начинает работать сразу, если YouTube ещё не использовался в этом сеансе,
иначе — после перезапуска программы (уже загруженный модуль подменить нельзя).
"""

from __future__ import annotations

import importlib.util
import io
import json
import logging
import os
import re
import shutil
import subprocess
import sys
import time
import zipfile
from pathlib import Path
from typing import Any, Callable, Dict, Optional, Tuple

from ..paths import deps_dir, vendor_dir
from ..i18n import tr

log = logging.getLogger(__name__)

PYPI_JSON = "https://pypi.org/pypi/{name}/json"
PYPI_VERSION_JSON = "https://pypi.org/pypi/{name}/{version}/json"
DENO_LATEST = "https://github.com/denoland/deno/releases/latest/download/{asset}"
DENO_MIN = (2, 3)
CHECK_INTERVAL = 24 * 3600
STATE_FILE = "state.json"

Progress = Callable[[str], None]

_active_dir: Optional[Path] = None


# ---------------------------------------------------------------- состояние
def _state_path() -> Path:
    return deps_dir() / STATE_FILE


def load_state() -> Dict[str, Any]:
    try:
        return json.loads(_state_path().read_text("utf-8"))
    except (OSError, ValueError):
        return {}


def save_state(state: Dict[str, Any]) -> None:
    p = _state_path()
    tmp = p.with_suffix(".tmp")
    tmp.write_text(json.dumps(state, ensure_ascii=False, indent=1), "utf-8")
    os.replace(tmp, p)


def version_tuple(v: str) -> Tuple[int, ...]:
    return tuple(int(x) for x in re.findall(r"\d+", v or "")[:4]) or (0,)


# ---------------------------------------------------------------- подключение
def activate() -> Optional[Path]:
    """Поставить скачанные пакеты первыми в sys.path. Вызывать до первого импорта yt_dlp."""
    global _active_dir
    if _active_dir is not None:
        return _active_dir
    state = load_state()
    name = state.get("pyDir") or ""
    root = deps_dir()
    target = root / name if name else None
    if target and (target / "yt_dlp" / "__init__.py").exists() and _older_than_bundled(
            "yt-dlp", _pkg_version(target / "yt_dlp"), module_version("yt_dlp")):
        state["pyDir"] = state["pending"] = ""
        _save_quiet(state)
        target = None
    if target and (target / "yt_dlp" / "__init__.py").exists():
        sys.path.insert(0, str(target))
        _active_dir = target
        log.info("yt-dlp из папки обновлений: %s", target)
        if state.get("pending"):
            state["pending"] = ""  # скачанная версия теперь действует
            try:
                save_state(state)
            except OSError:
                pass
    _activate_ytm(state, root)
    # старые распакованные версии больше не нужны
    for d in root.glob("py-*"):
        if d.is_dir() and d != target:
            shutil.rmtree(d, ignore_errors=True)
    return _active_dir


_ytm_active: Optional[Path] = None


def _older_than_bundled(label: str, downloaded: str, bundled: str) -> bool:
    """Скачанное обновление старее версии, встроенной в программу (после установки новой версии)?"""
    if downloaded and bundled and version_tuple(downloaded) < version_tuple(bundled):
        log.info("Встроенный %s %s новее скачанного %s — используется встроенный", label, bundled, downloaded)
        return True
    return False


def _save_quiet(state: Dict[str, Any]) -> None:
    try:
        save_state(state)
    except OSError:
        pass


def _ytm_dir_version(root: Path) -> str:
    for d in root.glob("ytmusicapi-*.dist-info"):
        return d.name[len("ytmusicapi-"):-len(".dist-info")]
    return ""


def _activate_ytm(state: Dict[str, Any], root: Path) -> None:
    global _ytm_active
    name = state.get("ytmDir") or ""
    target = root / name if name else None
    if (target and _ytm_active != target and (target / "ytmusicapi" / "__init__.py").exists()
            and _older_than_bundled("ytmusicapi", _ytm_dir_version(target), _dist_version("ytmusicapi"))):
        state["ytmDir"] = state["ytmPending"] = ""
        _save_quiet(state)
        target = None
    if target and (target / "ytmusicapi" / "__init__.py").exists() and _ytm_active != target:
        sys.path.insert(0, str(target))
        importlib.invalidate_caches()
        _ytm_active = target
        log.info("ytmusicapi из папки обновлений: %s", target)
        if state.get("ytmPending"):
            state["ytmPending"] = ""
            try:
                save_state(state)
            except OSError:
                pass
    for d in root.glob("ytm-*"):
        if d.is_dir() and d != target and d != _ytm_active:
            shutil.rmtree(d, ignore_errors=True)


def missing() -> list:
    """Каких компонентов не хватает: ["ytmusicapi", "yt-dlp", "deno"]."""
    out = []
    for mod, label in (("ytmusicapi", "ytmusicapi"), ("yt_dlp", "yt-dlp")):
        try:
            if importlib.util.find_spec(mod) is None:
                out.append(label)
        except (ImportError, ValueError):
            out.append(label)
    if find_deno() is None:
        out.append("deno")
    return out


def module_version(module: str) -> str:
    """Версия пакета, который будет импортирован (без импорта самого пакета)."""
    try:
        spec = importlib.util.find_spec(module)
    except (ImportError, ValueError):
        spec = None
    if not spec or not spec.origin:
        return ""
    return _pkg_version(Path(spec.origin).parent)


def _pkg_version(pkg: Path) -> str:
    """Версия из version.py / _version.py папки пакета (без импорта)."""
    for fname in ("version.py", "_version.py"):
        f = pkg / fname
        if f.exists():
            m = re.search(r"""^(?:__version__|version)\b[^'"\n]*=\s*['"]([^'"]+)['"]""",
                          f.read_text("utf-8", "replace"), re.M)
            if m:
                return m.group(1)
    return ""


def loaded_version(module: str) -> str:
    """Версия уже импортированного модуля (если он импортирован)."""
    mod = sys.modules.get(module)
    if mod is None:
        return ""
    if module == "yt_dlp":
        return getattr(getattr(mod, "version", None), "__version__", "") or ""
    for attr in ("__version__", "version"):   # у ytmusicapi .version — функция importlib.metadata.version
        v = getattr(mod, attr, "")
        if isinstance(v, str) and v:
            return v
    return ""


# ---------------------------------------------------------------- Deno
def _deno_exe_name() -> str:
    return "deno.exe" if os.name == "nt" else "deno"


def _deno_asset() -> str:
    if sys.platform == "win32":
        return "deno-x86_64-pc-windows-msvc.zip"
    if sys.platform == "darwin":
        return "deno-aarch64-apple-darwin.zip"
    return "deno-x86_64-unknown-linux-gnu.zip"


_deno_pick: Dict[tuple, Path] = {}


def find_deno() -> Optional[Path]:
    """deps\\deno (скачанный) → vendor (встроенный в установщик) → PATH. Если есть оба — более новый."""
    downloaded, bundled = deps_dir() / "deno" / _deno_exe_name(), vendor_dir() / _deno_exe_name()
    if downloaded.exists() and bundled.exists():
        try:
            key = (str(downloaded), downloaded.stat().st_mtime, bundled.stat().st_mtime)
        except OSError:
            key = None
        if key not in _deno_pick:
            dv, bv = deno_version(downloaded), deno_version(bundled)
            older = bool(bv) and (not dv or version_tuple(dv) < version_tuple(bv))
            _deno_pick[key] = bundled if older else downloaded
            if older:
                log.info("Встроенный Deno %s новее скачанного %s — используется встроенный", bv, dv or "?")
        return _deno_pick[key]
    for p in (downloaded, bundled):
        if p.exists():
            return p
    w = shutil.which("deno")
    return Path(w) if w else None


def deno_version(path: Optional[Path]) -> str:
    if not path:
        return ""
    try:
        kw: Dict[str, Any] = {}
        if os.name == "nt":
            kw["creationflags"] = 0x08000000  # CREATE_NO_WINDOW — без мелькающей консоли
        out = subprocess.run([str(path), "--version"], capture_output=True, text=True, timeout=15, **kw).stdout
        m = re.search(r"deno\s+([\d.]+)", out or "")
        return m.group(1) if m else ""
    except (OSError, subprocess.SubprocessError):
        return ""


# ---------------------------------------------------------------- сведения
def versions() -> Dict[str, str]:
    deno = find_deno()
    state = load_state()
    return {
        "ytdlp": loaded_version("yt_dlp") or module_version("yt_dlp"),
        "ytdlpPending": state.get("pending", ""),
        "ejs": loaded_version("yt_dlp_ejs") or module_version("yt_dlp_ejs"),
        "ytmusicapi": state.get("ytmPending") or loaded_version("ytmusicapi") or _dist_version("ytmusicapi"),
        "deno": state.get("denoVersion") or deno_version(deno),
        "denoPath": str(deno or ""),
        "lastCheck": str(state.get("lastCheck") or ""),
    }


def _dist_version(name: str) -> str:
    try:
        from importlib.metadata import version

        return version(name)
    except Exception:  # noqa: BLE001
        return ""


def check_due() -> bool:
    return time.time() - float(load_state().get("lastCheck") or 0) >= CHECK_INTERVAL


# ---------------------------------------------------------------- обновление
def _session():
    import requests

    s = requests.Session()
    from .. import APP_NAME, VERSION

    s.headers["User-Agent"] = f"{APP_NAME.replace(' ', '')}/{VERSION}"
    return s


def _wheel_url(meta: Dict[str, Any]) -> Optional[str]:
    for u in meta.get("urls") or []:
        if u.get("packagetype") == "bdist_wheel" and u.get("filename", "").endswith("py3-none-any.whl"):
            return u.get("url")
    return None


def _download(session, url: str, progress: Optional[Progress], label: str) -> bytes:
    with session.get(url, stream=True, timeout=(10, 60)) as r:
        r.raise_for_status()
        total = int(r.headers.get("content-length") or 0)
        buf = io.BytesIO()
        last = 0.0
        for chunk in r.iter_content(256 * 1024):
            buf.write(chunk)
            if progress and total and time.time() - last > 0.3:
                last = time.time()
                progress(f"{label}: {buf.tell() * 100 // total} %")
        return buf.getvalue()


def update_python_packages(session, progress: Optional[Progress] = None, force: bool = False) -> Dict[str, str]:
    """Скачать свежие yt-dlp и подходящий ему yt-dlp-ejs. Возвращает {"ytdlp": новая версия} или {}."""
    if progress:
        progress(tr("Проверка yt-dlp…"))
    meta = session.get(PYPI_JSON.format(name="yt-dlp"), timeout=15).json()
    latest = meta["info"]["version"]
    current = load_state().get("pending") or loaded_version("yt_dlp") or module_version("yt_dlp")
    if not force and version_tuple(latest) <= version_tuple(current):
        log.info("yt-dlp актуален (%s)", current)
        return {}
    # какую версию yt-dlp-ejs требует новая yt-dlp
    ejs_ver = ""
    for req in meta["info"].get("requires_dist") or []:
        m = re.match(r"yt-dlp-ejs\s*==\s*([\w.]+)", req)
        if m:
            ejs_ver = m.group(1)
            break
    ejs_meta = session.get(PYPI_VERSION_JSON.format(name="yt-dlp-ejs", version=ejs_ver) if ejs_ver
                           else PYPI_JSON.format(name="yt-dlp-ejs"), timeout=15).json()
    wheels = [("yt-dlp " + latest, _wheel_url(meta)), ("yt-dlp-ejs " + ejs_meta["info"]["version"], _wheel_url(ejs_meta))]
    stamp = time.strftime("%Y%m%d-%H%M%S")
    target = deps_dir() / f"py-{stamp}"
    tmp = deps_dir() / f"tmp-{stamp}"
    shutil.rmtree(tmp, ignore_errors=True)
    tmp.mkdir(parents=True)
    try:
        for label, url in wheels:
            if not url:
                raise RuntimeError(tr("Не найден wheel для {label}").format(label=label))
            data = _download(session, url, progress, tr("Загрузка ") + label)
            with zipfile.ZipFile(io.BytesIO(data)) as z:
                for info in z.infolist():
                    top = info.filename.split("/")[0]
                    if top.endswith(".dist-info") or top.endswith(".data"):
                        continue  # метаданные не нужны
                    z.extract(info, tmp)
        if not (tmp / "yt_dlp" / "__init__.py").exists():
            raise RuntimeError(tr("Скачанный yt-dlp повреждён"))
        os.replace(tmp, target)
    finally:
        shutil.rmtree(tmp, ignore_errors=True)
    state = load_state()
    state["pyDir"] = target.name
    state["pending"] = latest
    save_state(state)
    log.info("Скачан yt-dlp %s → %s", latest, target)
    return {"ytdlp": latest}


def ensure_ytmusicapi(session, progress: Optional[Progress] = None, force: bool = False) -> Dict[str, str]:
    """Скачать ytmusicapi, если его нет или вышла новая версия. Возвращает {"ytmusicapi": версия} или {}."""
    if progress:
        progress(tr("Проверка ytmusicapi…"))
    meta = session.get(PYPI_JSON.format(name="ytmusicapi"), timeout=15).json()
    latest = meta["info"]["version"]
    state = load_state()
    current = state.get("ytmPending") or loaded_version("ytmusicapi") or _dist_version("ytmusicapi")
    if current and not force and version_tuple(latest) <= version_tuple(current):
        log.info("ytmusicapi актуален (%s)", current)
        return {}
    url = _wheel_url(meta)
    if not url:
        raise RuntimeError(tr("Не найден wheel для ytmusicapi ") + latest)
    data = _download(session, url, progress, tr("Загрузка ytmusicapi ") + latest)
    stamp = time.strftime("%Y%m%d-%H%M%S")
    target = deps_dir() / f"ytm-{stamp}"
    tmp = deps_dir() / f"tmpytm-{stamp}"
    shutil.rmtree(tmp, ignore_errors=True)
    tmp.mkdir(parents=True)
    try:
        with zipfile.ZipFile(io.BytesIO(data)) as z:
            z.extractall(tmp)  # dist-info нужен: ytmusicapi читает из него свою версию
        if not (tmp / "ytmusicapi" / "__init__.py").exists():
            raise RuntimeError(tr("Скачанный ytmusicapi повреждён"))
        os.replace(tmp, target)
    finally:
        shutil.rmtree(tmp, ignore_errors=True)
    state = load_state()
    state["ytmDir"] = target.name
    loaded = "ytmusicapi" in sys.modules
    state["ytmPending"] = latest if loaded else ""
    save_state(state)
    if not loaded:
        _activate_ytm(state, deps_dir())  # модуль ещё не загружен — заработает сразу
    log.info("Скачан ytmusicapi %s → %s", latest, target)
    return {"ytmusicapi": latest}


def ensure_deno(session, progress: Optional[Progress] = None, force: bool = False) -> Dict[str, str]:
    """Скачать Deno, если его нет или он слишком старый."""
    path = find_deno()
    ver = deno_version(path) if path else ""
    if path and not force and version_tuple(ver)[:2] >= DENO_MIN:
        state = load_state()
        if state.get("denoVersion") != ver:
            state["denoVersion"] = ver
            save_state(state)
        return {}
    if progress:
        progress(tr("Загрузка Deno…"))
    data = _download(session, DENO_LATEST.format(asset=_deno_asset()), progress, tr("Загрузка Deno"))
    dest = deps_dir() / "deno"
    dest.mkdir(parents=True, exist_ok=True)
    exe = dest / _deno_exe_name()
    with zipfile.ZipFile(io.BytesIO(data)) as z:
        name = next(n for n in z.namelist() if n.split("/")[-1] == _deno_exe_name())
        tmp = exe.with_suffix(".new")
        tmp.write_bytes(z.read(name))
    try:
        os.replace(tmp, exe)
    except OSError:
        # deno.exe может быть занят (идёт расшифровка) — заменим при следующем запуске
        log.warning("deno занят, обновление отложено")
        return {}
    if os.name != "nt":
        exe.chmod(0o755)
    ver = deno_version(exe)
    state = load_state()
    state["denoVersion"] = ver
    save_state(state)
    log.info("Установлен Deno %s", ver)
    return {"deno": ver}


def update_all(force: bool = False, progress: Optional[Progress] = None) -> Dict[str, Any]:
    """Проверить и обновить все компоненты. Блокирующая функция — запускать в фоне."""
    session = _session()
    result: Dict[str, Any] = {"updated": {}, "errors": []}
    for fn in (ensure_ytmusicapi, update_python_packages, ensure_deno):
        try:
            result["updated"].update(fn(session, progress, force) or {})
        except Exception as exc:  # noqa: BLE001
            log.warning("Обновление компонентов (%s): %s", fn.__name__, exc)
            result["errors"].append(str(exc))
    state = load_state()
    state["lastCheck"] = time.time()
    save_state(state)
    result["needsRestart"] = ((bool(result["updated"].get("ytdlp")) and "yt_dlp" in sys.modules)
                              or (bool(result["updated"].get("ytmusicapi")) and "ytmusicapi" in sys.modules))
    return result


def main() -> int:
    """python -m app.youtube.deps — установить/обновить компоненты из консоли (используется setup.bat)."""
    logging.basicConfig(level=logging.INFO, format="%(message)s")
    force = "--force" in sys.argv
    activate()
    res = update_all(force=force, progress=lambda s: print("  " + s, flush=True))
    v = versions()
    print(f"yt-dlp {v['ytdlpPending'] or v['ytdlp']}, yt-dlp-ejs {v['ejs']}, ytmusicapi {v['ytmusicapi'] or 'нет'}, "
          f"Deno {v['deno'] or 'нет'}")
    for e in res["errors"]:
        print("Ошибка:", e)
    return 1 if res["errors"] else 0


if __name__ == "__main__":
    sys.exit(main())
