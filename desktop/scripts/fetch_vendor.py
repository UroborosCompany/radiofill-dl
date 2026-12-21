"""Скачать сторонние программы, которые кладутся внутрь установщика, в папку vendor\\:

* libmpv-2.dll — движок воспроизведения (shinchiro/mpv-winbuild-cmake);
* deno.exe     — нужен yt-dlp для расшифровки ссылок YouTube (denoland/deno);
* ffmpeg.exe   — перекодирование записей эфира в MP3 / FLAC / Opus (eugeneware/ffmpeg-static).

    python scripts/fetch_vendor.py           # скачать недостающее
    python scripts/fetch_vendor.py --force   # скачать всё заново (свежие версии)

Используется scripts/build.py. Только для Windows x64.
"""

from __future__ import annotations

import gzip
import io
import re
import shutil
import subprocess
import sys
import zipfile
from pathlib import Path

import requests

ROOT = Path(__file__).resolve().parents[1]
VENDOR = ROOT / "vendor"
sys.path.insert(0, str(ROOT))

DENO_URL = "https://github.com/denoland/deno/releases/latest/download/deno-x86_64-pc-windows-msvc.zip"
FFMPEG_URL = "https://github.com/eugeneware/ffmpeg-static/releases/latest/download/ffmpeg-win32-x64.gz"
DENO_MIN = (2, 3)


def _get(url: str, label: str) -> bytes:
    print(f"Скачиваю {label}…", flush=True)
    buf = io.BytesIO()
    with requests.get(url, stream=True, timeout=60, headers={"User-Agent": "RadioFill-DL-build"}) as r:
        r.raise_for_status()
        total = int(r.headers.get("content-length") or 0)
        done, shown = 0, -1
        for chunk in r.iter_content(1 << 20):
            buf.write(chunk)
            done += len(chunk)
            pct = done * 100 // total if total else -1
            if pct >= 0 and pct // 10 != shown:
                shown = pct // 10
                print(f"  {pct:3d} %  ({done / 1e6:.0f} из {total / 1e6:.0f} МБ)", flush=True)
    return buf.getvalue()


def _version(exe: Path, *args: str) -> str:
    try:
        out = subprocess.run([str(exe), *args], capture_output=True, text=True, timeout=60).stdout
    except (OSError, subprocess.SubprocessError):
        return ""
    m = re.search(r"(\d+\.\d+(?:\.\d+)?)", out or "")
    return m.group(1) if m else ""


def libmpv(force: bool) -> None:
    from scripts import get_libmpv

    if force and "--force" not in sys.argv:
        sys.argv.append("--force")
    if get_libmpv.main() != 0 or not (VENDOR / get_libmpv.DLL).exists():
        raise SystemExit("Не удалось получить libmpv-2.dll (см. сообщения выше)")


def deno(force: bool) -> None:
    exe = VENDOR / "deno.exe"
    if exe.exists() and not force:
        print(f"deno.exe уже есть ({_version(exe, '--version') or '?'})")
        return
    data = _get(DENO_URL, "Deno (~45 МБ)")
    with zipfile.ZipFile(io.BytesIO(data)) as z:
        name = next(n for n in z.namelist() if n.split("/")[-1] == "deno.exe")
        exe.write_bytes(z.read(name))
    ver = _version(exe, "--version")
    if not ver or tuple(int(x) for x in ver.split(".")[:2]) < DENO_MIN:
        raise SystemExit(f"deno.exe не запускается или слишком старый ({ver or 'нет версии'})")
    print(f"Готово: deno {ver}")


def ffmpeg(force: bool) -> None:
    exe = VENDOR / "ffmpeg.exe"
    if exe.exists() and not force:
        print(f"ffmpeg.exe уже есть ({_version(exe, '-version') or '?'})")
        return
    data = _get(FFMPEG_URL, "FFmpeg (~30 МБ)")
    exe.write_bytes(gzip.decompress(data))
    ver = _version(exe, "-version")
    if not ver:
        raise SystemExit("ffmpeg.exe не запускается")
    print(f"Готово: ffmpeg {ver}")


def main() -> int:
    if sys.platform != "win32":
        print("fetch_vendor.py скачивает программы для Windows — запускайте его в Windows.")
        return 1
    force = "--force" in sys.argv
    VENDOR.mkdir(exist_ok=True)
    libmpv(force)
    deno(force)
    ffmpeg(force)
    shutil.rmtree(VENDOR / "__pycache__", ignore_errors=True)
    return 0


if __name__ == "__main__":
    sys.exit(main())
