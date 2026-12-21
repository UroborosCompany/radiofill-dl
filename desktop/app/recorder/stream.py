"""Сетевой поток для записи: свой маленький HTTP-клиент (понимает «ICY 200 OK» старых Shoutcast),
плейлисты .pls / .m3u и HLS (.m3u8: сегменты AAC, MP3, MPEG-TS, fMP4).
"""

from __future__ import annotations

import logging
import re
import socket
import ssl
import time
from typing import Callable, Dict, Iterator, List, Optional, Tuple
from urllib.parse import urljoin, urlsplit

from .. import USER_AGENT
from .frames import TsDemuxer, skip_id3
from ..i18n import tr

log = logging.getLogger(__name__)

PLAYLIST_TYPES = ("audio/x-scpls", "audio/scpls", "audio/x-mpegurl", "audio/mpegurl", "application/x-mpegurl",
                  "application/vnd.apple.mpegurl", "application/pls+xml", "video/x-mpegurl")


class StreamError(Exception):
    pass


def _ssl_context() -> ssl.SSLContext:
    try:
        import certifi

        return ssl.create_default_context(cafile=certifi.where())
    except Exception:  # noqa: BLE001
        return ssl.create_default_context()


class HttpStream:
    """Ответ сервера: заголовки (в нижнем регистре) и чтение тела (с поддержкой chunked)."""

    def __init__(self, sock: socket.socket, fp, headers: Dict[str, str], url: str, status: int) -> None:
        self._sock = sock
        self._fp = fp
        self.headers = headers
        self.url = url
        self.status = status
        self._chunked = "chunked" in headers.get("transfer-encoding", "").lower()
        self._chunk_left = 0
        self._eof = False
        self._peeked = b""

    def _raw_read(self, n: int) -> bytes:
        if self._eof:
            return b""
        if not self._chunked:
            data = self._fp.read(n)
            if not data:
                self._eof = True
            return data
        if self._chunk_left == 0:
            line = self._fp.readline(1024).strip()
            if not line:
                line = self._fp.readline(1024).strip()
            try:
                self._chunk_left = int(line.split(b";")[0], 16)
            except ValueError:
                self._eof = True
                return b""
            if self._chunk_left == 0:
                self._eof = True
                return b""
        data = self._fp.read(min(n, self._chunk_left))
        self._chunk_left -= len(data)
        if self._chunk_left == 0:
            self._fp.readline(16)
        if not data:
            self._eof = True
        return data

    def read(self, n: int) -> bytes:
        """Ровно n байт (меньше — только в конце потока)."""
        out = bytearray()
        if self._peeked:
            out += self._peeked[:n]
            self._peeked = self._peeked[n:]
        while len(out) < n:
            part = self._raw_read(n - len(out))
            if not part:
                break
            out += part
        return bytes(out)

    def peek(self, n: int) -> bytes:
        if len(self._peeked) < n:
            self._peeked += self._raw_read_full(n - len(self._peeked))
        return self._peeked[:n]

    def _raw_read_full(self, n: int) -> bytes:
        out = bytearray()
        while len(out) < n:
            part = self._raw_read(n - len(out))
            if not part:
                break
            out += part
        return bytes(out)

    def read_all(self, limit: int = 2 * 1024 * 1024) -> bytes:
        out = bytearray()
        while len(out) < limit:
            part = self.read(65536)
            if not part:
                break
            out += part
        return bytes(out)

    def close(self) -> None:
        for obj in (self._fp, self._sock):
            try:
                obj.close()
            except Exception:  # noqa: BLE001
                pass


def open_url(url: str, timeout: float = 15.0, headers: Optional[Dict[str, str]] = None,
             max_redirects: int = 6) -> HttpStream:
    for _ in range(max_redirects + 1):
        parts = urlsplit(url)
        if parts.scheme not in ("http", "https"):
            raise StreamError(tr("Неподдерживаемый адрес: {url}").format(url=url))
        host = parts.hostname or ""
        port = parts.port or (443 if parts.scheme == "https" else 80)
        path = (parts.path or "/") + (f"?{parts.query}" if parts.query else "")
        try:
            sock = socket.create_connection((host, port), timeout=timeout)
            if parts.scheme == "https":
                sock = _ssl_context().wrap_socket(sock, server_hostname=host)
            sock.settimeout(timeout)
        except (OSError, ssl.SSLError) as exc:
            raise StreamError(tr("Нет соединения с {host}: {exc}").format(host=host, exc=exc)) from exc
        host_hdr = host if parts.port is None else f"{host}:{parts.port}"
        req = [f"GET {path} HTTP/1.1", f"Host: {host_hdr}", f"User-Agent: {USER_AGENT}", "Accept: */*",
               "Connection: close"]
        for k, v in (headers or {}).items():
            req.append(f"{k}: {v}")
        try:
            sock.sendall(("\r\n".join(req) + "\r\n\r\n").encode("latin-1", "replace"))
            fp = sock.makefile("rb")
            status_line = fp.readline(4096).decode("latin-1", "replace").strip()
            m = re.match(r"^(?:HTTP/\d(?:\.\d)?|ICY)\s+(\d{3})", status_line)
            if not m:
                raise StreamError(tr("Странный ответ сервера: {v1!r}").format(v1=status_line[:60]))
            status = int(m.group(1))
            hdrs: Dict[str, str] = {}
            while True:
                line = fp.readline(8192)
                if not line or line in (b"\r\n", b"\n"):
                    break
                k, _, v = line.decode("latin-1", "replace").partition(":")
                k = k.strip().lower()
                if k:
                    hdrs[k] = (hdrs[k] + ", " + v.strip()) if k in hdrs and k != "location" else v.strip()
        except (OSError, ssl.SSLError) as exc:
            sock.close()
            raise StreamError(tr("Сервер не ответил: {exc}").format(exc=exc)) from exc
        if status in (301, 302, 303, 307, 308) and hdrs.get("location"):
            sock.close()
            url = urljoin(url, hdrs["location"])
            continue
        if status != 200:
            sock.close()
            raise StreamError(tr("Сервер ответил {status}").format(status=status))
        return HttpStream(sock, fp, hdrs, url, status)
    raise StreamError(tr("Слишком много перенаправлений"))


# ---------------------------------------------------------------- плейлисты
def parse_playlist(text: str, base: str) -> List[str]:
    """Адреса из .pls / .m3u (не HLS)."""
    urls: List[str] = []
    for line in text.splitlines():
        line = line.strip()
        if not line or line.startswith("#") or line.startswith("["):
            continue
        m = re.match(r"^File\d+\s*=\s*(.+)$", line, re.IGNORECASE)
        if m:
            line = m.group(1).strip()
        elif "=" in line and not line.lower().startswith("http"):
            continue
        if re.match(r"^https?://", line, re.IGNORECASE) or not re.match(r"^\w+:", line):
            urls.append(urljoin(base, line))
    return urls


def looks_like_playlist(content_type: str, url: str, head: bytes) -> bool:
    ct = (content_type or "").split(";")[0].strip().lower()
    if ct in PLAYLIST_TYPES:
        return True
    text = head[:16].lstrip().lower()
    if text.startswith(b"#extm3u") or text.startswith(b"[playlist]"):
        return True
    path = urlsplit(url).path.lower()
    return path.endswith((".pls", ".m3u", ".m3u8")) and text[:1] in (b"#", b"[", b"h")


# ---------------------------------------------------------------- HLS
def _attrs(s: str) -> Dict[str, str]:
    return {k.upper(): v.strip('"') for k, v in re.findall(r'([A-Za-z0-9-]+)=("[^"]*"|[^,]*)', s)}


def parse_master(text: str, base: str) -> Optional[str]:
    """Для мастер-плейлиста — адрес варианта с лучшим качеством, иначе None."""
    best: Tuple[int, str] = (-1, "")
    lines = text.splitlines()
    for i, line in enumerate(lines):
        if line.startswith("#EXT-X-STREAM-INF"):
            bw = int(_attrs(line.split(":", 1)[1]).get("BANDWIDTH", "0") or 0)
            for nxt in lines[i + 1:]:
                nxt = nxt.strip()
                if nxt and not nxt.startswith("#"):
                    if bw > best[0]:
                        best = (bw, urljoin(base, nxt))
                    break
    return best[1] or None


def parse_media(text: str, base: str) -> Dict:
    """Медиаплейлист: сегменты [(номер, адрес, длительность)], init (EXT-X-MAP), длительность цели, конец."""
    seq = 0
    target = 6.0
    segs: List[Tuple[int, str, float]] = []
    init = ""
    dur = 0.0
    encrypted = False
    for line in text.splitlines():
        line = line.strip()
        if line.startswith("#EXT-X-MEDIA-SEQUENCE:"):
            seq = int(line.split(":", 1)[1] or 0)
        elif line.startswith("#EXT-X-TARGETDURATION:"):
            target = float(line.split(":", 1)[1] or 6)
        elif line.startswith("#EXTINF:"):
            try:
                dur = float(line.split(":", 1)[1].split(",")[0])
            except ValueError:
                dur = target
        elif line.startswith("#EXT-X-MAP:"):
            init = urljoin(base, _attrs(line.split(":", 1)[1]).get("URI", ""))
        elif line.startswith("#EXT-X-KEY:"):
            method = _attrs(line.split(":", 1)[1]).get("METHOD", "NONE").upper()
            encrypted = encrypted or method != "NONE"
        elif line and not line.startswith("#"):
            segs.append((seq, urljoin(base, line), dur))
            seq += 1
    return {"segments": segs, "target": target, "init": init, "end": "#EXT-X-ENDLIST" in text,
            "encrypted": encrypted}


def _fetch(url: str, timeout: float = 15.0) -> bytes:
    s = open_url(url, timeout=timeout)
    try:
        return s.read_all(limit=32 * 1024 * 1024)
    finally:
        s.close()


class HlsReader:
    """Читает HLS-поток как непрерывные аудиоданные. fmt — aac / mp3 / m4a."""

    def __init__(self, url: str, text: str, stop: Callable[[], bool]) -> None:
        self._stop = stop
        master = parse_master(text, url)
        if master:
            url = master
            text = _fetch(url).decode("utf-8", "replace")
        self.url = url
        self._first = parse_media(text, url)
        if self._first["encrypted"]:
            raise StreamError(tr("Поток зашифрован — запись недоступна"))
        self.fmt = ""
        self._demux = TsDemuxer()

    def _convert(self, data: bytes) -> bytes:
        if data[:1] == b"\x47":
            out = self._demux.feed(data)
            self.fmt = self.fmt or self._demux.fmt or "aac"
            return out
        if len(data) >= 8 and data[4:8] in (b"ftyp", b"styp", b"moof", b"sidx"):
            self.fmt = self.fmt or "m4a"
            return data
        data = data[skip_id3(data):]
        if not self.fmt:
            self.fmt = "aac" if (len(data) > 1 and data[0] == 0xFF and (data[1] & 0xF6) == 0xF0) else "mp3"
        return data

    def chunks(self) -> Iterator[bytes]:
        info = self._first
        seen = -1
        init_done = False
        # начинаем у «живого края»: последние 3 сегмента
        if info["segments"]:
            seen = info["segments"][max(0, len(info["segments"]) - 3)][0] - 1
        while not self._stop():
            if info["init"] and not init_done:
                yield self._convert(_fetch(info["init"]))
                init_done = True
            new = [s for s in info["segments"] if s[0] > seen]
            for num, seg_url, _dur in new:
                if self._stop():
                    return
                yield self._convert(_fetch(seg_url))
                seen = num
            if info["end"]:
                return
            wait = max(1.0, info["target"] / 2 if new else info["target"] / 3)
            t_end = time.time() + wait
            while time.time() < t_end:
                if self._stop():
                    return
                time.sleep(0.2)
            info = parse_media(_fetch(self.url).decode("utf-8", "replace"), self.url)


def parse_icy_title(block: bytes) -> Optional[str]:
    """Название из блока ICY-метаданных (StreamTitle='...';). None — в блоке нет названия."""
    raw = block.rstrip(b"\x00")
    if not raw:
        return None
    for enc in ("utf-8", "cp1251", "latin-1"):
        try:
            text = raw.decode(enc)
            break
        except UnicodeDecodeError:
            continue
    m = re.search(r"StreamTitle='(.*?)';(?:\s*\w+=|\s*$)", text, re.DOTALL) or re.search(r"StreamTitle='(.*)'", text)
    return m.group(1) if m else None
