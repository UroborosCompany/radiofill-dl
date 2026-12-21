"""Сеанс записи одной станции: отдельный поток, читает эфир независимо от воспроизведения (ТЗ §5.1).

Splitter — «чистая» логика разреза (без сети): принимает байты и смены названия, режет по границе кадра
со сдвигом точки разреза. Отрицательный сдвиг (резать раньше) работает за счёт задержки записи на диск.
"""

from __future__ import annotations

import logging
import os
import queue
import threading
import time
from collections import deque
from dataclasses import dataclass
from pathlib import Path
from typing import Any, Callable, Deque, Dict, List, Optional, Tuple

from ..radio.metadata import parse_title
from .frames import EXT, estimate_bps, find_sync, sniff_format
from .stream import HlsReader, StreamError, looks_like_playlist, open_url, parse_icy_title, parse_playlist
from ..i18n import tr

log = logging.getLogger(__name__)

MODE_FULL, MODE_SONGS, MODE_STARRED = "full", "songs", "starred"
Meta = Optional[Tuple[str, str, str]]   # (артист, название, исходная строка) или None — не песня


@dataclass
class Part:
    n: int
    path: str
    artist: str = ""
    title: str = ""
    raw: str = ""
    is_song: bool = False
    start_complete: bool = False
    end_complete: bool = False
    gap: bool = False
    bytes: int = 0
    stream_pos: int = 0          # позиция начала в потоке (байт)
    started_at: float = 0.0      # время начала (по часам, с учётом позиции в потоке)
    fmt: str = ""
    bps: int = 16000
    fh: Any = None

    @property
    def duration(self) -> float:
        return self.bytes / max(1, self.bps)

    @property
    def complete(self) -> bool:
        return self.start_complete and self.end_complete and not self.gap


class Splitter:
    """Режет поток на части. sink.open_part(meta, start_complete, stream_pos) -> Part; sink.close_part(part)."""

    SYNC_MARGIN = 8192

    def __init__(self, fmt: str, bps: int, offset_sec: float, per_song: bool, sink) -> None:
        self.fmt = fmt
        self.bps = max(1000, int(bps or 16000))
        self.offset = int(offset_sec * self.bps)
        self.per_song = per_song
        self.sink = sink
        self.delay = (max(0, -self.offset) + self.SYNC_MARGIN) if per_song else 0
        self.pos = 0
        self.buf = bytearray()
        self.buf_start = 0
        self.cuts: Deque[Tuple[int, Meta, bool]] = deque()
        self.cur: Optional[Part] = None
        self._had_title = False
        self._last_cut = 0
        self._resync = True
        self.timeline: List[Dict[str, Any]] = []   # для «Весь эфир»: [{t, artist, title}]
        self.meta: Meta = None

    # ---- вход ----
    def feed(self, data: bytes) -> None:
        if not data:
            return
        self.buf += data
        self.pos += len(data)
        self._flush(final=False)

    def title(self, meta: Meta) -> None:
        is_change = self._had_title
        self._had_title = True
        self.meta = meta
        cut = max(self.pos + self.offset, self.buf_start, self._last_cut)
        self._last_cut = cut
        if self.per_song:
            self.cuts.append((cut, meta, is_change))
            self._flush(final=False)
        else:
            t = round(max(0, self.pos + self.offset) / self.bps, 1)
            if meta:
                if self.timeline and self.timeline[-1]["t"] == t:
                    self.timeline.pop()
                self.timeline.append({"t": t, "artist": meta[0], "title": meta[1]})
            elif self.timeline and self.timeline[-1].get("title"):
                self.timeline.append({"t": t, "artist": "", "title": ""})   # реклама / не песня

    def gap(self) -> None:
        """Обрыв связи: дописать накопленное, следующий кусок начать с границы кадра."""
        self._flush(final=True, keep_future_cuts=True)
        if self.cur:
            self.cur.gap = True
        self._resync = True

    def finish(self) -> Optional[Part]:
        self._flush(final=True)
        part = self.cur
        if part:
            part.end_complete = False
            self.sink.close_part(part)
        self.cur = None
        return part

    # ---- запись ----
    def _write(self, data: bytes) -> None:
        if not data:
            return
        if self.cur is None:
            self.cur = self.sink.open_part(None, False, self.buf_start)
        if self._resync and self.fmt in ("mp3", "aac"):
            i = find_sync(data, 0, self.fmt, limit=len(data))
            if i < 0:
                return
            data = data[i:]
            self._resync = False
        self.cur.fh.write(data)
        self.cur.bytes += len(data)

    def _drop(self, n: int) -> None:
        del self.buf[:n]
        self.buf_start += n

    def _flush(self, final: bool, keep_future_cuts: bool = False) -> None:
        limit = self.pos if final else self.pos - self.delay
        while True:
            if self.cuts and self.cuts[0][0] <= limit:
                cp, meta, is_change = self.cuts[0]
                idx = max(0, cp - self.buf_start)
                sync = find_sync(self.buf, idx, self.fmt, limit=self.SYNC_MARGIN)
                if sync < 0:
                    if not final and len(self.buf) - idx < self.SYNC_MARGIN:
                        break          # ждём ещё данных, чтобы найти кадр
                    sync = idx
                self._write(bytes(self.buf[:sync]))
                self._drop(sync)
                self.cuts.popleft()
                if self.cur is not None:
                    self.cur.end_complete = is_change
                    self.sink.close_part(self.cur)
                self.cur = self.sink.open_part(meta, is_change, self.buf_start)
                self._resync = self.fmt in ("mp3", "aac") and self.buf[:1] != b"\xff"
                continue
            n = max(0, limit - self.buf_start)
            if n:
                self._write(bytes(self.buf[:n]))
                self._drop(n)
            if final and not keep_future_cuts:
                self.cuts.clear()
            break


# ---------------------------------------------------------------- сеанс
class RecordSession(threading.Thread):
    """Поток записи. События уходят в очередь events: ("part", sid, Part) / ("full", sid, Part, timeline) /
    ("notice", sid, text) / ("ended", sid, reason)."""

    def __init__(self, sid: int, station: Dict[str, Any], mode: str, opts: Dict[str, Any],
                 events: "queue.Queue", header: Callable[[str], bytes] = lambda fmt: b"") -> None:
        super().__init__(name=f"rec-{sid}", daemon=True)
        self.sid = sid
        self.station = dict(station)
        self.mode = mode
        self.opts = opts
        self.events = events
        self._header = header
        self._stop_ev = threading.Event()
        self._stream = None
        self.state = "connecting"
        self.reason = ""
        self.error = ""
        self.started = time.time()
        self.bytes = 0
        self.fmt = ""
        self.bps = 0
        self.artist = ""
        self.title = ""
        self.splitter: Optional[Splitter] = None
        self.saved = 0
        self.full_path = ""
        self._n = 0
        self._lock = threading.Lock()

    # ---- управление ----
    def stop(self, reason: str = "user") -> None:
        if not self._stop_ev.is_set():
            self.reason = self.reason or reason
            self._stop_ev.set()
            s = self._stream
            if s is not None:
                try:
                    s.close()
                except Exception:  # noqa: BLE001
                    pass

    @property
    def stopped(self) -> bool:
        return self._stop_ev.is_set()

    @property
    def elapsed(self) -> float:
        return time.time() - self.started

    # ---- приёмник частей для Splitter ----
    def open_part(self, meta: Meta, start_complete: bool, stream_pos: int) -> Part:
        self._n += 1
        if self.mode == MODE_FULL:
            path = self.full_path
        else:
            tmp = Path(self.opts["tmp_dir"])
            tmp.mkdir(parents=True, exist_ok=True)
            path = str(tmp / f"rec{self.sid}_{int(self.started)}_{self._n:04d}.{EXT.get(self.fmt, 'bin')}")
        part = Part(n=self._n, path=path, fmt=self.fmt, bps=self.bps, stream_pos=stream_pos,
                    started_at=self.started + stream_pos / max(1, self.bps), start_complete=start_complete)
        if meta:
            part.artist, part.title, part.raw = meta
            part.is_song = True
        if self.mode == MODE_FULL and self._n > 1:
            part.fh = open(path, "ab")
        else:
            Path(path).parent.mkdir(parents=True, exist_ok=True)
            part.fh = open(path, "wb")
            if self.mode == MODE_FULL:
                part.fh.write(self._header(self.fmt))
        return part

    def close_part(self, part: Part) -> None:
        try:
            part.fh.close()
        except Exception:  # noqa: BLE001
            pass
        part.fh = None
        if self.mode != MODE_FULL:
            self.events.put(("part", self.sid, part))

    # ---- поток ----
    def run(self) -> None:
        fails = 0
        while not self.stopped:
            t0 = time.time()
            try:
                self._session_once()
                if not self.stopped:
                    log.info("Запись %s: поток закончился, переподключаемся", self.station.get("name"))
            except StreamError as exc:
                self.error = str(exc)
                log.info("Запись %s: %s", self.station.get("name"), exc)
            except OSError as exc:
                if self.stopped:
                    break
                self.error = tr("Сеть: {exc}").format(exc=exc)
                log.info("Запись %s: обрыв (%s)", self.station.get("name"), exc)
            except Exception as exc:  # noqa: BLE001
                if self.stopped:      # stop() закрыл сокет посреди чтения — это не ошибка
                    break
                self.error = str(exc)
                log.exception("Запись %s: ошибка", self.station.get("name"))
            finally:
                self._stream = None
            if self.stopped:
                break
            fails = 0 if time.time() - t0 > 60 else fails + 1
            if fails > int(self.opts.get("max_retries", 12)):
                self.reason = "error"
                break
            self.state = "reconnecting"
            if self.splitter:
                self.splitter.gap()
            self._stop_ev.wait(min(30, 2 * fails))
        self._finish()

    def _finish(self) -> None:
        part = None
        if self.splitter:
            try:
                part = self.splitter.finish()
            except Exception:  # noqa: BLE001
                log.exception("Запись: не удалось завершить файл")
        if self.mode == MODE_FULL and part is not None:
            self.events.put(("full", self.sid, part, list(self.splitter.timeline if self.splitter else [])))
        self.state = "stopped"
        self.events.put(("ended", self.sid, self.reason or ("error" if self.error else "user")))

    def _limits_hit(self) -> str:
        o = self.opts
        if o.get("stop_at") and time.time() >= float(o["stop_at"]):
            return "schedule"
        if o.get("max_sec") and self.elapsed >= float(o["max_sec"]):
            return "time"
        if o.get("max_bytes") and self.bytes >= int(o["max_bytes"]):
            return "size"
        return ""

    def _check_limits(self) -> bool:
        why = self._limits_hit()
        if why:
            self.stop(why)
            return True
        return self.stopped

    def _ensure_splitter(self, fmt: str, bps: int, can_split: bool) -> None:
        if self.splitter is not None:
            return
        self.fmt, self.bps = fmt, bps
        if self.mode != MODE_FULL and not can_split:
            why = (tr("станция не передаёт названия песен") if fmt in ("mp3", "aac")
                   else tr("формат {v1} режется только целиком").format(v1=fmt.upper()))
            self.events.put(("notice", self.sid, tr("«{v1}»: {why} — пишем весь эфир").format(v1=self.station.get('name', ''), why=why)))
            self.mode = MODE_FULL
        if self.mode == MODE_FULL and not self.full_path:
            self.full_path = self.opts["full_path_fn"](EXT.get(fmt, "bin"))
        self.splitter = Splitter(fmt, bps, float(self.opts.get("offset", 0)), self.mode != MODE_FULL, self)

    def _session_once(self) -> None:
        url = self.station.get("url") or ""
        for _depth in range(4):
            s = open_url(url, timeout=15, headers={"Icy-MetaData": "1"})
            self._stream = s
            if self.stopped:
                return
            head = s.peek(4096)
            ct = s.headers.get("content-type", "")
            if looks_like_playlist(ct, s.url, head):
                text = s.read_all(512 * 1024).decode("utf-8", "replace")
                s.close()
                if "#EXT-X-" in text:
                    self._read_hls(s.url, text)
                    return
                urls = parse_playlist(text, s.url)
                if not urls:
                    raise StreamError(tr("Пустой плейлист станции"))
                url = urls[0]
                continue
            self._read_icy(s, head, ct)
            return
        raise StreamError(tr("Плейлист ссылается сам на себя"))

    def _read_icy(self, s, head: bytes, ct: str) -> None:
        metaint = int((s.headers.get("icy-metaint") or "0").split(",")[0].strip() or 0)
        fmt = self.fmt or sniff_format(ct, head)
        if self.splitter is None:
            sample = s.peek(min(65536, metaint)) if metaint else s.peek(65536)
            bps = estimate_bps(sample, fmt)
            try:
                br = int((s.headers.get("icy-br") or "0").split(",")[0])
            except ValueError:
                br = 0
            if not bps:
                bps = br * 125 if br else 16000
            self._ensure_splitter(fmt, bps, can_split=bool(metaint) and fmt in ("mp3", "aac"))
        self.state = "recording"
        self.error = ""
        sp = self.splitter
        left = metaint
        last_raw = None
        while not self._check_limits():
            n = min(16384, left) if metaint else 16384
            data = s.read(n)
            if not data:
                return
            sp.feed(data)
            with self._lock:
                self.bytes += len(data)
            if metaint:
                left -= len(data)
                if left == 0:
                    ln = s.read(1)
                    if not ln:
                        return
                    block = s.read(ln[0] * 16) if ln[0] else b""
                    left = metaint
                    raw = parse_icy_title(block) if block else None
                    if raw is not None and raw != last_raw:
                        last_raw = raw
                        self._on_title(raw)

    def _on_title(self, raw: str) -> None:
        parsed = parse_title(raw, self.station.get("name", ""))
        self.artist, self.title = parsed if parsed else ("", "")
        if self.splitter:
            self.splitter.title((parsed[0], parsed[1], raw) if parsed else None)

    def _read_hls(self, url: str, text: str) -> None:
        reader = HlsReader(url, text, lambda: self._check_limits())
        for data in reader.chunks():
            if not data:
                continue
            if self.splitter is None:
                fmt = reader.fmt or "aac"
                self._ensure_splitter(fmt, estimate_bps(data, fmt) or 16000, can_split=False)
            self.state = "recording"
            self.error = ""
            self.splitter.feed(data)
            with self._lock:
                self.bytes += len(data)


def cleanup_tmp(tmp_dir: str, max_age_h: float = 0) -> int:
    """Удалить временные части прошлых сеансов (после аварийного завершения)."""
    n = 0
    p = Path(tmp_dir)
    if not p.is_dir():
        return 0
    for f in p.glob("rec*_*"):
        try:
            if not max_age_h or time.time() - f.stat().st_mtime > max_age_h * 3600:
                os.remove(f)
                n += 1
        except OSError:
            pass
    return n
