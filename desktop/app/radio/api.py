"""Клиент API radio-browser.info.

Документация: https://api.radio-browser.info/
* Список зеркал берётся с all.api.radio-browser.info, при сбое — запасной список.
* Обязателен понятный User-Agent.
* При запуске станции регистрируем «клик» (/json/url/<uuid>): так просит проект.
"""

from __future__ import annotations

import logging
import random
import threading
from typing import Any, Dict, List, Optional

import requests

from .. import USER_AGENT
from ..i18n import tr

log = logging.getLogger(__name__)

FALLBACK_SERVERS = [
    "de1.api.radio-browser.info",
    "de2.api.radio-browser.info",
    "fi1.api.radio-browser.info",
    "nl1.api.radio-browser.info",
    "at1.api.radio-browser.info",
]

# Подборки → порядок сортировки API
KIND_ORDER = {
    "top": ("votes", True),
    "trending": ("clicktrend", True),
    "listening": ("clicktimestamp", True),
    "new": ("changetimestamp", True),
    "random": ("random", False),
    "popular": ("clickcount", True),
    "bitrate": ("bitrate", True),
    "name": ("name", False),
}


class RadioBrowserError(Exception):
    pass


def normalize_station(raw: Dict[str, Any]) -> Dict[str, Any]:
    """Привести станцию из API к компактному виду, удобному для интерфейса и базы."""
    tags = [t.strip() for t in (raw.get("tags") or "").split(",") if t.strip()]
    codec = (raw.get("codec") or "").strip()
    if codec.upper() == "UNKNOWN":
        codec = ""
    try:
        bitrate = int(raw.get("bitrate") or 0)
    except (TypeError, ValueError):
        bitrate = 0
    return {
        "uuid": raw.get("stationuuid") or "",
        "name": (raw.get("name") or "").strip() or tr("Без названия"),
        "url": (raw.get("url_resolved") or raw.get("url") or "").strip(),
        "homepage": (raw.get("homepage") or "").strip(),
        "favicon": (raw.get("favicon") or "").strip(),
        "tags": tags[:8],
        "country": (raw.get("country") or "").strip(),
        "countrycode": (raw.get("countrycode") or "").strip().upper(),
        "language": (raw.get("language") or "").strip(),
        "codec": codec,
        "bitrate": bitrate,
        "votes": int(raw.get("votes") or 0),
        "clicks": int(raw.get("clickcount") or 0),
        "hls": bool(raw.get("hls")),
    }


class RadioBrowser:
    def __init__(self, timeout: float = 12.0, user_agent: str = USER_AGENT) -> None:
        self.timeout = timeout
        self.session = requests.Session()
        self.session.headers.update({"User-Agent": user_agent, "Accept": "application/json"})
        self._servers: Optional[List[str]] = None
        self._current: Optional[str] = None
        self._lock = threading.Lock()

    # ---------- зеркала ----------
    def _discover(self) -> List[str]:
        servers: List[str] = []
        try:
            r = self.session.get("https://all.api.radio-browser.info/json/servers", timeout=8)
            r.raise_for_status()
            servers = sorted({s["name"] for s in r.json() if s.get("name")})
        except Exception as exc:  # noqa: BLE001
            log.warning("Не удалось получить список зеркал radio-browser: %s", exc)
        random.shuffle(servers)
        for fb in FALLBACK_SERVERS:
            if fb not in servers:
                servers.append(fb)
        return servers

    def servers(self) -> List[str]:
        with self._lock:
            if self._servers is None:
                self._servers = self._discover()
            ordered = list(self._servers)
            if self._current in ordered:
                ordered.remove(self._current)
                ordered.insert(0, self._current)
            return ordered

    def _get(self, path: str, params: Optional[Dict[str, Any]] = None) -> Any:
        last_exc: Optional[Exception] = None
        for host in self.servers()[:4]:
            try:
                r = self.session.get(f"https://{host}{path}", params=params, timeout=self.timeout)
                r.raise_for_status()
                self._current = host
                return r.json()
            except (requests.RequestException, ValueError) as exc:
                log.info("Зеркало %s недоступно (%s), пробую следующее", host, exc)
                last_exc = exc
        raise RadioBrowserError(tr("Сервис radio-browser недоступен: {last_exc}").format(last_exc=last_exc))

    # ---------- станции ----------
    def search(
        self,
        name: str = "",
        tag: str = "",
        countrycode: str = "",
        language: str = "",
        codec: str = "",
        bitrate_min: int = 0,
        order: str = "votes",
        reverse: bool = True,
        offset: int = 0,
        limit: int = 60,
        tag_exact: bool = False,
    ) -> List[Dict[str, Any]]:
        params: Dict[str, Any] = {
            "hidebroken": "true",
            "order": order,
            "reverse": "true" if reverse else "false",
            "offset": int(offset),
            "limit": int(limit),
        }
        if name:
            params["name"] = name
        if tag:
            params["tag"] = tag
            if tag_exact:
                params["tagExact"] = "true"
        if countrycode:
            params["countrycode"] = countrycode
        if language:
            params["language"] = language
            params["languageExact"] = "true"
        if codec:
            params["codec"] = codec
        if bitrate_min:
            params["bitrateMin"] = int(bitrate_min)
        data = self._get("/json/stations/search", params)
        return [normalize_station(s) for s in data if s.get("stationuuid")]

    def browse(self, kind: str = "top", offset: int = 0, limit: int = 60, **filters: Any) -> List[Dict[str, Any]]:
        order, reverse = KIND_ORDER.get(kind or "top", KIND_ORDER["top"])
        return self.search(order=order, reverse=reverse, offset=offset, limit=limit, **filters)

    def by_uuid(self, uuids: List[str]) -> List[Dict[str, Any]]:
        if not uuids:
            return []
        data = self._get("/json/stations/byuuid", {"uuids": ",".join(uuids)})
        return [normalize_station(s) for s in data]

    # ---------- справочники для фильтров ----------
    def countries(self) -> List[Dict[str, Any]]:
        data = self._get("/json/countries", {"order": "stationcount", "reverse": "true", "hidebroken": "true"})
        out = [
            {"value": (c.get("iso_3166_1") or "").upper(), "label": c.get("name") or "", "count": int(c.get("stationcount") or 0)}
            for c in data
        ]
        return [c for c in out if c["value"] and c["label"] and c["count"] > 0]

    def tags(self, limit: int = 300) -> List[Dict[str, Any]]:
        data = self._get("/json/tags", {"order": "stationcount", "reverse": "true", "hidebroken": "true", "limit": limit})
        return [
            {"value": t["name"], "label": t["name"], "count": int(t.get("stationcount") or 0)}
            for t in data
            if t.get("name") and int(t.get("stationcount") or 0) >= 10 and len(t["name"]) <= 30
        ]

    def languages(self, limit: int = 120) -> List[Dict[str, Any]]:
        data = self._get("/json/languages", {"order": "stationcount", "reverse": "true", "hidebroken": "true", "limit": limit})
        return [
            {"value": l["name"], "label": l["name"], "count": int(l.get("stationcount") or 0)}
            for l in data
            if l.get("name") and int(l.get("stationcount") or 0) >= 5
        ]

    def codecs(self) -> List[Dict[str, Any]]:
        data = self._get("/json/codecs", {"order": "stationcount", "reverse": "true", "hidebroken": "true"})
        return [
            {"value": c["name"], "label": c["name"], "count": int(c.get("stationcount") or 0)}
            for c in data
            if c.get("name") and c["name"].upper() != "UNKNOWN" and int(c.get("stationcount") or 0) >= 20
        ]

    # ---------- действия ----------
    def click(self, uuid: str) -> Dict[str, Any]:
        """Сообщить проекту о запуске станции (нужно для статистики популярности)."""
        return self._get(f"/json/url/{uuid}")

    def vote(self, uuid: str) -> Dict[str, Any]:
        """Проголосовать (не чаще раза в 10 минут с одного IP для станции)."""
        return self._get(f"/json/vote/{uuid}")
