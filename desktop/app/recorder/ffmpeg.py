"""FFmpeg по требованию: поиск, загрузка (один файл ~30 МБ) и конвертация записей в MP3 320 / FLAC / Opus."""

from __future__ import annotations

import gzip
import logging
import os
import shutil
import subprocess
from pathlib import Path
from typing import Callable, Dict, Optional

from ..paths import deps_dir, vendor_dir
from ..i18n import tr

log = logging.getLogger(__name__)

# Статические сборки FFmpeg одним файлом (github.com/eugeneware/ffmpeg-static) — mp3lame, opus, flac внутри
URLS = {
    "nt": "https://github.com/eugeneware/ffmpeg-static/releases/latest/download/ffmpeg-win32-x64.gz",
    "posix": "https://github.com/eugeneware/ffmpeg-static/releases/latest/download/ffmpeg-linux-x64.gz",
}
FORMATS = {
    "mp3": ("mp3", ["-c:a", "libmp3lame", "-b:a", "320k"]),
    "flac": ("flac", ["-c:a", "flac", "-compression_level", "5"]),
    "opus": ("opus", ["-c:a", "libopus", "-b:a", "160k"]),
}


def _exe_name() -> str:
    return "ffmpeg.exe" if os.name == "nt" else "ffmpeg"


def find() -> Optional[str]:
    """deps\\ffmpeg (скачанный) → vendor (встроенный в установщик) → PATH."""
    for local in (deps_dir() / "ffmpeg" / _exe_name(), vendor_dir() / _exe_name()):
        if local.is_file():
            return str(local)
    return shutil.which("ffmpeg")


def _no_window() -> Dict:
    if os.name == "nt":
        return {"creationflags": 0x08000000}   # CREATE_NO_WINDOW
    return {}


def version(path: Optional[str] = None) -> str:
    path = path or find()
    if not path:
        return ""
    try:
        out = subprocess.run([path, "-hide_banner", "-version"], capture_output=True, text=True, timeout=10,
                             **_no_window()).stdout
        first = out.splitlines()[0] if out else ""
        parts = first.split()
        return parts[2] if len(parts) > 2 else first
    except Exception:  # noqa: BLE001
        return ""


def download(progress: Optional[Callable[[str], None]] = None) -> str:
    import requests

    url = URLS["nt" if os.name == "nt" else "posix"]
    target_dir = deps_dir() / "ffmpeg"
    target_dir.mkdir(parents=True, exist_ok=True)
    tmp = target_dir / (_exe_name() + ".download")
    with requests.get(url, stream=True, timeout=30) as r:
        r.raise_for_status()
        total = int(r.headers.get("content-length") or 0)
        got = 0
        with open(tmp, "wb") as f:
            for chunk in r.iter_content(1024 * 256):
                f.write(chunk)
                got += len(chunk)
                if progress and total:
                    progress(tr("Загрузка FFmpeg… {v1} %").format(v1=got * 100 // total))
    if progress:
        progress(tr("Распаковка FFmpeg…"))
    exe = target_dir / _exe_name()
    with gzip.open(tmp, "rb") as src, open(str(exe) + ".new", "wb") as dst:
        shutil.copyfileobj(src, dst, 1024 * 1024)
    os.replace(str(exe) + ".new", exe)
    tmp.unlink(missing_ok=True)
    if os.name != "nt":
        exe.chmod(0o755)
    v = version(str(exe))
    if not v:
        raise RuntimeError(tr("Скачанный FFmpeg не запускается"))
    log.info("FFmpeg установлен: %s", v)
    return v


def convert(src: str, fmt: str, tags: Dict[str, str], cover: Optional[bytes] = None,
            exe: Optional[str] = None) -> str:
    """Перекодировать src → файл рядом с другим расширением. Возвращает новый путь (src удаляется)."""
    exe = exe or find()
    if not exe:
        raise RuntimeError(tr("FFmpeg не установлен"))
    ext, codec = FORMATS[fmt]
    if Path(src).suffix.lower() == "." + ext:
        return src           # уже в этом формате — перекодирование только ухудшит качество
    dst = Path(src).with_suffix("." + ext)
    cover_path = None
    args = [exe, "-hide_banner", "-loglevel", "error", "-y", "-i", src]
    if cover and fmt in ("mp3", "flac"):
        cover_path = str(dst) + ".cover.jpg"
        Path(cover_path).write_bytes(cover)
        args += ["-i", cover_path, "-map", "0:a", "-map", "1:0", "-c:v", "mjpeg", "-disposition:v", "attached_pic",
                 "-metadata:s:v", "comment=Cover (front)"]
    else:
        args += ["-map", "0:a"]
    args += codec
    if fmt == "mp3":
        args += ["-id3v2_version", "3"]
    for k, v in (("title", tags.get("title")), ("artist", tags.get("artist")), ("album", tags.get("album")),
                 ("date", tags.get("year")), ("comment", tags.get("comment")), ("genre", tags.get("genre"))):
        if v:
            args += ["-metadata", f"{k}={v}"]
    args.append(str(dst))
    try:
        res = subprocess.run(args, capture_output=True, text=True, timeout=3600, **_no_window())
    finally:
        if cover_path:
            Path(cover_path).unlink(missing_ok=True)
    if res.returncode != 0 or not dst.exists() or dst.stat().st_size == 0:
        dst.unlink(missing_ok=True)
        raise RuntimeError((res.stderr or tr("ошибка FFmpeg")).strip().splitlines()[-1][:200])
    os.remove(src)
    return str(dst)
