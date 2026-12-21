"""Имена и папки записей, сохранение песни (теги, обложка, дубликаты, неполные), шаблоны."""

from __future__ import annotations

import logging
import os
import re
import shutil
from datetime import datetime
from pathlib import Path
from typing import Any, Callable, Dict, Optional

from .tags import build_id3
from ..i18n import tr

log = logging.getLogger(__name__)

DEFAULT_SONG_TEMPLATE = "{artist} - {title}"
DEFAULT_FULL_TEMPLATE = "{station} {date} {time}"
_RESERVED = {"CON", "PRN", "AUX", "NUL", *(f"COM{i}" for i in range(1, 10)), *(f"LPT{i}" for i in range(1, 10))}
TAGGABLE = ("mp3", "aac")


def default_base_dir() -> str:
    """Музыка\\RadioFill DL\\Записи."""
    music = ""
    try:
        from PySide6.QtCore import QStandardPaths

        music = QStandardPaths.writableLocation(QStandardPaths.StandardLocation.MusicLocation)
    except Exception:  # noqa: BLE001
        pass
    if not music:
        music = str(Path.home() / ("Music" if os.name == "nt" else "Music"))
    return str(Path(music) / "RadioFill DL" / tr("Записи"))


def sanitize(name: str, max_len: int = 120) -> str:
    """Имя файла, допустимое в Windows."""
    s = re.sub(r'[<>:"/\\|?*\x00-\x1f]', " ", str(name or ""))
    s = re.sub(r"\s+", " ", s).strip().rstrip(". ")
    if not s:
        s = tr("Без названия")
    if s.split(".")[0].upper() in _RESERVED:
        s = "_" + s
    if len(s) > max_len:
        s = s[:max_len].rstrip(". ")
    return s


def render(template: str, values: Dict[str, str]) -> str:
    def rep(m: "re.Match[str]") -> str:
        return str(values.get(m.group(1), m.group(0)))

    out = re.sub(r"\{(\w+)\}", rep, template or "")
    out = re.sub(r"\s*-\s*$", "", re.sub(r"^\s*-\s*", "", out.strip()))
    return out


def values_for(station: str, when: float, artist: str = "", title: str = "") -> Dict[str, str]:
    d = datetime.fromtimestamp(when)
    return {"artist": artist or tr("Неизвестный исполнитель"), "title": title or tr("Без названия"), "station": station,
            "date": d.strftime("%Y-%m-%d"), "time": d.strftime("%H-%M"), "year": d.strftime("%Y")}


def folder_for(base_dir: str, station: str, when: float) -> Path:
    """<база>\\<Станция>\\<Дата>\\ (ТЗ §5.1)."""
    return Path(base_dir) / sanitize(station or tr("Радио")) / datetime.fromtimestamp(when).strftime("%Y-%m-%d")


def unique_path(p: Path) -> Path:
    if not p.exists():
        return p
    for i in range(2, 1000):
        q = p.with_name(f"{p.stem} ({i}){p.suffix}")
        if not q.exists():
            return q
    return p.with_name(f"{p.stem} ({int(datetime.now().timestamp())}){p.suffix}")


def song_tags(artist: str, title: str, station: str, when: float, url: str = "", incomplete: bool = False) -> Dict[str, str]:
    d = datetime.fromtimestamp(when)
    comment = tr("Записано с «{station}» {v3} · RadioFill DL").format(station=station, v3=d.strftime('%d.%m.%Y %H:%M'))
    if incomplete:
        comment += tr(" · неполная")
    return {"artist": artist, "title": title, "album": station, "station": station, "year": d.strftime("%Y"),
            "date": d.strftime("%d%m"), "comment": comment, "url": url, "genre": "Radio"}


def full_tags(station: str, when: float, url: str = "") -> Dict[str, str]:
    d = datetime.fromtimestamp(when)
    return {"artist": station, "title": f"{station} — {d.strftime('%d.%m.%Y %H:%M')}", "album": tr("Запись эфира"),
            "station": station, "year": d.strftime("%Y"), "date": d.strftime("%d%m"), "url": url,
            "comment": tr("Запись эфира · RadioFill DL"), "genre": "Radio"}


def write_with_tags(src: str, dst: Path, fmt: str, tags: Dict[str, str], cover: Optional[bytes]) -> None:
    """dst = ID3 + аудио из src (для mp3/aac) или просто перенос файла. src удаляется."""
    dst.parent.mkdir(parents=True, exist_ok=True)
    if fmt in TAGGABLE:
        with open(dst, "wb") as out, open(src, "rb") as inp:
            out.write(build_id3(tags, cover))
            shutil.copyfileobj(inp, out, 1024 * 1024)
        try:
            os.remove(src)
        except OSError:
            pass
    else:
        shutil.move(src, dst)


def fetch_cover(catalog, artist: str, title: str, http_get: Optional[Callable[[str], bytes]] = None) -> Dict[str, Any]:
    """Найти песню на YouTube Music → {track, cover(bytes), thumb(url)}. Ошибки не фатальны."""
    out: Dict[str, Any] = {"track": None, "cover": None, "thumb": ""}
    if catalog is None or not title:
        return out
    try:
        from ..youtube import match

        t = match.find(catalog, artist, title)
    except Exception as exc:  # noqa: BLE001
        log.info("Обложка «%s — %s»: %s", artist, title, exc)
        return out
    if not t:
        return out
    out["track"] = t
    url = t.get("cover") or t.get("thumb") or ""
    out["thumb"] = t.get("thumb") or url
    if url:
        url = re.sub(r"=w\d+-h\d+[^/]*$", "=w600-h600-l90-rj", url)
        try:
            if http_get is None:
                import requests

                r = requests.get(url, timeout=12)
                r.raise_for_status()
                data = r.content
            else:
                data = http_get(url)
            if data[:3] == b"\xff\xd8\xff" or data[:8] == b"\x89PNG\r\n\x1a\n":
                out["cover"] = data
        except Exception as exc:  # noqa: BLE001
            log.info("Обложка не скачалась: %s", exc)
    return out


def disk_free_mb(path: str) -> float:
    p = Path(path)
    while not p.exists() and p.parent != p:
        p = p.parent
    try:
        return shutil.disk_usage(str(p)).free / (1024 * 1024)
    except OSError:
        return 1e9
