"""Мост «Текст песни» (этап 4): какой текст показывать, откуда он, сдвиг, ручной поиск, свой файл.

Время для подсветки считает QML (позиция плеера с плавной интерполяцией; у радио — время с момента смены
названия в эфире). Здесь — только данные и сдвиги:

* YouTube: сдвиг запоминается для каждого трека (в кэше текстов);
* радио: если момент начала песни известен (название сменилось, пока мы слушали), действует сдвиг станции —
  он запоминается для станции и сам подстраивается, когда пользователь нажимает на строку, которую поют сейчас;
  если неизвестен (подключились посреди песни) — текст стоит, пока пользователь не нажмёт на строку.
"""

from __future__ import annotations

import logging
import time
from typing import Any, Dict, List, Optional

from PySide6.QtCore import Property, QObject, QTimer, Signal, Slot

from ...lyrics import model as lm
from ...lyrics import vocals_deps
from ...lyrics.vocals_service import analyze_source, load_cached, source_for
from ...lyrics.service import LyricsService, build_model, song_key
from ...utils.async_runner import run_async
from ...i18n import tr

log = logging.getLogger(__name__)

SOURCE_NAMES = {"lrclib": "LRCLIB", "ytmusic": "YouTube Music", "file": tr("Свой файл"), "manual": tr("LRCLIB · выбран вручную")}
STATION_DELAY_KEY = "lyrics.stationOffset."


def _plain(v: Any) -> Any:
    if hasattr(v, "toVariant"):
        v = v.toVariant()
    return v


class LyricsController(QObject):
    changed = Signal()          # текст / статус
    offsetChanged = Signal()
    activeChanged = Signal()
    candidatesChanged = Signal()
    syncChanged = Signal()      # радио: известна ли позиция
    vocalsChanged = Signal()    # «За голосом»: состояние анализа
    _vocalsProgress = Signal(int, str, float)   # из рабочего потока: (задание, текст, доля)

    def __init__(self, service: LyricsService, player, settings, app, parent=None, *, resolver=None) -> None:
        super().__init__(parent)
        self._resolver = resolver
        # «За голосом» (этап 7.1)
        self._vstate = "off"       # off radio wait nolines exact nosource missing installing idle work ready weak error
        self._vtext = ""
        self._vprogress = 0.0
        self._analysis = None
        self._analysis_id = ""
        self._vmodel: Optional[Dict[str, Any]] = None
        self._vtoken = 0
        self._vjob_id = ""
        self._deps_ok = False
        self._vocalsProgress.connect(self._on_vprogress)
        self._realign_timer = QTimer(self, singleShot=True, interval=250)
        self._realign_timer.timeout.connect(self._realign)
        self._svc = service
        self._player = player
        self._settings = settings
        self._app = app
        self._active = False
        self._key = ""
        self._req: Dict[str, Any] = {}
        self._token = 0
        self._status = "idle"   # idle | loading | ready | notfound | error | nosong
        self._error = ""
        self._model: Dict[str, Any] = {"synced": False, "wordSync": False, "plain": "", "lines": []}
        self._source = ""
        self._provider = ""
        self._offset = 0.0           # YouTube — сдвиг трека; радио — сдвиг станции
        self._session_offset = 0.0   # радио: ручная привязка, когда начало песни неизвестно
        self._manual_synced = False
        self._candidates: List[Dict[str, Any]] = []
        self._searching = False
        self._search_error = ""
        self._debounce = QTimer(self, singleShot=True, interval=350)
        self._debounce.timeout.connect(self._on_song)
        player.songChanged.connect(self._debounce.start)
        player.trackChanged.connect(self._debounce.start)
        player.modeChanged.connect(self._debounce.start)
        player.stationChanged.connect(self._debounce.start)
        # заранее (окно текста закрыто) ищем только у песни, которая играет уже несколько секунд —
        # при быстром листании очереди LRCLIB не заваливается запросами
        self._prefetch = QTimer(self, singleShot=True, interval=4000)
        self._prefetch.timeout.connect(self.ensureLoaded)
        settings.changed.connect(self._on_setting)
        self._on_song()

    # ---------- свойства ----------
    def _is_radio(self) -> bool:
        return not self._player.isTrack

    def _lines(self) -> List[Dict[str, Any]]:
        if self._vmodel is not None and self._vocals_on():
            return self._vmodel.get("lines") or []
        return self._model.get("lines") or []

    def _status_text(self) -> str:
        return {
            "idle": "", "nosong": tr("Сейчас ничего не играет") if not self._player.hasMedia else
            tr("Станция не передаёт название песни"),
            "loading": tr("Ищем текст…"), "notfound": tr("Текст не найден"), "error": self._error or tr("Ошибка поиска"),
            "ready": "",
        }.get(self._status, "")

    def _source_text(self) -> str:
        name = SOURCE_NAMES.get(self._source, "")
        if self._source == "ytmusic" and self._provider:
            name += " · " + self._provider
        return name

    def _time_known(self) -> bool:
        if not self._model.get("synced"):
            return False
        if not self._is_radio():
            return True
        return bool(self._player.songStartKnown) or self._manual_synced

    def _effective_offset(self) -> float:
        if self._is_radio() and not self._player.songStartKnown:
            return self._session_offset
        return self._offset

    status = Property(str, lambda self: self._status, notify=changed)
    statusText = Property(str, _status_text, notify=changed)
    errorText = Property(str, lambda self: self._error, notify=changed)
    hasLyrics = Property(bool, lambda self: self._status == "ready" and bool(self._model.get("plain") or self._lines()),
                         notify=changed)
    instrumental = Property(bool, lambda self: bool(self._model.get("instrumental")), notify=changed)
    synced = Property(bool, lambda self: bool(self._model.get("synced")), notify=changed)
    wordSync = Property(bool, lambda self: bool(self._model.get("wordSync")), notify=changed)
    lines = Property("QVariantList", _lines, notify=changed)
    plainText = Property(str, lambda self: self._model.get("plain") or "", notify=changed)
    source = Property(str, lambda self: self._source, notify=changed)
    sourceText = Property(str, _source_text, notify=changed)
    title = Property(str, lambda self: str(self._req.get("title") or ""), notify=changed)
    artist = Property(str, lambda self: str(self._req.get("artist") or ""), notify=changed)
    isRadio = Property(bool, _is_radio, notify=changed)
    offset = Property(float, _effective_offset, notify=offsetChanged)
    timeKnown = Property(bool, _time_known, notify=syncChanged)
    candidates = Property("QVariantList", lambda self: self._candidates, notify=candidatesChanged)
    searching = Property(bool, lambda self: self._searching, notify=candidatesChanged)
    searchError = Property(str, lambda self: self._search_error, notify=candidatesChanged)
    vocalsState = Property(str, lambda self: self._vstate, notify=vocalsChanged)
    vocalsText = Property(str, lambda self: self._vtext, notify=vocalsChanged)
    vocalsProgress = Property(float, lambda self: self._vprogress, notify=vocalsChanged)
    vocalsActive = Property(bool, lambda self: self._vmodel is not None and self._vocals_on(), notify=changed)
    defaultQuery = Property(str, lambda self: " ".join(x for x in (self.artist, self._clean_title()) if x), notify=changed)

    def _get_active(self) -> bool:
        return self._active

    def _set_active(self, v: bool) -> None:
        v = bool(v)
        if v == self._active:
            return
        self._active = v
        self.activeChanged.emit()
        if v and self._status in ("idle",) and self._req:
            self._fetch()
        if v:
            self._update_vocals()

    # QML сообщает, что окно текста открыто: искать текст в сети только тогда (кэш — всегда)
    active = Property(bool, _get_active, _set_active, notify=activeChanged)

    def _clean_title(self) -> str:
        from ...lyrics.lrclib import clean_track

        return clean_track(str(self._req.get("title") or ""))

    # ---------- смена песни ----------
    def _current_request(self) -> Dict[str, Any]:
        p = self._player
        if p.isTrack:
            t = _plain(p.track) or {}
            if not t.get("videoId") or t.get("isLive") or t.get("noLyrics"):
                return {}
            if t.get("path"):   # песня из записей эфира: текст ищется по названию
                return {"title": t.get("title") or "", "artist": t.get("artist") or "",
                        "duration": float(t.get("durationSec") or 0)}
            return {"videoId": t.get("videoId"), "title": t.get("title") or "", "artist": t.get("artist") or "",
                    "album": t.get("album") or "", "duration": float(t.get("durationSec") or 0),
                    "isVideo": bool(t.get("isVideo"))}
        if not p.hasSong:
            return {}
        st = _plain(p.station) or {}
        return {"title": p.songTitle, "artist": p.songArtist, "station": st.get("uuid") or "",
                "stationName": st.get("name") or ""}

    def _on_song(self) -> None:
        req = self._current_request()
        key = song_key(req) if req else ""
        radio_station_changed = req.get("station") != self._req.get("station")
        if key == self._key and req.get("videoId") == self._req.get("videoId"):
            # та же песня; у радио могло смениться только «известно ли начало»
            self._req = req or self._req
            self.syncChanged.emit()
            self.offsetChanged.emit()
            return
        self._token += 1
        self._key, self._req = key, req
        self._candidates, self._search_error = [], ""
        self._session_offset, self._manual_synced = 0.0, False
        self._model = {"synced": False, "wordSync": False, "plain": "", "lines": []}
        self._source = self._provider = ""
        self._error = ""
        if not req:
            self._status = "nosong"
            self._offset = 0.0
        else:
            self._offset = self._load_offset(radio_station_changed)
            row = self._svc.cached(key)
            if row and row.get("data"):
                self._apply(row["data"], row["source"])
            else:
                self._status = "idle"
                if self._active or (row and row.get("source") == "none"):
                    self._fetch()
                else:
                    self._prefetch.start()
        self._vmodel = None
        self._update_vocals(emit=False)
        self.changed.emit()
        self.offsetChanged.emit()
        self.syncChanged.emit()
        self.candidatesChanged.emit()

    def _load_offset(self, _station_changed: bool = False) -> float:
        if self._is_radio() and getattr(self._player, "songRecognized", False):
            return 0.0      # начало песни известно точно по распознаванию — задержка станции уже учтена
        if self._is_radio():
            uuid = self._req.get("station") or ""
            default = -float(self._settings.get("radioDelay") or 0.0)
            if not uuid:
                return default
            return float(self._svc.db.get_setting(STATION_DELAY_KEY + uuid, default))
        return self._svc.offset(self._key) if self._key else 0.0

    def _on_setting(self, name: str) -> None:
        if name == "radioDelay" and self._is_radio():
            self._offset = self._load_offset()
            self.offsetChanged.emit()
        elif name == "lyricsMode":
            self._update_vocals()
            self.changed.emit()

    def _apply(self, raw: Dict[str, Any], source: str) -> None:
        try:
            self._model = build_model(raw, float(self._req.get("duration") or 0))
        except Exception as exc:  # noqa: BLE001
            log.exception("Не удалось разобрать текст песни")
            self._model = {"synced": False, "wordSync": False, "plain": "", "lines": []}
            self._status, self._error = "error", tr("Текст повреждён: {exc}").format(exc=exc)
            return
        self._source = source
        self._provider = str(raw.get("provider") or "")
        empty = not self._model.get("plain") and not self._model.get("lines") and not self._model.get("instrumental")
        self._status = "notfound" if empty else "ready"

    # ---------- загрузка ----------
    def _fetch(self, force: bool = False) -> None:
        if not self._req:
            return
        self._token += 1
        token = self._token
        self._status = "loading"
        self.changed.emit()
        req = dict(self._req)

        def work():
            return self._svc.lookup(req, force=force, cancelled=lambda: token != self._token)

        run_async(work, lambda res, err: self._fetched(token, res, err))

    def _fetched(self, token: int, res: Optional[Dict[str, Any]], err: Optional[BaseException]) -> None:
        if token != self._token:
            return
        if err is not None or not res:
            self._status, self._error = "error", tr("Не удалось получить текст: {err}").format(err=err)
        elif res["status"] == "ready":
            self._apply(res["raw"], res["source"])
        elif res["status"] == "notfound":
            self._status = "notfound"
        elif res["status"] == "error":
            self._status, self._error = "error", res.get("error") or tr("Ошибка поиска")
        else:
            return
        self._vmodel = None
        self._update_vocals(emit=False)
        self.changed.emit()
        self.syncChanged.emit()

    @Slot()
    def retry(self) -> None:
        self._fetch(force=True)

    @Slot()
    def ensureLoaded(self) -> None:  # noqa: N802
        if self._status == "idle":
            self._fetch()

    # ---------- сдвиг ----------
    def _store_offset(self, value: float) -> None:
        value = round(max(-120.0, min(120.0, value)), 2)
        if self._is_radio():
            if self._player.songStartKnown:
                self._offset = value
                uuid = self._req.get("station") or ""
                if uuid:
                    self._svc.db.set_setting(STATION_DELAY_KEY + uuid, value)
            else:
                self._session_offset = value
                self._manual_synced = True
        else:
            self._offset = value
            if self._key:
                self._svc.set_offset(self._key, value)
            if self._analysis is not None and self._vocals_on():
                self._realign_timer.start()
        self.offsetChanged.emit()
        self.syncChanged.emit()

    @Slot(float)
    def nudgeOffset(self, delta: float) -> None:  # noqa: N802
        self._store_offset(self._effective_offset() + delta)

    @Slot()
    def resetOffset(self) -> None:  # noqa: N802
        if self._is_radio() and self._player.songStartKnown:
            self._store_offset(-float(self._settings.get("radioDelay") or 0.0))
        else:
            self._store_offset(0.0)
            if self._is_radio():
                self._manual_synced = False
                self.syncChanged.emit()

    @Slot(int, float)
    def syncLine(self, index: int, elapsed: float) -> None:  # noqa: N802
        """Радио: эту строку поют сейчас. elapsed — секунды с момента смены названия (считает QML)."""
        lines = self._lines()
        if not (0 <= index < len(lines)):
            return
        self._store_offset(float(lines[index]["t"]) - float(elapsed) + 0.15)

    def sync_position(self, song_pos: float) -> None:
        """Радио: «Что это за песня?» сообщило, на какой секунде песни мы сейчас — подстроить текст.
        Если название пришло из эфира, это заодно точная задержка станции (запоминается для неё)."""
        if not self._is_radio() or not self._player.hasSong:
            return
        elapsed = time.time() - float(self._player.songStartedAt) / 1000.0
        if getattr(self._player, "songRecognized", False):
            self._offset = 0.0
            self.offsetChanged.emit()
            return
        self._store_offset(float(song_pos) - elapsed)

    @Slot(float, result=int)
    def lineAt(self, t: float) -> int:  # noqa: N802
        return lm.line_index(self._lines(), t)

    # ---------- ручной поиск и свой файл ----------
    @Slot(str)
    def search(self, query: str) -> None:
        query = (query or "").strip()
        if not query:
            return
        self._searching, self._search_error = True, ""
        self.candidatesChanged.emit()
        dur = float(self._req.get("duration") or 0)

        def done(res, err):
            self._searching = False
            if err is not None:
                self._candidates, self._search_error = [], str(err) or tr("Ошибка поиска")
            else:
                self._candidates = res or []
                self._search_error = "" if self._candidates else tr("Ничего не найдено")
            self.candidatesChanged.emit()

        run_async(self._svc.search, done, query, dur)

    @Slot(int)
    def choose(self, rec_id: int) -> None:
        if not self._key:
            return
        key, token = self._key, self._token + 1
        self._token = token
        self._status = "loading"
        self.changed.emit()

        def done(raw, err):
            if token != self._token:
                return
            if err is not None or not raw:
                self._status, self._error = "error", tr("Не удалось загрузить выбранный текст: {v1}").format(v1=err or tr('пусто'))
            else:
                self._apply(raw, "manual")
                self._app.toast(tr("Текст сохранён для этой песни"))
            self._vmodel = None
            self._update_vocals(emit=False)
            self.changed.emit()
            self.syncChanged.emit()

        run_async(self._svc.choose, done, key, int(rec_id))

    @Slot()
    def loadFile(self) -> None:  # noqa: N802
        if not self._key:
            self._app.toast(tr("Сначала включите песню"))
            return
        from PySide6.QtWidgets import QFileDialog

        path, _ = QFileDialog.getOpenFileName(None, tr("Текст песни"), "",
                                              tr("Текст песни (*.lrc *.txt);;Все файлы (*)"))
        if path:
            self.loadPath(path)

    @Slot(str)
    def loadPath(self, path: str) -> None:  # noqa: N802
        if path.startswith("file:"):
            from PySide6.QtCore import QUrl

            path = QUrl(path).toLocalFile()
        try:
            raw = self._svc.load_file(self._key, path)
        except Exception as exc:  # noqa: BLE001
            self._app.toast(tr("Не удалось открыть файл: {exc}").format(exc=exc))
            return
        self._token += 1
        self._apply(raw, "file")
        self._vmodel = None
        self._update_vocals(emit=False)
        self.changed.emit()
        self.syncChanged.emit()
        self._app.toast(tr("Текст из файла сохранён для этой песни"))

    @Slot()
    def forget(self) -> None:
        """Убрать сохранённый текст этой песни и поискать заново."""
        if self._key:
            self._svc.db.delete_lyrics(self._key)
            self._fetch(force=True)

    @Slot()
    def clearCache(self) -> None:  # noqa: N802
        self._svc.db.clear_lyrics_cache()
        self._app.toast(tr("Кэш текстов очищен"))

    # ---------- «За голосом» ----------
    def _vocals_on(self) -> bool:
        return self._settings.get("lyricsMode") == "vocals"

    def _set_v(self, state: str, text: str = "", progress: float = 0.0, emit: bool = True) -> None:
        if (state, text, progress) == (self._vstate, self._vtext, self._vprogress):
            return
        self._vstate, self._vtext, self._vprogress = state, text, progress
        if emit:
            self.vocalsChanged.emit()

    def _drop_vocals(self, state: str, text: str = "", emit: bool = True) -> None:
        had = self._vmodel is not None
        self._vmodel = None
        self._vtoken += 1                        # отменить идущий анализ / подгонку
        self._vjob_id = ""
        self._set_v(state, text, emit=emit)
        if had and emit:
            self.changed.emit()

    def _update_vocals(self, start: bool = False, emit: bool = True) -> None:
        """Решить, что делать для «За голосом» с текущим треком и текстом."""
        if not self._vocals_on():
            self._drop_vocals("off", "", emit)
            return
        if self._is_radio():
            self._drop_vocals("radio", tr("«За голосом» слушает запись целиком — для радио текст идёт «По словам»"), emit)
            return
        if self._status in ("idle", "loading"):
            self._drop_vocals("wait", "", emit)
            return
        if self._status != "ready" or not self._model.get("synced"):
            self._drop_vocals("nolines", tr("Для «За голосом» нужен текст с отметками времени строк") if
                              self._status == "ready" else "", emit)
            return
        if self._model.get("wordSync"):
            self._drop_vocals("exact", tr("У этого текста уже есть точное время каждого слова — показываем его"), emit)
            return
        src = source_for(_plain(self._player.track) or {})
        if src is None:
            self._drop_vocals("nosource", tr("Этот трек не анализируется: прямой эфир или длиннее 15 минут"), emit)
            return
        if not self._deps_ok:
            if self._vstate == "installing":
                return
            self._deps_ok = vocals_deps.available()
            if not self._deps_ok:
                self._drop_vocals("missing", tr("Для «За голосом» нужны компоненты анализа звука (≈ 40 МБ, один раз)"), emit)
                return
        if self._analysis is not None and self._analysis_id == src["id"]:
            if self._vmodel is None:
                self._realign()
            return
        if self._vjob_id == src["id"]:
            return
        an = load_cached(src["id"])
        if an is not None:
            self._analysis, self._analysis_id = an, src["id"]
            self._realign()
            return
        if not (self._active or start):
            self._drop_vocals("idle", tr("Голос проанализируем, когда откроете текст"), emit)
            return
        self._start_job(src, emit)

    def _start_job(self, src: Dict[str, Any], emit: bool = True) -> None:
        self._vtoken += 1
        token = self._vtoken
        self._vjob_id = src["id"]
        self._vmodel = None
        self._set_v("work", tr("Готовим анализ голоса…"), 0.0, emit)
        resolver = self._resolver

        def work():
            return analyze_source(src, resolver, progress=lambda t, f: self._vocalsProgress.emit(token, t, f),
                                  cancelled=lambda: token != self._vtoken)

        def done(an, err):
            if token != self._vtoken:
                return
            self._vjob_id = ""
            if err is not None:
                if isinstance(err, InterruptedError):
                    return
                log.warning("«За голосом»: анализ не удался: %s", err)
                self._set_v("error", tr("Не удалось проанализировать трек: {err}").format(err=err))
                return
            self._analysis, self._analysis_id = an, src["id"]
            self._realign()

        run_async(work, done)

    @Slot(int, str, float)
    def _on_vprogress(self, token: int, text: str, frac: float) -> None:
        if token == self._vtoken and self._vstate in ("work", "installing"):
            self._set_v(self._vstate, f"{text}… {int(frac * 100)} %", frac)

    def _realign(self, emit: bool = True) -> None:
        """Подогнать слова под голос (0,1–0,5 с) — в фоне, чтобы окно не подвисало."""
        if self._analysis is None or not self._vocals_on() or not self._model.get("synced"):
            return
        from ...lyrics import vocals as vx

        an, model = self._analysis, self._model
        offset, dur = self._offset, float(self._req.get("duration") or 0)
        self._vtoken += 1
        token = self._vtoken

        def done(vm, err):
            if token != self._vtoken or model is not self._model:
                return
            if err is not None:
                log.error("«За голосом»: подгонка не удалась: %s", err)
                self._drop_vocals("error", tr("Не удалось подогнать текст: {err}").format(err=err))
                return
            total, aligned = int(vm.get("alignTotal") or 0), int(vm.get("aligned") or 0)
            if not an.reliable() or total == 0 or aligned < max(1, int(total * 0.3)):
                self._drop_vocals("weak", tr("Голос в этом треке выделить не удалось — текст идёт «По словам»"))
                return
            self._vmodel = vm
            self._set_v("ready", tr("За голосом · строк по голосу: {aligned} из {total}").format(aligned=aligned, total=total), 1.0)
            self.changed.emit()

        run_async(vx.rebuild, done, model, an, offset, dur)

    @Slot()
    def installVocals(self) -> None:  # noqa: N802
        if self._vstate == "installing":
            return
        self._vtoken += 1
        token = self._vtoken
        self._set_v("installing", tr("Скачиваем компоненты…"), 0.0)

        def work():
            vocals_deps.install(progress=lambda t, f: self._vocalsProgress.emit(token, t, f),
                                cancelled=lambda: token != self._vtoken)

        def done(_res, err):
            if token != self._vtoken:
                return
            if err is not None:
                self._set_v("missing", tr("Не удалось скачать компоненты: {err}").format(err=err))
                return
            self._deps_ok = True
            self._app.toast(tr("Компоненты «За голосом» установлены"))
            self._set_v("off", "")
            self._update_vocals(start=True)

        run_async(work, done)

    @Slot()
    def retryVocals(self) -> None:  # noqa: N802
        self._analysis, self._analysis_id = None, ""
        self._vjob_id = ""
        self._update_vocals(start=True)

    def shutdown(self) -> None:
        self._token += 1
        self._vtoken += 1

