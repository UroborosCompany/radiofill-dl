"""Получение прямой ссылки на звуковую дорожку YouTube через yt-dlp.

* Видео не загружается — только лучший аудиопоток (обычно Opus ~130 кбит/с, itag 251).
* Ссылки googlevideo живут несколько часов → храним их в кэше до истечения срока (с запасом 20 мин).
* Следующий трек в очереди «прогревается» заранее (prefetch), чтобы переход был мгновенным.
* YouTube (2026) открывает поток не сразу, а через несколько секунд — столько, сколько шла бы реклама
  перед видео. yt-dlp сообщает этот момент (available_at); раньше него сервер отвечает 403.
  Поэтому возвращаем availableAt, и плеер запускает поток не раньше этого времени.
* Ошибки yt-dlp переводятся в понятные сообщения.
"""

from __future__ import annotations

import logging
import re
import threading
import time
from typing import Any, Dict, Optional
from urllib.parse import parse_qs, urlparse

from ..paths import cache_dir
from . import deps
from ..i18n import tr

log = logging.getLogger(__name__)

QUALITY_FORMATS = {
    "best": "bestaudio[acodec=opus]/bestaudio[ext=m4a]/bestaudio/best",
    "saver": "bestaudio[abr<=80]/worstaudio[abr>=40]/worstaudio/bestaudio",
}
SAFETY_MARGIN = 20 * 60  # не использовать ссылку, если до её истечения меньше 20 минут


class ResolveError(RuntimeError):
    def __init__(self, message: str, *, update_hint: bool = False, permanent: bool = False) -> None:
        super().__init__(message)
        self.update_hint = update_hint
        self.permanent = permanent  # повтор бесполезен (видео удалено, приватное…)


def friendly_error(text: str) -> ResolveError:
    t = (text or "").lower()
    if "private video" in t:
        return ResolveError(tr("Это видео скрыто владельцем."), permanent=True)
    if "requested format is not available" in t or "no video formats" in t or "signature" in t or "nsig" in t:
        return ResolveError(tr("YouTube изменил формат страницы. Нажмите «Обновить компоненты» в настройках."),
                            update_hint=True)
    if "country" in t or "geo-restrict" in t or "geo restrict" in t:
        return ResolveError(tr("Видео недоступно в вашей стране."), permanent=True)
    if re.search(r"(video|is) (is )?(unavailable|not available)|been removed|terminated", t):
        return ResolveError(tr("Видео недоступно (удалено или заблокировано)."), permanent=True)
    if "confirm your age" in t or "age-restricted" in t or "inappropriate" in t:
        return ResolveError(tr("Видео с возрастным ограничением — без входа в аккаунт недоступно."), permanent=True)
    if "not a bot" in t or "sign in to confirm" in t:
        return ResolveError(tr("YouTube просит подтвердить, что вы не робот. Попробуйте позже или обновите компоненты."),
                            update_hint=True)
    if "premiere" in t or "live event will begin" in t:
        return ResolveError(tr("Трансляция ещё не началась."), permanent=True)
    if "timed out" in t or "connection" in t or "network" in t or "getaddrinfo" in t or "urlopen" in t:
        return ResolveError(tr("Нет связи с YouTube. Проверьте интернет."))
    return ResolveError(tr("Не удалось получить звук с YouTube. Если ошибка повторяется — «Настройки → Обновить компоненты»."),
                        update_hint=True)


class _Logger:
    """Перенаправляет сообщения yt-dlp в журнал программы."""

    def debug(self, msg: str) -> None:
        if msg.startswith("[debug] "):
            log.debug("yt-dlp: %s", msg[8:])
        else:
            log.debug("yt-dlp: %s", msg)

    def info(self, msg: str) -> None:
        log.debug("yt-dlp: %s", msg)

    def warning(self, msg: str) -> None:
        log.info("yt-dlp: %s", msg)

    def error(self, msg: str) -> None:
        log.warning("yt-dlp: %s", msg)


def _expires(url: str, fallback: float) -> float:
    try:
        return float(parse_qs(urlparse(url).query).get("expire", [fallback])[0])
    except (TypeError, ValueError):
        return fallback


class Resolver:
    def __init__(self, quality: str = "best") -> None:
        self.quality = quality if quality in QUALITY_FORMATS else "best"
        self._cache: Dict[str, Dict[str, Any]] = {}
        self._lock = threading.Lock()
        self._inflight: Dict[str, threading.Event] = {}

    def set_quality(self, quality: str) -> None:
        q = quality if quality in QUALITY_FORMATS else "best"
        if q != self.quality:
            self.quality = q
            with self._lock:
                self._cache.clear()

    def invalidate(self, video_id: str) -> None:
        with self._lock:
            self._cache.pop(video_id, None)

    def cached(self, video_id: str) -> Optional[Dict[str, Any]]:
        with self._lock:
            info = self._cache.get(video_id)
        if info and info["expires"] - time.time() > SAFETY_MARGIN:
            return info
        return None

    def _options(self) -> Dict[str, Any]:
        opts: Dict[str, Any] = {
            "format": QUALITY_FORMATS[self.quality],
            "quiet": True,
            "no_warnings": False,
            "noplaylist": True,
            "skip_download": True,
            "logger": _Logger(),
            "socket_timeout": 15,
            "retries": 2,
            "cachedir": str(cache_dir() / "yt-dlp"),
            "noprogress": True,
        }
        deno = deps.find_deno()
        if deno:
            opts["js_runtimes"] = {"deno": {"path": str(deno)}}
        return opts

    def resolve(self, video_id: str) -> Dict[str, Any]:
        """Блокирующий вызов (1–3 с): прямая ссылка на звук и сведения о треке."""
        hit = self.cached(video_id)
        if hit:
            return hit
        # если этот же трек уже получается в другом потоке (prefetch) — дождёмся его
        with self._lock:
            ev = self._inflight.get(video_id)
            owner = ev is None
            if owner:
                ev = self._inflight[video_id] = threading.Event()
        if not owner:
            ev.wait(30)
            hit = self.cached(video_id)
            if hit:
                return hit
        try:
            return self._extract(video_id)
        finally:
            if owner:
                with self._lock:
                    self._inflight.pop(video_id, None)
                ev.set()

    def download_audio(self, video_id: str, dst_dir, progress=None, cancelled=lambda: False) -> str:
        """Скачать звук трека во временный файл (для «За голосом»). Берётся самая лёгкая дорожка:
        для анализа голоса качества 50 кбит/с хватает. Качает сам yt-dlp — со всеми нужными заголовками
        и кусками. Блокирующий вызов. → путь к файлу."""
        deps.activate()
        try:
            import yt_dlp  # noqa: WPS433
        except ImportError as exc:
            raise ResolveError(tr("Не установлен компонент yt-dlp."), update_hint=True) from exc
        from pathlib import Path

        dst = Path(dst_dir)
        dst.mkdir(parents=True, exist_ok=True)

        def hook(d):
            if cancelled():
                raise InterruptedError
            if progress and d.get("status") == "downloading":
                total = d.get("total_bytes") or d.get("total_bytes_estimate") or 0
                if total:
                    progress(min(1.0, float(d.get("downloaded_bytes") or 0) / total))

        opts = self._options()
        opts.update({
            "format": "worstaudio[acodec=opus]/worstaudio/bestaudio/best",
            "outtmpl": str(dst / f"{video_id}.%(ext)s"),
            "progress_hooks": [hook],
            "overwrites": True,
            "continuedl": False,
            "nopart": False,
            "max_filesize": 120 * 1024 * 1024,
            "skip_download": False,
        })
        try:
            with yt_dlp.YoutubeDL(opts) as ydl:
                info = ydl.extract_info(f"https://www.youtube.com/watch?v={video_id}", download=True)
                if info.get("is_live"):
                    raise ResolveError(tr("Прямой эфир не анализируется."))
                path = info.get("requested_downloads", [{}])[0].get("filepath") or ydl.prepare_filename(info)
        except InterruptedError:
            raise
        except ResolveError:
            raise
        except Exception as exc:  # noqa: BLE001
            if isinstance(exc.__context__, InterruptedError) or "InterruptedError" in str(exc):
                raise InterruptedError from exc
            log.warning("yt-dlp (скачивание) %s: %s", video_id, exc)
            raise friendly_error(str(exc)) from exc
        return str(path)

    def _extract(self, video_id: str) -> Dict[str, Any]:
        deps.activate()
        try:
            import yt_dlp  # noqa: WPS433 — тяжёлый импорт только при первом использовании
        except ImportError as exc:
            raise ResolveError(tr("Не установлен компонент yt-dlp. Нажмите «Настройки → Обновить компоненты»."),
                               update_hint=True) from exc
        url = f"https://www.youtube.com/watch?v={video_id}"
        t0 = time.time()
        try:
            with yt_dlp.YoutubeDL(self._options()) as ydl:
                info = ydl.extract_info(url, download=False)
        except Exception as exc:  # noqa: BLE001 — DownloadError, ExtractorError и пр.
            log.warning("yt-dlp %s: %s", video_id, exc)
            raise friendly_error(str(exc)) from exc
        if not info or not info.get("url"):
            raise ResolveError(tr("YouTube не отдал звуковую дорожку."), update_hint=True)
        if info.get("is_live"):
            log.info("%s — прямая трансляция", video_id)
        stream = info["url"]
        headers = info.get("http_headers") or {}
        res = {
            "videoId": video_id,
            "url": stream,
            "userAgent": headers.get("User-Agent", ""),
            "expires": _expires(stream, time.time() + 5 * 3600),
            "duration": float(info.get("duration") or 0),
            "codec": str(info.get("acodec") or ""),
            "abr": float(info.get("abr") or 0),
            "title": info.get("track") or info.get("title") or "",
            "artist": info.get("artist") or info.get("uploader") or info.get("channel") or "",
            "album": info.get("album") or "",
            "thumb": info.get("thumbnail") or "",
            "isLive": bool(info.get("is_live")),
            "availableAt": float(info.get("available_at") or 0),
        }
        with self._lock:
            self._cache[video_id] = res
            if len(self._cache) > 60:  # не копим бесконечно
                for k in sorted(self._cache, key=lambda k: self._cache[k]["expires"])[:20]:
                    self._cache.pop(k, None)
        log.info("Звук %s получен за %.1f с (%s, %.0f кбит/с)", video_id, time.time() - t0, res["codec"], res["abr"])
        return res
