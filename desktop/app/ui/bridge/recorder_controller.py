"""Запись эфира для интерфейса (ТЗ §5.1): ⏺ / Ctrl+R, активные записи, вкладка «Записи», расписание, FFmpeg."""

from __future__ import annotations

import logging
import os
import queue
import subprocess
import sys
import time
from datetime import datetime, timedelta
from pathlib import Path
from typing import Any, Dict, List, Optional

from PySide6.QtCore import Property, QObject, QTimer, QUrl, Signal, Slot
from PySide6.QtGui import QDesktopServices

from ...core.db import Database
from ...recorder import ffmpeg
from ...recorder import files as rf
from ...recorder.schedule import describe, next_start, occurrence
from ...recorder.session import MODE_FULL, MODE_SONGS, MODE_STARRED, Part, RecordSession, cleanup_tmp
from ...recorder.tags import build_id3
from ...services import windows
from ...utils.async_runner import run_async
from ...youtube import match as ytmatch
from .library import day_label, plain_station
from .models import DictListModel
from ...i18n import tr

log = logging.getLogger(__name__)

ACTIVE_KEYS = ["id", "station", "uuid", "mode", "modeText", "state", "stateText", "elapsed", "size", "artist",
               "title", "saved", "fmt", "starred", "scheduled", "until"]
REC_KEYS = ["id", "kind", "path", "title", "artist", "station", "stationUuid", "day", "time", "durationText",
            "durationSec", "sizeText", "fmt", "incomplete", "exists", "thumb", "songs", "songCount", "recording"]
SCHED_KEYS = ["id", "station", "stationUuid", "text", "mode", "modeText", "enabled", "next", "running"]
MODE_TEXT = {MODE_FULL: tr("Весь эфир"), MODE_SONGS: tr("По песням"), MODE_STARRED: tr("Только отмеченные")}
STATE_TEXT = {"connecting": tr("Подключение…"), "recording": tr("Идёт запись"), "reconnecting": tr("Переподключение…"),
              "stopped": tr("Остановлено")}
END_TEXT = {"time": tr("достигнут лимит времени"), "size": tr("достигнут лимит размера"), "schedule": tr("закончилось время по расписанию"),
            "disk": tr("мало места на диске"), "error": tr("станция недоступна")}
LOW_DISK_MB, STOP_DISK_MB = 500, 150


def fmt_dur(sec: float) -> str:
    sec = int(max(0, sec))
    h, m, s = sec // 3600, sec % 3600 // 60, sec % 60
    return f"{h}:{m:02d}:{s:02d}" if h else f"{m}:{s:02d}"


def fmt_size(n: float) -> str:
    mb = n / (1024 * 1024)
    if mb < 1:
        return tr("{v0} КБ").format(v0=max(1, round(n / 1024))) if n else tr("0 КБ")
    if mb >= 1024:
        return tr("{v0:.1f} ГБ").format(v0=mb / 1024).replace(".", ",")
    return tr("{mb:.1f} МБ").format(mb=mb).replace(".", ",") if mb < 100 else tr("{mb:.0f} МБ").format(mb=mb)


class RecorderController(QObject):
    activeChanged = Signal()
    tickChanged = Signal()
    recordingsChanged = Signal()
    schedulesChanged = Signal()
    ffmpegChanged = Signal()
    baseDirChanged = Signal()
    songSaved = Signal("QVariantMap")   # песня из записи сохранена в файл (для уведомления)

    def __init__(self, db: Database, settings, player, heard, catalog, app, parent=None) -> None:
        super().__init__(parent)
        self._db = db
        self._settings = settings
        self._player = player
        self._heard = heard
        self._catalog = catalog
        self._app = app
        self._events: "queue.Queue" = queue.Queue()
        self._sessions: Dict[int, RecordSession] = {}
        self._info: Dict[int, Dict[str, Any]] = {}      # сведения о сеансе (живут и после остановки)
        self._pending_star: Dict[int, List[Part]] = {}  # «Только отмеченные»: последние песни ждут ⭐
        self._next_id = 1
        self._active = DictListModel(ACTIVE_KEYS, self)
        self._recs = DictListModel(REC_KEYS, self)
        self._scheds = DictListModel(SCHED_KEYS, self)
        self._ff_version = ""
        self._ff_busy = ""
        self._disk_warned = False
        self._tick_n = 0

        self._timer = QTimer(self)
        self._timer.setInterval(1000)
        self._timer.timeout.connect(self._tick)
        self._timer.start()
        self._sched_timer = QTimer(self)
        self._sched_timer.setInterval(15000)
        self._sched_timer.timeout.connect(self._check_schedules)
        self._sched_timer.start()
        QTimer.singleShot(3000, self._check_schedules)

        heard.changed.connect(self._check_pending_star)
        player.stationChanged.connect(self.activeChanged)
        player.modeChanged.connect(self.activeChanged)
        settings.changed.connect(self._on_setting)
        self._recover()
        self.reload()
        self.reload_schedules()
        run_async(ffmpeg.version, self._on_ff_version)

    # ================================================================ свойства
    def _base_dir(self) -> str:
        return str(self._settings.get("recordDir") or "") or rf.default_base_dir()

    def _current_session(self) -> Optional[RecordSession]:
        p = self._player
        if p.isTrack or not p.hasStation:
            return None
        uuid = plain_station(p.station).get("uuid") or plain_station(p.station).get("url")
        for s in self._sessions.values():
            if (s.station.get("uuid") or s.station.get("url")) == uuid and not s.stopped:
                return s
        return None

    def _current_text(self) -> str:
        s = self._current_session()
        return f"{fmt_dur(s.elapsed)} · {fmt_size(s.bytes)}" if s else ""

    def _current_tip(self) -> str:
        s = self._current_session()
        if not s:
            mode = MODE_TEXT.get(self._settings.get("recordMode") or MODE_SONGS, "")
            return tr("Записать эфир (Ctrl+R) — {v1}").format(v1=mode.lower())
        what = MODE_TEXT.get(s.mode, "")
        extra = tr(" · сохранено песен: {saved}").format(saved=self._info[s.sid]['saved']) if s.mode != MODE_FULL else ""
        return tr("Идёт запись: {v1} · {v3} · {v5}{extra}\nНажмите, чтобы остановить (Ctrl+R)").format(v1=what.lower(), v3=fmt_dur(s.elapsed), v5=fmt_size(s.bytes), extra=extra)

    activeModel = Property(QObject, lambda self: self._active, constant=True)
    recordingsModel = Property(QObject, lambda self: self._recs, constant=True)
    schedulesModel = Property(QObject, lambda self: self._scheds, constant=True)
    activeCount = Property(int, lambda self: sum(1 for s in self._sessions.values() if not s.stopped), notify=activeChanged)
    currentActive = Property(bool, lambda self: self._current_session() is not None, notify=activeChanged)
    currentText = Property(str, _current_text, notify=tickChanged)
    currentTip = Property(str, _current_tip, notify=tickChanged)
    baseDir = Property(str, _base_dir, notify=baseDirChanged)
    ffmpegVersion = Property(str, lambda self: self._ff_version, notify=ffmpegChanged)
    ffmpegBusy = Property(str, lambda self: self._ff_busy, notify=ffmpegChanged)
    recordingsCount = Property(int, lambda self: self._recs.rowCount(), notify=recordingsChanged)

    def _on_setting(self, name: str) -> None:
        if name == "recordDir":
            self.baseDirChanged.emit()
        if name == "recordMode":
            self.tickChanged.emit()

    # ================================================================ запуск / остановка
    def _make_opts(self, station: Dict[str, Any], stop_at: float = 0.0) -> Dict[str, Any]:
        base = self._base_dir()
        name = station.get("name") or tr("Радио")
        when = time.time()
        tpl = self._settings.get("recordFullTemplate") or rf.DEFAULT_FULL_TEMPLATE

        def full_path_fn(ext: str) -> str:
            folder = rf.folder_for(base, name, when)
            fname = rf.sanitize(rf.render(tpl, rf.values_for(name, when))) + "." + ext
            return str(rf.unique_path(folder / fname))

        return {
            "tmp_dir": str(Path(base) / ".temp"),
            "offset": float(self._settings.get("recordOffset") or 0),
            "max_sec": int(self._settings.get("recordMaxMinutes") or 0) * 60,
            "max_bytes": int(self._settings.get("recordMaxMb") or 0) * 1024 * 1024,
            "stop_at": stop_at or 0,
            "full_path_fn": full_path_fn,
        }

    def start(self, station: Dict[str, Any], mode: str = "", stop_at: float = 0.0, scheduled: bool = False) -> bool:
        st = plain_station(station)
        if not st.get("url"):
            self._app.toast(tr("У станции нет адреса потока"))
            return False
        key = st.get("uuid") or st.get("url")
        if any((s.station.get("uuid") or s.station.get("url")) == key and not s.stopped for s in self._sessions.values()):
            self._app.toast(tr("«{v1}» уже записывается").format(v1=st.get('name', '')))
            return False
        limit = max(1, int(self._settings.get("recordMaxSessions") or 3))
        if self.activeCount >= limit:
            self._app.toast(tr("Уже идёт {limit} записи — это предел (меняется в «Настройки → Запись»)").format(limit=limit))
            return False
        free = rf.disk_free_mb(self._base_dir())
        if free < STOP_DISK_MB:
            self._app.toast(tr("На диске осталось {free:.0f} МБ — запись не начата").format(free=free))
            return False
        mode = mode if mode in MODE_TEXT else (self._settings.get("recordMode") or MODE_SONGS)
        sid = self._next_id
        self._next_id += 1
        name = st.get("name") or tr("Радио")
        when = time.time()

        def header(fmt: str) -> bytes:
            return build_id3(rf.full_tags(name, when, st.get("url", ""))) if fmt in rf.TAGGABLE else b""

        sess = RecordSession(sid, st, mode, self._make_opts(st, stop_at), self._events, header)
        self._sessions[sid] = sess
        self._info[sid] = {"station": st, "mode": mode, "when": when, "saved": 0, "row": 0, "scheduled": scheduled,
                           "stop_at": stop_at}
        sess.start()
        windows.keep_awake(True, "rec")
        self._app.toast(tr("Запись «{name}» — {v3}").format(name=name, v3=MODE_TEXT[mode].lower()) if not scheduled
                        else tr("Запись по расписанию: «{name}»").format(name=name))
        self._refresh_active()
        self.activeChanged.emit()
        self.tickChanged.emit()
        return True

    @Slot()
    def toggleCurrent(self) -> None:  # noqa: N802
        p = self._player
        if p.isTrack or not p.hasStation:
            self._app.toast(tr("Записывать можно радиостанции — включите станцию"))
            return
        s = self._current_session()
        if s:
            self.stop(s.sid)
        else:
            self.start(plain_station(p.station))

    @Slot(str)
    def startCurrent(self, mode: str) -> None:  # noqa: N802
        p = self._player
        if p.isTrack or not p.hasStation:
            self._app.toast(tr("Записывать можно радиостанции — включите станцию"))
            return
        self.start(plain_station(p.station), mode)

    @Slot("QVariant", str)
    def startStation(self, station, mode: str) -> None:  # noqa: N802
        self.start(plain_station(station), mode)

    @Slot("QVariant", result=bool)
    def isRecording(self, station) -> bool:  # noqa: N802
        st = plain_station(station)
        key = st.get("uuid") or st.get("url")
        return any((s.station.get("uuid") or s.station.get("url")) == key and not s.stopped
                   for s in self._sessions.values())

    @Slot("QVariant")
    def stopStation(self, station) -> None:  # noqa: N802
        st = plain_station(station)
        key = st.get("uuid") or st.get("url")
        for s in list(self._sessions.values()):
            if (s.station.get("uuid") or s.station.get("url")) == key:
                self.stop(s.sid)

    @Slot(int)
    def listen(self, sid: int) -> None:
        """Включить в плеере эфир станции, которая сейчас записывается."""
        s = self._sessions.get(sid)
        if s:
            self._player.playStation(dict(s.station))

    @Slot(int)
    def stop(self, sid: int) -> None:
        s = self._sessions.get(sid)
        if s and not s.stopped:
            s.stop("user")
            self._refresh_active()
            self.activeChanged.emit()

    @Slot()
    def stopAll(self) -> None:  # noqa: N802
        for s in list(self._sessions.values()):
            s.stop("user")

    def shutdown(self) -> None:
        """Выход из программы: остановить записи и сохранить то, что успело записаться."""
        self._timer.stop()
        self._sched_timer.stop()
        sessions = list(self._sessions.values())
        for s in sessions:
            s.stop("quit")
        for s in sessions:
            s.join(5)
        self._drain(sync=True)
        for parts in self._pending_star.values():
            for p in parts:
                _remove(p.path)
        windows.keep_awake(False, "rec")

    # ================================================================ события сеансов
    def _tick(self) -> None:
        self._tick_n += 1
        self._drain(sync=False)
        if self._sessions:
            self._refresh_active()
            self.tickChanged.emit()
            if self._tick_n % 30 == 0:
                self._check_disk()
                self._save_full_progress()

    def _drain(self, sync: bool) -> None:
        while True:
            try:
                ev = self._events.get_nowait()
            except queue.Empty:
                break
            kind, sid = ev[0], ev[1]
            try:
                if kind == "part":
                    self._on_part(sid, ev[2], sync)
                elif kind == "full":
                    self._on_full(sid, ev[2], ev[3])
                elif kind == "notice":
                    self._app.toast(ev[2])
                    if sid in self._info:
                        self._info[sid]["mode"] = MODE_FULL
                elif kind == "ended":
                    self._on_ended(sid, ev[2])
            except Exception:  # noqa: BLE001
                log.exception("Запись: ошибка обработки события %s", kind)

    def _on_ended(self, sid: int, reason: str) -> None:
        s = self._sessions.pop(sid, None)
        name = (s.station.get("name") if s else "") or ""
        if reason in END_TEXT:
            self._app.toast(tr("Запись «{name}» остановлена: {v3}").format(name=name, v3=END_TEXT[reason]))
        elif reason == "user" and s:
            info = self._info.get(sid, {})
            saved = info.get("saved", 0)
            mode = info.get("mode")
            extra = tr(" · песен сохранено: {saved}").format(saved=saved) if mode != MODE_FULL else ""
            self._app.toast(tr("Запись «{name}» остановлена{extra}").format(name=name, extra=extra))
        if not any(not x.stopped for x in self._sessions.values()):
            windows.keep_awake(False, "rec")
        if sid in self._pending_star:
            QTimer.singleShot(90000, lambda: self._purge_pending(sid))
        self._refresh_active()
        self.activeChanged.emit()
        self.tickChanged.emit()

    def _ctx(self, sid: int) -> Dict[str, Any]:
        info = self._info.get(sid, {})
        g = self._settings.get
        return {"station": info.get("station", {}), "base": self._base_dir(),
                "template": g("recordSongTemplate") or rf.DEFAULT_SONG_TEMPLATE,
                "incomplete": g("recordIncomplete") or "mark", "dups": g("recordDuplicates") or "skip",
                "format": g("recordFormat") or "original"}

    def _on_part(self, sid: int, part: Part, sync: bool) -> None:
        info = self._info.get(sid, {})
        min_len = float(self._settings.get("recordMinSong") or 0)
        if not part.is_song or part.bytes == 0 or part.duration < min_len:
            _remove(part.path)   # реклама, джинглы, новости, обрывки
            return
        if info.get("mode") == MODE_STARRED:
            if self._heard.isStarred(part.artist, part.title):
                self._save_part(sid, part, sync)
            else:
                pend = self._pending_star.setdefault(sid, [])
                pend.append(part)
                while len(pend) > 2:      # ⭐ можно нажать до конца следующей песни
                    _remove(pend.pop(0).path)
            return
        self._save_part(sid, part, sync)

    def _check_pending_star(self) -> None:
        for sid, parts in list(self._pending_star.items()):
            for p in list(parts):
                if self._heard.isStarred(p.artist, p.title):
                    parts.remove(p)
                    self._save_part(sid, p, False)
                    self._app.toast(tr("Сохраняем «{title}» из записи").format(title=p.title))

    def _purge_pending(self, sid: int) -> None:
        for p in self._pending_star.pop(sid, []):
            _remove(p.path)

    def _save_part(self, sid: int, part: Part, sync: bool) -> None:
        ctx = self._ctx(sid)
        if sync:
            ctx["no_cover"] = True
            try:
                res = save_song(self._db, None, part, ctx)
            except Exception:  # noqa: BLE001
                log.exception("Запись: не удалось сохранить песню")
                return
            self._on_saved(sid, res, None)
            return
        run_async(save_song, lambda res, err: self._on_saved(sid, res, err), self._db, self._catalog, part, ctx)

    def _on_saved(self, sid: int, res: Optional[Dict[str, Any]], err) -> None:
        if err is not None:
            log.warning("Запись: песня не сохранена: %s", err)
            self._app.toast(tr("Не удалось сохранить песню: {err}").format(err=err))
            return
        if res and res.get("id"):
            if sid in self._info:
                self._info[sid]["saved"] += 1
            self.reload()
            self.songSaved.emit(dict(res))

    def _on_full(self, sid: int, part: Part, timeline: List[Dict[str, Any]]) -> None:
        info = self._info.get(sid, {})
        st = info.get("station", {})
        if part.bytes < 16 * 1024:            # почти ничего не записалось
            _remove(part.path)
            if info.get("row"):
                self._db.delete_recording(info["row"])
            self.reload()
            return
        fields = dict(duration=part.duration, size=_size(part.path), songs=timeline, state="done", fmt=part.fmt)
        if info.get("row"):
            self._db.update_recording(info["row"], **fields)
            rid = info["row"]
        else:
            rid = self._db.add_recording(kind="full", path=part.path, station_uuid=st.get("uuid", ""),
                                         station_name=st.get("name", ""), station=st, title="", artist="",
                                         started_at=info.get("when", time.time()), **fields)
        target = self._settings.get("recordFormat") or "original"
        if target != "original" and ffmpeg.find():
            self._convert_row(rid, target)
        self.reload()

    def _save_full_progress(self) -> None:
        """«Весь эфир»: строка в базе появляется сразу (на случай сбоя), длительность обновляется."""
        for sid, s in self._sessions.items():
            if s.mode != MODE_FULL or not s.full_path or s.splitter is None:
                continue
            info = self._info[sid]
            st = info["station"]
            dur = s.splitter.pos / max(1, s.bps)
            if not info["row"]:
                info["row"] = self._db.add_recording(kind="full", path=s.full_path, station_uuid=st.get("uuid", ""),
                                                     station_name=st.get("name", ""), station=st, title="", artist="",
                                                     started_at=info["when"], duration=dur, size=s.bytes, fmt=s.fmt,
                                                     songs=s.splitter.timeline, state="recording")
                self.reload()
            else:
                self._db.update_recording(info["row"], duration=dur, size=s.bytes, songs=s.splitter.timeline)

    def _check_disk(self) -> None:
        free = rf.disk_free_mb(self._base_dir())
        if free < STOP_DISK_MB:
            for s in list(self._sessions.values()):
                s.stop("disk")
        elif free < LOW_DISK_MB and not self._disk_warned:
            self._disk_warned = True
            self._app.toast(tr("На диске с записями осталось {free:.0f} МБ").format(free=free))
        elif free > LOW_DISK_MB * 2:
            self._disk_warned = False

    def _refresh_active(self) -> None:
        items = []
        for sid, s in sorted(self._sessions.items()):
            info = self._info.get(sid, {})
            until = ""
            if info.get("stop_at"):
                until = datetime.fromtimestamp(info["stop_at"]).strftime("%H:%M")
            items.append({
                "id": sid, "station": s.station.get("name", ""), "uuid": s.station.get("uuid", ""), "mode": s.mode,
                "modeText": MODE_TEXT.get(s.mode, ""), "state": s.state,
                "stateText": (s.error if s.state == "reconnecting" and s.error else STATE_TEXT.get(s.state, "")),
                "elapsed": fmt_dur(s.elapsed), "size": fmt_size(s.bytes), "artist": s.artist, "title": s.title,
                "saved": info.get("saved", 0), "fmt": (s.fmt or "").upper(),
                "starred": bool(s.title) and self._heard.isStarred(s.artist, s.title),
                "scheduled": bool(info.get("scheduled")), "until": until,
            })
        self._active.sync_items(items, key="id")

    @Slot(int)
    def starSession(self, sid: int) -> None:  # noqa: N802
        s = self._sessions.get(sid)
        if not s or not s.title:
            self._app.toast(tr("Сейчас в записи нет названия песни"))
            return
        self._heard.toggle(s.artist, s.title, s.station.get("name", ""), s.station.get("uuid", ""))
        self._refresh_active()

    # ================================================================ список записей
    def reload(self) -> None:
        items = []
        for r in self._db.list_recordings():
            exists = bool(r.get("path")) and os.path.exists(r["path"])
            songs = r.get("songs") or []
            if r["kind"] == "song":
                title, artist = r.get("title") or "", r.get("artist") or ""
            else:      # своё название после переименования, иначе «Весь эфир · ЧЧ:ММ»
                title = r.get("title") or (tr("Весь эфир · ") + datetime.fromtimestamp(r["started_at"] or 0).strftime("%H:%M"))
                artist = ""
            items.append({
                "id": r["id"], "kind": r["kind"], "path": r.get("path") or "", "title": title, "artist": artist,
                "station": r.get("station_name") or "", "stationUuid": r.get("station_uuid") or "",
                "day": day_label(r.get("started_at") or time.time()),
                "time": datetime.fromtimestamp(r.get("started_at") or 0).strftime("%H:%M"),
                "durationText": fmt_dur(r.get("duration") or 0), "durationSec": float(r.get("duration") or 0),
                "sizeText": fmt_size(r.get("size") or 0), "fmt": (r.get("fmt") or "").upper(),
                "incomplete": bool(r.get("incomplete")), "exists": exists, "thumb": r.get("thumb") or "",
                "songs": [s for s in songs if s.get("title")], "songCount": sum(1 for s in songs if s.get("title")),
                "recording": r.get("state") == "recording",
            })
        self._recs.sync_items(items, key="id")
        self.recordingsChanged.emit()

    def _recover(self) -> None:
        """После аварийного выхода: недописанные «Весь эфир» отметить готовыми, временные части удалить."""
        for r in self._db.unfinished_recordings():
            size = _size(r.get("path") or "")
            if size:
                self._db.update_recording(r["id"], state="done", size=size)
            else:
                self._db.delete_recording(r["id"])
        try:
            n = cleanup_tmp(str(Path(self._base_dir()) / ".temp"))
            if n:
                log.info("Удалено временных частей записи: %s", n)
        except Exception:  # noqa: BLE001
            pass

    def _track_for(self, item: Dict[str, Any]) -> Dict[str, Any]:
        full = item["kind"] == "full"
        return {"kind": "track", "videoId": f"rec:{item['id']}", "path": item["path"],
                "title": (f"{item['station']} — {item['day']} {item['time']}" if full else item["title"]),
                "artist": item["station"] if full else (item["artist"] or item["station"]),
                "album": tr("Запись эфира") if full else item["station"],
                "durationSec": int(item["durationSec"]), "duration": item["durationText"],
                "thumb": item.get("thumb") or "", "cover": item.get("thumb") or "", "isVideo": False,
                "local": True, "noLyrics": full}

    def _item(self, rec_id: int) -> Optional[Dict[str, Any]]:
        return next((it for it in self._recs.items() if it["id"] == rec_id), None)

    @Slot(int)
    def play(self, rec_id: int) -> None:
        self.playAt(rec_id, 0.0)

    @Slot(int, float)
    def playAt(self, rec_id: int, sec: float) -> None:  # noqa: N802
        it = self._item(rec_id)
        if not it:
            return
        if not it["exists"]:
            self._app.toast(tr("Файл записи не найден — возможно, его переместили или удалили"))
            return
        rec = self._db.get_recording(rec_id) or {}
        station = plain_station(rec.get("station") or {})     # для кнопки «Вернуться на «станцию»»
        if it["kind"] == "song":
            # очередь — песни той же станции за тот же день, по порядку записи
            same = [x for x in self._recs.items() if x["kind"] == "song" and x["exists"]
                    and x["station"] == it["station"] and x["day"] == it["day"]]
            same.reverse()
            idx = next(i for i, x in enumerate(same) if x["id"] == rec_id)
            self._player.play_tracks([self._track_for(x) for x in same], idx, False,
                                     {"kind": "recordings", "title": tr("Записи · {station}").format(station=it['station']), "station": station})
        else:
            self._player.play_tracks([self._track_for(it)], 0, False,
                                     {"kind": "recordings", "title": tr("Запись · {station}").format(station=it['station']), "station": station},
                                     start=sec)

    @Slot(int)
    def remove(self, rec_id: int) -> None:
        r = self._db.get_recording(rec_id)
        if not r:
            return
        if r.get("state") == "recording":
            self._app.toast(tr("Эта запись ещё идёт — сначала остановите её"))
            return
        path = r.get("path") or ""
        if path and os.path.exists(path):
            if not _to_trash(path):
                self._app.toast(tr("Не удалось удалить файл"))
                return
        self._db.delete_recording(rec_id)
        self.reload()
        self._app.toast(tr("Запись удалена в корзину") if path else tr("Запись удалена"))

    @Slot(int, str, result=str)
    def rename(self, rec_id: int, name: str) -> str:
        r = self._db.get_recording(rec_id)
        if not r or not r.get("path"):
            return tr("Запись не найдена")
        clean = rf.sanitize(name)
        if not name.strip():
            return tr("Введите название")
        old = Path(r["path"])
        new = old.with_name(clean + old.suffix)
        if new == old:
            return ""
        if new.exists():
            return tr("Файл с таким именем уже есть")
        try:
            old.rename(new)
        except OSError as exc:
            return tr("Не удалось переименовать: {v1}").format(v1=exc.strerror or exc)
        self._db.update_recording(rec_id, path=str(new))
        if r["kind"] == "song" and " - " in name:
            a, t = name.split(" - ", 1)
            self._db.update_recording(rec_id, artist=a.strip(), title=t.strip(), key=ytmatch.song_key(a.strip(), t.strip()))
        elif r["kind"] == "full":
            self._db.update_recording(rec_id, title=name.strip())
        self.reload()
        return ""

    @Slot(int, result=str)
    def fileName(self, rec_id: int) -> str:  # noqa: N802
        it = self._item(rec_id)
        return Path(it["path"]).stem if it and it["path"] else ""

    @Slot(int)
    def openFolder(self, rec_id: int) -> None:  # noqa: N802
        it = self._item(rec_id) if rec_id else None
        if it and it["exists"]:
            _reveal(it["path"])
            return
        folder = Path(it["path"]).parent if it and it["path"] else Path(self._base_dir())
        if not folder.exists():
            folder = Path(self._base_dir())
        folder.mkdir(parents=True, exist_ok=True)
        QDesktopServices.openUrl(QUrl.fromLocalFile(str(folder)))

    @Slot(int)
    def findOnYouTube(self, rec_id: int) -> None:  # noqa: N802
        it = self._item(rec_id)
        if it and it["kind"] == "song":
            self._heard.play(it["artist"], it["title"])

    @Slot()
    def clearMissing(self) -> None:  # noqa: N802
        n = 0
        for it in self._recs.items():
            if not it["exists"] and not it["recording"]:
                self._db.delete_recording(it["id"])
                n += 1
        self.reload()
        self._app.toast(tr("Убрано из списка: {n}").format(n=n) if n else tr("Все файлы на месте"))

    # ================================================================ конвертация
    def _convert_row(self, rec_id: int, target: str) -> None:
        r = self._db.get_recording(rec_id)
        if not r or not r.get("path"):
            return
        st = r.get("station_name") or ""
        if r["kind"] == "song":
            tags = rf.song_tags(r.get("artist") or "", r.get("title") or "", st, r.get("started_at") or time.time())
        else:
            tags = rf.full_tags(st, r.get("started_at") or time.time())

        def work():
            return ffmpeg.convert(r["path"], target, tags)

        def done(path, err):
            if err is not None:
                self._app.toast(f"FFmpeg: {err}")
                return
            self._db.update_recording(rec_id, path=path, size=_size(path), fmt=target)
            self.reload()

        run_async(work, done)

    @Slot()
    def downloadFfmpeg(self) -> None:  # noqa: N802
        if self._ff_busy:
            return
        self._ff_busy = tr("Загрузка FFmpeg…")
        self.ffmpegChanged.emit()

        def progress(text: str) -> None:
            self._ff_busy = text

        def done(v, err):
            self._ff_busy = ""
            if err is not None:
                self._app.toast(tr("FFmpeg не скачался: {err}").format(err=err))
            else:
                self._ff_version = v or ""
                self._app.toast(tr("FFmpeg {v} установлен — записи будут конвертироваться").format(v=v))
            self.ffmpegChanged.emit()

        run_async(ffmpeg.download, done, progress)
        QTimer.singleShot(500, self._ff_poll)

    def _ff_poll(self) -> None:
        if self._ff_busy:
            self.ffmpegChanged.emit()
            QTimer.singleShot(500, self._ff_poll)

    def _on_ff_version(self, v, err) -> None:
        self._ff_version = v or ""
        self.ffmpegChanged.emit()

    # ================================================================ папка
    @Slot()
    def pickFolder(self) -> None:  # noqa: N802
        from PySide6.QtWidgets import QFileDialog

        path = QFileDialog.getExistingDirectory(None, tr("Папка для записей"), self._base_dir())
        if path:
            self._settings.recordDir = os.path.normpath(path)

    @Slot()
    def resetFolder(self) -> None:  # noqa: N802
        self._settings.recordDir = ""

    # ================================================================ расписание
    def reload_schedules(self) -> None:
        now = datetime.now()
        running = {s.station.get("uuid") for s in self._sessions.values() if self._info.get(s.sid, {}).get("scheduled")}
        items = []
        for s in self._db.list_schedules():
            nxt = next_start(s, now)
            if not s.get("enabled"):
                nt = tr("выключено")
            elif nxt is None:
                nt = tr("больше не повторится")
            elif nxt.date() == now.date():
                nt = tr("сегодня в ") + nxt.strftime("%H:%M")
            elif nxt.date() == (now + timedelta(days=1)).date():
                nt = tr("завтра в ") + nxt.strftime("%H:%M")
            else:
                nt = nxt.strftime(tr("%d.%m в %H:%M"))
            items.append({"id": s["id"], "station": s.get("station_name") or "", "stationUuid": (s.get("station") or {}).get("uuid", ""),
                          "text": describe(s), "mode": s.get("mode") or MODE_FULL,
                          "modeText": MODE_TEXT.get(s.get("mode") or MODE_FULL, ""), "enabled": bool(s.get("enabled")),
                          "next": nt, "running": (s.get("station") or {}).get("uuid") in running})
        self._scheds.sync_items(items, key="id")
        self.schedulesChanged.emit()

    def _check_schedules(self) -> None:
        now = datetime.now()
        changed = False
        for s in self._db.list_schedules():
            occ = occurrence(s, now)
            if not occ:
                continue
            key, stop_at = occ
            upd = {"last_run": key}
            if not int(s.get("days") or 0):
                upd["enabled"] = 0
            self._db.update_schedule(s["id"], **upd)
            changed = True
            st = s.get("station") or {}
            if self.isRecording(st):
                self._app.toast(tr("«{v1}» уже записывается — расписание пропущено").format(v1=st.get('name', '')))
                continue
            self.start(st, s.get("mode") or MODE_FULL, stop_at=stop_at, scheduled=True)
        if changed or self._tick_n % 4 == 0:
            self.reload_schedules()

    @Slot("QVariant", result=str)
    def saveSchedule(self, data) -> str:  # noqa: N802
        """data: {id?, station, start ("ЧЧ:ММ"), end, days (маска), once (bool), mode}. Возвращает ошибку или ""."""
        d = data.toVariant() if hasattr(data, "toVariant") else dict(data or {})
        st = plain_station(d.get("station") or {})
        if not st.get("url"):
            return tr("Выберите станцию")
        try:
            sh, sm = (int(x) for x in str(d.get("start", "")).split(":"))
            eh, em = (int(x) for x in str(d.get("end", "")).split(":"))
            assert 0 <= sh < 24 and 0 <= sm < 60 and 0 <= eh < 24 and 0 <= em < 60
        except Exception:  # noqa: BLE001
            return tr("Время — в формате ЧЧ:ММ")
        start_min, end_min = sh * 60 + sm, eh * 60 + em
        if start_min == end_min:
            return tr("Время начала и конца совпадают")
        days = int(d.get("days") or 0)
        once_date = ""
        if d.get("once") or days == 0:
            days = 0
            now = datetime.now()
            day = now.date() if now.hour * 60 + now.minute < start_min else (now + timedelta(days=1)).date()
            once_date = day.isoformat()
        fields = dict(station=st, station_name=st.get("name", ""), start_min=start_min, end_min=end_min, days=days,
                      once_date=once_date, mode=d.get("mode") if d.get("mode") in MODE_TEXT else MODE_FULL,
                      enabled=1, last_run="")
        if d.get("id"):
            self._db.update_schedule(int(d["id"]), **fields)
        else:
            self._db.add_schedule(**fields)
        self.reload_schedules()
        QTimer.singleShot(200, self._check_schedules)
        return ""

    @Slot(int, result="QVariant")
    def schedule(self, sched_id: int):
        for s in self._db.list_schedules():
            if s["id"] == sched_id:
                return {"id": s["id"], "station": s.get("station") or {},
                        "start": f"{s['start_min'] // 60:02d}:{s['start_min'] % 60:02d}",
                        "end": f"{s['end_min'] // 60:02d}:{s['end_min'] % 60:02d}",
                        "days": int(s.get("days") or 0), "once": not int(s.get("days") or 0), "mode": s.get("mode")}
        return {}

    @Slot(int, bool)
    def setScheduleEnabled(self, sched_id: int, on: bool) -> None:  # noqa: N802
        self._db.update_schedule(sched_id, enabled=1 if on else 0)
        self.reload_schedules()

    @Slot(int)
    def removeSchedule(self, sched_id: int) -> None:  # noqa: N802
        self._db.delete_schedule(sched_id)
        self.reload_schedules()

    @Slot(result="QVariant")
    def stationChoices(self):  # noqa: N802
        """Станции для расписания: текущая, «Мои станции», недавние."""
        out, seen = [], set()

        def add(st):
            st = plain_station(st)
            k = st.get("uuid") or st.get("url")
            if k and k not in seen and st.get("url"):
                seen.add(k)
                out.append(st)

        if self._player.hasStation:
            add(self._player.station)
        for st in self._db.list_favorites() if hasattr(self._db, "list_favorites") else []:
            add(st)
        for st in (self._db.recent_stations(30) if hasattr(self._db, "recent_stations") else []):
            add(st)
        return out


# ==================================================================== сохранение песни (в фоне)
def save_song(db: Database, catalog, part: Part, ctx: Dict[str, Any]) -> Dict[str, Any]:
    """Песня из записи «По песням» → итоговый файл с тегами и обложкой; запись в базу. Возвращает {id} или {skip}."""
    complete = part.complete
    if not complete and ctx["incomplete"] == "delete":
        _remove(part.path)
        return {"skip": "incomplete"}
    key = ytmatch.song_key(part.artist, part.title)
    existing = [r for r in db.find_song_recordings(key) if r.get("path") and os.path.exists(r["path"])]
    if existing and ctx["dups"] == "skip":
        if complete and all(r.get("incomplete") for r in existing):
            for r in existing:          # была только неполная — заменяем полной
                _remove(r["path"])
                db.delete_recording(r["id"])
        else:
            _remove(part.path)
            return {"skip": "duplicate"}
    st = ctx["station"]
    station = st.get("name") or tr("Радио")
    info = {"cover": None, "thumb": ""} if ctx.get("no_cover") else rf.fetch_cover(catalog, part.artist, part.title)
    when = part.started_at or time.time()
    folder = rf.folder_for(ctx["base"], station, when)
    name = rf.sanitize(rf.render(ctx["template"], rf.values_for(station, when, part.artist, part.title)))
    if not complete and ctx["incomplete"] == "mark":
        name += tr(" (неполная)")
    dst = rf.unique_path(folder / f"{name}.{part.fmt}")
    tags = rf.song_tags(part.artist, part.title, station, when, st.get("url", ""), incomplete=not complete)
    rf.write_with_tags(part.path, dst, part.fmt, tags, info["cover"])
    path, fmt = str(dst), part.fmt
    target = ctx.get("format") or "original"
    if target != "original" and ffmpeg.find():
        try:
            path = ffmpeg.convert(path, target, tags, info["cover"])
            fmt = target
        except Exception as exc:  # noqa: BLE001
            log.warning("Конвертация не удалась: %s", exc)
    rid = db.add_recording(kind="song", path=path, station_uuid=st.get("uuid", ""), station_name=station, station=st,
                           artist=part.artist, title=part.title, key=key, started_at=when, duration=part.duration,
                           size=_size(path), fmt=fmt, incomplete=not complete, thumb=info.get("thumb") or "",
                           state="done")
    return {"id": rid, "path": path, "artist": part.artist, "title": part.title, "incomplete": not complete,
            "station": {k: st.get(k) for k in ("uuid", "name", "favicon") if st.get(k)}}


def _remove(path: str) -> None:
    try:
        if path and os.path.exists(path):
            os.remove(path)
    except OSError:
        pass


def _size(path: str) -> int:
    try:
        return os.path.getsize(path)
    except OSError:
        return 0


def _to_trash(path: str) -> bool:
    from PySide6.QtCore import QFile

    try:
        ok = QFile.moveToTrash(path)
        if isinstance(ok, tuple):
            ok = ok[0]
        if ok:
            return True
    except Exception:  # noqa: BLE001
        pass
    try:
        os.remove(path)
        return True
    except OSError:
        return False


def _reveal(path: str) -> None:
    """Открыть папку с выделенным файлом."""
    if sys.platform == "win32":
        try:
            subprocess.Popen(["explorer", "/select,", os.path.normpath(path)])
            return
        except OSError:
            pass
    QDesktopServices.openUrl(QUrl.fromLocalFile(str(Path(path).parent)))
