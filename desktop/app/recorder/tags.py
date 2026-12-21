"""ID3v2.3 — теги записей (артист, название, станция, дата, обложка) без сторонних библиотек.

ID3v2 в начале файла читают проигрыватели и для MP3, и для «сырого» AAC (ADTS).
"""

from __future__ import annotations

import struct
from typing import Dict, Optional


def _syncsafe(n: int) -> bytes:
    return bytes([(n >> 21) & 0x7F, (n >> 14) & 0x7F, (n >> 7) & 0x7F, n & 0x7F])


def _text_frame(fid: str, text: str) -> bytes:
    body = b"\x01" + "\ufeff".encode("utf-16-le") + text.encode("utf-16-le") + b"\x00\x00"
    return fid.encode("ascii") + struct.pack(">I", len(body)) + b"\x00\x00" + body


def _comment_frame(text: str) -> bytes:
    bom = "\ufeff".encode("utf-16-le")
    body = b"\x01" + b"rus" + bom + b"\x00\x00" + bom + text.encode("utf-16-le") + b"\x00\x00"
    return b"COMM" + struct.pack(">I", len(body)) + b"\x00\x00" + body


def _txxx_frame(desc: str, text: str) -> bytes:
    bom = "\ufeff".encode("utf-16-le")
    body = b"\x01" + bom + desc.encode("utf-16-le") + b"\x00\x00" + bom + text.encode("utf-16-le") + b"\x00\x00"
    return b"TXXX" + struct.pack(">I", len(body)) + b"\x00\x00" + body


def _picture_frame(data: bytes) -> bytes:
    mime = b"image/png" if data[:8] == b"\x89PNG\r\n\x1a\n" else b"image/jpeg"
    body = b"\x00" + mime + b"\x00" + b"\x03" + b"\x00" + data   # 3 = обложка (front cover)
    return b"APIC" + struct.pack(">I", len(body)) + b"\x00\x00" + body


def build_id3(tags: Dict[str, str], cover: Optional[bytes] = None, padding: int = 512) -> bytes:
    """tags: artist, title, album, year, date (ДДММ), genre, comment, station, url."""
    frames = []
    for key, fid in (("title", "TIT2"), ("artist", "TPE1"), ("album", "TALB"), ("year", "TYER"),
                     ("date", "TDAT"), ("genre", "TCON"), ("track", "TRCK")):
        v = (tags.get(key) or "").strip()
        if v:
            frames.append(_text_frame(fid, v))
    if tags.get("station"):
        frames.append(_text_frame("TRSN", tags["station"]))
    if tags.get("comment"):
        frames.append(_comment_frame(tags["comment"]))
    if tags.get("url"):
        frames.append(_txxx_frame("Stream URL", tags["url"]))
    if cover:
        frames.append(_picture_frame(cover))
    body = b"".join(frames) + b"\x00" * padding
    return b"ID3\x03\x00\x00" + _syncsafe(len(body)) + body


def read_id3_text(data: bytes) -> Dict[str, str]:
    """Прочитать текстовые кадры ID3v2.3 (для тестов и восстановления)."""
    out: Dict[str, str] = {}
    if data[:3] != b"ID3":
        return out
    size = (data[6] << 21) | (data[7] << 14) | (data[8] << 7) | data[9]
    i, end = 10, 10 + size
    while i + 10 <= end:
        fid = data[i:i + 4]
        if fid == b"\x00\x00\x00\x00":
            break
        flen = struct.unpack(">I", data[i + 4:i + 8])[0]
        body = data[i + 10:i + 10 + flen]
        name = fid.decode("ascii", "replace")
        if name.startswith("T") and name != "TXXX" and body:
            enc, raw = body[0], body[1:]
            text = raw.decode("utf-16") if enc == 1 else raw.decode("latin-1")
            out[name] = text.rstrip("\x00")
        elif name == "COMM" and len(body) > 4:
            enc, raw = body[0], body[4:]
            if enc == 1:      # UTF-16: описание и текст разделены 00 00 на чётной позиции
                k = next((j for j in range(0, len(raw) - 1, 2) if raw[j:j + 2] == b"\x00\x00"), len(raw))
                out["COMM"] = raw[k + 2:].decode("utf-16", "replace").rstrip("\x00")
            else:
                out["COMM"] = raw.split(b"\x00", 1)[-1].decode("latin-1").rstrip("\x00")
        elif name == "APIC":
            out["APIC"] = str(flen)
        i += 10 + flen
    return out
