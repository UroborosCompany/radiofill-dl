"""YouTube Music для QML: поиск, главная (подборки, чарты, настроения), страницы альбомов/исполнителей/плейлистов,
распознавание ссылок и обновление компонентов (yt-dlp, Deno)."""

from __future__ import annotations

import logging
import time
from typing import Any, Dict, List, Optional, Tuple

from PySide6.QtCore import Property, QObject, QTimer, Signal, Slot

from ...core.db import Database
from ...utils.async_runner import run_async
from ...youtube import deps
from ...youtube.catalog import Catalog, CatalogError, fmt_long, parse_link, plural
from ...youtube.videosearch import VideoSearch
from .app_controller import AppController
from .playlists import PlaylistsController, _plain, _plain_list
from .settings import SettingsController
from ...i18n import tr

log = logging.getLogger(__name__)

DETAIL_TTL = 15 * 60
SCOPES = ("tracks", "albums", "artists", "playlists", "videos")


def _err_text(error: BaseException) -> str:
    return str(error) if isinstance(error, CatalogError) else tr("Не удалось загрузить данные YouTube Music")


def _is_missing(error: Optional[BaseException]) -> bool:
    return bool(getattr(error, "missing", False))


class YouTubeController(QObject):
    searchChanged = Signal()
    scopeChanged = Signal()
    homeChanged = Signal()
    detailChanged = Signal()
    recentChanged = Signal()
    depsChanged = Signal()
    pageRequested = Signal()          # открыть страницу detail (Main.qml переключает вкладку)

    def __init__(self, catalog: Catalog, db: Database, playlists: PlaylistsController, settings: SettingsController,
                 app: AppController, parent=None, videos: Optional[VideoSearch] = None) -> None:
        super().__init__(parent)
        self._cat = catalog
        self._vs = videos or VideoSearch()
        self._db = db
        self._pl = playlists
        self._settings = settings
        self._app = app
        self._player = None  # задаётся позже (set_player), чтобы избежать циклической зависимости

        # поиск
        self._query = ""
        self._searching = False
        self._search_token = 0
        self._search: Dict[str, Any] = {"top": None, "tracks": [], "albums": [], "artists": [], "playlists": []}
        self._search_error = ""
        self._needs_deps = False          # поиск не работает из-за отсутствующего компонента
        self._videos: List[Dict[str, Any]] = []   # «Видео YouTube» для страницы «Всё»
        self._videos_loading = False
        self._videos_error = ""
        self._scope = ""
        self._scope_items: List[Dict[str, Any]] = []
        self._scope_loading = False
        self._scope_cache: Dict[Tuple[str, str], List[Dict[str, Any]]] = {}

        # главная
        self._home: List[Dict[str, Any]] = []
        self._charts: Dict[str, Any] = {}
        self._moods: List[Dict[str, Any]] = []
        self._home_loading = False
        self._home_error = ""
        self._home_loaded_at = 0.0

        # страница альбома/исполнителя/плейлиста
        self._detail: Dict[str, Any] = {}
        self._detail_loading = False
        self._detail_error = ""
        self._detail_token = 0
        self._detail_cache: Dict[Tuple[str, str], Tuple[float, Dict[str, Any]]] = {}

        self._recent: List[Dict[str, Any]] = []

        # компоненты
        self._deps: Dict[str, str] = {}
        self._updating = False
        self._update_status = ""

        playlists.likedChanged.connect(self._decorate_all)
        playlists.playlistContentChanged.connect(self._on_local_changed)
        playlists.playlistsChanged.connect(self._on_playlists_changed)
        settings.changed.connect(self._on_setting)
        self.reloadRecent()

    def set_player(self, player) -> None:
        self._player = player
        player.trackChanged.connect(self.reloadRecent)

    # ---------- общее ----------
    def _decorate(self, items: List[Dict[str, Any]]) -> List[Dict[str, Any]]:
        out = []
        for it in items or []:
            if it.get("kind") == "track":
                it = dict(it)
                it["isLiked"] = self._pl.is_liked(it.get("videoId", ""))
            out.append(it)
        return out

    def _decorate_all(self) -> None:
        if self._search["tracks"] or self._search.get("top"):
            self._search["tracks"] = self._decorate(self._search["tracks"])
            self.searchChanged.emit()
        if self._scope in ("tracks", "videos") and self._scope_items:
            self._scope_items = self._decorate(self._scope_items)
            self.scopeChanged.emit()
        if self._videos:
            self._videos = self._decorate(self._videos)
            self.searchChanged.emit()
        if self._detail.get("tracks"):
            if self._detail.get("kind") == "liked":
                self._open_local("liked", "0")
            else:
                self._detail = {**self._detail, "tracks": self._decorate(self._detail["tracks"])}
                self.detailChanged.emit()
        self._recent = self._decorate(self._recent)
        self.recentChanged.emit()

    # ---------- поиск ----------
    def _search_map(self) -> Dict[str, Any]:
        return self._search

    query = Property(str, lambda self: self._query, notify=searchChanged)
    searching = Property(bool, lambda self: self._searching, notify=searchChanged)
    searchError = Property(str, lambda self: self._search_error, notify=searchChanged)
    results = Property("QVariantMap", _search_map, notify=searchChanged)
    scope = Property(str, lambda self: self._scope, notify=scopeChanged)
    scopeItems = Property("QVariantList", lambda self: self._scope_items, notify=scopeChanged)
    scopeLoading = Property(bool, lambda self: self._scope_loading, notify=scopeChanged)
    searchNeedsDeps = Property(bool, lambda self: self._needs_deps, notify=searchChanged)
    videoResults = Property("QVariantList", lambda self: self._videos, notify=searchChanged)
    videosLoading = Property(bool, lambda self: self._videos_loading, notify=searchChanged)
    videosError = Property(str, lambda self: self._videos_error, notify=searchChanged)

    @Slot(str)
    def search(self, text: str) -> None:
        text = (text or "").strip()
        self._search_token += 1
        token = self._search_token
        self._query = text
        self._search_error = ""
        self._needs_deps = False
        self._videos, self._videos_error = [], ""
        if not text or parse_link(text):
            self._searching = self._videos_loading = False
            self._search = {"top": None, "tracks": [], "albums": [], "artists": [], "playlists": []}
            self._scope_items = []
            self.searchChanged.emit()
            self.scopeChanged.emit()
            return
        self._searching = True
        self._videos_loading = True
        self.searchChanged.emit()

        def videos_done(res, err) -> None:
            if token != self._search_token:
                return
            self._videos_loading = False
            if err:
                self._videos_error = _err_text(err)
                log.info("Поиск видео: %s", err)
            else:
                self._videos = self._decorate(res)
                self._scope_cache[(text, "videos")] = res
            self.searchChanged.emit()

        # обычный YouTube ищется параллельно и независимо: даже если YouTube Music не ответит, видео будут
        run_async(self._vs.search, videos_done, text, 30)

        def done(res, err) -> None:
            if token != self._search_token:
                return
            self._searching = False
            if err:
                log.warning("Поиск YouTube Music «%s»: %r (причина: %r)", text, err, err.__cause__)
                self._search_error = _err_text(err)
                self._needs_deps = _is_missing(err)
                self._search = {"top": None, "tracks": [], "albums": [], "artists": [], "playlists": []}
            else:
                res["tracks"] = self._decorate(res["tracks"])
                if res.get("top") and res["top"].get("kind") == "track":
                    res["top"] = self._decorate([res["top"]])[0]
                self._search = res
            self.searchChanged.emit()
            if self._scope:
                self.loadScope(self._scope)

        run_async(self._cat.search_all, done, text)

    @Slot(str)
    def loadScope(self, scope: str) -> None:  # noqa: N802
        """Вкладка «Треки / Альбомы / Исполнители / Плейлисты» — полный список по запросу."""
        self._scope = scope if scope in SCOPES else ""
        q = self._query
        if not self._scope or not q:
            self._scope_items = []
            self._scope_loading = False
            self.scopeChanged.emit()
            return
        key = (q, self._scope)
        if key in self._scope_cache:
            self._scope_items = self._decorate(self._scope_cache[key])
            self._scope_loading = False
            self.scopeChanged.emit()
            return
        self._scope_loading = True
        self._scope_items = []
        self.scopeChanged.emit()

        def done(res, err) -> None:
            if (self._query, self._scope) != key:
                return
            self._scope_loading = False
            if err:
                if not (_is_missing(err) and self._needs_deps):  # о нехватке компонента уже сказано на странице
                    self._app.toast(_err_text(err))
                res = []
            else:
                self._scope_cache[key] = res
                if len(self._scope_cache) > 30:
                    self._scope_cache.pop(next(iter(self._scope_cache)))
            self._scope_items = self._decorate(res)
            self.scopeChanged.emit()

        if self._scope == "videos":
            run_async(self._vs.search, done, q, 30)
        else:
            run_async(self._cat.search, done, q, self._scope)

    # ---------- ссылки ----------
    @Slot(str, result=bool)
    def isLink(self, text: str) -> bool:  # noqa: N802
        return parse_link(text) is not None

    @Slot(str, result=bool)
    def openLink(self, text: str) -> bool:  # noqa: N802
        link = parse_link(text)
        if not link:
            return False
        kind, ident = link["type"], link["id"]
        if kind == "video":
            self._app.toast(tr("Ссылка YouTube распознана — открываем трек…"))

            def done(track, err) -> None:
                if err or not track:
                    track = {"kind": "track", "videoId": ident, "title": tr("Трек YouTube"), "artist": "", "artistId": "",
                             "album": "", "albumId": "", "duration": "", "durationSec": 0,
                             "thumb": f"https://i.ytimg.com/vi/{ident}/mqdefault.jpg",
                             "cover": f"https://i.ytimg.com/vi/{ident}/hqdefault.jpg", "isVideo": True, "explicit": False}
                if self._player:
                    self._player.play_tracks([track], 0, False)
                if link.get("playlistId") and not link["playlistId"].startswith("RD"):
                    self.open("playlist", link["playlistId"], "")

            run_async(self._cat.song, done, ident)
        elif kind in ("playlist", "album", "artist"):
            self.open(kind, ident, "")
        return True

    # ---------- главная YouTube ----------
    homeShelves = Property("QVariantList", lambda self: self._home, notify=homeChanged)
    charts = Property("QVariantMap", lambda self: self._charts, notify=homeChanged)
    moods = Property("QVariantList", lambda self: self._moods, notify=homeChanged)
    homeLoading = Property(bool, lambda self: self._home_loading, notify=homeChanged)
    homeError = Property(str, lambda self: self._home_error, notify=homeChanged)
    recentTracks = Property("QVariantList", lambda self: self._recent, notify=recentChanged)

    @Slot()
    def loadHome(self) -> None:  # noqa: N802
        if self._home_loading or (self._home and time.time() - self._home_loaded_at < 30 * 60):
            return
        self._home_loading = True
        self._home_error = ""
        self.homeChanged.emit()
        country = self._settings.get("country") or "ZZ"

        def fetch() -> Dict[str, Any]:
            out: Dict[str, Any] = {"home": [], "charts": {}, "moods": []}
            errors = []
            for key, fn in (("home", self._cat.home), ("charts", lambda: self._cat.charts(country)),
                            ("moods", self._cat.moods)):
                try:
                    out[key] = fn()
                except CatalogError as exc:
                    errors.append(str(exc))
            if errors and not out["home"]:
                raise CatalogError(errors[0])
            return out

        def done(res, err) -> None:
            self._home_loading = False
            if err:
                self._home_error = _err_text(err)
            else:
                self._home = [{"title": s["title"], "items": self._decorate(s["items"])} for s in res["home"]]
                self._charts = res["charts"] or {}
                self._moods = res["moods"] or []
                self._home_loaded_at = time.time()
            self.homeChanged.emit()

        run_async(fetch, done)

    def on_account_changed(self, _signed: bool = False) -> None:
        """Вошли / вышли из аккаунта: личные подборки и закрытые плейлисты — заново."""
        self._detail_cache.clear()
        self.reloadHome()

    @Slot()
    def reloadHome(self) -> None:  # noqa: N802
        self._home_loaded_at = 0
        self._home = []
        self.loadHome()

    @Slot()
    def reloadRecent(self) -> None:  # noqa: N802
        self._recent = self._decorate(self._db.recent_tracks(30))
        self.recentChanged.emit()

    # ---------- страницы ----------
    detail = Property("QVariantMap", lambda self: self._detail, notify=detailChanged)
    detailLoading = Property(bool, lambda self: self._detail_loading, notify=detailChanged)
    detailError = Property(str, lambda self: self._detail_error, notify=detailChanged)

    @Slot(str, str, str)
    def open(self, kind: str, ident: str, title: str = "") -> None:
        """Открыть страницу: album | artist | playlist | mood | liked | local."""
        if kind in ("liked", "local"):
            self._open_local(kind, ident)
            self.pageRequested.emit()
            return
        self._detail_token += 1
        token = self._detail_token
        key = (kind, ident)
        cached = self._detail_cache.get(key)
        self._detail_error = ""
        if cached and time.time() - cached[0] < DETAIL_TTL:
            self._detail = {**cached[1], "tracks": self._decorate(cached[1].get("tracks") or [])}
            self._detail_loading = False
            self.detailChanged.emit()
            self.pageRequested.emit()
            return
        self._detail = {"kind": kind, "id": ident, "title": title, "label": "", "subtitle": "", "tracks": [],
                        "sections": []}
        self._detail_loading = True
        self.detailChanged.emit()
        self.pageRequested.emit()
        fn = {"album": self._cat.album, "artist": self._cat.artist, "playlist": self._cat.playlist,
              "mood": lambda p: self._cat.mood_playlists(p, title)}.get(kind)
        if fn is None:
            self._detail_loading = False
            self._detail_error = tr("Неизвестный тип страницы")
            self.detailChanged.emit()
            return

        def done(res, err) -> None:
            if token != self._detail_token:
                return
            self._detail_loading = False
            if err:
                self._detail_error = _err_text(err)
            else:
                self._detail_cache[key] = (time.time(), res)
                if len(self._detail_cache) > 40:
                    self._detail_cache.pop(next(iter(self._detail_cache)))
                self._detail = {**res, "tracks": self._decorate(res.get("tracks") or [])}
            self.detailChanged.emit()

        run_async(fn, done, ident)

    def _open_local(self, kind: str, ident: str) -> None:
        self._detail_token += 1
        self._detail_loading = False
        self._detail_error = ""
        if kind == "liked":
            tracks = self._db.list_liked()
            total = sum(int(t.get("durationSec") or 0) for t in tracks)
            self._detail = {"kind": "liked", "id": "0", "title": tr("Любимые треки"), "label": tr("Плейлист"),
                            "subtitle": " · ".join(x for x in (plural(len(tracks)), fmt_long(total)) if x),
                            "thumb": "", "cover": "", "tracks": self._decorate(tracks), "sections": [], "localId": 0}
        else:
            pid = int(ident or 0)
            info = self._db.get_playlist(pid)
            if not info:
                self._detail = {"kind": "local", "id": ident, "title": tr("Плейлист удалён"), "label": "", "subtitle": "",
                                "tracks": [], "sections": [], "localId": pid}
                self.detailChanged.emit()
                return
            tracks = self._db.playlist_tracks(pid)
            total = sum(int(t.get("durationSec") or 0) for t in tracks)
            first = tracks[0] if tracks else {}
            self._detail = {"kind": "local", "id": str(pid), "title": info["name"], "label": tr("Мой плейлист"),
                            "subtitle": " · ".join(x for x in (plural(len(tracks)), fmt_long(total)) if x),
                            "thumb": first.get("thumb", ""), "cover": first.get("cover", ""),
                            "tracks": self._decorate(tracks), "sections": [], "localId": pid,
                            "source": info.get("source") or ""}
        self.detailChanged.emit()

    def _on_local_changed(self, pid: int) -> None:
        kind = self._detail.get("kind")
        if (kind == "liked" and pid == 0) or (kind == "local" and int(self._detail.get("localId") or -1) == pid):
            self._open_local(kind, str(pid))

    def _on_playlists_changed(self) -> None:
        if self._detail.get("kind") == "local":
            pid = int(self._detail.get("localId") or 0)
            if not self._db.get_playlist(pid):
                self._open_local("local", str(pid))

    @Slot(bool)
    def playDetail(self, shuffle: bool) -> None:  # noqa: N802
        tracks = self._detail.get("tracks") or []
        if not tracks or not self._player:
            return
        self._player.play_tracks(tracks, 0, shuffle, self._source())

    @Slot(int)
    def playDetailAt(self, index: int) -> None:  # noqa: N802
        tracks = self._detail.get("tracks") or []
        if self._player and 0 <= index < len(tracks):
            self._player.play_tracks(tracks, index, None, self._source())

    def _source(self) -> Dict[str, Any]:
        d = self._detail
        return {"kind": d.get("kind", ""), "id": d.get("id", ""), "title": d.get("title", "")}

    @Slot()
    def saveDetail(self) -> None:  # noqa: N802
        """Сохранить альбом / публичный плейлист как свой плейлист (импорт)."""
        d = self._detail
        tracks = d.get("tracks") or []
        if not tracks:
            self._app.toast(tr("Нечего сохранять — список пуст"))
            return
        src = f"{d.get('kind')}:{d.get('id')}"
        for p in self._pl.playlists():
            if p.get("source") == src:
                self._pl.addTracks(p["id"], tracks)
                return
        pid = self._db.create_playlist(d.get("title") or tr("Плейлист"), src)
        n = self._db.add_to_playlist(pid, tracks)
        self._pl._reload()  # noqa: SLF001
        self._app.toast(tr("Сохранено в «Плейлисты»: {v1} · {n}").format(v1=d.get('title'), n=plural(n)))

    @Slot(result=bool)
    def detailSaved(self) -> bool:  # noqa: N802
        src = f"{self._detail.get('kind')}:{self._detail.get('id')}"
        return any(p.get("source") == src for p in self._pl.playlists())

    # ---------- карточки: открыть / играть ----------
    @Slot("QVariant")
    def openItem(self, item) -> None:  # noqa: N802
        it = _plain(item)
        kind = it.get("kind")
        if kind == "track":
            if self._player:
                self._player.play_tracks([it], 0, False)
        elif kind in ("album", "artist", "playlist") and it.get("browseId"):
            self.open(kind, it["browseId"], it.get("title", ""))

    @Slot("QVariant", int)
    def playFromList(self, items, index: int) -> None:  # noqa: N802
        """Трек из полки/сетки: играть его и следующие треки этого списка."""
        lst = _plain_list(items)
        if not (0 <= index < len(lst)) or not self._player:
            return
        clicked = lst[index]
        if clicked.get("kind") != "track":
            self.playItem(clicked)
            return
        tracks = [t for t in lst if t.get("kind") == "track"]
        self._player.play_tracks(tracks, tracks.index(clicked), None, {"kind": "list", "id": "", "title": ""})

    @Slot("QVariant")
    def playItem(self, item) -> None:  # noqa: N802
        """Кнопка ▶ на карточке альбома/плейлиста/исполнителя — играть, не открывая страницу."""
        it = _plain(item)
        kind, ident = it.get("kind"), it.get("browseId") or ""
        if kind == "track":
            self.openItem(it)
            return
        if not self._player or not ident:
            return
        if kind == "artist":
            self._app.toast(tr("Радио исполнителя «{v1}»…").format(v1=it.get('title', '')))

            def got_artist(res, err) -> None:
                if err or not res:
                    self._app.toast(_err_text(err) if err else tr("Не удалось открыть исполнителя"))
                elif res.get("radioId") or res.get("shuffleId"):
                    self.playRadio(res.get("radioId") or res.get("shuffleId"), tr("Радио: {v1}").format(v1=res.get('title', '')))
                elif res.get("tracks"):
                    self._player.play_tracks(res["tracks"], 0, False, {"kind": "artist", "id": ident,
                                                                      "title": res.get("title", "")})

            run_async(self._cat.artist, got_artist, ident)
            return
        fn = {"album": self._cat.album, "playlist": self._cat.playlist}.get(kind)
        if fn is None:
            return
        cached = self._detail_cache.get((kind, ident))

        def got(res, err) -> None:
            if err or not res or not res.get("tracks"):
                self._app.toast(_err_text(err) if err else tr("Список пуст"))
                return
            self._detail_cache[(kind, ident)] = (time.time(), res)
            self._player.play_tracks(res["tracks"], 0, False, {"kind": kind, "id": ident, "title": res.get("title", "")})

        if cached and time.time() - cached[0] < DETAIL_TTL:
            got(cached[1], None)
        else:
            run_async(fn, got, ident)

    @Slot(str)
    def playLocal(self, ident: str) -> None:  # noqa: N802
        """▶ на карточке своего плейлиста ("0" — «Любимые треки»)."""
        if not self._player:
            return
        if ident == "0":
            tracks, title, kind = self._db.list_liked(), tr("Любимые треки"), "liked"
        else:
            info = self._db.get_playlist(int(ident or 0))
            if not info:
                return
            tracks, title, kind = self._db.playlist_tracks(int(ident)), info["name"], "local"
        if not tracks:
            self._app.toast(tr("В плейлисте пока нет треков"))
            return
        self._player.play_tracks(tracks, 0, None, {"kind": kind, "id": ident, "title": title})

    # ---------- микс ----------
    @Slot("QVariant")
    def startMix(self, track) -> None:  # noqa: N802
        t = _plain(track)
        if not t.get("videoId") or not self._player:
            return
        self._app.toast(tr("Микс по треку «{v1}»…").format(v1=t.get('title', '')))

        def done(tracks, err) -> None:
            if err or not tracks:
                self._app.toast(_err_text(err) if err else tr("Похожие треки не найдены"))
                return
            if tracks[0]["videoId"] != t["videoId"]:
                tracks = [t] + [x for x in tracks if x["videoId"] != t["videoId"]]
            self._player.play_tracks(tracks, 0, False, {"kind": "mix", "id": t["videoId"],
                                                       "title": tr("Микс: {v1}").format(v1=t.get('title', ''))})

        run_async(self._cat.watch, done, t["videoId"], "", True, 50)

    @Slot(str, str)
    def playRadio(self, playlist_id: str, title: str) -> None:  # noqa: N802
        """Радио исполнителя / перемешать исполнителя (radioId, shuffleId)."""
        if not playlist_id or not self._player:
            return

        def done(tracks, err) -> None:
            if err or not tracks:
                self._app.toast(_err_text(err) if err else tr("Не удалось запустить радио"))
                return
            self._player.play_tracks(tracks, 0, False, {"kind": "mix", "id": playlist_id, "title": title})

        run_async(self._cat.watch, done, "", playlist_id, False, 50)

    # ---------- компоненты (yt-dlp, Deno) ----------
    depsInfo = Property("QVariantMap", lambda self: self._deps, notify=depsChanged)
    updating = Property(bool, lambda self: self._updating, notify=depsChanged)
    updateStatus = Property(str, lambda self: self._update_status, notify=depsChanged)

    @Slot()
    def refreshDeps(self) -> None:  # noqa: N802
        def done(res, err) -> None:
            if not err:
                self._deps = res
                self.depsChanged.emit()

        run_async(deps.versions, done)

    @Slot()
    def updateComponents(self) -> None:  # noqa: N802
        self._run_update(force=False, manual=True)

    @Slot()
    def retrySearch(self) -> None:  # noqa: N802
        if self._query:
            self._scope_cache = {k: v for k, v in self._scope_cache.items() if k[0] != self._query}
            self.search(self._query)

    def auto_update(self) -> None:
        missing = deps.missing()
        if missing:
            # без них YouTube не работает вовсе — ставим независимо от настройки автообновления
            log.info("Не хватает компонентов YouTube: %s — устанавливаем", ", ".join(missing))
            self._run_update(force=False, manual=False)
        elif self._settings.get("autoUpdateDeps") and deps.check_due():
            self._run_update(force=False, manual=False)
        else:
            self.refreshDeps()

    def _run_update(self, force: bool, manual: bool) -> None:
        if self._updating:
            return
        self._updating = True
        self._update_status = tr("Проверка обновлений…")
        self.depsChanged.emit()
        bridge = _ProgressBridge(self)

        def done(res, err) -> None:
            self._updating = False
            if err:
                self._update_status = tr("Ошибка обновления")
                if manual:
                    self._app.toast(tr("Не удалось обновить компоненты: ") + str(err))
            else:
                up = res.get("updated") or {}
                parts = []
                if up.get("ytmusicapi"):
                    parts.append(f"ytmusicapi {up['ytmusicapi']}")
                if up.get("ytdlp"):
                    parts.append(f"yt-dlp {up['ytdlp']}")
                if up.get("deno"):
                    parts.append(f"Deno {up['deno']}")
                if res.get("errors") and not parts:
                    self._update_status = tr("Нет связи с сервером обновлений")
                    if manual:
                        self._app.toast(tr("Не удалось проверить обновления: ") + res["errors"][0])
                elif parts:
                    tail = tr(" — применится после перезапуска программы") if res.get("needsRestart") else ""
                    self._update_status = tr("Обновлено: ") + ", ".join(parts) + tail
                    self._app.toast(tr("Компоненты YouTube обновлены: ") + ", ".join(parts) + tail)
                else:
                    self._update_status = tr("Всё актуально")
                    if manual:
                        self._app.toast(tr("Компоненты YouTube уже последней версии"))
            self.depsChanged.emit()
            self.refreshDeps()
            # поиск не работал из-за отсутствующего ytmusicapi — после установки повторяем его сами
            if not err and self._needs_deps and self._query and not res.get("needsRestart"):
                self.search(self._query)

        run_async(deps.update_all, done, force, bridge.emit_progress)

    def _on_progress(self, text: str) -> None:
        self._update_status = text
        self.depsChanged.emit()

    def _on_setting(self, name: str) -> None:
        if name == "country":
            self._cat.set_location(self._settings.get("country") or "")
            self._home_loaded_at = 0


class _ProgressBridge(QObject):
    """Передаёт строки прогресса из фонового потока в главный."""

    progress = Signal(str)

    def __init__(self, owner: YouTubeController) -> None:
        super().__init__(owner)
        self.progress.connect(owner._on_progress)  # noqa: SLF001

    def emit_progress(self, text: str) -> None:
        self.progress.emit(text)


def start_auto_update(ctrl: YouTubeController, delay_ms: int = 15000) -> Optional[QTimer]:
    t = QTimer(ctrl, singleShot=True, interval=delay_ms)
    t.timeout.connect(ctrl.auto_update)
    t.start()
    return t
