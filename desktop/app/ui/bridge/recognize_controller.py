"""«Что это за песня?» (этап 7.2): распознавание песни в эфире радио по звуку.

По кнопке: берём ~12 с эфира из кэша плеера (ровно то, что слышно; если не вышло — отдельно подключаемся
к потоку), считаем отпечаток (app/recognize/shazam.py) и спрашиваем сервис. Если не узнали — слушаем
ещё и пробуем снова (до трёх попыток, ~25 с: мог говорить ведущий). Узнанная песня становится текущей
песней станции (история, ⭐, «Включить на YouTube», текст — сразу синхронно, т. к. известно, на какой
секунде песни мы сейчас).

QML-имя: Recognize.
"""

from __future__ import annotations

import logging
import os
import tempfile
import time
from typing import Any, Callable, Dict, Optional

from PySide6.QtCore import Property, QObject, QTimer, Signal, Slot

from ...lyrics import vocals_deps
from ...utils.async_runner import run_async
from ...i18n import tr

log = logging.getLogger(__name__)

ATTEMPTS = 3
RETRY_GAP_MS = 6000
CLIP_SECONDS = 12.0


def _plain(v: Any) -> Any:
    if hasattr(v, "toVariant"):
        v = v.toVariant()
    return v


def decode_mono(path: str):
    from ...lyrics import vocals as vx

    st = vx.decode(path)
    return st.mean(axis=0)


def _decode_tail(source, seconds: float, cancelled: Callable[[], bool], opts=None):
    import av
    import numpy as np

    from ...lyrics.vocals import SR

    out, total = [], 0
    with av.open(source, options=opts or {}, timeout=15) as c:
        stream = next((s for s in c.streams if s.type == "audio"), None)
        if stream is None:
            raise RuntimeError(tr("в потоке нет звука"))
        rs = av.AudioResampler(format="flt", layout="mono", rate=SR)
        try:
            for frame in c.decode(stream):
                if cancelled():
                    raise InterruptedError
                for f in rs.resample(frame):
                    a = f.to_ndarray().reshape(-1)
                    out.append(a)
                    total += len(a)
                if total >= seconds * SR:
                    break
        except av.error.FFmpegError:
            if total < 3 * SR:            # оборванный конец буфера — не страшно, если звука уже достаточно
                raise
    return np.concatenate(out) if out else np.zeros(0, dtype=np.float32)


def capture_network(url: str, user_agent: str, seconds: float = CLIP_SECONDS,
                    cancelled: Callable[[], bool] = lambda: False):
    """Запасной путь: подключиться к потоку станции и снять `seconds` секунд звука (моно 16 кГц).
    Поток читается через requests (надёжный TLS), звук декодирует PyAV; если не вышло (HLS и т. п.) —
    PyAV открывает ссылку сам."""
    import io

    import requests

    headers = {"User-Agent": user_agent or "RadioFillDL", "Icy-MetaData": "0"}
    err: Optional[BaseException] = None
    try:
        buf = io.BytesIO()
        deadline = time.time() + 25
        with requests.get(url, headers=headers, stream=True, timeout=(10, 15)) as r:
            r.raise_for_status()
            ctype = r.headers.get("content-type", "")
            if "mpegurl" in ctype or "html" in ctype:
                raise RuntimeError(tr("не прямой звуковой поток"))
            try:
                kbps = int(str(r.headers.get("icy-br", "")).split(",")[0] or 0)
            except ValueError:
                kbps = 0
            # сколько байт нужно на `seconds` секунд (+1 с запаса); битрейт неизвестен — проверяем декодированием
            need = int(kbps * 125 * (seconds + 1)) if 16 <= kbps <= 512 else 0
            next_check = 96 * 1024
            for chunk in r.iter_content(16 * 1024):
                if cancelled():
                    raise InterruptedError
                buf.write(chunk)
                if time.time() > deadline or buf.tell() >= 700 * 1024:
                    break
                if need and buf.tell() >= need:
                    break
                if not need and buf.tell() >= next_check:
                    next_check += 64 * 1024
                    try:
                        got = len(_decode_tail(io.BytesIO(buf.getvalue()), seconds, cancelled))
                    except Exception:  # noqa: BLE001
                        got = 0
                    if got >= seconds * 16000:
                        break
        buf.seek(0)
        x = _decode_tail(buf, seconds, cancelled)
        if len(x) >= 5 * 16000:
            return x
    except InterruptedError:
        raise
    except Exception as exc:  # noqa: BLE001
        err = exc
        log.info("Распознавание: поток через requests не прочитан: %s", exc)
    try:
        return _decode_tail(url, seconds, cancelled, {"user_agent": user_agent} if user_agent else None)
    except InterruptedError:
        raise
    except Exception as exc:  # noqa: BLE001
        raise RuntimeError(tr("не удалось послушать эфир: {v1}").format(v1=err or exc)) from exc


class RecognizeController(QObject):
    changed = Signal()
    _progress = Signal(int, str, float)

    def __init__(self, player, lyrics, settings, app, parent=None) -> None:
        super().__init__(parent)
        self._player = player
        self._lyrics = lyrics
        self._settings = settings
        self._app = app
        # idle listening found notfound error missing installing
        self._state = "idle"
        self._text = ""
        self._result: Dict[str, Any] = {}
        self._attempt = 0
        self._token = 0
        self._station_uuid = ""
        self._retry = QTimer(self, singleShot=True, interval=RETRY_GAP_MS)
        self._retry.timeout.connect(self._try_once)
        self._progress.connect(self._on_progress)
        player.stationChanged.connect(self._on_station)
        player.modeChanged.connect(self._on_station)

    # ---------- свойства для QML ----------
    state = Property(str, lambda self: self._state, notify=changed)
    text = Property(str, lambda self: self._text, notify=changed)
    result = Property("QVariantMap", lambda self: self._result, notify=changed)
    busy = Property(bool, lambda self: self._state in ("listening", "installing"), notify=changed)
    available = Property(bool, lambda self: bool(self._player.hasStation) and not self._player.isTrack,
                         notify=changed)

    def _set(self, state: str, text: str = "", result: Optional[Dict[str, Any]] = None) -> None:
        self._state, self._text = state, text
        if result is not None:
            self._result = result
        self.changed.emit()

    def _on_station(self) -> None:
        uuid = (_plain(self._player.station) or {}).get("uuid", "")
        if self._player.isTrack or uuid != self._station_uuid:
            self._cancel()
            if self._state != "idle":
                self._set("idle", "", {})
        self.changed.emit()

    def _cancel(self) -> None:
        self._token += 1
        self._retry.stop()

    # ---------- действия ----------
    @Slot()
    def start(self) -> None:
        """Кнопка «Что это за песня?»."""
        if self._state in ("listening", "installing"):
            return
        if self._player.isTrack or not self._player.hasStation:
            self._app.toast(tr("Распознавание работает для радио"))
            return
        if vocals_deps.missing():
            self._set("missing", tr("Для распознавания нужны компоненты анализа звука (≈ 40 МБ, один раз)"), {})
            return
        self._cancel()
        self._station_uuid = (_plain(self._player.station) or {}).get("uuid", "")
        self._attempt = 0
        self._set("listening", tr("Слушаем эфир…"), {})
        self._try_once()

    @Slot()
    def stop(self) -> None:
        self._cancel()
        self._set("idle", "", {})

    @Slot()
    def dismiss(self) -> None:
        if self._state in ("listening", "installing"):
            return
        self._set("idle", "", self._result)

    @Slot()
    def install(self) -> None:
        if self._state == "installing":
            return
        self._cancel()
        token = self._token
        self._set("installing", tr("Скачиваем компоненты…"))

        def work():
            vocals_deps.install(progress=lambda t, f: self._progress.emit(token, t, f),
                                cancelled=lambda: token != self._token)

        def done(_r, err):
            if token != self._token:
                return
            if err is not None:
                self._set("missing", tr("Не удалось скачать компоненты: {err}").format(err=err))
                return
            self._app.toast(tr("Компоненты установлены"))
            self._set("idle", "")
            self.start()

        run_async(work, done)

    @Slot(int, str, float)
    def _on_progress(self, token: int, text: str, frac: float) -> None:
        if token == self._token and self._state == "installing":
            self._set("installing", f"{text}… {int(frac * 100)} %")

    def _try_once(self) -> None:
        self._attempt += 1
        token = self._token
        player = self._player
        st = dict(_plain(player.station) or {})
        ua = ""
        try:
            ua = player._e._default_ua  # noqa: SLF001 — тот же User-Agent, что у плеера
        except AttributeError:
            pass
        lang, country = "en-US", (str(self._settings.get("country") or "") or "US").upper()

        def work():
            from ...recognize import shazam

            cancelled = lambda: token != self._token  # noqa: E731
            fd, path = tempfile.mkstemp(prefix="rf-id-", suffix=".mkv")
            os.close(fd)
            exact = False
            try:
                info = None
                deadline = time.time() + 12
                while True:          # только что включили станцию — подождём, пока наберётся звук
                    info = player.dump_recent(path, CLIP_SECONDS, 8.0)
                    if info is None or not info.get("short") or time.time() > deadline:
                        break
                    if cancelled():
                        raise InterruptedError
                    time.sleep(1.0)
                t_cap = time.time()
                if info is not None and not info.get("short") and os.path.getsize(path) > 1000:
                    samples = decode_mono(path)
                    exact = True
                else:
                    samples = capture_network(st.get("url_resolved") or st.get("url") or "", ua,
                                              cancelled=cancelled)
                    t_cap = time.time()
                if cancelled():
                    raise InterruptedError
                match = shazam.recognize(samples, lang=lang, country=country, cancelled=cancelled)
            finally:
                try:
                    os.unlink(path)
                except OSError:
                    pass
            if match is None:
                return None
            res = match.to_dict()
            # на какой секунде песни мы «сейчас» (на момент снятия звука)
            if exact:
                res["songPosAt"] = (match.offset + (info["pos"] - info["start"]), t_cap)
            return res

        def done(res, err):
            if token != self._token:
                return
            if err is not None:
                if isinstance(err, InterruptedError):
                    return
                log.warning("Распознавание: %s", err)
                self._set("error", str(err) or tr("Не удалось распознать"))
                return
            if res is None:
                if self._attempt < ATTEMPTS and not self._player.isTrack:
                    self._set("listening", tr("Пока не узнали — слушаем ещё… (попытка {v1} из {ATTEMPTS})").format(v1=self._attempt + 1, ATTEMPTS=ATTEMPTS))
                    self._retry.start()
                else:
                    self._set("notfound", tr("Не узнали. Возможно, сейчас говорит ведущий, идёт реклама "
                                          "или песни нет в базе. Попробуйте чуть позже."))
                return
            self._found(res)

        run_async(work, done)

    def _found(self, res: Dict[str, Any]) -> None:
        from ...lyrics.service import song_key

        pos_at = res.pop("songPosAt", None)
        song_pos = (pos_at[0] + (time.time() - pos_at[1])) if pos_at else None
        artist, title = res.get("artist", ""), res.get("title", "")
        same = False
        if self._player.hasSong:
            cur = song_key({"artist": self._player.songArtist, "title": self._player.songTitle})
            new = song_key({"artist": artist, "title": title})
            same = cur == new or _loose_same(self._player.songArtist, self._player.songTitle, artist, title)
        res["sameAsMeta"] = same
        res["stationName"] = (_plain(self._player.station) or {}).get("name", "")
        res["at"] = time.strftime("%H:%M")
        if same:
            if song_pos is not None:
                self._lyrics.sync_position(song_pos)
        else:
            self._player.apply_recognized(artist, title, song_pos)
        self._set("found", "", res)


def _norm(s: str) -> str:
    import re

    s = re.sub(r"\(.*?\)|\[.*?\]", " ", (s or "").casefold())
    return re.sub(r"[^\w]+", " ", s).strip()


def _loose_same(a1: str, t1: str, a2: str, t2: str) -> bool:
    """«Never Gonna Give You Up (2022 Remaster)» = «Never Gonna Give You Up»; исполнитель — хотя бы частично."""
    n1, n2 = _norm(t1), _norm(t2)
    if not n1 or not n2 or not (n1 == n2 or n1.startswith(n2) or n2.startswith(n1)):
        return False
    x1, x2 = _norm(a1), _norm(a2)
    return not x1 or not x2 or x1 in x2 or x2 in x1 or bool(set(x1.split()) & set(x2.split()))
