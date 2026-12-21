"""Клиент LRCLIB (https://lrclib.net) — открытая база синхронизированных текстов.

Правила из документации (lrclib.net/docs):
* обязателен User-Agent с названием, версией и ссылкой;
* лимиты ~45 запросов/мин (≈90 для опознанных клиентов); на 429 — ждать Retry-After (+ немного случайности);
* 404 TrackNotFound — текста нет; 400 при кривом запросе приходит обычным текстом — смотреть Content-Type;
* /api/get ищет точное совпадение (длительность ±2 с), /api/search — до 20 вариантов без пагинации.
"""

from __future__ import annotations

import logging
import random
import re
import threading
import time
from typing import Any, Dict, List, Optional

import requests

from app import VERSION
from ..i18n import tr

log = logging.getLogger(__name__)

BASE = "https://lrclib.net"
USER_AGENT = f"RadioFillDL v{VERSION} (personal Windows desktop player)"
MIN_INTERVAL = 0.35  # пауза между запросами


class LrclibError(Exception):
    pass


class LrclibClient:
    def __init__(self, timeout: float = 10.0, session: Optional[requests.Session] = None) -> None:
        self.timeout = timeout
        self.session = session or requests.Session()
        self.session.headers.update({"User-Agent": USER_AGENT, "Accept": "application/json"})
        self._lock = threading.Lock()
        self._last = 0.0
        self._blocked_until = 0.0

    # ---------- HTTP ----------
    def _request(self, path: str, params: Optional[Dict[str, Any]] = None, retries: int = 2) -> Any:
        """GET → JSON или None (404). Исключение LrclibError при прочих ошибках."""
        for attempt in range(retries + 1):
            with self._lock:
                now = time.monotonic()
                wait = max(self._blocked_until - now, self._last + MIN_INTERVAL - now)
                if wait > 0:
                    if wait > 30:
                        raise LrclibError(tr("LRCLIB просит подождать (лимит запросов)"))
                    time.sleep(wait)
                self._last = time.monotonic()
            try:
                r = self.session.get(BASE + path, params=params, timeout=self.timeout)
            except requests.RequestException as exc:
                if attempt < retries:
                    time.sleep(0.8 * (attempt + 1))
                    continue
                raise LrclibError(tr("Нет связи с LRCLIB: {name__}").format(name__=exc.__class__.__name__)) from exc
            if r.status_code == 404:
                return None
            if r.status_code in (429, 503):
                ra = r.headers.get("Retry-After", "")
                try:
                    delay = float(ra)
                except ValueError:
                    delay = 2.0 * (attempt + 1)
                delay = min(delay, 60.0) + random.uniform(0.1, 0.7)
                with self._lock:
                    self._blocked_until = time.monotonic() + delay
                log.info("LRCLIB %s, ждём %.1f с", r.status_code, delay)
                if attempt < retries and delay <= 15:
                    continue
                raise LrclibError(tr("LRCLIB перегружен, попробуйте позже"))
            ctype = r.headers.get("Content-Type", "")
            if r.status_code >= 400:
                msg = r.text[:200] if "json" not in ctype else str(_safe_json(r))[:200]
                raise LrclibError(f"LRCLIB {r.status_code}: {msg}")
            if "json" not in ctype:
                raise LrclibError(tr("LRCLIB вернул не JSON ({v1})").format(v1=ctype or tr('без типа')))
            data = _safe_json(r)
            if data is None:
                raise LrclibError(tr("LRCLIB вернул повреждённый JSON"))
            return data
        return None

    # ---------- API ----------
    def get(self, track: str, artist: str, album: str = "", duration: float = 0.0) -> Optional[Dict[str, Any]]:
        params: Dict[str, Any] = {"track_name": track, "artist_name": artist}
        if album:
            params["album_name"] = album
        if duration and 1 <= duration <= 3600:
            params["duration"] = int(round(duration))
        data = self._request("/api/get", params)
        return data if isinstance(data, dict) else None

    def get_by_id(self, rec_id: int) -> Optional[Dict[str, Any]]:
        data = self._request(f"/api/get/{int(rec_id)}")
        return data if isinstance(data, dict) else None

    def search(self, track: str = "", artist: str = "", q: str = "") -> List[Dict[str, Any]]:
        params: Dict[str, Any] = {}
        if q:
            params["q"] = q
        else:
            if not track:
                return []
            params["track_name"] = track
            if artist:
                params["artist_name"] = artist
        data = self._request("/api/search", params)
        return [x for x in data if isinstance(x, dict)] if isinstance(data, list) else []


def _safe_json(r: requests.Response) -> Any:
    try:
        return r.json()
    except ValueError:
        return None


# ---------- подбор лучшего варианта ----------
_PAREN = re.compile(r"\s*[\(\[][^\)\]]*[\)\]]")
_FEAT = re.compile(r"\s+(feat\.?|ft\.?|featuring|при уч\.?)\s+.*$", re.IGNORECASE)


def norm(s: str) -> str:
    s = (s or "").lower().replace("ё", "е")
    s = _PAREN.sub("", s)
    s = _FEAT.sub("", s)
    s = re.sub(r"[^\w]+", " ", s, flags=re.UNICODE)
    return " ".join(s.split())


def clean_track(title: str) -> str:
    """«Song (Official Video) [4K]» → «Song»; «- Remastered 2011» убирается."""
    t = _PAREN.sub("", title or "")
    t = re.sub(r"\s+-\s+(remaster(ed)?|live|radio edit|mono|stereo)\b.*$", "", t, flags=re.IGNORECASE)
    t = _FEAT.sub("", t)
    return t.strip(" -–—") or (title or "").strip()


def _sim(a: str, b: str) -> float:
    if not a or not b:
        return 0.0
    if a == b:
        return 1.0
    if a in b or b in a:
        return 0.8
    sa, sb = set(a.split()), set(b.split())
    return len(sa & sb) / max(1, len(sa | sb))


def score(rec: Dict[str, Any], track: str, artist: str, duration: float = 0.0) -> float:
    """Оценка кандидата: название, исполнитель, длительность, наличие синхронизации."""
    if rec.get("instrumental"):
        base = 0.2
    else:
        base = 0.0
    s = 3.0 * _sim(norm(track), norm(rec.get("trackName") or rec.get("name") or ""))
    s += 2.0 * _sim(norm(artist), norm(rec.get("artistName") or "")) if artist else 0.0
    if duration and rec.get("duration"):
        diff = abs(float(rec["duration"]) - duration)
        s += 2.0 if diff <= 2 else 1.2 if diff <= 5 else 0.4 if diff <= 12 else -1.5
    if rec.get("syncedLyrics"):
        s += 1.0
    if rec.get("hasWordSync"):
        s += 0.4
    if not rec.get("syncedLyrics") and not rec.get("plainLyrics"):
        s -= 3.0
    return s - base


def best(cands: List[Dict[str, Any]], track: str, artist: str, duration: float = 0.0,
         min_score: float = 3.5) -> Optional[Dict[str, Any]]:
    if not cands:
        return None
    ranked = sorted(cands, key=lambda r: score(r, track, artist, duration), reverse=True)
    top = ranked[0]
    return top if score(top, track, artist, duration) >= min_score else None
