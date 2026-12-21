"""Библиотека: «Мои станции», недавно слушали, история песен."""

from __future__ import annotations

import logging
import time
from datetime import datetime, timedelta
from typing import Any, Dict

from PySide6.QtCore import Property, QObject, QTimer, Signal, Slot

from ...core.db import Database
from .app_controller import AppController
from .models import STATION_KEYS, DictListModel, decorate_station
from ...i18n import tr

log = logging.getLogger("radiofill.library")

SONG_KEYS = ["id", "day", "time", "artist", "title", "text", "station", "stationUuid"]

_MONTHS = [tr("января"), tr("февраля"), tr("марта"), tr("апреля"), tr("мая"), tr("июня"),
           tr("июля"), tr("августа"), tr("сентября"), tr("октября"), tr("ноября"), tr("декабря")]


def day_label(ts: float) -> str:
    d = datetime.fromtimestamp(ts).date()
    today = datetime.now().date()
    if d == today:
        return tr("Сегодня")
    if d == today - timedelta(days=1):
        return tr("Вчера")
    year = f" {d.year}" if d.year != today.year else ""
    return f"{d.day} {_MONTHS[d.month - 1]}{year}"


def plain_station(station: Any) -> Dict[str, Any]:
    """Копия станции из простых Python-типов (QML может передать QJSValue/вложенные объекты)."""
    if hasattr(station, "toVariant"):
        station = station.toVariant()
    out: Dict[str, Any] = {}
    for k, v in dict(station or {}).items():
        if hasattr(v, "toVariant"):
            v = v.toVariant()
        if isinstance(v, (str, int, float, bool)) or v is None:
            out[str(k)] = v
        elif isinstance(v, (list, tuple)):
            out[str(k)] = [x for x in v if isinstance(x, (str, int, float, bool))]
    return out


def song_item(row: Dict[str, Any]) -> Dict[str, Any]:
    ts = row.get("played_at") or time.time()
    artist, title = row.get("artist") or "", row.get("title") or ""
    return {
        "id": row.get("id"),
        "day": day_label(ts),
        "time": datetime.fromtimestamp(ts).strftime("%H:%M"),
        "artist": artist,
        "title": title,
        "text": f"{artist} — {title}" if artist else title,
        "station": row.get("station_name") or "",
        "stationUuid": row.get("station_uuid") or "",
    }


class LibraryController(QObject):
    favoritesChanged = Signal()

    def __init__(self, db: Database, app: AppController, parent=None) -> None:
        super().__init__(parent)
        self._db = db
        self._app = app
        self._fav = db.favorite_uuids()
        self._fav_pending = False
        self._favorites = DictListModel(STATION_KEYS, self)
        self._recent = DictListModel(STATION_KEYS, self)
        self._songs = DictListModel(SONG_KEYS, self)
        self._song_filter = ""
        self.reload_favorites()
        self.reload_recent()
        self.reload_songs()

    # --- модели ---
    def _get_favorites(self):
        return self._favorites

    def _get_recent(self):
        return self._recent

    def _get_songs(self):
        return self._songs

    favoritesModel = Property(QObject, _get_favorites, constant=True)
    recentModel = Property(QObject, _get_recent, constant=True)
    songsModel = Property(QObject, _get_songs, constant=True)

    def fav_uuids(self) -> set:
        return self._fav

    def decorate(self, station: Dict[str, Any]) -> Dict[str, Any]:
        return decorate_station(station, self._fav)

    # --- загрузка ---
    def reload_favorites(self) -> None:
        self._fav = self._db.favorite_uuids()
        self._favorites.sync_items(self.decorate(s) for s in self._db.list_favorites())

    def reload_recent(self) -> None:
        self._recent.set_items(self.decorate(s) for s in self._db.recent_stations(24))

    def reload_songs(self) -> None:
        self._songs.set_items(song_item(r) for r in self._db.recent_songs(500, query=self._song_filter))

    def add_song_item(self, row: Dict[str, Any]) -> None:
        if self._song_filter:
            text = f"{row.get('artist') or ''} {row.get('title') or ''} {row.get('station_name') or ''}"
            if self._song_filter.casefold() not in text.casefold():
                return
        self._songs.prepend_item(song_item(row), max_len=500)

    @Slot(str)
    def filterSongs(self, text: str) -> None:  # noqa: N802
        text = (text or "").strip()
        if text != self._song_filter:
            self._song_filter = text
            self.reload_songs()

    # --- действия из QML ---
    @Slot(str, result=bool)
    def isFavorite(self, uuid: str) -> bool:  # noqa: N802
        return uuid in self._fav

    @Slot("QVariant", result=bool)
    def toggleFavorite(self, station) -> bool:  # noqa: N802
        """Добавить/убрать станцию. База и множество uuid меняются сразу,
        а модели и интерфейс — на следующем витке цикла событий (после выхода из обработчика клика)."""
        try:
            st = plain_station(station)
            uuid = st.get("uuid")
            if not uuid:
                return False
            if uuid in self._fav:
                self._db.remove_favorite(uuid)
                self._fav.discard(uuid)
                self._app.toast(tr("Удалено из «Мои станции»"))
                result = False
            else:
                self._db.add_favorite(st)
                self._fav.add(uuid)
                self._app.toast(tr("Добавлено в «Мои станции»"))
                result = True
            self._schedule_fav_refresh()
            return result
        except Exception:  # noqa: BLE001
            log.exception("toggleFavorite")
            self._app.toast(tr("Не удалось изменить «Мои станции» — подробности в журнале"))
            return False

    @Slot(str)
    def removeFavorite(self, uuid: str) -> None:  # noqa: N802
        try:
            if uuid in self._fav:
                self._db.remove_favorite(uuid)
                self._fav.discard(uuid)
                self._schedule_fav_refresh()
        except Exception:  # noqa: BLE001
            log.exception("removeFavorite")

    def _schedule_fav_refresh(self) -> None:
        if not self._fav_pending:
            self._fav_pending = True
            QTimer.singleShot(0, self._apply_fav_refresh)

    def _apply_fav_refresh(self) -> None:
        self._fav_pending = False
        try:
            self.reload_favorites()
            self._recent.update_where("isFav", lambda it: it.get("uuid") in self._fav)
        except Exception:  # noqa: BLE001
            log.exception("обновление списка «Мои станции»")
        self.favoritesChanged.emit()

    @Slot()
    def clearHistory(self) -> None:  # noqa: N802
        self._db.clear_history()
        self.reload_recent()
        self.reload_songs()
        self._app.toast(tr("История очищена"))
