"""Сборка RadioFill DL для Windows: программа (PyInstaller) → проверка → установщик (Inno Setup) + портативный ZIP.

Запуск — двойной щелчок по build.bat (или: python scripts\\build.py). Всё нужное скрипт скачает сам:
* Python 3.13 с python.org (пакет NuGet, в папку tools\\, без установки в систему) — если подходящего Python нет;
* все библиотеки — в отдельное окружение build\\venv (ваш .venv для run.bat не трогается);
* libmpv, Deno, FFmpeg — в vendor\\ (scripts/fetch_vendor.py);
* Inno Setup — если не установлен (только для текущего пользователя, без прав администратора).

Результат — в папке release\\:
    RadioFill_DL_<версия>_setup.exe      — установщик (всё внутри, ничего докачивать не нужно)
    RadioFill_DL_<версия>_portable.zip   — портативная версия (данные хранятся рядом, в папке UserData)

Ключи:
    --clean          пересоздать build\\venv с нуля
    --fresh-vendor   скачать libmpv / Deno / FFmpeg заново (свежие версии)
    --no-installer   не собирать установщик
    --no-zip         не собирать ZIP
    --no-test        пропустить самопроверку собранной программы (не рекомендуется)
    --python <путь>  каким Python собирать (3.12 или 3.13, не из Microsoft Store)
"""

from __future__ import annotations

import hashlib
import io
import json
import os
import re
import shutil
import subprocess
import sys
import tempfile
import time
import urllib.request
import zipfile
from pathlib import Path
from typing import List, Optional

ROOT = Path(__file__).resolve().parents[1]
BUILD = ROOT / "build"
VENV = BUILD / "venv"
DIST = ROOT / "dist"
RELEASE = ROOT / "release"
TOOLS = ROOT / "tools"
SPEC = ROOT / "installer" / "radiofill_dl.spec"
ISS = ROOT / "installer" / "radiofill_dl.iss"
APP_NAME = "RadioFill DL"
EXE_NAME = APP_NAME + ".exe"
PY_SERIES = ((3, 13), (3, 12))     # PySide6, av, winrt, numpy — колёса есть для всех
NUGET_INDEX = "https://api.nuget.org/v3-flatcontainer/python/index.json"
NUGET_PKG = "https://api.nuget.org/v3-flatcontainer/python/{v}/python.{v}.nupkg"
INNO_PAGE = "https://jrsoftware.org/isdl.php"
INNO_FALLBACK = "https://github.com/jrsoftware/issrc/releases/download/is-7_1_1/innosetup-7.1.1-x64.exe"
REQUIREMENTS = ["requirements.txt", "requirements-vocals.txt", "requirements-windows.txt"]
BUILD_TOOLS = ["pyinstaller>=6.10", "py7zr"]


# ---------------------------------------------------------------- вывод
def say(msg: str = "") -> None:
    print(msg, flush=True)


def step(n: int, total: int, msg: str) -> None:
    say()
    say(f"=== [{n}/{total}] {msg} ===")


class BuildError(RuntimeError):
    pass


def run(cmd: List[str], **kw) -> None:
    say("  > " + " ".join(f'"{c}"' if " " in str(c) else str(c) for c in cmd))
    r = subprocess.run([str(c) for c in cmd], **kw)
    if r.returncode != 0:
        raise BuildError(f"команда завершилась с кодом {r.returncode}")


def download(url: str, label: str) -> bytes:
    say(f"  Скачиваю {label}…")
    req = urllib.request.Request(url, headers={"User-Agent": "RadioFill-DL-build"})
    with urllib.request.urlopen(req, timeout=120) as r:
        total = int(r.headers.get("content-length") or 0)
        buf, done, shown = io.BytesIO(), 0, -1
        while True:
            chunk = r.read(1 << 20)
            if not chunk:
                break
            buf.write(chunk)
            done += len(chunk)
            if total and (done * 10 // total) != shown:
                shown = done * 10 // total
                say(f"    {done * 100 // total:3d} %  ({done / 1e6:.0f} из {total / 1e6:.0f} МБ)")
    return buf.getvalue()


def app_version() -> str:
    text = (ROOT / "app" / "__init__.py").read_text("utf-8")
    m = re.search(r'^VERSION\s*=\s*"([^"]+)"', text, re.M)
    if not m:
        raise BuildError("не найдена VERSION в app/__init__.py")
    return m.group(1)


# ---------------------------------------------------------------- Python для сборки
def _is_store(path: str) -> bool:
    return "WindowsApps" in path or "PythonSoftwareFoundation" in path


def _py_info(exe: str) -> Optional[tuple]:
    try:
        out = subprocess.run([exe, "-c", "import sys,struct;print(sys.version_info[0],sys.version_info[1],"
                                         "struct.calcsize('P')*8,sys.base_prefix)"],
                             capture_output=True, text=True, timeout=30).stdout.split(maxsplit=3)
        return int(out[0]), int(out[1]), int(out[2]), out[3].strip()
    except Exception:  # noqa: BLE001
        return None


def _suitable(exe: str) -> bool:
    info = _py_info(exe)
    if not info:
        return False
    major, minor, bits, base = info
    return (major, minor) in PY_SERIES and bits == 64 and not _is_store(exe) and not _is_store(base)


def find_python(explicit: Optional[str]) -> str:
    if explicit:
        if not _py_info(explicit):
            raise BuildError(f"не запускается: {explicit}")
        return explicit
    cands: List[str] = []
    for d in sorted(TOOLS.glob("python-*"), reverse=True):    # скачанный ранее этим скриптом
        cands.append(str(d / "tools" / "python.exe"))
    if not _is_store(sys.executable):
        cands.append(sys.executable)
    try:   # установленные с python.org (py launcher)
        out = subprocess.run(["py", "-0p"], capture_output=True, text=True, timeout=30).stdout
        cands += re.findall(r"([A-Za-z]:\\[^\r\n*]+python\.exe)", out)
    except (OSError, subprocess.SubprocessError):
        pass
    for base in (os.environ.get("LOCALAPPDATA", ""), os.environ.get("ProgramFiles", "")):
        for major, minor in PY_SERIES:
            for sub in (rf"Programs\Python\Python{major}{minor}", rf"Python{major}{minor}"):
                cands.append(str(Path(base) / sub / "python.exe"))
    for c in cands:
        if c and Path(c).exists() and _suitable(c):
            return c
    return download_python()


def download_python() -> str:
    """Python с python.org в виде пакета NuGet: полноценный Python в папке, без установки в систему."""
    say("  Подходящий Python (3.12/3.13 с python.org) не найден — скачаю отдельную копию в tools\\")
    with urllib.request.urlopen(NUGET_INDEX, timeout=60) as r:
        versions = json.load(r)["versions"]
    series = f"{PY_SERIES[0][0]}.{PY_SERIES[0][1]}."
    stable = [v for v in versions if v.startswith(series) and re.fullmatch(r"\d+\.\d+\.\d+", v)]
    if not stable:
        raise BuildError("на nuget.org не нашлось Python " + series + "x")
    ver = max(stable, key=lambda v: tuple(int(x) for x in v.split(".")))
    data = download(NUGET_PKG.format(v=ver), f"Python {ver} (~15 МБ)")
    dest = TOOLS / f"python-{ver}"
    shutil.rmtree(dest, ignore_errors=True)
    with zipfile.ZipFile(io.BytesIO(data)) as z:
        for info in z.infolist():
            if info.filename.startswith("tools/"):
                z.extract(info, dest)
    exe = dest / "tools" / "python.exe"
    if not _py_info(str(exe)):
        raise BuildError(f"скачанный Python не запускается: {exe}")
    return str(exe)


# ---------------------------------------------------------------- окружение сборки
def venv_python() -> Path:
    return VENV / "Scripts" / "python.exe"


def prepare_venv(py: str, clean: bool) -> Path:
    reqs = "".join((ROOT / r).read_text("utf-8") for r in REQUIREMENTS) + "|".join(BUILD_TOOLS)
    want = {"python": str(Path(py).resolve()).lower(), "reqs": hashlib.sha256(reqs.encode()).hexdigest()}
    stamp = VENV / "radiofill_build.json"
    try:
        have = json.loads(stamp.read_text("utf-8"))
    except (OSError, ValueError):
        have = {}
    if VENV.exists() and (clean or not venv_python().exists() or have.get("python") != want["python"]):
        say("  Пересоздаю build\\venv")
        shutil.rmtree(VENV, ignore_errors=True)
        have = {}
    if not venv_python().exists():
        run([py, "-m", "venv", VENV])
    vpy = venv_python()
    pip = [vpy, "-m", "pip", "install", "--disable-pip-version-check", "-U"]
    if have.get("reqs") == want["reqs"]:
        say("  Библиотеки уже установлены — обновляю только yt-dlp, yt-dlp-ejs и ytmusicapi")
        run(pip + ["-q", "yt-dlp", "yt-dlp-ejs", "ytmusicapi"])
        return vpy
    run(pip + ["-q", "pip"])
    cmd = list(pip)
    for r in REQUIREMENTS:
        cmd += ["-r", ROOT / r]
    run(cmd + BUILD_TOOLS)
    stamp.write_text(json.dumps(want), encoding="utf-8")
    return vpy


# ---------------------------------------------------------------- PyInstaller
def version_info_file(version: str) -> Path:
    nums = [int(x) for x in re.findall(r"\d+", version)[:4]]
    nums += [0] * (4 - len(nums))
    tup = tuple(nums)
    text = f"""# Сведения о версии для RadioFill DL.exe (их показывают «Свойства» файла и Диспетчер задач)
VSVersionInfo(
  ffi=FixedFileInfo(filevers={tup}, prodvers={tup}, mask=0x3f, flags=0x0, OS=0x40004,
                    fileType=0x1, subtype=0x0, date=(0, 0)),
  kids=[
    StringFileInfo([
      StringTable('041904B0', [
        StringStruct('CompanyName', 'RadioFill'),
        StringStruct('FileDescription', '{APP_NAME}'),
        StringStruct('FileVersion', '{version}'),
        StringStruct('InternalName', '{APP_NAME}'),
        StringStruct('LegalCopyright', 'RadioFill DL'),
        StringStruct('OriginalFilename', '{EXE_NAME}'),
        StringStruct('ProductName', '{APP_NAME}'),
        StringStruct('ProductVersion', '{version}')])
    ]),
    VarFileInfo([VarStruct('Translation', [0x0419, 1200, 0x0409, 1200])])
  ]
)
"""
    path = BUILD / "version_info.txt"
    path.write_text(text, encoding="utf-8")
    return path


def pyinstaller(vpy: Path, version: str) -> Path:
    for sub in ("app", "scripts"):
        for d in (ROOT / sub).rglob("__pycache__"):
            shutil.rmtree(d, ignore_errors=True)
    env = dict(os.environ, RADIOFILL_VERSION_FILE=str(version_info_file(version)))
    run([vpy, "-m", "PyInstaller", "--noconfirm", "--clean", "--log-level", "WARN",
         "--distpath", DIST, "--workpath", BUILD / "pyinstaller", SPEC], cwd=ROOT, env=env)
    out = DIST / APP_NAME
    if not (out / EXE_NAME).exists():
        raise BuildError(f"PyInstaller не создал {out / EXE_NAME}")
    # pylib: заранее скомпилировать .py → .pyc (быстрее первый запуск; в Program Files писать нельзя)
    # unchecked-hash: .pyc не сверяется с датой .py (даты меняются при распаковке ZIP / установке)
    run([vpy, "-m", "compileall", "-q", "-j", "0", "--invalidation-mode", "unchecked-hash", out / "_internal" / "pylib"])
    return out


# ---------------------------------------------------------------- самопроверка
def self_test(app_dir: Path) -> None:
    exe = app_dir / EXE_NAME
    tmp = Path(tempfile.mkdtemp(prefix="rfdl-selftest-"))
    env = dict(os.environ)
    # чистые папки: проверяем то, что ВНУТРИ сборки, а не скачанные обновления из %LOCALAPPDATA%
    env.update(RADIOFILL_DEPS_DIR=str(tmp / "deps"), RADIOFILL_DATA_DIR=str(tmp / "data"),
               RADIOFILL_CACHE_DIR=str(tmp / "cache"), RADIOFILL_AO="null")
    failed = []
    for flag, extra, limit in (("--self-test", {}, 180), ("--self-test-ui", {"QT_QPA_PLATFORM": "offscreen"}, 180)):
        out = tmp / (flag.strip("-") + ".json")
        try:
            subprocess.run([str(exe), flag, str(out)], env=dict(env, **extra), timeout=limit)
        except subprocess.TimeoutExpired:
            failed.append(f"{flag}: программа не завершилась за {limit} с")
            continue
        if not out.exists():
            failed.append(f"{flag}: программа не записала результат (упала при запуске?)")
            continue
        data = json.loads(out.read_text("utf-8"))
        for r in data["results"]:
            mark = "OK " if r["ok"] else ("ОШИБКА" if r["critical"] else "предупр.")
            say(f"  {mark:8} {r['name']}: {r['info']}")
            if not r["ok"] and r["critical"]:
                failed.append(f"{r['name']}: {r['info']}")
                if r.get("trace"):
                    say("           " + r["trace"].replace("\n", "\n           "))
    shutil.rmtree(tmp, ignore_errors=True)
    if failed:
        raise BuildError("самопроверка не пройдена:\n  - " + "\n  - ".join(failed))


# ---------------------------------------------------------------- ZIP
def portable_zip(app_dir: Path, version: str) -> Path:
    RELEASE.mkdir(exist_ok=True)
    out = RELEASE / f"RadioFill_DL_{version}_portable.zip"
    marker = ("Портативная версия RadioFill DL: настройки, избранное и история хранятся в папке UserData рядом.\r\n"
              "Чтобы программа хранила данные как установленная (в %APPDATA%\\RadioFillDL), удалите этот файл.\r\n\r\n"
              "Portable RadioFill DL: settings and library are kept in the UserData folder next to the program.\r\n"
              "Delete this file to use %APPDATA%\\RadioFillDL instead.\r\n")
    tmp = out.with_suffix(".tmp")
    with zipfile.ZipFile(tmp, "w", zipfile.ZIP_DEFLATED, compresslevel=6) as z:
        for f in sorted(app_dir.rglob("*")):
            if f.is_file():
                z.write(f, Path(APP_NAME) / f.relative_to(app_dir))
        z.writestr(f"{APP_NAME}/portable.txt", marker.encode("utf-8-sig"))
        guide = ROOT / "docs" / "ИНСТРУКЦИЯ.txt"
        if guide.exists():
            z.write(guide, f"{APP_NAME}/ИНСТРУКЦИЯ.txt")
    os.replace(tmp, out)
    return out


# ---------------------------------------------------------------- Inno Setup
def find_iscc() -> Optional[Path]:
    env = os.environ.get("ISCC")
    cands = [Path(env)] if env else []
    cands += [TOOLS / "InnoSetup" / "ISCC.exe"]
    for base in (os.environ.get("LOCALAPPDATA", "") + r"\Programs", os.environ.get("ProgramFiles", ""),
                 os.environ.get("ProgramFiles(x86)", "")):
        for ver in ("7", "6"):
            cands.append(Path(base) / f"Inno Setup {ver}" / "ISCC.exe")
    w = shutil.which("ISCC") or shutil.which("iscc")
    if w:
        cands.append(Path(w))
    for c in cands:
        if c and c.exists():
            return c
    return None


def get_inno() -> Path:
    iscc = find_iscc()
    if iscc:
        return iscc
    say("  Inno Setup не найден — скачиваю и ставлю в tools\\InnoSetup (только для этой сборки)")
    url = INNO_FALLBACK
    try:
        with urllib.request.urlopen(urllib.request.Request(INNO_PAGE, headers={"User-Agent": "Mozilla/5.0"}),
                                    timeout=60) as r:
            m = re.search(r'href="(https://[^"]+/innosetup-[\d.]+-x64\.exe)"', r.read().decode("utf-8", "replace"))
            if m:
                url = m.group(1)
    except Exception as exc:  # noqa: BLE001
        say(f"  (страница загрузок недоступна: {exc}; беру {url})")
    data = download(url, url.rsplit("/", 1)[-1])
    TOOLS.mkdir(exist_ok=True)
    setup = TOOLS / url.rsplit("/", 1)[-1]
    setup.write_bytes(data)
    target = TOOLS / "InnoSetup"
    run([setup, "/VERYSILENT", "/SUPPRESSMSGBOXES", "/NORESTART", "/SP-", "/CURRENTUSER", "/NOICONS",
         f"/DIR={target}"])
    setup.unlink(missing_ok=True)
    iscc = target / "ISCC.exe"
    if not iscc.exists():
        raise BuildError("Inno Setup не установился. Поставьте его вручную: https://jrsoftware.org/isdl.php")
    return iscc


def installer(app_dir: Path, version: str) -> Path:
    iscc = get_inno()
    RELEASE.mkdir(exist_ok=True)
    run([iscc, "/Q", f"/DAppVersion={version}", f"/DSourceDir={app_dir}", f"/DOutputDir={RELEASE}",
         f"/DRootDir={ROOT}", ISS])
    out = RELEASE / f"RadioFill_DL_{version}_setup.exe"
    if not out.exists():
        raise BuildError(f"Inno Setup не создал {out.name}")
    return out


# ---------------------------------------------------------------- main
def dir_size(p: Path) -> int:
    return sum(f.stat().st_size for f in p.rglob("*") if f.is_file())


def main() -> int:
    args = sys.argv[1:]
    if sys.platform != "win32":
        say("Сборка установщика возможна только в Windows.")
        return 1
    explicit = args[args.index("--python") + 1] if "--python" in args and args.index("--python") + 1 < len(args) else None
    t0 = time.monotonic()
    version = app_version()
    total = 6
    say(f"Сборка {APP_NAME} {version}")
    try:
        step(1, total, "Python для сборки")
        py = find_python(explicit)
        info = _py_info(py)
        say(f"  {py}  (Python {info[0]}.{info[1]}, {info[2]} бит)")

        step(2, total, "Библиотеки (build\\venv)")
        BUILD.mkdir(exist_ok=True)
        vpy = prepare_venv(py, "--clean" in args)

        step(3, total, "libmpv, Deno, FFmpeg (vendor\\)")
        run([vpy, ROOT / "scripts" / "fetch_vendor.py"] + (["--force"] if "--fresh-vendor" in args else []), cwd=ROOT)

        step(4, total, "Программа (PyInstaller) — 3–10 минут")
        app_dir = pyinstaller(vpy, version)
        say(f"  Готово: {app_dir}  ({dir_size(app_dir) / 1e6:.0f} МБ)")

        step(5, total, "Самопроверка собранной программы")
        if "--no-test" in args:
            say("  пропущена (--no-test)")
        else:
            self_test(app_dir)

        step(6, total, "Установщик и портативный ZIP")
        results = []
        if "--no-zip" not in args:
            results.append(portable_zip(app_dir, version))
        if "--no-installer" not in args:
            results.append(installer(app_dir, version))
    except BuildError as exc:
        say()
        say(f"СБОРКА НЕ УДАЛАСЬ: {exc}")
        return 1
    say()
    say(f"Готово за {(time.monotonic() - t0) / 60:.1f} мин. Файлы для друзей — в папке release\\:")
    for r in results:
        say(f"  {r.name}  ({r.stat().st_size / 1e6:.0f} МБ)")
    if os.environ.get("RADIOFILL_NO_EXPLORER") != "1" and results:
        subprocess.Popen(["explorer", str(RELEASE)])
    return 0


if __name__ == "__main__":
    sys.exit(main())
