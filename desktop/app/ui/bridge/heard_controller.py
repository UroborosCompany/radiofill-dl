"""«Услышано на радио» (ТЗ §7.5, §8): ⭐ отметка песни из эфира и связка «Радио → YouTube».

* ⭐ (кнопка в плеере, на правой панели, в истории; Ctrl+B) сохраняет песню: исполнитель, название, станция, время;
* сразу в фоне ищется трек на YouTube Music — потом «Включить на YouTube» срабатывает мгновенно;
* «Включить на YouTube» работает и для любой песни из истории; радио останавливается, трек играет,
  по окончании (если включено в настройках) — возврат на станцию;
* «Слушать всё» и «Создать плейлист» — из всех найденных треков.
"""

from __future__ import annotations

import logging
import time
from datetime import datetime
from typing import Any, Dict, List, Optional

from PySide6.QtCore import Property, QObject, Signal, Slot

from ...core.db import Database
from ...youtube import match as ytmatch
from ...utils.async_runner import run_async
from .library import day_label, plain_station
from .models import DictListModel
from ...i18n import tr

log = logging.getLogger(__name__)

HEARD_KEYS = ["id", "key", "day", "time", "artist", "title", "text", "station", "stationUuid", "state",
              "matchText", "thumb", "videoId"]
_MONTHS = [tr("января"), tr("февраля"), tr("марта"), tr("апреля"), tr("мая"), tr("июня"),
           tr("июля"), tr("августа"), tr("сентября"), tr("октября"), tr("ноября"), tr("декабря")]


def _item(row: Dict[str, Any], searching: bool = False) -> Dict[str, Any]:
    ts = row.get("starred_at") or time.time()
    artist, title = row.get("artist") or "", row.get("title") or ""
    m = row.get("match") or {}
    state = "searching" if searching else (row.get("match_state") or "")
    return {
        "id": row.get("id"), "key": row.get("key"),
        "day": day_label(ts), "time": datetime.fromtimestamp(ts).strftime("%H:%M"),
        "artist": artist, "title": title, "text": f"{artist} — {title}" if artist else title,
        "station": row.get("station_name") or "", "stationUuid": row.get("station_uuid") or "",
        "state": state,
        "matchText": (f"{m.get('title', '')} — {m.get('artist', '')}" if m else ""),
        "thumb": m.get("thumb") or "" if m else "",
        "videoId": m.get("videoId") or "" if m else "",
    }


class HeardController(QObject):
    changed = Signal()          # список ⭐ изменился
    busyChanged = Signal()
    searchRequested = Signal(str)  # не нашли трек — открыть поиск с этим текстом

    def __init__(self, db: Database, catalog, player, playlists, settings, app, parent=None) -> None:
        super().__init__(parent)
        self._db = db
        self._cat = catalog
        self._player = player
        self._playlists = playlists
        self._settings = settings
        self._app = app
        self._keys = db.starred_keys()
        self._rows: List[Dict[str, Any]] = []
        self._model = DictListModel(HEARD_KEYS, self)
        self._searching: set = set()
        self._match_cache: Dict[str, Optional[Dict[str, Any]]] = {}  # для песен из истории (без ⭐)
        self._busy = ""
        self._rev = 0
        player.songChanged.connect(self.changed)
        player.modeChanged.connect(self.changed)
        self._reload()

    # ---------- свойства ----------
    def _current(self) -> Optional[Dict[str, Any]]:
        p = self._player
        if p.isTrack or not p.hasSong:
            return None
        return {"artist": p.songArtist, "title": p.songTitle, "station": plain_station(p.station)}

    def _current_starred(self) -> bool:
        cur = self._current()
        return bool(cur) and ytmatch.song_key(cur["artist"], cur["title"]) in self._keys

    model = Property(QObject, lambda self: self._model, constant=True)
    count = Property(int, lambda self: len(self._rows), notify=changed)
    rev = Property(int, lambda self: self._rev, notify=changed)
    currentStarred = Property(bool, _current_starred, notify=changed)
    busy = Property(bool, lambda self: bool(self._busy), notify=busyChanged)
    busyText = Property(str, lambda self: self._busy, notify=busyChanged)
    foundCount = Property(int, lambda self: sum(1 for r in self._rows if r.get("match")), notify=changed)

    def _reload(self) -> None:
        self._rows = self._db.list_starred()
        self._keys = {r["key"] for r in self._rows}
        self._model.set_items(_item(r, r["key"] in self._searching) for r in self._rows)
        self._rev += 1
        self.changed.emit()

    # ---------- ⭐ ----------
    @Slot(str, str, result=bool)
    def isStarred(self, artist: str, title: str) -> bool:  # noqa: N802
        return ytmatch.song_key(artist, title) in self._keys

    def star(self, artist: str, title: str, station: Dict[str, Any], raw: str = "") -> None:
        if not title:
            return
        key = ytmatch.song_key(artist, title)
        self._db.star_song(key, artist, title, raw or f"{artist} - {title}", station)
        self._reload()
        self._app.toast(tr("Добавлено в «Услышано на радио»"))
        if key not in self._searching and not any(r["key"] == key and r.get("match_state") for r in self._rows):
            self._match_rows([key])

    def unstar(self, key: str) -> None:
        self._db.unstar_song(key)
        self._reload()

    @Slot(result=bool)
    def toggleCurrent(self) -> bool:  # noqa: N802
        cur = self._current()
        if not cur:
            self._app.toast(tr("Сейчас в эфире нет названия песни") if not self._player.isTrack
                            else tr("Звёздочка отмечает песни из эфира радио. Трек YouTube можно добавить в ♡ (Ctrl+D)"))
            return False
        key = ytmatch.song_key(cur["artist"], cur["title"])
        if key in self._keys:
            self.unstar(key)
            self._app.toast(tr("Убрано из «Услышано на радио»"))
            return False
        self.star(cur["artist"], cur["title"], cur["station"], getattr(self._player, "_raw", "") or "")
        return True

    @Slot(str, str, str, str, result=bool)
    def toggle(self, artist: str, title: str, station_name: str, station_uuid: str) -> bool:
        key = ytmatch.song_key(artist, title)
        if key in self._keys:
            self.unstar(key)
            return False
        self.star(artist, title, self._station_for(station_uuid, station_name))
        return True

    @Slot(str)
    def remove(self, key: str) -> None:
        self.unstar(key)

    @Slot()
    def clearAll(self) -> None:  # noqa: N802
        self._db.clear_starred()
        self._reload()
        self._app.toast(tr("Список «Услышано на радио» очищен"))

    def _station_for(self, uuid: str, name: str) -> Dict[str, Any]:
        cur = plain_station(self._player.station)
        if uuid and cur.get("uuid") == uuid:
            return cur
        return {"uuid": uuid, "name": name}

    # ---------- поиск на YouTube Music ----------
    def _match_rows(self, keys: List[str], then=None) -> None:
        """Найти треки для строк ⭐ (последовательно, в фоне). then(список найденных) — по окончании."""
        todo = [r for r in self._rows if r["key"] in keys]
        if not todo:
            if then:
                then()
            return
        for r in todo:
            self._searching.add(r["key"])
        self._model.update_where("state", lambda it: "searching" if it.get("key") in self._searching else it.get("state"))

        def work():
            out = {}
            for r in todo:
                try:
                    out[r["key"]] = ytmatch.find(self._cat, r.get("artist") or "", r.get("title") or "")
                except Exception as exc:  # noqa: BLE001
                    log.info("Поиск «%s — %s» на YouTube Music: %s", r.get("artist"), r.get("title"), exc)
                    out[r["key"]] = "error"
            return out

        def done(res, err):
            for r in todo:
                self._searching.discard(r["key"])
            if err is None and res:
                for key, track in res.items():
                    if track != "error":
                        self._db.set_star_match(key, track)
            self._reload()
            if then:
                then()

        run_async(work, done)

    @Slot()
    def findAll(self) -> None:  # noqa: N802
        keys = [r["key"] for r in self._rows if not r.get("match")]
        if not keys:
            self._app.toast(tr("Все песни уже найдены на YouTube Music"))
            return
        self._set_busy(tr("Ищем на YouTube Music… ({keys})").format(keys=len(keys)))
        self._match_rows(keys, then=lambda: (self._set_busy(""),
                                             self._app.toast(tr("Найдено на YouTube Music: {foundCount} из {v3}").format(foundCount=self.foundCount, v3=len(self._rows)))))

    def _set_busy(self, text: str) -> None:
        self._busy = text
        self.busyChanged.emit()

    def _found_tracks(self) -> List[Dict[str, Any]]:
        return [dict(r["match"], kind="track") for r in self._rows if r.get("match")]

    def _with_all_matched(self, fn) -> None:
        keys = [r["key"] for r in self._rows if not r.get("match_state")]
        if keys:
            self._set_busy(tr("Ищем на YouTube Music… ({keys})").format(keys=len(keys)))
            self._match_rows(keys, then=lambda: (self._set_busy(""), fn()))
        else:
            fn()

    @Slot()
    def playAll(self) -> None:  # noqa: N802
        def go():
            tracks = self._found_tracks()
            if not tracks:
                self._app.toast(tr("Ни одной песни не нашлось на YouTube Music"))
                return
            self._player.play_tracks(tracks, 0, None, {"kind": "heard", "title": tr("Услышано на радио")})
        self._with_all_matched(go)

    @Slot()
    def createPlaylist(self) -> None:  # noqa: N802
        def go():
            tracks = self._found_tracks()
            if not tracks:
                self._app.toast(tr("Ни одной песни не нашлось на YouTube Music"))
                return
            d = datetime.now()
            base = tr("Услышано на радио — {day} {v3}").format(day=d.day, v3=_MONTHS[d.month - 1])
            names = {str(p.get("name")) for p in self._db.list_playlists()}
            name, n = base, 2
            while name in names:
                name, n = f"{base} ({n})", n + 1
            self._playlists.createWithTracks(name, tracks)
        self._with_all_matched(go)

    # ---------- «Включить на YouTube» ----------
    @Slot()
    def playCurrent(self) -> None:  # noqa: N802
        cur = self._current()
        if not cur:
            self._app.toast(tr("Сейчас в эфире нет названия песни"))
            return
        self.play(cur["artist"], cur["title"])

    @Slot(str, str)
    def play(self, artist: str, title: str) -> None:
        """Найти песню на YouTube Music и включить; радио останавливается, станция запоминается для возврата."""
        key = ytmatch.song_key(artist, title)
        back = plain_station(self._player.station) if not self._player.isTrack and self._player.hasStation else {}
        row = next((r for r in self._rows if r["key"] == key), None)
        if row and row.get("match"):
            self._player.play_from_radio(dict(row["match"], kind="track"), back)
            return
        if key in self._match_cache:
            self._play_found(self._match_cache[key], artist, title, back)
            return
        self._app.toast(tr("Ищем «{title}» на YouTube Music…").format(title=title))

        def done(track, err):
            if err is not None:
                self._app.toast(f"YouTube Music: {err}")
                return
            self._match_cache[key] = track
            if row:
                self._db.set_star_match(key, track)
                self._reload()
            self._play_found(track, artist, title, back)

        run_async(ytmatch.find, done, self._cat, artist, title)

    def _play_found(self, track: Optional[Dict[str, Any]], artist: str, title: str, back: Dict[str, Any]) -> None:
        if not track:
            self._app.toast(tr("Точного совпадения на YouTube Music нет — открыт поиск"))
            self.searchRequested.emit(" ".join(x for x in (artist, title) if x))
            return
        self._player.play_from_radio(dict(track, kind="track"), back)
