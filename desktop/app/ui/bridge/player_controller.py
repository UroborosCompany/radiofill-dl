"""Плеер для QML: радио (станция, песня в эфире) и треки YouTube (очередь, перемотка), громкость, состояние."""

from __future__ import annotations

import logging
import os
import time
from datetime import datetime
from typing import Any, Dict, List, Optional

from PySide6.QtCore import Property, QObject, QTimer, Signal, Slot

from ...core import player as eng
from ...core.db import Database
from ...core.queue import PlayQueue
from ...core.volume import round_volume
from ...radio.api import RadioBrowser
from ...radio.metadata import parse_title
from ...services import windows
from ...utils.async_runner import run_async
from .app_controller import AppController
from .library import LibraryController
from .settings import SettingsController
from ...i18n import tr

log = logging.getLogger(__name__)

RECENT_KEYS = ["time", "artist", "title", "text"]
QUEUE_KEYS = ["qid", "videoId", "title", "artist", "artistId", "album", "albumId", "duration", "durationSec",
              "thumb", "cover", "isVideo", "explicit", "pos", "isCurrent", "isPlayed", "isLiked"]

MODE_RADIO = "radio"
MODE_TRACK = "track"
LONG_TRACK = 600          # длиннее 10 минут — позиция запоминается
PREFETCH_BEFORE_END = 45  # за сколько секунд до конца «прогреть» следующий трек

STATUS_TEXT = {
    eng.STATE_CONNECTING: tr("Подключение…"),
    eng.STATE_BUFFERING: tr("Буферизация…"),
    eng.STATE_PAUSED: tr("Пауза"),
    eng.STATE_ERROR: tr("Станция недоступна"),
}
TRACK_STATUS_TEXT = {
    eng.STATE_CONNECTING: tr("Загрузка…"),
    eng.STATE_BUFFERING: tr("Буферизация…"),
    eng.STATE_RECONNECTING: tr("Восстановление связи…"),
    eng.STATE_ERROR: tr("Не удалось воспроизвести"),
}


def _plain(value: Any) -> Any:
    if hasattr(value, "toVariant"):
        value = value.toVariant()
    return value


def _track_list(value: Any) -> List[Dict[str, Any]]:
    value = _plain(value)
    if isinstance(value, dict):
        value = [value]
    return [dict(t) for t in (value or []) if t and dict(t).get("videoId")]


class PlayerController(QObject):
    stateChanged = Signal()
    stationChanged = Signal()
    songChanged = Signal()
    volumeChanged = Signal()
    mutedChanged = Signal()
    audioInfoChanged = Signal()
    favoriteChanged = Signal()
    maxVolumeChanged = Signal()
    retryChanged = Signal()
    # YouTube
    modeChanged = Signal()
    trackChanged = Signal()
    positionChanged = Signal()
    queueChanged = Signal()
    likedChanged = Signal()
    navChanged = Signal()      # доступность ⏮ / ⏭ (очередь, режим, «Мои станции»)

    def __init__(self, engine: eng.AudioEngine, db: Database, api: RadioBrowser, library: LibraryController,
                 settings: SettingsController, app: AppController, parent=None, *, resolver=None, catalog=None,
                 playlists=None) -> None:
        super().__init__(parent)
        from .models import DictListModel  # локальный импорт, чтобы избежать циклов

        self._e = engine
        self._db = db
        self._api = api
        self._library = library
        self._settings = settings
        self._app = app
        self._resolver = resolver
        self._catalog = catalog
        self._playlists = playlists

        self._state = eng.STATE_STOPPED
        self._station: Dict[str, Any] = {}
        self._artist = ""
        self._title = ""
        self._raw = ""
        self._codec = ""
        self._bitrate = 0
        self._retry = 0
        self._play_id: Optional[int] = None
        self._play_started: Optional[float] = None
        self._recent = DictListModel(RECENT_KEYS, self)
        # момент смены песни в эфире — по нему оценивается позиция для текста песни (этап 4)
        self._song_started = 0.0
        self._song_start_known = False
        self._song_recognized = False     # название узнано по звуку («Что это за песня?»), а не из эфира
        self._meta_seen = 0

        # YouTube
        self._mode = MODE_RADIO
        self._queue = PlayQueue()
        self._queue_model = DictListModel(QUEUE_KEYS, self)
        self._track: Dict[str, Any] = {}
        self._pos = 0.0
        self._dur = 0.0
        self._cached = 0.0
        self._token = 0
        self._fail_streak = 0
        self._interrupts = 0
        self._mix_loading = False
        self._prefetched = ""
        self._pos_saved_at = 0.0
        self._session_timer = QTimer(self, singleShot=True, interval=2000)
        self._session_timer.timeout.connect(self._save_session)

        self._volume = round_volume(float(db.get_setting("volume", 40.0)), self._max_volume())
        self._muted = bool(db.get_setting("muted", False))
        self._save_timer = QTimer(self, singleShot=True, interval=600)
        self._save_timer.timeout.connect(lambda: db.set_setting("volume", self._volume))

        engine.set_curve(settings.get("volumeCurve"))
        engine.set_fade_enabled(settings.get("fadeEnabled"))
        engine.set_volume(self._volume)
        engine.set_muted(self._muted)

        engine.stateChanged.connect(self._on_state)
        engine.metadataChanged.connect(self._on_meta)
        engine.audioInfoChanged.connect(self._on_info)
        engine.retryChanged.connect(self._on_retry)
        engine.errorOccurred.connect(lambda msg: app.toast(msg))
        engine.positionChanged.connect(self._on_position)
        engine.trackEnded.connect(self._on_track_ended)
        engine.trackInterrupted.connect(self._on_track_interrupted)
        engine.trackFailed.connect(self._on_track_failed)
        engine.notice.connect(lambda msg: app.toast(msg))
        settings.changed.connect(self._on_setting)
        library.favoritesChanged.connect(self.favoriteChanged)
        library.favoritesChanged.connect(self.navChanged)
        self.queueChanged.connect(self.navChanged)
        self.modeChanged.connect(self.navChanged)
        self.stationChanged.connect(self.navChanged)
        if playlists is not None:
            playlists.likedChanged.connect(self._on_liked_changed)

        last = db.get_setting("last_station")
        if isinstance(last, dict) and last.get("url"):
            self._station = library.decorate(last)
        self._restore_session()

    # ---------- свойства ----------
    def _max_volume(self) -> float:
        return 150.0 if self._settings.get("allowBoost") else 100.0

    def _is_busy(self) -> bool:
        return self._state in (eng.STATE_CONNECTING, eng.STATE_BUFFERING, eng.STATE_RECONNECTING)

    def _is_playing(self) -> bool:
        return self._state in (eng.STATE_PLAYING, eng.STATE_BUFFERING, eng.STATE_CONNECTING, eng.STATE_RECONNECTING)

    def _status(self) -> str:
        if self._mode == MODE_TRACK:
            return TRACK_STATUS_TEXT.get(self._state, "")
        if self._state == eng.STATE_RECONNECTING:
            return tr("Переподключение… (попытка {retry})").format(retry=self._retry)
        return STATUS_TEXT.get(self._state, "")

    def _song_title(self) -> str:
        return self._track.get("title", "") if self._mode == MODE_TRACK else self._title

    def _song_artist(self) -> str:
        return self._track.get("artist", "") if self._mode == MODE_TRACK else self._artist

    def _track_map(self) -> Dict[str, Any]:
        if not self._track:
            return {}
        t = dict(self._track)
        t["isLiked"] = self._is_liked()
        return t

    def _is_liked(self) -> bool:
        return bool(self._playlists and self._track and self._playlists.is_liked(self._track.get("videoId", "")))

    def _has_next(self) -> bool:
        if self._mode != MODE_TRACK:
            return self._fav_neighbour(1) is not None
        return self._queue.has_next() or bool(self._settings.get("endlessMix"))

    def _has_prev(self) -> bool:
        if self._mode != MODE_TRACK:
            return self._fav_neighbour(-1) is not None
        return bool(self._track)

    def _fav_neighbour(self, step: int) -> Optional[Dict[str, Any]]:
        """Радио: соседняя станция в «Мои станции» (по кругу). Если играет станция не из списка — первая/последняя."""
        try:
            favs = [st for st in self._library.favoritesModel.items() if st.get("url")]
        except Exception:  # noqa: BLE001
            return None
        if not favs:
            return None
        uuid = self._station.get("uuid") if self._station else None
        idx = next((i for i, st in enumerate(favs) if uuid and st.get("uuid") == uuid), None)
        if idx is None:
            return favs[0] if step > 0 else favs[-1]
        if len(favs) < 2:
            return None
        return favs[(idx + step) % len(favs)]

    def _has_media(self) -> bool:
        return bool(self._track) if self._mode == MODE_TRACK else bool(self._station)

    state = Property(str, lambda self: self._state, notify=stateChanged)
    isBusy = Property(bool, _is_busy, notify=stateChanged)
    isPlaying = Property(bool, _is_playing, notify=stateChanged)
    statusText = Property(str, _status, notify=stateChanged)
    station = Property("QVariantMap", lambda self: self._station, notify=stationChanged)
    hasStation = Property(bool, lambda self: bool(self._station), notify=stationChanged)
    songTitle = Property(str, _song_title, notify=songChanged)
    songArtist = Property(str, _song_artist, notify=songChanged)
    hasSong = Property(bool, lambda self: bool(self._song_title()), notify=songChanged)
    # радио: когда в эфире сменилось название (мс от эпохи) и известен ли этот момент точно
    # (первое название после подключения приходит посреди песни — её начало неизвестно)
    songStartedAt = Property(float, lambda self: self._song_started * 1000.0, notify=songChanged)
    songStartKnown = Property(bool, lambda self: self._song_start_known, notify=songChanged)
    songRecognized = Property(bool, lambda self: self._song_recognized, notify=songChanged)
    volume = Property(float, lambda self: self._volume, notify=volumeChanged)
    muted = Property(bool, lambda self: self._muted, notify=mutedChanged)
    maxVolume = Property(float, _max_volume, notify=maxVolumeChanged)
    codec = Property(str, lambda self: self._codec, notify=audioInfoChanged)
    bitrate = Property(int, lambda self: self._bitrate, notify=audioInfoChanged)
    isFavorite = Property(bool, lambda self: self._station.get("uuid") in self._library.fav_uuids(),
                          notify=favoriteChanged)
    recentSongsModel = Property(QObject, lambda self: self._recent, constant=True)

    mode = Property(str, lambda self: self._mode, notify=modeChanged)
    isTrack = Property(bool, lambda self: self._mode == MODE_TRACK, notify=modeChanged)
    hasMedia = Property(bool, _has_media, notify=modeChanged)
    track = Property("QVariantMap", _track_map, notify=trackChanged)
    position = Property(float, lambda self: self._pos, notify=positionChanged)
    duration = Property(float, lambda self: self._dur, notify=positionChanged)
    buffered = Property(float, lambda self: self._cached, notify=positionChanged)
    canSeek = Property(bool, lambda self: self._mode == MODE_TRACK and self._dur > 0 and not self._track.get("isLive"),
                       notify=positionChanged)
    isLive = Property(bool, lambda self: self._mode == MODE_TRACK and bool(self._track.get("isLive")), notify=trackChanged)
    shuffle = Property(bool, lambda self: self._queue.shuffle, notify=queueChanged)
    repeat = Property(str, lambda self: self._queue.repeat, notify=queueChanged)
    hasNext = Property(bool, _has_next, notify=navChanged)
    hasPrev = Property(bool, _has_prev, notify=navChanged)
    queueModel = Property(QObject, lambda self: self._queue_model, constant=True)
    queueTitle = Property(str, lambda self: str(self._queue.source.get("title") or ""), notify=queueChanged)
    queueIndex = Property(int, lambda self: self._queue.position, notify=queueChanged)
    isLiked = Property(bool, _is_liked, notify=likedChanged)

    def _return_station(self) -> Dict[str, Any]:
        """Станция, с которой пользователь ушёл на YouTube кнопкой «Включить на YouTube» (ТЗ §8)."""
        # «radio» — ушли на YouTube из эфира; «recordings» — слушаем запись станции (без автовозврата)
        src = self._queue.source or {}
        st = src.get("station") if src.get("kind") in ("radio", "recordings") else None
        if not (self._mode == MODE_TRACK and isinstance(st, dict) and st.get("url")):
            return {}
        return dict(st, autoReturn=src.get("kind") == "radio")

    returnStation = Property("QVariantMap", _return_station, notify=queueChanged)

    # ---------- радио ----------
    @Slot("QVariant")
    def playStation(self, station) -> None:  # noqa: N802
        station = _plain(station)
        if not station or not station.get("url"):
            self._app.toast(tr("У станции нет адреса потока"))
            return
        station = dict(station)
        if (self._mode == MODE_RADIO and station.get("uuid") and station.get("uuid") == self._station.get("uuid")
                and self._is_playing()):
            return
        self._leave_track_mode()
        self._finish_play_record()
        self._station = self._library.decorate(station)
        self._meta_seen = 0
        self._set_song("", "", "")
        self._codec, self._bitrate = "", 0
        self.audioInfoChanged.emit()
        self.stationChanged.emit()
        self.favoriteChanged.emit()
        self._recent.set_items(self._recent_items(self._station.get("uuid", "")))
        self._db.set_setting("last_station", {k: v for k, v in self._station.items()
                                              if k not in ("isFav", "subtitle", "metaText")})
        self._e.play(self._station["url"])
        self._play_id = self._db.add_station_play(self._station)
        self._play_started = time.time()
        if self._station.get("uuid"):
            self._db.touch_favorite(self._station["uuid"])
            run_async(self._api.click, None, self._station["uuid"])
        self._library.reload_recent()

    def _leave_track_mode(self) -> None:
        if self._mode != MODE_TRACK:
            return
        self._token += 1  # отменить ожидающее получение ссылки
        self._save_position()
        self._mode = MODE_RADIO
        self._pos = self._dur = self._cached = 0.0
        self.modeChanged.emit()
        self.songChanged.emit()
        self.positionChanged.emit()
        self.queueChanged.emit()
        self._schedule_session_save()

    @Slot()
    def toggle(self) -> None:
        if self._mode == MODE_TRACK:
            if not self._track:
                return
            if self._is_playing():
                self._e.pause()
            elif self._state == eng.STATE_PAUSED:
                self._e.resume()
            else:
                start = self._pos if 0 < self._pos < self._dur - 2 else 0.0
                self._start_track(self._track, start=start)
            return
        if not self._station:
            return
        if self._is_playing():
            self._e.pause()
        elif self._state == eng.STATE_PAUSED:
            self._e.resume()
        else:
            self._e.play(self._station["url"])
            if self._play_id is None:
                self._play_id = self._db.add_station_play(self._station)
                self._play_started = time.time()

    @Slot()
    def stop(self) -> None:
        if self._mode == MODE_TRACK:
            self._token += 1
            self._save_position()
        self._e.stop()
        self._finish_play_record()

    @Slot()
    def playLast(self) -> None:  # noqa: N802
        if self._mode == MODE_TRACK:
            if self._track and not self._is_playing():
                self.toggle()
            return
        if self._station and not self._is_playing():
            st, self._station = self._station, {}
            self.playStation(st)

    def _finish_play_record(self) -> None:
        if self._play_id is not None and self._play_started:
            self._db.set_station_play_duration(self._play_id, time.time() - self._play_started)
        self._play_id = None
        self._play_started = None

    # ---------- YouTube: запуск ----------
    def play_tracks(self, tracks: List[Dict[str, Any]], index: int = 0, shuffle: Optional[bool] = None,
                    source: Optional[Dict[str, Any]] = None, start: float = 0.0) -> None:
        tracks = _track_list(tracks)
        if not tracks:
            return
        if self._resolver is None and not all(t.get("path") for t in tracks):
            self._app.toast(tr("YouTube недоступен в этой сборке"))
            return
        first = self._queue.set(tracks, index, shuffle=shuffle, source=source)
        self._fail_streak = 0
        if first:
            self._start_track(first, start=start)

    @Slot("QVariant", int, bool)
    def playTracks(self, tracks, index: int, shuffle: bool) -> None:  # noqa: N802
        """Играть список (альбом, плейлист, результаты поиска) с трека index. shuffle — «Перемешать»."""
        self.play_tracks(tracks, index, True if shuffle else None)

    def play_from_radio(self, track: Dict[str, Any], station: Optional[Dict[str, Any]] = None) -> None:
        """Песня из эфира → трек YouTube. station — откуда пришли (по окончании можно вернуться)."""
        st = dict(station or {})
        title = tr("Из эфира · {v1}").format(v1=st.get('name')) if st.get("name") else tr("Из эфира")
        self.play_tracks([track], 0, None, {"kind": "radio", "title": title, "station": st})

    @Slot()
    def returnToRadio(self) -> None:  # noqa: N802
        st = self._return_station()
        if st:
            st.pop("autoReturn", None)
            self.playStation(st)

    @Slot("QVariant")
    def playTrack(self, track) -> None:  # noqa: N802
        t = _track_list(track)
        if not t:
            return
        if self._mode == MODE_TRACK and self._track.get("videoId") == t[0]["videoId"] and self._is_playing():
            return
        self.play_tracks(t, 0, None, {"kind": "track", "title": t[0].get("title", "")})

    def _start_track(self, track: Dict[str, Any], start: float = 0.0, from_interrupt: bool = False) -> None:
        if self._resolver is None and not track.get("path"):
            return
        self._token += 1
        token = self._token
        if self._mode != MODE_TRACK:
            self._finish_play_record()
            self._mode = MODE_TRACK
            self.modeChanged.emit()
        same = track.get("qid") == self._track.get("qid") and track.get("videoId") == self._track.get("videoId")
        if not same:
            self._save_position()
            self._track = dict(track)
            self._interrupts = 0
            self._prefetched = ""
            self._codec, self._bitrate = "", 0
            self.audioInfoChanged.emit()
        vid = self._track["videoId"]
        dur = float(self._track.get("durationSec") or 0)
        if start <= 0 and not from_interrupt and not same and dur > LONG_TRACK and self._settings.get("rememberPositions"):
            saved = self._db.get_track_position(vid)
            if 5 < saved < dur - 30:
                start = saved
                self._app.toast(tr("Продолжаем с {saved}").format(saved=_fmt(saved)))
        self._pos, self._dur, self._cached = float(start), dur, 0.0
        self.trackChanged.emit()
        self.songChanged.emit()
        self.positionChanged.emit()
        self.likedChanged.emit()
        self._refresh_queue()
        self._e.begin_loading()
        local = self._track.get("path")
        if not same and not from_interrupt and not local:
            self._db.add_track_play(self._track)
        self._schedule_session_save()
        if local:
            # запись эфира с диска (ТЗ §5.1, §6.1): играем файл напрямую, перемотка работает
            if not os.path.exists(local):
                self._app.toast(tr("Файл записи не найден — возможно, его переместили или удалили"))
                self._e.stop()
                return
            self._e.play(local, track=True, start=self._pos, duration_hint=dur)
            return

        def done(res, err) -> None:
            if token != self._token:
                return
            if err:
                self._on_resolve_error(err)
                return
            self._fail_streak = 0
            self._merge_track_info(res)
            wait = float(res.get("availableAt") or 0) - time.time()
            if wait > 0:
                # сервер YouTube откроет поток через несколько секунд (см. resolver.py)
                log.info("YouTube откроет поток через %.1f с", wait)
                QTimer.singleShot(int(wait * 1000) + 250, lambda: token == self._token and launch())
            else:
                launch()

        def launch() -> None:
            res = self._resolver.cached(vid) or pending.get("res")
            if not res:
                return
            # если во время загрузки пользователь перемотал — начинаем с выбранного места
            self._e.play(res["url"], track=True, start=self._pos, user_agent=res.get("userAgent") or None,
                         duration_hint=res.get("duration") or dur)
            if not self._queue.has_next() and self._settings.get("endlessMix"):
                self._extend_mix(then_play=False)
            QTimer.singleShot(4000, lambda: token == self._token and self._prefetch_next())

        pending: Dict[str, Any] = {}

        def remember(res, err) -> None:
            if res:
                pending["res"] = res
            done(res, err)

        run_async(self._resolver.resolve, remember, vid)

    def _merge_track_info(self, res: Dict[str, Any]) -> None:
        """Для вставленных ссылок сведения о треке известны только после yt-dlp — дополним."""
        t = self._track
        changed = False
        for key, src in (("title", "title"), ("artist", "artist"), ("album", "album")):
            if res.get(src) and (not t.get(key) or t.get(key) in ("Трек YouTube", tr("Трек YouTube"))):
                t[key] = res[src]
                changed = True
        if res.get("isLive") and not t.get("isLive"):
            # прямой эфир: перемотки нет, длительность HLS-окна не показываем
            t["isLive"], t["durationSec"], t["duration"] = True, 0, "LIVE"
            self._dur = 0.0
            changed = True
        elif res.get("duration") and not t.get("durationSec"):
            t["durationSec"] = int(res["duration"])
            t["duration"] = _fmt(res["duration"])
            changed = True
        if changed:
            self.trackChanged.emit()
            self.songChanged.emit()
            self._refresh_queue()

    def _on_resolve_error(self, err: BaseException) -> None:
        msg = str(err) if err.__class__.__name__ == "ResolveError" else tr("Не удалось получить звук трека")
        log.info("Трек %s не воспроизводится: %s", self._track.get("videoId"), err)
        self._fail_streak += 1
        if self._fail_streak < 4 and self._queue.has_next():
            self._app.toast(msg + tr(" — переходим к следующему"))
            token = self._token
            QTimer.singleShot(900, lambda: token == self._token and self._advance(auto=True))
        else:
            self._app.toast(msg)
            self._e.abort(error=True)

    # ---------- YouTube: события движка ----------
    @Slot(float, float, float)
    def _on_position(self, pos: float, dur: float, cached: float) -> None:
        if self._mode != MODE_TRACK:
            return
        self._pos, self._cached = pos, cached
        if dur > 0 and not self._track.get("isLive"):
            self._dur = dur
        self.positionChanged.emit()
        if self._dur > LONG_TRACK and time.time() - self._pos_saved_at > 10 and self._is_playing():
            self._save_position()
        if self._dur and self._dur - pos < PREFETCH_BEFORE_END:
            self._prefetch_next()

    def _prefetch_next(self) -> None:
        up = self._queue.upcoming()
        if not up or self._resolver is None:
            return
        vid = up[0].get("videoId")
        if vid and vid != self._prefetched and not up[0].get("path"):
            self._prefetched = vid
            run_async(self._resolver.resolve, None, vid)

    @Slot()
    def _on_track_ended(self) -> None:
        if self._mode != MODE_TRACK:
            return
        if self._dur > LONG_TRACK:
            self._db.set_track_position(self._track.get("videoId", ""), 0)
        self._advance(auto=True)

    def _advance(self, auto: bool) -> None:
        nxt = self._queue.next(auto=auto)
        if nxt is not None:
            if nxt.get("qid") == self._track.get("qid"):  # повтор трека
                self._start_track(nxt, start=0.0, from_interrupt=True)
            else:
                self._start_track(nxt)
            return
        st = self._return_station()
        if auto and st and st.get("autoReturn") and self._settings.get("returnToRadio"):
            self._app.toast(tr("Возвращаемся на «{v1}»").format(v1=st.get('name') or tr('радио')))
            QTimer.singleShot(0, lambda: self.playStation(st))
            return
        if self._settings.get("endlessMix"):
            self._extend_mix(then_play=True)
            return
        # очередь закончилась
        self._e.abort(error=False)
        self._pos = 0.0
        self.positionChanged.emit()
        self._refresh_queue()
        if not auto:
            self._app.toast(tr("Это последний трек в очереди"))

    @Slot(float)
    def _on_track_interrupted(self, pos: float) -> None:
        if self._mode != MODE_TRACK or not self._track:
            return
        if self._interrupts < 3:
            self._interrupts += 1
            log.info("Восстанавливаем трек с %.1f с (попытка %s)", pos, self._interrupts)
            self._resolver.invalidate(self._track["videoId"])
            token = self._token
            QTimer.singleShot(800 * self._interrupts,
                              lambda: token == self._token and self._start_track(self._track, start=pos,
                                                                                 from_interrupt=True))
        else:
            self._app.toast(tr("Связь с YouTube прерывается. Попробуйте позже."))
            self._e.abort(error=True)

    @Slot(str)
    def _on_track_failed(self, message: str) -> None:
        if self._mode != MODE_TRACK or not self._track:
            return
        self._resolver.invalidate(self._track["videoId"])
        if self._interrupts < 1:  # ссылка могла устареть — один раз пробуем получить новую
            self._interrupts += 1
            self._start_track(self._track, start=self._pos, from_interrupt=True)
        else:
            self._on_resolve_error(RuntimeError(message))

    # ---------- YouTube: управление ----------
    @Slot()
    def next(self) -> None:
        if self._mode != MODE_TRACK:
            st = self._fav_neighbour(1)
            if st:
                self.playStation(st)
            return
        if not self._track:
            return
        self._fail_streak = 0
        self._advance(auto=False)

    @Slot()
    def prev(self) -> None:
        if self._mode != MODE_TRACK:
            st = self._fav_neighbour(-1)
            if st:
                self.playStation(st)
            return
        if not self._track:
            return
        if self._pos > 3:
            self.seek(0)
            return
        p = self._queue.prev()
        if p is not None:
            self._start_track(p)
        else:
            self.seek(0)

    @Slot(float)
    def seek(self, seconds: float) -> None:
        if self._mode != MODE_TRACK or not self._track:
            return
        dur = self._dur or float(self._track.get("durationSec") or 0)
        seconds = max(0.0, min(float(seconds), max(0.0, dur - 0.5) if dur else float(seconds)))
        if self._state in (eng.STATE_STOPPED, eng.STATE_ERROR, eng.STATE_CONNECTING):
            self._pos = seconds  # применится при запуске
            self.positionChanged.emit()
            return
        self._e.seek(seconds)

    @Slot(float)
    def seekRelative(self, delta: float) -> None:  # noqa: N802
        self.seek(self._pos + delta)

    @Slot(float)
    def seekFraction(self, fraction: float) -> None:  # noqa: N802
        if self._dur > 0:
            self.seek(self._dur * max(0.0, min(1.0, fraction)))

    @Slot()
    def toggleShuffle(self) -> None:  # noqa: N802
        self._queue.set_shuffle(not self._queue.shuffle)
        self._db.set_setting("yt_shuffle", self._queue.shuffle)
        self._refresh_queue()
        self._schedule_session_save()

    @Slot()
    def cycleRepeat(self) -> None:  # noqa: N802
        mode = self._queue.cycle_repeat()
        self._app.toast({"off": tr("Повтор выключен"), "all": tr("Повтор очереди"), "one": tr("Повтор трека")}[mode])
        self._refresh_queue()
        self._schedule_session_save()

    @Slot("QVariant")
    def playNext(self, tracks) -> None:  # noqa: N802
        lst = _track_list(tracks)
        if not lst:
            return
        if self._mode != MODE_TRACK or not self._track:
            self.play_tracks(lst)
            return
        self._queue.play_next(lst)
        self._refresh_queue()
        self._schedule_session_save()
        self._app.toast(tr("Будет играть следующим") if len(lst) == 1 else tr("Следующими: {lst} треков").format(lst=len(lst)))

    @Slot("QVariant")
    def addToQueue(self, tracks) -> None:  # noqa: N802
        lst = _track_list(tracks)
        if not lst:
            return
        if self._mode != MODE_TRACK or not self._track:
            self.play_tracks(lst)
            return
        self._queue.add(lst)
        self._refresh_queue()
        self._schedule_session_save()
        self._app.toast(tr("Добавлено в очередь") if len(lst) == 1 else tr("В очередь добавлено: {lst}").format(lst=len(lst)))

    @Slot(int)
    def playQueueAt(self, pos: int) -> None:  # noqa: N802
        t = self._queue.jump(pos)
        if t is not None:
            self._fail_streak = 0
            self._start_track(t)

    @Slot(int)
    def removeFromQueue(self, pos: int) -> None:  # noqa: N802
        if self._queue.remove(pos):
            self._refresh_queue()
            self._schedule_session_save()

    @Slot(int, int)
    def moveInQueue(self, src: int, dst: int) -> None:  # noqa: N802
        if self._queue.move(src, dst):
            self._refresh_queue()
            self._schedule_session_save()

    @Slot()
    def clearQueue(self) -> None:  # noqa: N802
        self._queue.clear_upcoming()
        self._refresh_queue()
        self._schedule_session_save()

    @Slot()
    def toggleLike(self) -> None:  # noqa: N802
        if self._playlists and self._track:
            self._playlists.toggleLike(dict(self._track))

    def _on_liked_changed(self) -> None:
        self.likedChanged.emit()
        self.trackChanged.emit()
        self._queue_model.update_where("isLiked", lambda it: self._playlists.is_liked(it.get("videoId", "")))

    def _extend_mix(self, then_play: bool) -> None:
        """Бесконечный микс: очередь кончается — добавляем похожие треки."""
        if self._mix_loading or self._catalog is None:
            return
        seed = self._track or (self._queue.ordered()[-1] if len(self._queue) else None)
        if not seed or seed.get("path"):
            return
        self._mix_loading = True
        token = self._token

        def done(tracks, err) -> None:
            self._mix_loading = False
            have = {t.get("videoId") for t in self._queue.ordered()}
            new = [t for t in (tracks or []) if t.get("videoId") not in have][:25]
            if err or not new:
                if then_play and token == self._token:
                    self._e.abort(error=False)
                    self._app.toast(tr("Очередь закончилась") if not err else str(err))
                return
            self._queue.add(new)
            if not self._queue.source.get("title"):
                self._queue.source = {"kind": "mix", "title": tr("Микс: {v1}").format(v1=seed.get('title', ''))}
            self._refresh_queue()
            self._schedule_session_save()
            if then_play and token == self._token:
                nxt = self._queue.next()
                if nxt:
                    self._start_track(nxt)

        run_async(self._catalog.watch, done, seed["videoId"], "", True, 40)

    def _refresh_queue(self) -> None:
        cur = self._queue.position
        liked = self._playlists.is_liked if self._playlists else (lambda _v: False)
        items = []
        for i, t in enumerate(self._queue.ordered()):
            it = {k: t.get(k) for k in QUEUE_KEYS}
            it.update(pos=i, isCurrent=i == cur, isPlayed=i < cur, isLiked=liked(t.get("videoId", "")))
            items.append(it)
        self._queue_model.sync_items(items, key="qid")
        self.queueChanged.emit()

    def _save_position(self) -> None:
        if self._mode != MODE_TRACK or not self._track:
            return
        dur = self._dur or float(self._track.get("durationSec") or 0)
        if dur > LONG_TRACK and self._settings.get("rememberPositions"):
            pos = self._pos if 5 < self._pos < dur - 30 else 0
            self._db.set_track_position(self._track["videoId"], pos)
            self._pos_saved_at = time.time()

    # ---------- сохранение сеанса YouTube ----------
    def _schedule_session_save(self) -> None:
        self._session_timer.start()

    def _save_session(self) -> None:
        snap = self._queue.snapshot() if len(self._queue) else {}
        self._db.set_setting("yt_session", {"mode": self._mode, "queue": snap, "pos": round(self._pos, 1),
                                            "shuffle": self._queue.shuffle})

    def _restore_session(self) -> None:
        sess = self._db.get_setting("yt_session")
        if not isinstance(sess, dict):
            return
        try:
            cur = self._queue.restore(sess.get("queue") or {})
        except Exception:  # noqa: BLE001 — повреждённые данные просто игнорируем
            log.debug("Не удалось восстановить очередь", exc_info=True)
            self._queue.clear()
            cur = None
        self._queue.shuffle = bool(sess.get("shuffle"))
        if cur and sess.get("mode") == MODE_TRACK:
            self._mode = MODE_TRACK
            self._track = dict(cur)
            self._dur = float(cur.get("durationSec") or 0)
            self._pos = float(sess.get("pos") or 0) if self._dur > LONG_TRACK else 0.0
        self._refresh_queue()

    # ---------- будильник ----------
    def set_master_volume(self, factor: float) -> None:
        """Временный множитель громкости (0…1) — не меняет громкость пользователя."""
        self._e.set_master(factor)

    def soft_stop(self) -> None:
        """Будильник («Отложить» / «Выключить»): трек — на паузу (можно продолжить), радио — остановить."""
        if self._mode == MODE_TRACK and self._is_playing():
            self._e.pause()
        elif self._is_playing() or self._state == eng.STATE_PAUSED:
            self.stop()

    # ---------- громкость ----------
    @Slot(float)
    def setVolume(self, value: float) -> None:  # noqa: N802
        v = round_volume(value, self._max_volume())
        if self._muted and v > 0:
            self._muted = False
            self._e.set_muted(False)
            self._db.set_setting("muted", False)
            self.mutedChanged.emit()
        if v != self._volume:
            self._volume = v
            self._e.set_volume(v)
            self.volumeChanged.emit()
            self._save_timer.start()

    @Slot(float)
    def stepVolume(self, delta: float) -> None:  # noqa: N802
        self.setVolume(self._volume + delta)

    @Slot()
    def toggleMute(self) -> None:  # noqa: N802
        self._muted = not self._muted
        self._e.set_muted(self._muted)
        self._db.set_setting("muted", self._muted)
        self.mutedChanged.emit()

    # ---------- действия со станцией ----------
    @Slot()
    def toggleFavorite(self) -> None:  # noqa: N802
        if self._mode == MODE_TRACK:
            self.toggleLike()
            return
        if self._station and self._station.get("uuid"):
            self._library.toggleFavorite(dict(self._station))

    # ---------- события движка ----------
    @Slot(str)
    def _on_state(self, state: str) -> None:
        self._state = state
        windows.keep_awake(self._is_playing())
        if state in (eng.STATE_STOPPED, eng.STATE_ERROR) and self._mode == MODE_RADIO:
            self._meta_seen = 0
            self._set_song("", "", "")
        self.stateChanged.emit()

    @Slot(int)
    def _on_retry(self, n: int) -> None:
        self._retry = n
        self.stateChanged.emit()

    @Slot(str, int)
    def _on_info(self, codec: str, kbps: int) -> None:
        self._codec, self._bitrate = codec.upper(), kbps
        self.audioInfoChanged.emit()

    @Slot(str)
    def _on_meta(self, raw: str) -> None:
        if self._mode != MODE_RADIO or raw == self._raw:
            return
        parsed = parse_title(raw, self._station.get("name", ""))
        known = self._meta_seen > 0
        self._meta_seen += 1
        if not parsed:
            self._set_song("", "", raw)
            return
        artist, title = parsed
        self._set_song(artist, title, raw, known)
        row_id = self._db.add_song(artist, title, raw, self._station)
        if row_id is not None:
            now = time.time()
            row = {"id": row_id, "artist": artist, "title": title, "played_at": now,
                   "station_name": self._station.get("name", ""), "station_uuid": self._station.get("uuid", "")}
            self._library.add_song_item(row)
            self._recent.prepend_item(self._recent_item(artist, title, now), max_len=30)

    def _set_song(self, artist: str, title: str, raw: str, start_known: bool = False) -> None:
        self._raw = raw
        if (artist, title) != (self._artist, self._title) or self._song_recognized:
            self._artist, self._title = artist, title
            self._song_started = time.time()
            self._song_start_known = bool(start_known and title)
            self._song_recognized = False
            self.songChanged.emit()

    # ---------- «Что это за песня?» (этап 7.2) ----------
    def dump_recent(self, path: str, length: float = 12.0, before: float = 8.0):
        """Кусок эфира из кэша плеера в файл (см. AudioEngine.dump_recent). Можно вызывать из потока."""
        if self._mode != MODE_RADIO:
            return None
        return self._e.dump_recent(path, length, before)

    def apply_recognized(self, artist: str, title: str, song_pos: Optional[float]) -> None:
        """Песня узнана по звуку: показать её как текущую (до следующей смены названия в эфире).
        song_pos — на какой секунде песни мы сейчас (если известно) — для точного текста."""
        if self._mode != MODE_RADIO or not title:
            return
        now = time.time()
        self._artist, self._title = artist, title
        self._song_recognized = True
        if song_pos is not None and song_pos >= 0:
            self._song_started = now - song_pos
            self._song_start_known = True
        else:
            self._song_started = now
            self._song_start_known = False
        raw = f"{artist} - {title}" if artist else title
        row_id = self._db.add_song(artist, title, raw, self._station)
        if row_id is not None:
            row = {"id": row_id, "artist": artist, "title": title, "played_at": now,
                   "station_name": self._station.get("name", ""), "station_uuid": self._station.get("uuid", "")}
            self._library.add_song_item(row)
            self._recent.prepend_item(self._recent_item(artist, title, now), max_len=30)
        self.songChanged.emit()

    @staticmethod
    def _recent_item(artist: str, title: str, ts: float) -> Dict[str, Any]:
        return {"time": datetime.fromtimestamp(ts).strftime("%H:%M"), "artist": artist, "title": title,
                "text": f"{artist} — {title}" if artist else title}

    def _recent_items(self, uuid: str):
        if not uuid:
            return []
        return [self._recent_item(r["artist"] or "", r["title"] or "", r["played_at"])
                for r in self._db.recent_songs(30, station_uuid=uuid)]

    def _on_setting(self, name: str) -> None:
        if name == "volumeCurve":
            self._e.set_curve(self._settings.get("volumeCurve"))
        elif name == "fadeEnabled":
            self._e.set_fade_enabled(self._settings.get("fadeEnabled"))
        elif name == "allowBoost":
            self.maxVolumeChanged.emit()
            if self._volume > self._max_volume():
                self.setVolume(self._max_volume())
        elif name == "endlessMix":
            self.queueChanged.emit()
        elif name == "audioQuality" and self._resolver is not None:
            self._resolver.set_quality(self._settings.get("audioQuality"))

    def shutdown(self) -> None:
        self._finish_play_record()
        self._save_position()
        if self._save_timer.isActive():
            self._save_timer.stop()
        self._session_timer.stop()
        try:
            self._save_session()
        except Exception:  # noqa: BLE001
            log.debug("Не удалось сохранить сеанс", exc_info=True)
        self._db.set_setting("volume", self._volume)
        windows.keep_awake(False)
        self._e.shutdown()


def _fmt(sec: float) -> str:
    sec = int(max(0, sec))
    h, rem = divmod(sec, 3600)
    m, s = divmod(rem, 60)
    return f"{h}:{m:02d}:{s:02d}" if h else f"{m}:{s:02d}"
