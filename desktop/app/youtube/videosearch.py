"""Поиск по обычному YouTube (вкладка «Видео YouTube»): каверы, концерты, прямые эфиры, редкие загрузки —
всё, чего нет в каталоге YouTube Music.

Используется yt-dlp в «плоском» режиме (``ytsearchN:`` + ``extract_flat``): страница поиска разбирается
за ~1 с, без расшифровки ссылок на сами видео. Звук получает Resolver уже при воспроизведении.
"""

from __future__ import annotations

import logging
import re
import threading
from typing import Any, Dict, List, Optional

from ..paths import cache_dir
from . import deps
from .catalog import CatalogError, fmt_duration
from ..i18n import plural, tr

log = logging.getLogger(__name__)

_VIDEO_ID = re.compile(r"^[\w-]{11}$")


def fmt_count(n: Optional[float]) -> str:
    """12 345 678 → «12 млн», 45 600 → «45 тыс.», 950 → «950»."""
    if n is None:
        return ""
    n = float(n)
    if n >= 1e9:
        s, unit = n / 1e9, tr(" млрд")
    elif n >= 1e6:
        s, unit = n / 1e6, tr(" млн")
    elif n >= 1e3:
        s, unit = n / 1e3, tr(" тыс.")
    else:
        return str(int(n))
    txt = f"{s:.1f}" if s < 10 else f"{s:.0f}"
    return txt.replace(".0", "").replace(".", ",") + unit


def _views_text(n: Optional[float]) -> str:
    if n is None:
        return ""
    if n < 1000:
        k = int(n)
        return plural(k, ("просмотр", "просмотра", "просмотров"))
    return fmt_count(n) + tr(" просмотров")


def norm_video(e: Dict[str, Any]) -> Optional[Dict[str, Any]]:
    """Запись плоского поиска yt-dlp → словарь трека (как у catalog.norm_track) + сведения о видео."""
    if not isinstance(e, dict):
        return None
    vid = e.get("id") or ""
    if not _VIDEO_ID.match(vid) or e.get("ie_key") not in (None, "Youtube"):
        return None  # каналы и плейлисты в выдаче пропускаем
    url = e.get("url") or ""
    live = e.get("live_status") in ("is_live", "is_upcoming")
    if e.get("live_status") == "is_upcoming":
        return None  # премьера/эфир ещё не начался — играть нечего
    dur = int(e.get("duration") or 0)
    channel = e.get("channel") or e.get("uploader") or ""
    big = ""
    for t in e.get("thumbnails") or []:
        if t.get("url") and (t.get("width") or 0) >= 600:
            big = t["url"]
    if live:
        info = tr("{v0} смотрят").format(v0=fmt_count(e.get('concurrent_view_count'))) if e.get("concurrent_view_count") else tr("Прямой эфир")
    else:
        info = _views_text(e.get("view_count"))
    return {
        "kind": "track",
        "videoId": vid,
        "title": e.get("title") or "",
        "artist": channel,
        "artistId": "",              # канал YouTube не страница исполнителя YouTube Music
        "channelId": e.get("channel_id") or "",
        "album": "",
        "albumId": "",
        "duration": "LIVE" if live else (fmt_duration(dur) if dur else ""),
        "durationSec": 0 if live else dur,
        "thumb": f"https://i.ytimg.com/vi/{vid}/mqdefault.jpg",
        "cover": big or f"https://i.ytimg.com/vi/{vid}/hqdefault.jpg",
        "isVideo": True,
        "isLive": live,
        "isShort": "/shorts/" in url,
        "explicit": False,
        "info": info,
        "source": "youtube",
    }


class VideoSearch:
    """Поиск видео на youtube.com. Потокобезопасен (на каждый вызов — свой YoutubeDL)."""

    def __init__(self) -> None:
        self._lock = threading.Lock()

    def search(self, query: str, limit: int = 30) -> List[Dict[str, Any]]:
        query = (query or "").strip()
        if not query:
            return []
        deps.activate()
        try:
            import yt_dlp  # noqa: WPS433
        except ImportError as exc:
            raise CatalogError(tr("Не установлен компонент yt-dlp. Откройте «Настройки → YouTube» и нажмите "
                               "«Обновить компоненты»."), missing=True) from exc
        opts = {
            "quiet": True,
            "no_warnings": True,
            "skip_download": True,
            "extract_flat": "in_playlist",
            "socket_timeout": 15,
            "retries": 2,
            "cachedir": str(cache_dir() / "yt-dlp"),
            "noprogress": True,
            "logger": _QuietLogger(),
        }
        try:
            with yt_dlp.YoutubeDL(opts) as ydl:
                info = ydl.extract_info(f"ytsearch{int(limit)}:{query}", download=False) or {}
        except Exception as exc:  # noqa: BLE001
            log.warning("Поиск видео YouTube «%s»: %s", query, exc)
            msg = str(exc)
            if any(s in msg for s in ("Max retries", "getaddrinfo", "Name or service", "timed out",
                                      "Connection", "Unable to download")):
                raise CatalogError(tr("Нет связи с YouTube. Проверьте интернет.")) from exc
            raise CatalogError(tr("YouTube не вернул результаты поиска. Попробуйте ещё раз или обновите компоненты "
                               "(«Настройки → YouTube»)."), update_hint=True) from exc
        out: List[Dict[str, Any]] = []
        seen = set()
        for e in info.get("entries") or []:
            n = norm_video(e)
            if n and n["videoId"] not in seen:
                seen.add(n["videoId"])
                out.append(n)
        return out


class _QuietLogger:
    def debug(self, msg: str) -> None:
        pass

    def info(self, msg: str) -> None:
        pass

    def warning(self, msg: str) -> None:
        log.debug("yt-dlp: %s", msg)

    def error(self, msg: str) -> None:
        log.debug("yt-dlp: %s", msg)
