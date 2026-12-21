"""Каталог YouTube Music через ytmusicapi: поиск, альбомы, исполнители, плейлисты, подборки.

Все функции блокирующие (сеть) — вызывать из фонового потока (utils.async_runner).
Результаты приводятся к простым словарям, понятным интерфейсу:

* трек:       kind="track", videoId, title, artist, artistId, album, albumId, duration, durationSec,
              thumb, cover, isVideo, explicit
* альбом:     kind="album", browseId, playlistId, title, subtitle, year, thumb, cover
* исполнитель kind="artist", browseId, title, subtitle, thumb, cover
* плейлист:   kind="playlist", browseId (= playlistId), title, subtitle, thumb, cover
"""

from __future__ import annotations

import logging
import re
import threading
import sys
from typing import Any, Dict, List, Optional
from urllib.parse import parse_qs, urlparse

from ..utils.c_locale import preserve_locale
from ..i18n import tr

log = logging.getLogger(__name__)

TRACK_KEYS = ["kind", "videoId", "title", "artist", "artistId", "album", "albumId", "duration",
              "durationSec", "thumb", "cover", "isVideo", "explicit"]

_ALBUM_TYPES = {"album": tr("Альбом"), "single": tr("Сингл"), "ep": "EP", "audiobook": tr("Аудиокнига")}


class CatalogError(RuntimeError):
    """Понятное пользователю сообщение. missing — не установлен компонент (ytmusicapi / yt-dlp),
    update_hint — вероятно, поможет «Обновить компоненты», auth — вход в аккаунт недействителен."""

    def __init__(self, message: str, *, missing: bool = False, update_hint: bool = False, auth: bool = False) -> None:
        super().__init__(message)
        self.missing = missing
        self.update_hint = (update_hint or missing) and not auth
        self.auth = auth


AUTH_TEXT = tr("Вход в YouTube Music больше не действует. Войдите в аккаунт снова в «Настройки → YouTube Music».")
NOT_SIGNED_TEXT = tr("Нужно войти в аккаунт YouTube Music («Настройки → YouTube Music»).")
AUTH_MARKERS = ("HTTP 401", "HTTP 403", "Unauthorized", "Please provide authentication", "sign in",
                "__Secure-3PAPISID", "requires authentication")


def is_auth_error(exc: BaseException) -> bool:
    text = str(exc)
    return any(m.lower() in text.lower() for m in AUTH_MARKERS)


MISSING_TEXT = (tr("Не установлен компонент поиска YouTube Music (ytmusicapi). Нажмите «Установить компоненты» "
                "или запустите setup.bat ещё раз.")) if not getattr(sys, "frozen", False) else \
    tr("Не загружается компонент поиска YouTube Music (ytmusicapi). Нажмите «Установить компоненты» "
       "или переустановите программу.")
NETWORK_MARKERS = ("Max retries", "NameResolution", "ConnectionError", "timed out", "Connection", "getaddrinfo")


# ---------------------------------------------------------------- вспомогательные
def fmt_duration(sec: float) -> str:
    sec = int(max(0, round(sec or 0)))
    h, rem = divmod(sec, 3600)
    m, s = divmod(rem, 60)
    return f"{h}:{m:02d}:{s:02d}" if h else f"{m}:{s:02d}"


def parse_duration(text: Any) -> int:
    """«3:45» / «1:02:03» → секунды."""
    if isinstance(text, (int, float)):
        return int(text)
    if not text or not isinstance(text, str):
        return 0
    try:
        parts = [int(p) for p in text.strip().split(":")]
    except ValueError:
        return 0
    total = 0
    for p in parts:
        total = total * 60 + p
    return total


_GOOGLE_SIZE = re.compile(r"=w\d+-h\d+[^/]*$")


def _resize(url: str, size: int) -> str:
    """Миниатюры googleusercontent можно запросить нужного размера, поменяв суффикс."""
    if not url:
        return ""
    if "googleusercontent.com" in url and _GOOGLE_SIZE.search(url):
        return _GOOGLE_SIZE.sub(f"=w{size}-h{size}-l90-rj", url)
    return url


def thumbs(item: Dict[str, Any]) -> tuple[str, str]:
    """(маленькая ~120px, большая ~544px) миниатюры элемента."""
    lst = item.get("thumbnails") or item.get("thumbnail") or []
    if isinstance(lst, dict):
        lst = lst.get("thumbnails") or []
    lst = [t for t in lst if isinstance(t, dict) and t.get("url")]
    if not lst:
        vid = item.get("videoId")
        if vid:
            return f"https://i.ytimg.com/vi/{vid}/mqdefault.jpg", f"https://i.ytimg.com/vi/{vid}/hqdefault.jpg"
        return "", ""
    lst.sort(key=lambda t: int(t.get("width") or 0))
    small = next((t["url"] for t in lst if int(t.get("width") or 0) >= 110), lst[-1]["url"])
    big = lst[-1]["url"]
    return _resize(small, 226), _resize(big, 544)


def _artists(item: Dict[str, Any]) -> tuple[str, str]:
    arts = [a for a in (item.get("artists") or []) if isinstance(a, dict) and a.get("name")]
    # ytmusicapi иногда кладёт в artists «3.2M views» и т.п. — отбрасываем
    arts = [a for a in arts if not re.search(r"\b(views|просмотр)", a["name"], re.I)]
    names = ", ".join(a["name"] for a in arts)
    first_id = next((a.get("id") for a in arts if a.get("id")), "") or ""
    if not names and isinstance(item.get("author"), (str, dict)):
        au = item["author"]
        names = au.get("name", "") if isinstance(au, dict) else au
    return names, first_id


def norm_track(item: Dict[str, Any], album: Optional[Dict[str, Any]] = None) -> Optional[Dict[str, Any]]:
    vid = item.get("videoId")
    if not vid or item.get("isAvailable") is False:
        return None
    artist, artist_id = _artists(item)
    alb = item.get("album")
    if isinstance(alb, dict):
        album_name, album_id = alb.get("name") or "", alb.get("id") or ""
    else:
        album_name, album_id = (alb or "") if isinstance(alb, str) else "", ""
    if album:
        album_name = album_name or album.get("title", "")
        album_id = album_id or album.get("browseId", "")
    sec = int(item.get("duration_seconds") or 0) or parse_duration(item.get("duration") or item.get("length"))
    small, big = thumbs(item)
    if album and not small:
        small, big = album.get("thumb", ""), album.get("cover", "")
    vtype = item.get("videoType") or ""
    return {
        "kind": "track",
        "videoId": vid,
        "title": item.get("title") or tr("Без названия"),
        "artist": artist,
        "artistId": artist_id,
        "album": album_name,
        "albumId": album_id,
        "duration": fmt_duration(sec) if sec else "",
        "durationSec": sec,
        "thumb": small,
        "cover": big,
        "isVideo": vtype not in ("MUSIC_VIDEO_TYPE_ATV", ""),
        "explicit": bool(item.get("isExplicit")),
    }


def norm_album(item: Dict[str, Any]) -> Optional[Dict[str, Any]]:
    bid = item.get("browseId")
    if not bid:
        return None
    artist, artist_id = _artists(item)
    typ = str(item.get("type") or "Album")
    typ_ru = _ALBUM_TYPES.get(typ.lower(), typ)
    year = str(item.get("year") or "")
    small, big = thumbs(item)
    return {
        "kind": "album", "browseId": bid, "playlistId": item.get("audioPlaylistId") or item.get("playlistId") or "",
        "title": item.get("title") or "", "artist": artist, "artistId": artist_id, "year": year,
        "subtitle": " · ".join(x for x in (typ_ru, year, artist) if x), "thumb": small, "cover": big,
    }


def norm_artist(item: Dict[str, Any]) -> Optional[Dict[str, Any]]:
    bid = item.get("browseId") or next((a.get("id") for a in item.get("artists") or [] if a.get("id")), None)
    if not bid:
        return None
    name = item.get("artist") or item.get("title") or (item.get("artists") or [{}])[0].get("name") or ""
    subs = item.get("subscribers") or ""
    small, big = thumbs(item)
    return {"kind": "artist", "browseId": bid, "title": name,
            "subtitle": tr("Исполнитель · {subs} подписчиков").format(subs=subs) if subs else tr("Исполнитель"), "thumb": small, "cover": big}


def norm_playlist(item: Dict[str, Any]) -> Optional[Dict[str, Any]]:
    pid = item.get("playlistId") or item.get("browseId") or ""
    if pid.startswith("VL"):
        pid = pid[2:]
    if not pid:
        return None
    author = item.get("author")
    if isinstance(author, list):
        author = ", ".join(a.get("name", "") for a in author if isinstance(a, dict))
    elif isinstance(author, dict):
        author = author.get("name", "")
    sub = item.get("description") or author or ""
    count = item.get("itemCount") or item.get("count") or ""
    if count and author:
        sub = f"{author} · {plural(count) if str(count).isdigit() else count}"
    small, big = thumbs(item)
    return {"kind": "playlist", "browseId": pid, "title": item.get("title") or "", "subtitle": str(sub or tr("Плейлист")),
            "thumb": small, "cover": big}


def norm_any(item: Dict[str, Any]) -> Optional[Dict[str, Any]]:
    """Элемент подборки неизвестного типа (главная, чарты)."""
    if not isinstance(item, dict):
        return None
    if item.get("videoId") and not item.get("playlistId", "").startswith(("RD", "PL", "OLAK", "VL")):
        return norm_track(item)
    bid = item.get("browseId") or ""
    if bid.startswith("MPRE"):
        return norm_album(item)
    if bid.startswith("UC"):
        return norm_artist(item)
    if item.get("playlistId") or bid.startswith(("VL", "PL", "RD", "OLAK")):
        return norm_playlist(item)
    if item.get("videoId"):
        return norm_track(item)
    return None


def _clean(items, fn) -> List[Dict[str, Any]]:
    out, seen = [], set()
    for it in items or []:
        try:
            n = fn(it)
        except Exception:  # noqa: BLE001 — один «кривой» элемент не должен ломать список
            log.debug("Не удалось разобрать элемент: %r", it, exc_info=True)
            n = None
        if not n:
            continue
        key = n.get("videoId") or n.get("browseId")
        if key in seen:
            continue
        seen.add(key)
        out.append(n)
    return out


# ---------------------------------------------------------------- ссылки
_VID_RE = re.compile(r"^[A-Za-z0-9_-]{11}$")


def parse_link(text: str) -> Optional[Dict[str, str]]:
    """Распознать ссылку youtube.com / youtu.be / music.youtube.com.

    Возвращает {"type": "video"|"playlist"|"album"|"artist", "id": ..., "playlistId": ...} или None.
    """
    text = (text or "").strip()
    if not text or " " in text:
        return None
    if not re.match(r"^(https?://)?([\w-]+\.)*(youtube\.com|youtu\.be|youtube-nocookie\.com)/", text, re.I):
        return None
    if "://" not in text:
        text = "https://" + text
    u = urlparse(text)
    host = (u.hostname or "").lower()
    qs = parse_qs(u.query)
    path = u.path or "/"
    vid = ""
    if host.endswith("youtu.be"):
        vid = path.strip("/").split("/")[0]
    elif path.startswith("/watch"):
        vid = (qs.get("v") or [""])[0]
    elif path.startswith(("/shorts/", "/live/", "/embed/")):
        vid = path.split("/")[2] if len(path.split("/")) > 2 else ""
    plist = (qs.get("list") or [""])[0]
    if path.startswith("/browse/MPRE"):
        return {"type": "album", "id": path.split("/")[2]}
    if path.startswith("/channel/UC"):
        return {"type": "artist", "id": path.split("/")[2]}
    if vid and _VID_RE.match(vid):
        return {"type": "video", "id": vid, "playlistId": plist}
    if plist:
        return {"type": "playlist", "id": plist}
    return None


# ---------------------------------------------------------------- каталог
class Catalog:
    """Обёртка над ytmusicapi. Клиенты создаются лениво и по одному на поток (ytmusicapi не потокобезопасна)."""

    def __init__(self, ui_language: str = "ru", location: str = "") -> None:
        self._local = threading.local()
        self.ui_language = ui_language
        self.location = location
        self._auth: Optional[Dict[str, str]] = None   # заголовки входа (этап 7.3) или None
        self._auth_gen = 0
        self.on_auth_failed = None                     # callback(): вход перестал действовать

    def set_location(self, country: str) -> None:
        self.location = (country or "").upper()
        self._local = threading.local()

    # --- аккаунт (этап 7.3) ---
    @property
    def signed_in(self) -> bool:
        return bool(self._auth)

    def set_auth(self, headers: Optional[Dict[str, str]]) -> None:
        """Заголовки «как у браузера» (youtube/account.build_headers) или None — выйти."""
        self._auth = dict(headers) if headers else None
        self._auth_gen += 1
        self._local = threading.local()

    def _make_client(self, localized: bool, location: str, auth: Optional[Dict[str, str]] = None):
        from ytmusicapi import YTMusic

        kw: Dict[str, Any] = {"language": self.ui_language if localized else "en"}
        if location and len(location) == 2:
            kw["location"] = location
        if auth:
            kw["auth"] = dict(auth)
        # YTMusic() вызывает locale.setlocale(LC_ALL, язык): на Windows это включает русскую локаль для всего
        # процесса, и libmpv перестаёт понимать дробные числа (перемотка, громкость). Возвращаем локаль назад.
        with preserve_locale():
            try:
                return YTMusic(**kw)
            except ImportError:
                raise
            except Exception:  # noqa: BLE001 — неизвестная страна/язык → без них
                if auth:
                    raise
                log.warning("ytmusicapi не принял %s — используются значения по умолчанию", kw)
                return YTMusic()

    def _client(self, localized: bool = False, fresh: bool = False, authed: bool = False):
        """localized=False — английский клиент: разбор поиска/исполнителей в ytmusicapi надёжен только для него
        (с language="ru" фильтр «songs» возвращает пусто, а у исполнителя теряются разделы).
        authed — клиент с входом в аккаунт (отдельный от анонимного)."""
        attr = ("a" if authed else "") + ("loc" if localized else "en")
        c = None if fresh else getattr(self._local, attr, None)
        if c is None:
            c = self._make_client(localized, self.location, self._auth if authed else None)
            setattr(self._local, attr, c)
        return c

    def _auth_failed(self, gen: int) -> None:
        if gen != self._auth_gen or not self._auth:
            return
        log.warning("Вход в YouTube Music перестал действовать")
        cb = self.on_auth_failed
        if cb:
            try:
                cb()
            except Exception:  # noqa: BLE001
                log.exception("on_auth_failed")

    def _call_auth(self, localized: bool, name: str, *args, **kwargs):
        """Вызов от имени пользователя. Нет входа → CatalogError(auth=True)."""
        if not self._auth:
            raise CatalogError(NOT_SIGNED_TEXT, auth=True)
        return self._call(localized, name, *args, _authed=True, **kwargs)

    def _call_maybe_auth(self, localized: bool, name: str, *args, **kwargs):
        """С входом, если он есть (личные рекомендации, свои плейлисты); вход сломался — анонимно."""
        if self._auth:
            try:
                return self._call(localized, name, *args, _authed=True, **kwargs)
            except CatalogError as exc:
                if not exc.auth:
                    raise
        return self._call(localized, name, *args, **kwargs)

    def _call(self, localized: bool, name: str, *args, _authed: bool = False, **kwargs):
        """Вызов метода ytmusicapi. Разбор ответов YouTube Music иногда ломается на отдельных запросах или
        странах, поэтому при ошибке разбора пробуем ещё раз: новым клиентом, затем без указания страны."""
        last: Optional[BaseException] = None
        gen = self._auth_gen
        for attempt in range(3):
            try:
                extra = {"authed": True} if _authed else {}
                if attempt == 0:
                    client = self._client(localized, **extra)
                elif attempt == 1:
                    client = self._client(localized, fresh=True, **extra)  # новые cookies/visitorData
                elif self.location:
                    client = self._make_client(localized, "", self._auth if _authed else None)
                else:
                    break
                return getattr(client, name)(*args, **kwargs)
            except ImportError as exc:
                log.error("ytmusicapi не установлен: %s", exc)
                raise CatalogError(MISSING_TEXT, missing=True) from exc
            except Exception as exc:  # noqa: BLE001
                last = exc
                log.warning("ytmusicapi.%s%s %s (попытка %d): %s: %s", name, args, kwargs or "", attempt + 1,
                            type(exc).__name__, exc, exc_info=attempt == 0 and not _authed)
                if any(m in str(exc) for m in NETWORK_MARKERS):
                    raise CatalogError(tr("Нет связи с YouTube Music. Проверьте интернет.")) from exc
                if _authed and is_auth_error(exc):
                    self._auth_failed(gen)
                    raise CatalogError(AUTH_TEXT, auth=True) from exc
        raise CatalogError(tr("YouTube Music не ответил как ожидалось ({name__}). Попробуйте ещё раз или обновите компоненты в «Настройки → YouTube».").format(name__=type(last).__name__), update_hint=True) from last

    # --- текст песни (этап 4) ---
    def lyrics(self, video_id: str) -> Optional[Dict[str, Any]]:
        """Текст из YouTube Music (обычно Musixmatch/LyricFind). → {"lines": [{"t", "end", "text"}] | None,
        "plain": str, "source": str} или None, если текста нет."""
        if not video_id:
            return None
        wp = self._call(False, "get_watch_playlist", videoId=video_id, limit=1)
        bid = (wp or {}).get("lyrics")
        if not bid:
            return None
        try:
            res = self._call(False, "get_lyrics", bid, True)
        except CatalogError:
            res = self._call(False, "get_lyrics", bid)
        if not res:
            return None
        raw = res.get("lyrics")
        source = str(res.get("source") or "").replace("Source:", "").replace("Источник:", "").strip()
        if isinstance(raw, list):
            lines = []
            for ln in raw:
                text = getattr(ln, "text", None)
                start = getattr(ln, "start_time", None)
                if isinstance(ln, dict):
                    text, start = ln.get("text"), ln.get("start_time")
                end = getattr(ln, "end_time", None) if not isinstance(ln, dict) else ln.get("end_time")
                if start is None:
                    continue
                lines.append({"t": float(start) / 1000.0, "end": float(end) / 1000.0 if end else None,
                              "text": str(text or "").strip()})
            plain = "\n".join(x["text"] for x in lines)
            return {"lines": lines or None, "plain": plain, "source": source} if plain.strip() else None
        if isinstance(raw, str) and raw.strip():
            return {"lines": None, "plain": raw.strip(), "source": source}
        return None

    # --- поиск ---
    def search_all(self, query: str) -> Dict[str, Any]:
        """Общий поиск: лучший результат + треки, альбомы, исполнители, плейлисты."""
        from concurrent.futures import ThreadPoolExecutor

        with ThreadPoolExecutor(max_workers=2) as pool:
            f_all = pool.submit(self._call, False, "search", query, limit=20)
            f_songs = pool.submit(self._call, False, "search", query, filter="songs", limit=10)
            # один из двух запросов может не разобраться — показываем то, что получилось
            try:
                raw = f_all.result() or []
                err_all: Optional[CatalogError] = None
            except CatalogError as exc:
                raw, err_all = [], exc
            try:
                songs = _clean(f_songs.result(), norm_track)
            except CatalogError as exc:
                if err_all is not None:
                    raise err_all from exc
                songs = []
        top: Optional[Dict[str, Any]] = None
        groups: Dict[str, List[Dict[str, Any]]] = {"tracks": [], "albums": [], "artists": [], "playlists": []}
        for it in raw:
            rt = it.get("resultType")
            if rt in ("song", "video"):
                n = norm_track(it)
                key = "tracks"
            elif rt == "album":
                n, key = norm_album(it), "albums"
            elif rt == "artist":
                n, key = norm_artist(it), "artists"
            elif rt == "playlist":
                n, key = norm_playlist(it), "playlists"
            else:
                continue
            if not n:
                continue
            if top is None and (it.get("category") or "").lower() in ("top result", "лучший результат"):
                top = n
            groups[key].append(n)
        if songs:
            # в общем поиске ytmusicapi иногда теряет исполнителя у песен — берём точные данные из «songs»
            by_id = {t["videoId"]: t for t in songs}
            mixed = [by_id.get(t["videoId"], t) for t in groups["tracks"]]
            first = {x["videoId"] for x in songs[:6]}
            groups["tracks"] = songs[:6] + [t for t in mixed if t["videoId"] not in first and t["artist"]]
            if top and top.get("kind") == "track":
                top = by_id.get(top["videoId"], top)
        for k in groups:
            groups[k] = _clean(groups[k], lambda x: x)
        if top is None:
            top = (groups["artists"] or groups["tracks"] or groups["albums"] or [None])[0]
        return {"top": top, **groups}

    def search(self, query: str, scope: str, limit: int = 40) -> List[Dict[str, Any]]:
        """scope: tracks | albums | artists | playlists."""
        if scope == "tracks":
            songs = _clean(self._call(False, "search", query, filter="songs", limit=limit), norm_track)
            videos = _clean(self._call(False, "search", query, filter="videos", limit=max(10, limit // 2)), norm_track)
            have = {t["videoId"] for t in songs}
            return songs + [v for v in videos if v["videoId"] not in have]
        if scope == "albums":
            return _clean(self._call(False, "search", query, filter="albums", limit=limit), norm_album)
        if scope == "artists":
            return _clean(self._call(False, "search", query, filter="artists", limit=limit), norm_artist)
        if scope == "playlists":
            res = self._call(False, "search", query, filter="playlists", limit=limit)
            return _clean(res, norm_playlist)
        raise ValueError(scope)

    # --- страницы ---
    def album(self, browse_id: str) -> Dict[str, Any]:
        a = self._call(False, "get_album", browse_id)
        head = norm_album({**a, "browseId": browse_id}) or {}
        tracks = _clean(a.get("tracks"), lambda t: norm_track(t, head))
        total = sum(t["durationSec"] for t in tracks)
        sub = [head.get("artist", ""), head.get("year", ""), plural(len(tracks)), fmt_long(total)]
        others = _clean(a.get("other_versions"), norm_album)
        return {"kind": "album", "id": browse_id, "title": head.get("title", ""),
                "label": _ALBUM_TYPES.get(str(a.get("type", "")).lower(), tr("Альбом")),
                "subtitle": " · ".join(x for x in sub if x), "artistId": head.get("artistId", ""),
                "thumb": head.get("thumb", ""), "cover": head.get("cover", ""),
                "playlistId": a.get("audioPlaylistId") or "", "tracks": tracks,
                "sections": [{"title": tr("Другие версии"), "items": others}] if others else []}

    def playlist(self, playlist_id: str, limit: int = 300) -> Dict[str, Any]:
        if playlist_id.startswith("VL"):
            playlist_id = playlist_id[2:]
        p = self._call_maybe_auth(False, "get_playlist", playlist_id, limit=limit)
        tracks = _clean(p.get("tracks"), norm_track)
        small, big = thumbs(p)
        author = p.get("author")
        author = author.get("name", "") if isinstance(author, dict) else (author or "")
        count = p.get("trackCount") or len(tracks)
        total = sum(t["durationSec"] for t in tracks)
        sub = [author, plural(count) if str(count).isdigit() else str(count), fmt_long(total)]
        return {"kind": "playlist", "id": playlist_id, "title": p.get("title") or tr("Плейлист"), "label": tr("Плейлист"),
                "subtitle": " · ".join(str(x) for x in sub if x), "thumb": small or (tracks[0]["thumb"] if tracks else ""),
                "cover": big or (tracks[0]["cover"] if tracks else ""), "playlistId": playlist_id,
                "tracks": tracks, "sections": []}

    def artist(self, channel_id: str) -> Dict[str, Any]:
        a = self._call(False, "get_artist", channel_id)
        small, big = thumbs(a)
        songs = _clean((a.get("songs") or {}).get("results"), norm_track)
        sections = []
        for key, title, fn in (("albums", tr("Альбомы"), norm_album), ("singles", tr("Синглы и EP"), norm_album),
                               ("videos", tr("Клипы"), norm_track), ("related", tr("Похожие исполнители"), norm_artist)):
            items = _clean((a.get(key) or {}).get("results"), fn)
            if items:
                sections.append({"title": title, "items": items})
        listeners = a.get("monthlyListeners") or ""
        subs = a.get("subscribers") or ""
        sub = tr("{listeners} слушателей в месяц").format(listeners=listeners) if listeners else (tr("{subs} подписчиков").format(subs=subs) if subs else "")
        songs_pl = (a.get("songs") or {}).get("browseId") or ""
        return {"kind": "artist", "id": channel_id, "title": a.get("name") or "", "label": tr("Исполнитель"),
                "subtitle": sub, "thumb": small, "cover": big, "playlistId": songs_pl[2:] if songs_pl.startswith("VL") else songs_pl,
                "radioId": a.get("radioId") or "", "shuffleId": a.get("shuffleId") or "",
                "description": (a.get("description") or "")[:600], "tracks": songs, "sections": sections}

    def watch(self, video_id: str = "", playlist_id: str = "", radio: bool = True, limit: int = 40) -> List[Dict[str, Any]]:
        """Похожие треки («радио / микс») или содержимое плейлиста в порядке воспроизведения."""
        kw: Dict[str, Any] = {"limit": limit}
        if video_id:
            kw["videoId"] = video_id
        if playlist_id:
            kw["playlistId"] = playlist_id
        if radio:
            kw["radio"] = True
        w = self._call(False, "get_watch_playlist", **kw)
        return _clean(w.get("tracks"), norm_track)

    def song(self, video_id: str) -> Optional[Dict[str, Any]]:
        """Сведения об одном треке (для вставленной ссылки)."""
        tracks = self.watch(video_id=video_id, radio=False, limit=1)
        for t in tracks:
            if t["videoId"] == video_id:
                return t
        return tracks[0] if tracks else None

    # --- подборки ---
    def home(self, limit: int = 8) -> List[Dict[str, Any]]:
        shelves = []
        for s in self._call_maybe_auth(True, "get_home", limit=limit) or []:
            items = _clean(s.get("contents"), norm_any)
            if items:
                shelves.append({"title": s.get("title") or "", "items": items})
        return shelves

    def charts(self, country: str = "ZZ") -> Dict[str, Any]:
        c = self._call(True, "get_charts", country or "ZZ")
        out: Dict[str, Any] = {"country": ((c.get("countries") or {}).get("selected") or {}).get("text", ""),
                               "playlists": [], "artists": []}
        for key in ("videos", "songs", "trending", "genres"):
            v = c.get(key)
            if isinstance(v, dict):
                v = v.get("items") or v.get("playlist") and [v] or []
            out["playlists"] += _clean(v if isinstance(v, list) else [], norm_playlist)
        out["artists"] = _clean(c.get("artists") if isinstance(c.get("artists"), list)
                                else (c.get("artists") or {}).get("items"), norm_artist)
        return out

    def moods(self) -> List[Dict[str, Any]]:
        out = []
        for group, items in (self._call(True, "get_mood_categories") or {}).items():
            for it in items:
                if it.get("params"):
                    out.append({"group": group, "title": it.get("title", ""), "params": it["params"]})
        return out

    def mood_playlists(self, params: str, title: str = "") -> Dict[str, Any]:
        items = _clean(self._call(True, "get_mood_playlists", params), norm_playlist)
        return {"kind": "mood", "id": params, "title": title or tr("Подборка"), "label": tr("Настроение и жанр"),
                "subtitle": plural(len(items), ("плейлист", "плейлиста", "плейлистов")), "thumb": items[0]["thumb"] if items else "",
                "cover": items[0]["cover"] if items else "", "tracks": [],
                "sections": [{"title": tr("Плейлисты"), "items": items}]}

    # --- медиатека аккаунта (этап 7.3; нужен вход) ---
    def account_info(self) -> Dict[str, Any]:
        """{name, handle, photo} — заодно проверка, что вход действует."""
        info = self._call_auth(False, "get_account_info") or {}
        if not info.get("accountName") and not info.get("channelHandle"):
            raise CatalogError(AUTH_TEXT, auth=True)
        return {"name": info.get("accountName") or "", "handle": info.get("channelHandle") or "",
                "photo": _resize(info.get("accountPhotoUrl") or "", 120)}

    def library_playlists(self, limit: int = 100) -> List[Dict[str, Any]]:
        """Плейлисты медиатеки: свои и сохранённые. Служебный «Понравившиеся» (LM) — отдельно."""
        out = []
        for it in self._call_auth(False, "get_library_playlists", limit=limit) or []:
            n = norm_playlist(it)
            if not n or n["browseId"] in ("LM", "SE"):
                continue
            n["editable"] = _own_playlist(it)
            out.append(n)
        return _clean(out, lambda x: x)

    def library_albums(self, limit: int = 100) -> List[Dict[str, Any]]:
        return _clean(self._call_auth(False, "get_library_albums", limit=limit), norm_album)

    def library_artists(self, limit: int = 100) -> List[Dict[str, Any]]:
        """Подписки на исполнителей (а если их нет — исполнители из медиатеки)."""
        items = _clean(self._call_auth(False, "get_library_subscriptions", limit=limit), norm_artist)
        if not items:
            items = _clean(self._call_auth(False, "get_library_artists", limit=limit), norm_artist)
        return items

    def history(self) -> List[Dict[str, Any]]:
        return _clean(self._call_auth(False, "get_history"), norm_track)

    def liked_preview(self, limit: int = 1) -> Dict[str, Any]:
        """Обложка и число треков в «Понравившиеся» (для плитки медиатеки)."""
        p = self._call_auth(False, "get_playlist", "LM", limit=limit) or {}
        tracks = _clean(p.get("tracks"), norm_track)
        count = p.get("trackCount") or len(tracks)
        return {"kind": "playlist", "browseId": "LM", "title": tr("Понравившиеся"),
                "subtitle": plural(count) if str(count).isdigit() else tr("Ваши лайки"),
                "thumb": tracks[0]["thumb"] if tracks else "", "cover": tracks[0]["cover"] if tracks else "",
                "special": "liked"}

    def library(self) -> Dict[str, Any]:
        """Всё для раздела «Моя медиатека» за раз. Отдельный раздел не загрузился — остальные показываем."""
        out: Dict[str, Any] = {"liked": None, "playlists": [], "albums": [], "artists": [], "history": []}
        first_err: Optional[CatalogError] = None
        for key, fn in (("liked", self.liked_preview), ("playlists", self.library_playlists),
                        ("albums", self.library_albums), ("artists", self.library_artists),
                        ("history", self.history)):
            try:
                out[key] = fn()
            except CatalogError as exc:
                if exc.auth:
                    raise
                first_err = first_err or exc
        if first_err and not any(out.values()):
            raise first_err
        return out

    def rate(self, video_id: str, like: bool) -> None:
        """♡ на YouTube Music: LIKE / INDIFFERENT (снять лайк)."""
        self._call_auth(False, "rate_song", video_id, "LIKE" if like else "INDIFFERENT")

    def add_to_playlist(self, playlist_id: str, video_ids: List[str]) -> None:
        if playlist_id.startswith("VL"):
            playlist_id = playlist_id[2:]
        res = self._call_auth(False, "add_playlist_items", playlist_id, list(video_ids), duplicates=True)
        if isinstance(res, dict) and str(res.get("status", "")).upper() not in ("", "STATUS_SUCCEEDED"):
            raise CatalogError(tr("YouTube Music не добавил треки в плейлист"))

    def create_playlist(self, title: str, video_ids: List[str], description: str = "") -> str:
        res = self._call_auth(False, "create_playlist", title, description or "RadioFill DL",
                              privacy_status="PRIVATE", video_ids=list(video_ids) or None)
        if not isinstance(res, str):
            raise CatalogError(tr("YouTube Music не создал плейлист"))
        return res


def _own_playlist(item: Dict[str, Any]) -> bool:
    """Свой плейлист (можно добавлять треки): YouTube помечает чужие автором, свои — без автора или «You»/«Вы»."""
    pid = str(item.get("playlistId") or "")
    if pid.startswith(("RD", "OLAK", "LM", "SE")):
        return False
    if "owned" in item:                       # ytmusicapi ≥ 1.11 знает это точно
        return bool(item["owned"])
    author = item.get("author")
    if isinstance(author, list):
        names = [str(a.get("name", "")) for a in author if isinstance(a, dict)]
    elif isinstance(author, dict):
        names = [str(author.get("name", ""))]
    else:
        names = [str(author or "")]
    names = [n for n in names if n]
    return not names or any(n.lower() in ("you", "вы", "я", "me") for n in names) or bool(item.get("isOwn"))


def plural(n: int, forms: tuple = ("трек", "трека", "треков")) -> str:
    from ..i18n import plural as _plural

    return _plural(n, forms)


def fmt_long(sec: int) -> str:
    if not sec:
        return ""
    h, rem = divmod(int(sec), 3600)
    m = rem // 60
    if h:
        return tr("{h} ч {m} мин").format(h=h, m=m)
    return tr("{m} мин").format(m=m)
