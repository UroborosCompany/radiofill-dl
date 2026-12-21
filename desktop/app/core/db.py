"""SQLite-хранилище: настройки, избранное, история станций и песен, плейлисты и любимые треки YouTube."""

from __future__ import annotations

import json
import sqlite3
import threading
import time
from pathlib import Path
from typing import Any, Dict, List, Optional

SCHEMA_VERSION = 7

SCHEMA = """
CREATE TABLE IF NOT EXISTS settings(
    key   TEXT PRIMARY KEY,
    value TEXT NOT NULL
);
CREATE TABLE IF NOT EXISTS station_groups(
    id       INTEGER PRIMARY KEY AUTOINCREMENT,
    name     TEXT NOT NULL,
    position INTEGER DEFAULT 0
);
CREATE TABLE IF NOT EXISTS favorites(
    uuid          TEXT PRIMARY KEY,
    data          TEXT NOT NULL,
    group_id      INTEGER,
    note          TEXT DEFAULT '',
    position      INTEGER DEFAULT 0,
    added_at      REAL,
    last_played   REAL,
    volume_offset REAL DEFAULT 0,
    eq_preset     TEXT
);
CREATE TABLE IF NOT EXISTS history_stations(
    id         INTEGER PRIMARY KEY AUTOINCREMENT,
    uuid       TEXT,
    data       TEXT,
    started_at REAL,
    duration   REAL DEFAULT 0
);
CREATE TABLE IF NOT EXISTS history_songs(
    id           INTEGER PRIMARY KEY AUTOINCREMENT,
    artist       TEXT,
    title        TEXT,
    raw          TEXT,
    station_uuid TEXT,
    station_name TEXT,
    played_at    REAL
);
CREATE INDEX IF NOT EXISTS ix_songs_time    ON history_songs(played_at);
CREATE INDEX IF NOT EXISTS ix_songs_station ON history_songs(station_uuid, played_at);
CREATE INDEX IF NOT EXISTS ix_stations_time ON history_stations(started_at);
CREATE TABLE IF NOT EXISTS eq_presets(
    id         INTEGER PRIMARY KEY AUTOINCREMENT,
    name       TEXT NOT NULL UNIQUE,
    gains      TEXT NOT NULL,
    preamp     REAL DEFAULT 0,
    created_at REAL
);
CREATE TABLE IF NOT EXISTS station_prefs(
    uuid          TEXT PRIMARY KEY,
    volume_offset REAL DEFAULT 0,
    eq_preset     TEXT
);
CREATE TABLE IF NOT EXISTS liked_tracks(
    video_id TEXT PRIMARY KEY,
    data     TEXT NOT NULL,
    added_at REAL
);
CREATE TABLE IF NOT EXISTS playlists(
    id         INTEGER PRIMARY KEY AUTOINCREMENT,
    name       TEXT NOT NULL,
    source     TEXT DEFAULT '',
    created_at REAL,
    updated_at REAL
);
CREATE TABLE IF NOT EXISTS playlist_tracks(
    id          INTEGER PRIMARY KEY AUTOINCREMENT,
    playlist_id INTEGER NOT NULL REFERENCES playlists(id) ON DELETE CASCADE,
    position    INTEGER DEFAULT 0,
    video_id    TEXT NOT NULL,
    data        TEXT NOT NULL,
    added_at    REAL
);
CREATE INDEX IF NOT EXISTS ix_pl_tracks ON playlist_tracks(playlist_id, position);
CREATE TABLE IF NOT EXISTS history_tracks(
    id        INTEGER PRIMARY KEY AUTOINCREMENT,
    video_id  TEXT NOT NULL,
    data      TEXT NOT NULL,
    played_at REAL
);
CREATE INDEX IF NOT EXISTS ix_tracks_time ON history_tracks(played_at);
CREATE TABLE IF NOT EXISTS track_positions(
    video_id   TEXT PRIMARY KEY,
    position   REAL,
    updated_at REAL
);
CREATE TABLE IF NOT EXISTS lyrics_cache(
    key        TEXT PRIMARY KEY,   -- yt:<videoId> или s:<исполнитель>|<название>
    source     TEXT,               -- lrclib / ytmusic / file / manual / none
    data       TEXT,               -- исходник: {"kind": "lrc|lyricsfile|plain", "text": ..., ...}
    "offset"   REAL DEFAULT 0,     -- сдвиг, заданный пользователем
    vocals     TEXT,               -- разметка «За голосом» (этап 6)
    updated_at REAL
);
CREATE TABLE IF NOT EXISTS starred_songs(
    id           INTEGER PRIMARY KEY AUTOINCREMENT,
    key          TEXT NOT NULL UNIQUE, -- нормализованные «исполнитель|название»
    artist       TEXT,
    title        TEXT,
    raw          TEXT,
    station_uuid TEXT,
    station_name TEXT,
    station      TEXT,                 -- станция целиком (JSON), чтобы вернуться на неё
    starred_at   REAL,
    match        TEXT,                 -- найденный трек YouTube Music (JSON) или NULL
    match_state  TEXT DEFAULT ''       -- '' — не искали, found, none
);
CREATE INDEX IF NOT EXISTS ix_starred_time ON starred_songs(starred_at);
CREATE TABLE IF NOT EXISTS recordings(
    id           INTEGER PRIMARY KEY AUTOINCREMENT,
    kind         TEXT,                 -- full (весь эфир) / song (песня)
    path         TEXT,
    station_uuid TEXT,
    station_name TEXT,
    station      TEXT,                 -- JSON
    artist       TEXT,
    title        TEXT,
    key          TEXT,                 -- нормализованные «исполнитель|название» (песни)
    started_at   REAL,
    duration     REAL DEFAULT 0,
    size         INTEGER DEFAULT 0,
    fmt          TEXT,
    incomplete   INTEGER DEFAULT 0,
    thumb        TEXT,
    songs        TEXT,                 -- «Весь эфир»: JSON [{t, artist, title}]
    state        TEXT DEFAULT 'done'   -- recording / done
);
CREATE INDEX IF NOT EXISTS ix_rec_time ON recordings(started_at);
CREATE INDEX IF NOT EXISTS ix_rec_key ON recordings(key);
CREATE TABLE IF NOT EXISTS record_schedules(
    id           INTEGER PRIMARY KEY AUTOINCREMENT,
    station      TEXT,                 -- JSON
    station_name TEXT,
    start_min    INTEGER,
    end_min      INTEGER,
    days         INTEGER DEFAULT 0,    -- маска Пн=1 … Вс=64; 0 — разово (once_date)
    once_date    TEXT,
    mode         TEXT DEFAULT 'full',
    enabled      INTEGER DEFAULT 1,
    last_run     TEXT,
    created_at   REAL
);
CREATE TABLE IF NOT EXISTS alarms(
    id           INTEGER PRIMARY KEY AUTOINCREMENT,
    label        TEXT DEFAULT '',
    time_min     INTEGER,              -- минуты от полуночи
    days         INTEGER DEFAULT 0,    -- маска Пн=1 … Вс=64; 0 — разово (once_date)
    once_date    TEXT,
    source       TEXT,                 -- JSON: {kind: station|playlist|liked, station?, id?, name}
    volume       REAL DEFAULT 35,
    fade_min     INTEGER DEFAULT 3,
    wake         INTEGER DEFAULT 1,    -- будить компьютер из сна
    shuffle      INTEGER DEFAULT 0,
    enabled      INTEGER DEFAULT 1,
    last_run     TEXT,
    created_at   REAL
);
"""

# поля трека, которые сохраняются в базе (служебные — qid, isLiked… — нет)
TRACK_FIELDS = ("videoId", "title", "artist", "artistId", "album", "albumId", "duration", "durationSec",
                "thumb", "cover", "isVideo", "explicit")


def _track_data(track: Dict[str, Any]) -> str:
    return json.dumps({k: track.get(k) for k in TRACK_FIELDS if track.get(k) not in (None, "")}, ensure_ascii=False)


def _track_row(data: str, **extra: Any) -> Dict[str, Any]:
    try:
        t = json.loads(data)
    except (TypeError, ValueError):
        t = {}
    t.setdefault("kind", "track")
    for k in ("title", "artist", "artistId", "album", "albumId", "duration", "thumb", "cover"):
        t.setdefault(k, "")
    t.setdefault("durationSec", 0)
    t.setdefault("isVideo", False)
    t.setdefault("explicit", False)
    t.update(extra)
    return t


class Database:
    def __init__(self, path: Path | str) -> None:
        self.path = str(path)
        self._lock = threading.RLock()
        self.conn = sqlite3.connect(self.path, check_same_thread=False)
        self.conn.row_factory = sqlite3.Row
        self.conn.execute("PRAGMA journal_mode=WAL")
        self.conn.execute("PRAGMA foreign_keys=ON")
        self.conn.executescript(SCHEMA)
        version = self.conn.execute("PRAGMA user_version").fetchone()[0]
        if version < SCHEMA_VERSION:
            self._migrate(version)
            self.conn.execute(f"PRAGMA user_version={SCHEMA_VERSION}")
        self.conn.commit()

    def _migrate(self, version: int) -> None:
        if 1 <= version < 2:
            # v2: настройки звука станций переехали в station_prefs (работают и не для избранного)
            self.conn.execute(
                "INSERT OR IGNORE INTO station_prefs(uuid, volume_offset, eq_preset) "
                "SELECT uuid, volume_offset, eq_preset FROM favorites "
                "WHERE COALESCE(volume_offset, 0) != 0 OR eq_preset IS NOT NULL"
            )

    def close(self) -> None:
        with self._lock:
            self.conn.close()

    def _exec(self, sql: str, params: tuple = ()) -> sqlite3.Cursor:
        with self._lock:
            cur = self.conn.execute(sql, params)
            self.conn.commit()
            return cur

    def _query(self, sql: str, params: tuple = ()) -> List[sqlite3.Row]:
        with self._lock:
            return self.conn.execute(sql, params).fetchall()

    # ---------- настройки ----------
    def get_setting(self, key: str, default: Any = None) -> Any:
        rows = self._query("SELECT value FROM settings WHERE key=?", (key,))
        if not rows:
            return default
        try:
            return json.loads(rows[0]["value"])
        except (TypeError, ValueError):
            return default

    def set_setting(self, key: str, value: Any) -> None:
        self._exec(
            "INSERT INTO settings(key, value) VALUES(?, ?) ON CONFLICT(key) DO UPDATE SET value=excluded.value",
            (key, json.dumps(value, ensure_ascii=False)),
        )

    # ---------- избранное ----------
    def list_favorites(self) -> List[Dict[str, Any]]:
        rows = self._query("SELECT * FROM favorites ORDER BY position ASC, added_at DESC")
        out = []
        for r in rows:
            st = json.loads(r["data"])
            st.update({"note": r["note"] or "", "lastPlayed": r["last_played"] or 0, "groupId": r["group_id"]})
            out.append(st)
        return out

    def favorite_uuids(self) -> set:
        return {r["uuid"] for r in self._query("SELECT uuid FROM favorites")}

    def add_favorite(self, station: Dict[str, Any]) -> None:
        data = {k: v for k, v in station.items() if k not in ("isFav", "subtitle", "metaText", "note", "lastPlayed", "groupId")}
        top = self._query("SELECT MIN(position) AS p FROM favorites")[0]["p"]
        position = (top if top is not None else 0) - 1
        self._exec(
            "INSERT INTO favorites(uuid, data, position, added_at) VALUES(?, ?, ?, ?) "
            "ON CONFLICT(uuid) DO UPDATE SET data=excluded.data",
            (station["uuid"], json.dumps(data, ensure_ascii=False), position, time.time()),
        )

    def remove_favorite(self, uuid: str) -> None:
        self._exec("DELETE FROM favorites WHERE uuid=?", (uuid,))

    def touch_favorite(self, uuid: str) -> None:
        self._exec("UPDATE favorites SET last_played=? WHERE uuid=?", (time.time(), uuid))

    # ---------- история станций ----------
    def add_station_play(self, station: Dict[str, Any]) -> int:
        data = {k: v for k, v in station.items() if k not in ("isFav", "subtitle", "metaText")}
        cur = self._exec(
            "INSERT INTO history_stations(uuid, data, started_at) VALUES(?, ?, ?)",
            (station.get("uuid", ""), json.dumps(data, ensure_ascii=False), time.time()),
        )
        return int(cur.lastrowid)

    def set_station_play_duration(self, play_id: int, duration: float) -> None:
        self._exec("UPDATE history_stations SET duration=? WHERE id=?", (max(0.0, duration), play_id))

    def recent_stations(self, limit: int = 20) -> List[Dict[str, Any]]:
        rows = self._query(
            "SELECT data, MAX(started_at) AS last FROM history_stations "
            "GROUP BY uuid ORDER BY last DESC LIMIT ?",
            (limit,),
        )
        return [json.loads(r["data"]) for r in rows]

    def listening_seconds(self, uuid: str) -> float:
        rows = self._query("SELECT SUM(duration) AS s FROM history_stations WHERE uuid=?", (uuid,))
        return float(rows[0]["s"] or 0)

    # ---------- история песен ----------
    def add_song(self, artist: str, title: str, raw: str, station: Dict[str, Any]) -> Optional[int]:
        """Записать песню. Повтор той же строки на той же станции в течение 10 минут игнорируется."""
        uuid = station.get("uuid", "")
        last = self._query(
            "SELECT raw, played_at FROM history_songs WHERE station_uuid=? ORDER BY played_at DESC LIMIT 1",
            (uuid,),
        )
        now = time.time()
        if last and last[0]["raw"] == raw and now - (last[0]["played_at"] or 0) < 600:
            return None
        cur = self._exec(
            "INSERT INTO history_songs(artist, title, raw, station_uuid, station_name, played_at) VALUES(?, ?, ?, ?, ?, ?)",
            (artist, title, raw, uuid, station.get("name", ""), now),
        )
        return int(cur.lastrowid)

    def recent_songs(self, limit: int = 300, station_uuid: Optional[str] = None,
                     query: str = "") -> List[Dict[str, Any]]:
        if query:
            # LIKE в SQLite не понимает регистр кириллицы — фильтруем в Python
            q = query.casefold().strip()
            rows = self._query("SELECT * FROM history_songs ORDER BY played_at DESC LIMIT 5000")
            out = [dict(r) for r in rows
                   if q in f"{r['artist'] or ''} {r['title'] or ''} {r['station_name'] or ''}".casefold()]
            return out[:limit]
        if station_uuid:
            rows = self._query(
                "SELECT * FROM history_songs WHERE station_uuid=? ORDER BY played_at DESC LIMIT ?",
                (station_uuid, limit),
            )
        else:
            rows = self._query("SELECT * FROM history_songs ORDER BY played_at DESC LIMIT ?", (limit,))
        return [dict(r) for r in rows]

    def clear_history(self) -> None:
        with self._lock:
            self.conn.execute("DELETE FROM history_songs")
            self.conn.execute("DELETE FROM history_stations")
            self.conn.commit()

    # ---------- пресеты эквалайзера ----------
    def list_eq_presets(self) -> List[Dict[str, Any]]:
        rows = self._query("SELECT name, gains, preamp FROM eq_presets ORDER BY created_at, id")
        out = []
        for r in rows:
            try:
                gains = [float(x) for x in json.loads(r["gains"])]
            except (ValueError, TypeError):
                continue
            out.append({"name": r["name"], "gains": gains, "preamp": float(r["preamp"] or 0)})
        return out

    def save_eq_preset(self, name: str, gains: List[float], preamp: float = 0.0) -> None:
        self._exec(
            "INSERT INTO eq_presets(name, gains, preamp, created_at) VALUES(?, ?, ?, ?) "
            "ON CONFLICT(name) DO UPDATE SET gains=excluded.gains, preamp=excluded.preamp",
            (name, json.dumps([float(g) for g in gains]), float(preamp), time.time()),
        )

    def rename_eq_preset(self, old: str, new: str) -> None:
        self._exec("UPDATE eq_presets SET name=? WHERE name=?", (new, old))
        self._exec("UPDATE station_prefs SET eq_preset=? WHERE eq_preset=?", (new, old))

    def delete_eq_preset(self, name: str) -> None:
        self._exec("DELETE FROM eq_presets WHERE name=?", (name,))
        self._exec("UPDATE station_prefs SET eq_preset=NULL WHERE eq_preset=?", (name,))

    # ---------- звук отдельных станций ----------
    def get_station_prefs(self, uuid: str) -> Dict[str, Any]:
        rows = self._query("SELECT volume_offset, eq_preset FROM station_prefs WHERE uuid=?", (uuid,))
        if not rows:
            return {"volume_offset": 0.0, "eq_preset": None}
        return {"volume_offset": float(rows[0]["volume_offset"] or 0), "eq_preset": rows[0]["eq_preset"]}

    def set_station_pref(self, uuid: str, **values: Any) -> None:
        cur = self.get_station_prefs(uuid)
        cur.update({k: v for k, v in values.items() if k in ("volume_offset", "eq_preset")})
        if not cur["volume_offset"] and not cur["eq_preset"]:
            self._exec("DELETE FROM station_prefs WHERE uuid=?", (uuid,))
            return
        self._exec(
            "INSERT INTO station_prefs(uuid, volume_offset, eq_preset) VALUES(?, ?, ?) "
            "ON CONFLICT(uuid) DO UPDATE SET volume_offset=excluded.volume_offset, eq_preset=excluded.eq_preset",
            (uuid, float(cur["volume_offset"] or 0), cur["eq_preset"]),
        )

    # ---------- любимые треки ----------
    def liked_ids(self) -> set:
        return {r["video_id"] for r in self._query("SELECT video_id FROM liked_tracks")}

    def list_liked(self) -> List[Dict[str, Any]]:
        rows = self._query("SELECT data, added_at FROM liked_tracks ORDER BY added_at DESC")
        return [_track_row(r["data"], addedAt=r["added_at"]) for r in rows]

    def set_liked(self, track: Dict[str, Any], liked: bool) -> None:
        if liked:
            self._exec("INSERT INTO liked_tracks(video_id, data, added_at) VALUES(?, ?, ?) "
                       "ON CONFLICT(video_id) DO UPDATE SET data=excluded.data",
                       (track["videoId"], _track_data(track), time.time()))
        else:
            self._exec("DELETE FROM liked_tracks WHERE video_id=?", (track["videoId"],))

    # ---------- плейлисты ----------
    def list_playlists(self) -> List[Dict[str, Any]]:
        rows = self._query(
            "SELECT p.id, p.name, p.source, p.updated_at, COUNT(t.id) AS cnt, "
            "(SELECT data FROM playlist_tracks WHERE playlist_id=p.id ORDER BY position, id LIMIT 1) AS first "
            "FROM playlists p LEFT JOIN playlist_tracks t ON t.playlist_id=p.id "
            "GROUP BY p.id ORDER BY p.updated_at DESC, p.id DESC")
        out = []
        for r in rows:
            first = _track_row(r["first"]) if r["first"] else {}
            out.append({"id": int(r["id"]), "name": r["name"], "source": r["source"] or "", "count": int(r["cnt"]),
                        "thumb": first.get("thumb", ""), "cover": first.get("cover", "")})
        return out

    def get_playlist(self, playlist_id: int) -> Optional[Dict[str, Any]]:
        rows = self._query("SELECT id, name, source FROM playlists WHERE id=?", (playlist_id,))
        return dict(rows[0]) if rows else None

    def create_playlist(self, name: str, source: str = "") -> int:
        now = time.time()
        cur = self._exec("INSERT INTO playlists(name, source, created_at, updated_at) VALUES(?, ?, ?, ?)",
                         (name, source, now, now))
        return int(cur.lastrowid)

    def rename_playlist(self, playlist_id: int, name: str) -> None:
        self._exec("UPDATE playlists SET name=?, updated_at=? WHERE id=?", (name, time.time(), playlist_id))

    def delete_playlist(self, playlist_id: int) -> None:
        with self._lock:
            self.conn.execute("DELETE FROM playlist_tracks WHERE playlist_id=?", (playlist_id,))
            self.conn.execute("DELETE FROM playlists WHERE id=?", (playlist_id,))
            self.conn.commit()

    def playlist_tracks(self, playlist_id: int) -> List[Dict[str, Any]]:
        rows = self._query("SELECT id, data FROM playlist_tracks WHERE playlist_id=? ORDER BY position, id",
                           (playlist_id,))
        return [_track_row(r["data"], rowId=int(r["id"])) for r in rows]

    def add_to_playlist(self, playlist_id: int, tracks: List[Dict[str, Any]], skip_duplicates: bool = True) -> int:
        """Добавить треки в конец плейлиста. Возвращает, сколько добавлено."""
        with self._lock:
            have = {r[0] for r in self.conn.execute(
                "SELECT video_id FROM playlist_tracks WHERE playlist_id=?", (playlist_id,))} if skip_duplicates else set()
            top = self.conn.execute("SELECT MAX(position) FROM playlist_tracks WHERE playlist_id=?",
                                    (playlist_id,)).fetchone()[0]
            pos = (top if top is not None else -1) + 1
            now = time.time()
            added = 0
            for t in tracks:
                vid = t.get("videoId")
                if not vid or vid in have:
                    continue
                have.add(vid)
                self.conn.execute("INSERT INTO playlist_tracks(playlist_id, position, video_id, data, added_at) "
                                  "VALUES(?, ?, ?, ?, ?)", (playlist_id, pos, vid, _track_data(t), now))
                pos += 1
                added += 1
            self.conn.execute("UPDATE playlists SET updated_at=? WHERE id=?", (now, playlist_id))
            self.conn.commit()
            return added

    def remove_from_playlist(self, playlist_id: int, row_id: int) -> None:
        self._exec("DELETE FROM playlist_tracks WHERE id=? AND playlist_id=?", (row_id, playlist_id))
        self._exec("UPDATE playlists SET updated_at=? WHERE id=?", (time.time(), playlist_id))

    def move_in_playlist(self, playlist_id: int, src: int, dst: int) -> None:
        """Переставить трек с позиции src на dst (индексы в текущем порядке)."""
        with self._lock:
            ids = [r[0] for r in self.conn.execute(
                "SELECT id FROM playlist_tracks WHERE playlist_id=? ORDER BY position, id", (playlist_id,))]
            if not (0 <= src < len(ids) and 0 <= dst < len(ids)) or src == dst:
                return
            ids.insert(dst, ids.pop(src))
            self.conn.executemany("UPDATE playlist_tracks SET position=? WHERE id=?",
                                  [(i, rid) for i, rid in enumerate(ids)])
            self.conn.commit()

    # ---------- история треков ----------
    def add_track_play(self, track: Dict[str, Any]) -> None:
        """Записать прослушивание. Повтор того же трека подряд в течение 10 минут не дублируется."""
        last = self._query("SELECT video_id, played_at FROM history_tracks ORDER BY played_at DESC LIMIT 1")
        now = time.time()
        if last and last[0]["video_id"] == track["videoId"] and now - (last[0]["played_at"] or 0) < 600:
            return
        self._exec("INSERT INTO history_tracks(video_id, data, played_at) VALUES(?, ?, ?)",
                   (track["videoId"], _track_data(track), now))

    def recent_tracks(self, limit: int = 50, unique: bool = True) -> List[Dict[str, Any]]:
        if unique:
            rows = self._query("SELECT data, MAX(played_at) AS last FROM history_tracks GROUP BY video_id "
                               "ORDER BY last DESC LIMIT ?", (limit,))
            return [_track_row(r["data"], playedAt=r["last"]) for r in rows]
        rows = self._query("SELECT data, played_at FROM history_tracks ORDER BY played_at DESC LIMIT ?", (limit,))
        return [_track_row(r["data"], playedAt=r["played_at"]) for r in rows]

    def clear_track_history(self) -> None:
        self._exec("DELETE FROM history_tracks")

    # ---------- позиция в длинных треках ----------
    def get_track_position(self, video_id: str) -> float:
        rows = self._query("SELECT position FROM track_positions WHERE video_id=?", (video_id,))
        return float(rows[0]["position"] or 0) if rows else 0.0

    # ---------- «Услышано на радио» (⭐) ----------
    def star_song(self, key: str, artist: str, title: str, raw: str, station: Dict[str, Any]) -> int:
        st = {k: v for k, v in (station or {}).items() if isinstance(v, (str, int, float, bool, list)) or v is None}
        self._exec("INSERT INTO starred_songs(key, artist, title, raw, station_uuid, station_name, station, starred_at) "
                   "VALUES(?, ?, ?, ?, ?, ?, ?, ?) ON CONFLICT(key) DO UPDATE SET starred_at=excluded.starred_at, "
                   "station_uuid=excluded.station_uuid, station_name=excluded.station_name, station=excluded.station",
                   (key, artist, title, raw, st.get("uuid", ""), st.get("name", ""),
                    json.dumps(st, ensure_ascii=False), time.time()))
        return int(self._query("SELECT id FROM starred_songs WHERE key=?", (key,))[0]["id"])

    def unstar_song(self, key: str) -> None:
        self._exec("DELETE FROM starred_songs WHERE key=?", (key,))

    def starred_keys(self) -> set:
        return {r["key"] for r in self._query("SELECT key FROM starred_songs")}

    def list_starred(self) -> List[Dict[str, Any]]:
        out = []
        for r in self._query("SELECT * FROM starred_songs ORDER BY starred_at DESC"):
            d = dict(r)
            for k in ("station", "match"):
                try:
                    d[k] = json.loads(d[k]) if d.get(k) else None
                except (TypeError, ValueError):
                    d[k] = None
            out.append(d)
        return out

    def set_star_match(self, key: str, track: Optional[Dict[str, Any]]) -> None:
        self._exec("UPDATE starred_songs SET match=?, match_state=? WHERE key=?",
                   (_track_data(track) if track else None, "found" if track else "none", key))

    def clear_starred(self) -> None:
        self._exec("DELETE FROM starred_songs")

    # ---------- записи эфира ----------
    _REC_FIELDS = ("kind", "path", "station_uuid", "station_name", "station", "artist", "title", "key", "started_at",
                   "duration", "size", "fmt", "incomplete", "thumb", "songs", "state")

    @staticmethod
    def _rec_value(k: str, v: Any) -> Any:
        if k in ("station", "songs") and not isinstance(v, (str, type(None))):
            return json.dumps(v, ensure_ascii=False)
        if k == "incomplete":
            return int(bool(v))
        return v

    def add_recording(self, **fields: Any) -> int:
        keys = [k for k in self._REC_FIELDS if k in fields]
        cur = self._exec(f"INSERT INTO recordings({', '.join(keys)}) VALUES({', '.join('?' * len(keys))})",
                         tuple(self._rec_value(k, fields[k]) for k in keys))
        return int(cur.lastrowid)

    def update_recording(self, rec_id: int, **fields: Any) -> None:
        keys = [k for k in self._REC_FIELDS if k in fields]
        if keys:
            self._exec(f"UPDATE recordings SET {', '.join(k + '=?' for k in keys)} WHERE id=?",
                       tuple(self._rec_value(k, fields[k]) for k in keys) + (rec_id,))

    @staticmethod
    def _rec_row(r: sqlite3.Row) -> Dict[str, Any]:
        d = dict(r)
        for k in ("station", "songs"):
            try:
                d[k] = json.loads(d[k]) if d.get(k) else ([] if k == "songs" else {})
            except (TypeError, ValueError):
                d[k] = [] if k == "songs" else {}
        return d

    def list_recordings(self, limit: int = 2000) -> List[Dict[str, Any]]:
        return [self._rec_row(r) for r in
                self._query("SELECT * FROM recordings ORDER BY started_at DESC, id DESC LIMIT ?", (limit,))]

    def get_recording(self, rec_id: int) -> Optional[Dict[str, Any]]:
        rows = self._query("SELECT * FROM recordings WHERE id=?", (rec_id,))
        return self._rec_row(rows[0]) if rows else None

    def delete_recording(self, rec_id: int) -> None:
        self._exec("DELETE FROM recordings WHERE id=?", (rec_id,))

    def find_song_recordings(self, key: str) -> List[Dict[str, Any]]:
        return [self._rec_row(r) for r in
                self._query("SELECT * FROM recordings WHERE kind='song' AND key=? ORDER BY started_at DESC", (key,))]

    def unfinished_recordings(self) -> List[Dict[str, Any]]:
        return [self._rec_row(r) for r in self._query("SELECT * FROM recordings WHERE state='recording'")]

    # ---------- расписание записей ----------
    _SCHED_FIELDS = ("station", "station_name", "start_min", "end_min", "days", "once_date", "mode", "enabled",
                     "last_run")

    def add_schedule(self, **fields: Any) -> int:
        keys = [k for k in self._SCHED_FIELDS if k in fields]
        vals = [json.dumps(fields[k], ensure_ascii=False) if k == "station" and not isinstance(fields[k], str)
                else fields[k] for k in keys]
        cur = self._exec(f"INSERT INTO record_schedules({', '.join(keys)}, created_at) "
                         f"VALUES({', '.join('?' * len(keys))}, ?)", tuple(vals) + (time.time(),))
        return int(cur.lastrowid)

    def update_schedule(self, sid: int, **fields: Any) -> None:
        keys = [k for k in self._SCHED_FIELDS if k in fields]
        if not keys:
            return
        vals = [json.dumps(fields[k], ensure_ascii=False) if k == "station" and not isinstance(fields[k], str)
                else fields[k] for k in keys]
        self._exec(f"UPDATE record_schedules SET {', '.join(k + '=?' for k in keys)} WHERE id=?", tuple(vals) + (sid,))

    def list_schedules(self) -> List[Dict[str, Any]]:
        out = []
        for r in self._query("SELECT * FROM record_schedules ORDER BY start_min, id"):
            d = dict(r)
            try:
                d["station"] = json.loads(d["station"]) if d.get("station") else {}
            except (TypeError, ValueError):
                d["station"] = {}
            out.append(d)
        return out

    def delete_schedule(self, sid: int) -> None:
        self._exec("DELETE FROM record_schedules WHERE id=?", (sid,))

    # ---------- будильники ----------
    _ALARM_FIELDS = ("label", "time_min", "days", "once_date", "source", "volume", "fade_min", "wake", "shuffle",
                     "enabled", "last_run")

    @staticmethod
    def _alarm_value(k: str, v: Any) -> Any:
        if k == "source" and not isinstance(v, (str, type(None))):
            return json.dumps(v, ensure_ascii=False)
        if k in ("wake", "shuffle", "enabled") and isinstance(v, bool):
            return int(v)
        return v

    def add_alarm(self, **fields: Any) -> int:
        keys = [k for k in self._ALARM_FIELDS if k in fields]
        cur = self._exec(f"INSERT INTO alarms({', '.join(keys)}, created_at) VALUES({', '.join('?' * len(keys))}, ?)",
                         tuple(self._alarm_value(k, fields[k]) for k in keys) + (time.time(),))
        return int(cur.lastrowid)

    def update_alarm(self, aid: int, **fields: Any) -> None:
        keys = [k for k in self._ALARM_FIELDS if k in fields]
        if keys:
            self._exec(f"UPDATE alarms SET {', '.join(k + '=?' for k in keys)} WHERE id=?",
                       tuple(self._alarm_value(k, fields[k]) for k in keys) + (aid,))

    def list_alarms(self) -> List[Dict[str, Any]]:
        out = []
        for r in self._query("SELECT * FROM alarms ORDER BY time_min, id"):
            d = dict(r)
            try:
                d["source"] = json.loads(d["source"]) if d.get("source") else {}
            except (TypeError, ValueError):
                d["source"] = {}
            out.append(d)
        return out

    def delete_alarm(self, aid: int) -> None:
        self._exec("DELETE FROM alarms WHERE id=?", (aid,))

    # ---------- кэш текстов песен ----------
    def get_lyrics(self, key: str) -> Optional[Dict[str, Any]]:
        rows = self._query('SELECT source, data, "offset", vocals, updated_at FROM lyrics_cache WHERE key=?', (key,))
        if not rows:
            return None
        r = rows[0]
        try:
            data = json.loads(r["data"]) if r["data"] else None
        except (TypeError, ValueError):
            data = None
        return {"source": r["source"] or "", "data": data, "offset": float(r["offset"] or 0),
                "vocals": r["vocals"], "updatedAt": float(r["updated_at"] or 0)}

    def set_lyrics(self, key: str, source: str, data: Optional[Dict[str, Any]]) -> None:
        """Сохранить текст (data=None — «не найден», чтобы не искать заново при каждом запуске)."""
        self._exec('INSERT INTO lyrics_cache(key, source, data, updated_at) VALUES(?, ?, ?, ?) '
                   'ON CONFLICT(key) DO UPDATE SET source=excluded.source, data=excluded.data, '
                   'updated_at=excluded.updated_at',
                   (key, source, json.dumps(data, ensure_ascii=False) if data else None, time.time()))
        self._exec("DELETE FROM lyrics_cache WHERE key NOT IN "
                   "(SELECT key FROM lyrics_cache ORDER BY updated_at DESC LIMIT 3000)")

    def set_lyrics_offset(self, key: str, offset: float) -> None:
        self._exec('INSERT INTO lyrics_cache(key, source, data, "offset", updated_at) VALUES(?, NULL, NULL, ?, ?) '
                   'ON CONFLICT(key) DO UPDATE SET "offset"=excluded."offset"',
                   (key, float(offset), time.time()))

    def delete_lyrics(self, key: str) -> None:
        self._exec("DELETE FROM lyrics_cache WHERE key=?", (key,))

    def clear_lyrics_cache(self) -> None:
        self._exec('DELETE FROM lyrics_cache WHERE COALESCE("offset", 0) = 0')
        self._exec("UPDATE lyrics_cache SET data=NULL, source=NULL")

    def lyrics_cache_count(self) -> int:
        return int(self._query("SELECT COUNT(*) AS n FROM lyrics_cache WHERE data IS NOT NULL")[0]["n"])

    def set_track_position(self, video_id: str, position: float) -> None:
        if position <= 0:
            self._exec("DELETE FROM track_positions WHERE video_id=?", (video_id,))
            return
        self._exec("INSERT INTO track_positions(video_id, position, updated_at) VALUES(?, ?, ?) "
                   "ON CONFLICT(video_id) DO UPDATE SET position=excluded.position, updated_at=excluded.updated_at",
                   (video_id, float(position), time.time()))
        # храним не больше 200 последних
        self._exec("DELETE FROM track_positions WHERE video_id NOT IN "
                   "(SELECT video_id FROM track_positions ORDER BY updated_at DESC LIMIT 200)")
