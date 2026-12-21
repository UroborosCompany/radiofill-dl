"""Аудиодвижок на libmpv.

* Одно ядро mpv играет MP3 / AAC / OGG / Opus / FLAC / HLS / PLS / M3U.
* События mpv приходят из его собственного потока; через внутренние сигналы
  они безопасно доставляются в главный поток Qt.
* Громкость задаётся с точностью 0,5 % и не трогает системный микшер Windows.
* Плавное нарастание/затухание звука, автопереподключение с нарастающей паузой.
* Два режима: «радио» (бесконечный поток, переподключение при обрыве) и «трек» (YouTube:
  позиция, длительность, загруженная часть, перемотка; по окончании — сигнал trackEnded).
"""

from __future__ import annotations

import logging
import os
import time
from typing import Callable, Optional

from PySide6.QtCore import QEasingCurve, QObject, QTimer, QVariantAnimation, Signal, Slot

from .. import APP_NAME
from ..utils.c_locale import ensure_c_numeric
from ..paths import vendor_dir
from . import eq as eqm
from .volume import CURVE_NATURAL, ui_to_mpv
from ..i18n import tr

log = logging.getLogger(__name__)


def _fmt_time(sec: float) -> str:
    sec = max(0, int(sec))
    h, m, s = sec // 3600, sec % 3600 // 60, sec % 60
    return f"{h}:{m:02d}:{s:02d}" if h else f"{m}:{s:02d}"

# Причины окончания файла в mpv (MPV_END_FILE_REASON_*)
END_EOF, END_RESTARTED, END_STOP, END_QUIT, END_ERROR, END_REDIRECT = range(6)

STATE_STOPPED = "stopped"
STATE_CONNECTING = "connecting"
STATE_PLAYING = "playing"
STATE_BUFFERING = "buffering"
STATE_PAUSED = "paused"
STATE_RECONNECTING = "reconnecting"
STATE_ERROR = "error"


def load_mpv_module():
    """Подключить libmpv: сначала ищем libmpv-2.dll в папке vendor, затем в системе."""
    vd = vendor_dir()
    if vd.exists():
        os.environ["PATH"] = str(vd) + os.pathsep + os.environ.get("PATH", "")
        if hasattr(os, "add_dll_directory"):
            try:
                os.add_dll_directory(str(vd))
            except OSError:
                pass
    import mpv  # noqa: WPS433 — импорт после настройки PATH намеренно

    return mpv


def clip_window(pos: float, ranges, length: float = 12.0, before: float = 8.0) -> Optional[dict]:
    """Какой кусок кэша взять для распознавания: `before` с до текущего момента и остальное после,
    в пределах загруженного участка. → {"start", "end", "pos", "short"} или None (позиция вне кэша)."""
    rng = None
    for r in ranges:
        if r.get("start") is None or r.get("end") is None:
            continue
        if float(r["start"]) - 0.5 <= pos <= float(r["end"]) + 0.5:
            rng = r
            break
    if rng is None:
        return None
    r0, r1 = float(rng["start"]), float(rng["end"])
    start = max(r0, pos - before)
    end = min(r1, start + length)
    if end - start < length:
        start = max(r0, end - length)
    return {"start": start, "end": end, "pos": pos, "short": end - start < 6.0}


class AudioEngine(QObject):
    stateChanged = Signal(str)
    metadataChanged = Signal(str)          # «сырое» название песни из эфира
    audioInfoChanged = Signal(str, int)    # кодек, битрейт (кбит/с)
    retryChanged = Signal(int)             # номер попытки переподключения
    errorOccurred = Signal(str)
    # режим трека
    positionChanged = Signal(float, float, float)  # позиция, длительность, докуда загружено (с)
    trackEnded = Signal()                          # трек доиграл до конца
    trackInterrupted = Signal(float)               # поток оборвался посреди трека (позиция)
    trackFailed = Signal(str)                      # трек не удалось открыть
    notice = Signal(str)                           # сообщение для пользователя (всплывающее уведомление)

    # внутренние сигналы: поток mpv → главный поток
    _evMeta = Signal(object)
    _evEnd = Signal(int, int)
    _evLoaded = Signal()
    _evCache = Signal(bool)
    _evAudio = Signal(bool)
    devicesChanged = Signal()

    RETRY_DELAYS = (1, 2, 4, 8, 15, 30, 30, 30)
    RETRY_NEVER_LOADED = 3        # если станция ни разу не открылась — сдаёмся быстрее
    PAUSE_DISCONNECT_MS = 30_000  # после 30 с паузы поток отключается (экономия трафика)

    # Опции для треков YouTube (задаются при открытии файла, радио не затрагивают).
    # Весь трек держим в памяти (128 МБ ≈ 2 ч Opus): перемотка по загруженному не требует сети.
    # force-seekable: если сервер или посредник (антивирус с проверкой HTTPS, прокси, VPN) не сообщает,
    # что поддерживает частичную загрузку, mpv без этой опции молча отказывается перематывать
    # («Cannot seek in this stream») — ползунок просто не действует.
    TRACK_FILE_OPTS = dict(force_seekable="yes", demuxer_max_bytes="128MiB", demuxer_max_back_bytes="128MiB")
    SEEK_STALL_S = 8.0            # перемотка за пределы загруженного не началась за это время → сеть без Range

    # Встроенные Lua-скрипты mpv (OSC, консоль, статистика, меню…) плееру без видео не нужны.
    # К тому же LuaJIT на Windows сообщает о своих внутренних ошибках через SEH-исключения,
    # из-за которых faulthandler засоряет crash.log ложными «Windows fatal exception».
    # Не все версии libmpv знают все опции, поэтому пробуем по убыванию.
    _NO_SCRIPTS = (
        dict(config=False, load_scripts=False, osc=False, load_stats_overlay=False, load_console=False,
             load_select=False, load_positioning=False, load_commands=False, load_auto_profiles="no"),
        dict(config=False, load_scripts=False, osc=False, load_stats_overlay=False, load_auto_profiles="no"),
        dict(load_scripts=False, osc=False),
        {},
    )

    @classmethod
    def _create_mpv(cls, mpv, opts: dict):
        last_exc: Optional[Exception] = None
        for extra in cls._NO_SCRIPTS:
            try:
                return mpv.MPV(**{**opts, **extra})
            except Exception as exc:  # noqa: BLE001 — неизвестная опция в старой libmpv
                last_exc = exc
                log.debug("libmpv не приняла опции %s: %s", list(extra), exc)
        raise last_exc  # type: ignore[misc]

    def __init__(self, user_agent: str, ao: Optional[str] = None, parent: Optional[QObject] = None) -> None:
        super().__init__(parent)
        mpv = load_mpv_module()
        opts = dict(
            video=False,
            ytdl=False,
            terminal=False,
            input_default_bindings=False,
            input_vo_keyboard=False,
            idle="yes",
            cache="yes",
            demuxer_max_bytes="32MiB",
            demuxer_max_back_bytes="8MiB",
            network_timeout=20,
            user_agent=user_agent,
            volume_max=150,
            audio_client_name=APP_NAME,
        )
        if ao:
            opts["ao"] = ao
        self._last_mpv_msg = ""
        ensure_c_numeric()
        opts["log_handler"] = self._mpv_log
        opts["loglevel"] = "warn"
        self._m = self._create_mpv(mpv, opts)
        self._default_ua = user_agent

        # режим трека (YouTube)
        self._track = False
        self._pos = 0.0
        self._dur = 0.0
        self._cache_end = 0.0
        self._seek_target: Optional[float] = None
        self._pending_seek: Optional[float] = None      # перемотать, когда это место загрузится
        self._seek_check: Optional[tuple] = None         # (цель, срок) — проверка, что перемотка состоялась
        self._partial = False                            # текущий поток перематывается только по загруженному
        self._no_range = False                           # в этой сети уже встречался поток без Range
        self._last_ua: Optional[str] = None
        self._pos_timer = QTimer(self, interval=250)
        self._pos_timer.timeout.connect(self._poll_position)

        self._state = STATE_STOPPED
        self._url: Optional[str] = None
        self._want = False
        self._ever_loaded = False
        self._retry = 0
        self._stopped_while_paused = False

        self._ui_volume = 40.0
        self._curve = CURVE_NATURAL
        self._fade_enabled = True
        self._fade = 1.0
        self._master = 1.0          # таймер сна / будильник: плавно меняют громкость, не трогая настройку пользователя
        self._muted = False
        self._after_fade: Optional[Callable[[], None]] = None
        self._codec = ""
        self._bitrate = 0

        # звуковые фильтры (эквалайзер, Preamp, баланс…) — см. app/core/eq.py
        self._fstate = eqm.FilterState()
        self._applied: Optional[eqm.FilterState] = None  # что сейчас в работающей цепочке
        self._af_set = ""                                # последняя строка, записанная в свойство af
        self._af_stereo = False                          # есть ли в цепочке stereotools
        self._graph_live = False                         # фильтры инициализированы (идёт звук)

        self._anim = QVariantAnimation(self)
        self._anim.setEasingCurve(QEasingCurve.Type.InOutQuad)
        self._anim.valueChanged.connect(self._on_fade_value)
        self._anim.finished.connect(self._on_fade_finished)

        self._retry_timer = QTimer(self, singleShot=True)
        self._retry_timer.timeout.connect(self._do_retry)
        self._pause_timer = QTimer(self, singleShot=True)
        self._pause_timer.timeout.connect(self._disconnect_paused)
        self._info_timer = QTimer(self, interval=2000)
        self._info_timer.timeout.connect(self._poll_info)

        self._evMeta.connect(self._on_meta)
        self._evEnd.connect(self._on_end)
        self._evLoaded.connect(self._on_loaded)
        self._evCache.connect(self._on_cache)
        self._evAudio.connect(self._on_audio_params)

        self._m.observe_property("metadata", lambda _n, v: self._evMeta.emit(v))
        self._m.observe_property("paused-for-cache", lambda _n, v: self._evCache.emit(bool(v)))
        self._m.observe_property("audio-params", lambda _n, v: self._evAudio.emit(bool(v)))
        try:
            self._m.observe_property("audio-device-list", lambda _n, _v: self.devicesChanged.emit())
        except Exception:  # noqa: BLE001
            pass

        @self._m.event_callback("end-file")
        def _end(event):  # поток mpv
            data = event.data
            self._evEnd.emit(int(data.reason), int(data.error))

        @self._m.event_callback("file-loaded")
        def _loaded(_event):  # поток mpv
            self._evLoaded.emit()

        self._apply_volume()
        self._prepare_filters()

    def _mpv_log(self, level: str, component: str, text: str) -> None:
        """Предупреждения и ошибки libmpv — в radiofill.log (вызывается из потока mpv)."""
        msg = f"{component}: {text.strip()}"
        if msg == self._last_mpv_msg or "client removed during hook" in msg:
            return
        self._last_mpv_msg = msg
        if level in ("fatal", "error"):
            log.warning("mpv %s", msg)
        else:
            log.info("mpv %s", msg)

    # ---------- свойства ----------
    @property
    def state(self) -> str:
        return self._state

    @property
    def is_track(self) -> bool:
        return self._track

    @property
    def position(self) -> float:
        return self._pos

    @property
    def duration(self) -> float:
        return self._dur

    def _set_state(self, state: str) -> None:
        if state != self._state:
            log.debug("Состояние: %s → %s", self._state, state)
            self._state = state
            self.stateChanged.emit(state)

    # ---------- громкость ----------
    def set_volume(self, ui_volume: float) -> None:
        self._ui_volume = max(0.0, float(ui_volume))
        self._apply_volume()

    def set_curve(self, curve: str) -> None:
        self._curve = curve or CURVE_NATURAL
        self._apply_volume()

    def set_master(self, factor: float) -> None:
        f = min(1.0, max(0.0, float(factor)))
        if abs(f - self._master) > 1e-4:
            self._master = f
            self._apply_volume()

    def set_fade_enabled(self, enabled: bool) -> None:
        self._fade_enabled = bool(enabled)

    def set_muted(self, muted: bool) -> None:
        self._muted = bool(muted)
        try:
            self._m.mute = self._muted
        except Exception:  # noqa: BLE001
            log.exception("Не удалось переключить mute")

    def _apply_volume(self) -> None:
        value = min(150.0, ui_to_mpv(self._ui_volume, self._curve) * self._fade * self._master)
        ensure_c_numeric()
        try:
            self._m.volume = value
        except Exception as exc:  # noqa: BLE001
            # не засоряем журнал трассировками на каждом шаге плавной громкости
            if str(exc) != getattr(self, "_vol_err", ""):
                self._vol_err = str(exc)
                log.warning("Не удалось установить громкость %.2f: %s", value, exc)

    def _fade_to(self, target: float, ms: int, after: Optional[Callable[[], None]] = None) -> None:
        self._anim.stop()
        self._after_fade = after
        if not self._fade_enabled or ms <= 0:
            self._fade = target
            self._apply_volume()
            self._on_fade_finished()
            return
        self._anim.setDuration(ms)
        self._anim.setStartValue(float(self._fade))
        self._anim.setEndValue(float(target))
        self._anim.start()

    @Slot(object)
    def _on_fade_value(self, value) -> None:
        self._fade = float(value)
        self._apply_volume()

    @Slot()
    def _on_fade_finished(self) -> None:
        cb, self._after_fade = self._after_fade, None
        if cb:
            cb()

    # ---------- управление ----------
    def begin_loading(self, track: bool = True) -> None:
        """Остановить текущий звук и показать «Подключение…» — пока yt-dlp получает ссылку на трек."""
        self._anim.stop()
        self._after_fade = None
        for t in (self._retry_timer, self._pause_timer, self._info_timer, self._pos_timer):
            t.stop()
        self._want = True
        self._track = track
        self._set_retry(0)
        try:
            self._m.stop()
        except Exception:  # noqa: BLE001
            pass
        self._set_state(STATE_CONNECTING)

    def play(self, url: str, track: bool = False, start: float = 0.0, user_agent: Optional[str] = None,
             duration_hint: float = 0.0) -> None:
        """Запустить поток. track=True — трек YouTube (есть длительность и перемотка)."""
        self._anim.stop()
        self._after_fade = None
        self._retry_timer.stop()
        self._pause_timer.stop()
        self._pos_timer.stop()
        self._track = bool(track)
        self._pos = max(0.0, float(start or 0))
        self._dur = float(duration_hint or 0)
        self._cache_end = 0.0
        self._seek_target = None
        self._pending_seek = None
        self._seek_check = None
        self._partial = False
        self._last_ua = user_agent
        self.positionChanged.emit(self._pos, self._dur, 0.0)
        try:
            self._m.user_agent = user_agent or self._default_ua
        except Exception:  # noqa: BLE001
            log.debug("Не удалось установить user-agent", exc_info=True)
        self._url = url
        self._want = True
        self._ever_loaded = False
        self._stopped_while_paused = False
        self._set_retry(0)
        self._codec, self._bitrate = "", 0
        self.audioInfoChanged.emit("", 0)
        self._fade = 0.0 if self._fade_enabled else 1.0
        self._apply_volume()
        self._set_state(STATE_CONNECTING)
        ensure_c_numeric()
        try:
            self._prepare_filters()
            self._m.pause = False
            if not self._track:
                self._m.loadfile(url, "replace")
            elif self._pos > 0.5 and self._no_range:
                # сеть без Range: открыть с нужного места нельзя — играем с начала и перейдём, когда догрузится
                self._pending_seek = self._pos
                self._pos = 0.0
                self._m.loadfile(url, "replace", **self.TRACK_FILE_OPTS)
            elif self._pos > 0.5:
                self._seek_check = (self._pos, time.time() + self.SEEK_STALL_S + 4)
                self._m.loadfile(url, "replace", start=f"{self._pos:.2f}", **self.TRACK_FILE_OPTS)
            else:
                self._m.loadfile(url, "replace", **self.TRACK_FILE_OPTS)
        except Exception as exc:  # noqa: BLE001
            log.exception("loadfile не удался")
            self._fail(tr("Не удалось открыть поток: {exc}").format(exc=exc))

    # ---------- перемотка (только трек) ----------
    def seek(self, seconds: float) -> None:
        if not self._track:
            return
        dur = self._dur
        target = max(0.0, float(seconds))
        if dur > 0:
            target = min(target, max(0.0, dur - 0.25))
        loaded = self._state in (STATE_PLAYING, STATE_BUFFERING, STATE_PAUSED) and self._ever_loaded
        if not loaded:
            # трек ещё открывается или остановлен — позицию применит контроллер при запуске
            self._pos = target
            self.positionChanged.emit(self._pos, self._dur, self._cache_end)
            return
        beyond = target > self._cache_end - 0.5 and not (dur > 0 and self._cache_end >= dur - 0.5)
        if self._partial and beyond:
            # этот поток перематывается только по загруженной части — перейдём, как только догрузится
            self._pending_seek = target
            self._seek_target = None
            self.notice.emit(tr("Перемотка на {target} — догружаем трек…").format(target=_fmt_time(target)))
            return
        self._pending_seek = None
        self._pos = target
        self._seek_target = target
        self.positionChanged.emit(self._pos, self._dur, self._cache_end)
        self._mpv_seek(target)
        self._seek_check = (target, time.time() + self.SEEK_STALL_S) if beyond else None

    def _mpv_seek(self, target: float) -> bool:
        ensure_c_numeric()
        try:
            self._m.seek(target, "absolute")
            return True
        except Exception as exc:  # noqa: BLE001
            log.warning("mpv отказал в перемотке на %.1f с: %s", target, exc)
            return False

    def _seek_stalled(self, target: float) -> None:
        """Перемотка за пределы загруженного не состоялась: сервер/посредник не выполняет запросы Range.
        Открываем трек заново с начала и перейдём к цели, когда она загрузится (по кэшу перемотка работает)."""
        log.warning("Перемотка на %.1f с не состоялась — сеть не поддерживает частичную загрузку; "
                    "перематываем по загруженной части", target)
        self._no_range = True
        self.notice.emit(tr("Ваша сеть не даёт перематывать дальше загруженного — перейдём, как только трек догрузится"))
        if self._url:
            self.play(self._url, track=True, start=target, user_agent=self._last_ua, duration_hint=self._dur)

    @Slot()
    def _poll_position(self) -> None:
        if not self._track:
            return
        try:
            pos = self._m.time_pos
            dur = self._m.duration
            cache = self._m.demuxer_cache_time
        except Exception:  # noqa: BLE001
            return
        if dur:
            self._dur = float(dur)
        if pos is not None:
            pos = float(pos)
            # пока mpv выполняет перемотку, он может кратко отдавать старую позицию
            if self._seek_target is not None:
                if abs(pos - self._seek_target) < 2.5:
                    self._seek_target = None
                else:
                    pos = self._seek_target
            self._pos = pos
        if cache is not None:
            self._cache_end = float(cache)
        # отложенная перемотка: нужное место загрузилось
        if self._pending_seek is not None:
            tgt = self._pending_seek
            if self._cache_end >= tgt + 1.0 or (self._dur > 0 and self._cache_end >= self._dur - 0.5):
                self._pending_seek = None
                self._seek_target = tgt
                self._pos = tgt
                self._mpv_seek(tgt)
        # проверка: перемотка за пределы загруженного действительно началась
        if self._seek_check is not None:
            tgt, deadline = self._seek_check
            moved = pos is not None and self._seek_target is None and self._pos > tgt + 0.3
            if moved:
                self._seek_check = None
            elif time.time() > deadline:
                self._seek_check = None
                if self._state in (STATE_PLAYING, STATE_BUFFERING) and (cache is None or float(cache) < tgt + 0.5):
                    self._seek_stalled(tgt)
                    return
        self.positionChanged.emit(self._pos, self._dur, self._cache_end)

    def pause(self) -> None:
        if self._state not in (STATE_PLAYING, STATE_BUFFERING, STATE_CONNECTING, STATE_RECONNECTING):
            return
        self._want = False
        self._retry_timer.stop()
        self._set_state(STATE_PAUSED)

        def do_pause() -> None:
            try:
                self._m.pause = True
            except Exception:  # noqa: BLE001
                log.exception("Пауза не удалась")
            if not self._track:  # трек держим открытым: он уже загружен, а позиция важна
                self._pause_timer.start(self.PAUSE_DISCONNECT_MS)

        self._fade_to(0.0, 160, do_pause)

    def resume(self) -> None:
        if not self._url:
            return
        if self._state in (STATE_STOPPED, STATE_ERROR) or self._stopped_while_paused:
            if self._track:
                self.play(self._url, track=True, start=self._pos, duration_hint=self._dur)
            else:
                self.play(self._url)
            return
        if self._state != STATE_PAUSED:
            return
        self._pause_timer.stop()
        self._want = True
        try:
            self._m.pause = False
        except Exception:  # noqa: BLE001
            log.exception("Снятие паузы не удалось")
        self._set_state(STATE_PLAYING)
        self._fade_to(1.0, 300)

    def stop(self) -> None:
        self._want = False
        self._retry_timer.stop()
        self._pause_timer.stop()
        self._info_timer.stop()
        self._pos_timer.stop()
        self._seek_target = None
        self._set_retry(0)

        def do_stop() -> None:
            try:
                self._m.stop()
            except Exception:  # noqa: BLE001
                log.exception("Остановка не удалась")

        if self._state in (STATE_PLAYING, STATE_BUFFERING):
            self._fade_to(0.0, 200, do_stop)
        else:
            self._anim.stop()
            do_stop()
        self._set_state(STATE_STOPPED)

    def abort(self, error: bool = False) -> None:
        """Прекратить попытки воспроизведения (например, трек не удалось получить или очередь кончилась)."""
        self._want = False
        for t in (self._retry_timer, self._pause_timer, self._info_timer, self._pos_timer):
            t.stop()
        self._anim.stop()
        self._after_fade = None
        try:
            self._m.stop()
        except Exception:  # noqa: BLE001
            pass
        self._set_state(STATE_ERROR if error else STATE_STOPPED)

    def shutdown(self) -> None:
        self._want = False
        for t in (self._retry_timer, self._pause_timer, self._info_timer, self._pos_timer):
            t.stop()
        self._anim.stop()
        try:
            self._m.terminate()
        except Exception:  # noqa: BLE001
            log.exception("Ошибка при завершении mpv")

    # ---------- звуковые фильтры ----------
    @property
    def filter_state(self) -> "eqm.FilterState":
        return self._fstate

    def set_filters(self, state: "eqm.FilterState") -> None:
        """Применить новое состояние фильтров. Во время звучания — командами на лету, без пауз."""
        if state == self._fstate:
            return
        self._fstate = state
        if not self._graph_live:
            self._prepare_filters()
            return
        cmds = eqm.live_commands(self._applied, state, self._af_stereo)
        if cmds is None or not self._run_commands(cmds):
            log.info("Перестройка цепочки фильтров")
            self._prepare_filters(force=True)
            return
        self._applied = state

    def dump_recent(self, path: str, length: float = 12.0, before: float = 8.0) -> Optional[dict]:
        """«Что это за песня?»: записать в файл кусок эфира из кэша плеера — по возможности `before` секунд
        до текущего момента и остаток после (mpv заранее подгружает поток вперёд). Это ровно то, что слышит
        человек, без второго подключения. → {"start", "end", "pos"} (время потока) или None."""
        if self._track or self._state not in (STATE_PLAYING, STATE_BUFFERING):
            return None
        try:
            pos = self._m.time_pos
            cache = self._m.demuxer_cache_state or {}
        except Exception:  # noqa: BLE001
            return None
        if pos is None:
            return None
        win = clip_window(float(pos), cache.get("seekable-ranges") or [], length, before)
        if win is None or win["short"]:
            return win
        start, end = win["start"], win["end"]
        ensure_c_numeric()
        try:
            self._m.command("dump-cache", f"{start:.3f}", f"{end:.3f}", path)
        except Exception as exc:  # noqa: BLE001 — старая libmpv без dump-cache
            log.info("dump-cache не удался: %s", exc)
            return None
        return win

    def _run_commands(self, cmds) -> bool:
        ensure_c_numeric()
        try:
            for c in cmds:
                self._m.command("af-command", *c)
            return True
        except Exception as exc:  # noqa: BLE001
            log.debug("af-command не прошла: %s", exc)
            return False

    def _prepare_filters(self, force: bool = False) -> None:
        """Записать актуальную цепочку в свойство af (перед запуском потока или при перестройке)."""
        ensure_c_numeric()
        st = self._fstate
        stereo = st.needs_stereo_stage()
        text = eqm.af_string(st, stereo)
        if force or text != self._af_set:
            try:
                self._m.af = text
                self._af_set = text
            except Exception:  # noqa: BLE001
                log.exception("Не удалось установить фильтры: %s", text)
                try:
                    self._m.af = ""
                except Exception:  # noqa: BLE001
                    pass
                self._af_set = ""
        self._af_stereo = stereo
        self._applied = st
        if force:
            self._graph_live = False

    @Slot(bool)
    def _on_audio_params(self, has_audio: bool) -> None:
        # Цепочка (пере)создана: mpv строит её из строки af. Значения, менявшиеся командами,
        # в строку не попадали — поэтому повторяем полный набор команд (это дёшево и без щелчков).
        self._graph_live = has_audio
        if has_audio and self._af_set:
            cmds = eqm.live_commands(None, self._fstate, self._af_stereo)
            if cmds and self._run_commands(cmds):
                self._applied = self._fstate

    # ---------- устройство вывода ----------
    def audio_devices(self) -> list:
        try:
            items = self._m.audio_device_list or []
        except Exception:  # noqa: BLE001
            return []
        return [{"name": str(d.get("name", "")), "description": str(d.get("description", "") or d.get("name", ""))}
                for d in items if d.get("name")]

    def audio_device(self) -> str:
        try:
            return str(self._m.audio_device or "auto")
        except Exception:  # noqa: BLE001
            return "auto"

    def set_audio_device(self, name: str) -> bool:
        name = name or "auto"
        if name != "auto" and name not in {d["name"] for d in self.audio_devices()}:
            log.warning("Устройство вывода не найдено: %s — используется системное", name)
            name = "auto"
        try:
            self._m.audio_device = name
            return True
        except Exception:  # noqa: BLE001
            log.exception("Не удалось выбрать устройство %s", name)
            return False

    # ---------- события mpv (уже в главном потоке) ----------
    @Slot()
    def _on_loaded(self) -> None:
        if not self._want:
            return
        self._ever_loaded = True
        self._set_retry(0)
        self._set_state(STATE_PLAYING)
        self._fade_to(1.0, 350)
        self._info_timer.start()
        QTimer.singleShot(800, self._poll_info)
        if self._track:
            try:
                seekable = self._m.seekable
                self._partial = bool(self._m.partially_seekable)
            except Exception:  # noqa: BLE001
                seekable, self._partial = None, False
            if self._partial:
                if not self._no_range:
                    log.warning("Сервер/посредник не поддерживает частичную загрузку (Range): перемотка — "
                                "по загруженной части трека")
                self._no_range = True
            else:
                log.debug("Трек открыт: seekable=%s", seekable)
            self._pos_timer.start()
            self._poll_position()

    @Slot(bool)
    def _on_cache(self, waiting: bool) -> None:
        if not self._want:
            return
        if waiting and self._state == STATE_PLAYING:
            self._set_state(STATE_BUFFERING)
        elif not waiting and self._state == STATE_BUFFERING:
            self._set_state(STATE_PLAYING)

    @Slot(object)
    def _on_meta(self, meta) -> None:
        if not isinstance(meta, dict) or self._track:
            return
        lower = {str(k).lower(): v for k, v in meta.items()}
        title = lower.get("icy-title") or lower.get("streamtitle") or ""
        self.metadataChanged.emit(str(title))

    @Slot(int, int)
    def _on_end(self, reason: int, error: int) -> None:
        if reason not in (END_EOF, END_ERROR) or not self._want:
            return
        if self._track:
            self._on_track_end(reason, error)
            return
        log.info("Поток прервался (reason=%s, error=%s)", reason, error)
        self._schedule_retry()

    def _on_track_end(self, reason: int, error: int) -> None:
        self._pos_timer.stop()
        self._info_timer.stop()
        pos, dur = self._pos, self._dur
        if reason == END_EOF and (dur <= 0 or pos >= dur - 4):
            log.info("Трек доиграл (%.1f / %.1f)", pos, dur)
            self._pos = dur
            self.positionChanged.emit(self._pos, self._dur, self._cache_end)
            self._set_state(STATE_CONNECTING)  # контроллер сразу запустит следующий трек или остановит
            self.trackEnded.emit()
        elif self._ever_loaded:
            log.info("Трек оборвался на %.1f с (reason=%s, error=%s)", pos, reason, error)
            self._set_state(STATE_RECONNECTING)
            self.trackInterrupted.emit(pos)
        else:
            log.info("Трек не открылся (reason=%s, error=%s)", reason, error)
            self._want = False
            self._set_state(STATE_ERROR)
            self.trackFailed.emit(tr("Не удалось открыть звук трека"))

    # ---------- переподключение ----------
    def _set_retry(self, n: int) -> None:
        if n != self._retry:
            self._retry = n
            self.retryChanged.emit(n)

    def _schedule_retry(self) -> None:
        limit = len(self.RETRY_DELAYS) if self._ever_loaded else self.RETRY_NEVER_LOADED
        if self._retry >= limit:
            self._fail(tr("Станция не отвечает. Попробуйте позже или выберите другую."))
            return
        delay = self.RETRY_DELAYS[self._retry]
        self._set_retry(self._retry + 1)
        self._info_timer.stop()
        self._set_state(STATE_RECONNECTING)
        self._retry_timer.start(delay * 1000)

    @Slot()
    def _do_retry(self) -> None:
        if not self._want or not self._url:
            return
        log.info("Переподключение, попытка %s", self._retry)
        try:
            self._prepare_filters()
            self._m.loadfile(self._url, "replace")
        except Exception as exc:  # noqa: BLE001
            log.exception("Переподключение не удалось")
            self._fail(str(exc))

    def _fail(self, message: str) -> None:
        self._want = False
        self._info_timer.stop()
        try:
            self._m.stop()
        except Exception:  # noqa: BLE001
            pass
        self._set_state(STATE_ERROR)
        self.errorOccurred.emit(message)

    @Slot()
    def _disconnect_paused(self) -> None:
        if self._state == STATE_PAUSED:
            self._stopped_while_paused = True
            try:
                self._m.stop()
            except Exception:  # noqa: BLE001
                pass

    # ---------- сведения о потоке ----------
    @Slot()
    def _poll_info(self) -> None:
        try:
            codec = self._m.audio_codec_name or ""
            br = self._m.audio_bitrate or 0
        except Exception:  # noqa: BLE001
            return
        kbps = int(round(float(br) / 1000)) if br else 0
        if kbps and self._bitrate:
            kbps = int(round(self._bitrate * 0.7 + kbps * 0.3))  # сглаживание для VBR
        if codec != self._codec or abs(kbps - self._bitrate) >= 2:
            self._codec, self._bitrate = codec, kbps
            self.audioInfoChanged.emit(codec, kbps)

