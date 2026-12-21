"""Поиск и обзор станций radio-browser для QML."""

from __future__ import annotations

import logging
from typing import Any, Dict, List

from PySide6.QtCore import Property, QObject, Signal, Slot

from ...radio.api import RadioBrowser, RadioBrowserError
from ...utils.async_runner import run_async
from .app_controller import AppController
from .library import LibraryController
from .models import STATION_KEYS, DictListModel
from .settings import SettingsController
from ...i18n import tr

log = logging.getLogger(__name__)

PAGE = 60
HOME_LIMIT = 24
NET_ERROR = tr("Не удалось загрузить станции. Проверьте подключение к интернету.")


class RadioController(QObject):
    searchingChanged = Signal()
    browsingChanged = Signal()
    browseHasMoreChanged = Signal()
    homeLoadingChanged = Signal()
    filtersChanged = Signal()
    lastQueryChanged = Signal()

    def __init__(self, api: RadioBrowser, library: LibraryController, settings: SettingsController,
                 app: AppController, parent=None) -> None:
        super().__init__(parent)
        self._api = api
        self._library = library
        self._settings = settings
        self._app = app

        self._search = DictListModel(STATION_KEYS, self)
        self._browse = DictListModel(STATION_KEYS, self)
        self._top = DictListModel(STATION_KEYS, self)
        self._local = DictListModel(STATION_KEYS, self)
        self._trending = DictListModel(STATION_KEYS, self)

        self._searching = False
        self._browsing = False
        self._has_more = False
        self._home_pending = 0
        self._search_id = 0
        self._browse_id = 0
        self._browse_filters: Dict[str, Any] = {}
        self._browse_offset = 0
        self._last_query = ""

        self._countries: List[Dict[str, Any]] = []
        self._tags: List[Dict[str, Any]] = []
        self._languages: List[Dict[str, Any]] = []
        self._codecs: List[Dict[str, Any]] = []
        self._filters_loaded = False

        library.favoritesChanged.connect(self._refresh_fav)
        settings.countryChanged.connect(self._load_local)

    # ---------- свойства ----------
    def _m(name):  # noqa: N805
        return Property(QObject, lambda self: getattr(self, name), constant=True)

    searchModel = _m("_search")
    browseModel = _m("_browse")
    homeTopModel = _m("_top")
    homeLocalModel = _m("_local")
    homeTrendingModel = _m("_trending")
    del _m

    searching = Property(bool, lambda self: self._searching, notify=searchingChanged)
    browsing = Property(bool, lambda self: self._browsing, notify=browsingChanged)
    browseHasMore = Property(bool, lambda self: self._has_more, notify=browseHasMoreChanged)
    homeLoading = Property(bool, lambda self: self._home_pending > 0, notify=homeLoadingChanged)
    lastQuery = Property(str, lambda self: self._last_query, notify=lastQueryChanged)
    countries = Property("QVariantList", lambda self: self._countries, notify=filtersChanged)
    tags = Property("QVariantList", lambda self: self._tags, notify=filtersChanged)
    languages = Property("QVariantList", lambda self: self._languages, notify=filtersChanged)
    codecs = Property("QVariantList", lambda self: self._codecs, notify=filtersChanged)

    def _decorate(self, stations: List[Dict[str, Any]]) -> List[Dict[str, Any]]:
        return [self._library.decorate(s) for s in stations if s.get("url")]

    def _refresh_fav(self) -> None:
        fav = self._library.fav_uuids()
        for model in (self._search, self._browse, self._top, self._local, self._trending):
            model.update_where("isFav", lambda it: it.get("uuid") in fav)

    # ---------- поиск ----------
    @Slot(str)
    def search(self, text: str) -> None:
        text = (text or "").strip()
        self._last_query = text
        self.lastQueryChanged.emit()
        self._search_id += 1
        rid = self._search_id
        if not text:
            self._search.clear()
            self._set_searching(False)
            return
        self._set_searching(True)
        run_async(self._do_search, lambda r, e: self._on_search(rid, r, e), text)

    def _do_search(self, text: str) -> List[Dict[str, Any]]:
        by_name = self._api.search(name=text, order="votes", limit=80)
        try:
            by_tag = self._api.search(tag=text.lower(), order="votes", limit=40)
        except RadioBrowserError:
            by_tag = []
        seen, out = set(), []
        low = text.lower()
        starts = [s for s in by_name if s["name"].lower().startswith(low)]
        rest = [s for s in by_name if not s["name"].lower().startswith(low)]
        for st in starts + rest + by_tag:
            if st["uuid"] not in seen:
                seen.add(st["uuid"])
                out.append(st)
        return out

    def _on_search(self, rid: int, result, error) -> None:
        if rid != self._search_id:
            return  # устаревший ответ
        self._set_searching(False)
        if error:
            self._app.toast(NET_ERROR)
            return
        self._search.set_items(self._decorate(result))

    def _set_searching(self, v: bool) -> None:
        if v != self._searching:
            self._searching = v
            self.searchingChanged.emit()

    # ---------- обзор с фильтрами ----------
    @Slot("QVariant")
    def browse(self, filters) -> None:
        self._browse_filters = dict(filters or {})
        self._browse_offset = 0
        self._browse_id += 1
        rid = self._browse_id
        self._set_browsing(True)
        self._set_has_more(False)
        run_async(self._fetch, lambda r, e: self._on_browse(rid, r, e, append=False), self._browse_filters, 0)

    @Slot()
    def loadMore(self) -> None:  # noqa: N802
        if self._browsing or not self._has_more:
            return
        self._browse_offset += PAGE
        rid = self._browse_id
        self._set_browsing(True)
        run_async(self._fetch, lambda r, e: self._on_browse(rid, r, e, append=True),
                  self._browse_filters, self._browse_offset)

    def _fetch(self, f: Dict[str, Any], offset: int) -> List[Dict[str, Any]]:
        return self._api.browse(
            kind=f.get("kind") or "top",
            offset=offset,
            limit=PAGE,
            countrycode=f.get("country") or "",
            tag=f.get("tag") or "",
            language=f.get("language") or "",
            codec=f.get("codec") or "",
            bitrate_min=int(f.get("bitrateMin") or 0),
        )

    def _on_browse(self, rid: int, result, error, append: bool) -> None:
        if rid != self._browse_id:
            return
        self._set_browsing(False)
        if error:
            self._app.toast(NET_ERROR)
            return
        items = self._decorate(result)
        if append:
            known = {it["uuid"] for it in self._browse.items()}
            self._browse.append_items(it for it in items if it["uuid"] not in known)
        else:
            self._browse.set_items(items)
        self._set_has_more(len(result) >= PAGE and (self._browse_filters.get("kind") != "random"))

    def _set_browsing(self, v: bool) -> None:
        if v != self._browsing:
            self._browsing = v
            self.browsingChanged.emit()

    def _set_has_more(self, v: bool) -> None:
        if v != self._has_more:
            self._has_more = v
            self.browseHasMoreChanged.emit()

    # ---------- главная ----------
    @Slot()
    def loadHome(self) -> None:  # noqa: N802
        self._home_request(self._top, kind="top")
        self._home_request(self._trending, kind="trending")
        self._load_local()

    def _load_local(self) -> None:
        cc = self._settings.get("country") or ""
        if cc:
            self._home_request(self._local, kind="popular", countrycode=cc)

    def _home_request(self, model: DictListModel, **kw: Any) -> None:
        self._home_pending += 1
        self.homeLoadingChanged.emit()

        def done(result, error) -> None:
            self._home_pending = max(0, self._home_pending - 1)
            self.homeLoadingChanged.emit()
            if error:
                log.warning("Не удалось загрузить подборку %s: %s", kw, error)
                if self._home_pending == 0 and not model.count:
                    self._app.toast(NET_ERROR)
                return
            model.set_items(self._decorate(result))

        run_async(self._api.browse, done, limit=HOME_LIMIT, **kw)

    # ---------- справочники фильтров ----------
    @Slot()
    def loadFilters(self) -> None:  # noqa: N802
        if self._filters_loaded:
            return
        self._filters_loaded = True

        def collect():
            out = {}
            for key, fn in (("countries", self._api.countries), ("tags", self._api.tags),
                            ("languages", self._api.languages), ("codecs", self._api.codecs)):
                try:
                    out[key] = fn()
                except RadioBrowserError as exc:
                    log.warning("Справочник %s не загружен: %s", key, exc)
                    out[key] = []
            return out

        def done(result, error) -> None:
            if error or not result:
                self._filters_loaded = False
                return
            self._countries = result["countries"]
            self._tags = result["tags"]
            self._languages = result["languages"]
            self._codecs = result["codecs"]
            if not any(result.values()):
                self._filters_loaded = False
            # название страны пользователя для главной
            cc = self._settings.get("country")
            for c in self._countries:
                if c["value"] == cc:
                    self._settings.countryName = c["label"]
                    break
            self.filtersChanged.emit()

        run_async(collect, done)

    # ---------- голосование ----------
    @Slot(str)
    def vote(self, uuid: str) -> None:
        if not uuid:
            return

        def done(result, error) -> None:
            if error:
                self._app.toast(tr("Не удалось проголосовать — нет связи с radio-browser"))
            elif result and result.get("ok"):
                self._app.toast(tr("Спасибо! Голос учтён"))
            else:
                self._app.toast(tr("Голосовать за станцию можно раз в 10 минут"))

        run_async(self._api.vote, done, uuid)
