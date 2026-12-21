"""Аудиокадры MP3 / AAC (ADTS) и разбор MPEG-TS — чтобы резать поток по границе кадра и считать битрейт."""

from __future__ import annotations

from typing import Dict, List, Optional, Tuple

# --------------------------------------------------------------- MP3
_MP3_BITRATES = {
    # (version_is_1, layer) -> таблица кбит/с
    (True, 1): [0, 32, 64, 96, 128, 160, 192, 224, 256, 288, 320, 352, 384, 416, 448],
    (True, 2): [0, 32, 48, 56, 64, 80, 96, 112, 128, 160, 192, 224, 256, 320, 384],
    (True, 3): [0, 32, 40, 48, 56, 64, 80, 96, 112, 128, 160, 192, 224, 256, 320],
    (False, 1): [0, 32, 48, 56, 64, 80, 96, 112, 128, 144, 160, 176, 192, 224, 256],
    (False, 2): [0, 8, 16, 24, 32, 40, 48, 56, 64, 80, 96, 112, 128, 144, 160],
    (False, 3): [0, 8, 16, 24, 32, 40, 48, 56, 64, 80, 96, 112, 128, 144, 160],
}
_MP3_RATES = {3: [44100, 48000, 32000], 2: [22050, 24000, 16000], 0: [11025, 12000, 8000]}  # ver bits -> Гц


def mp3_frame(b: bytes, i: int) -> Optional[Tuple[int, int, int]]:
    """(длина кадра, частота, сэмплов в кадре) для заголовка MP3 в позиции i, иначе None."""
    if i + 4 > len(b) or b[i] != 0xFF or (b[i + 1] & 0xE0) != 0xE0:
        return None
    ver = (b[i + 1] >> 3) & 3          # 3 = MPEG1, 2 = MPEG2, 0 = MPEG2.5
    layer_bits = (b[i + 1] >> 1) & 3   # 3 = Layer I, 2 = II, 1 = III
    if ver == 1 or layer_bits == 0:
        return None
    layer = 4 - layer_bits
    br_idx = (b[i + 2] >> 4) & 0xF
    sr_idx = (b[i + 2] >> 2) & 3
    if br_idx in (0, 15) or sr_idx == 3:
        return None
    pad = (b[i + 2] >> 1) & 1
    v1 = ver == 3
    kbps = _MP3_BITRATES[(v1, layer)][br_idx]
    sr = _MP3_RATES[ver][sr_idx]
    if layer == 1:
        return (12 * kbps * 1000 // sr + pad) * 4, sr, 384
    spf = 1152 if (layer == 2 or v1) else 576
    return spf // 8 * kbps * 1000 // sr + pad, sr, spf


# --------------------------------------------------------------- AAC ADTS
_AAC_RATES = [96000, 88200, 64000, 48000, 44100, 32000, 24000, 22050, 16000, 12000, 11025, 8000, 7350]


def adts_frame(b: bytes, i: int) -> Optional[Tuple[int, int, int]]:
    """(длина кадра, частота, сэмплов) для заголовка ADTS в позиции i, иначе None."""
    if i + 7 > len(b) or b[i] != 0xFF or (b[i + 1] & 0xF6) != 0xF0:
        return None
    sr_idx = (b[i + 2] >> 2) & 0xF
    if sr_idx >= len(_AAC_RATES):
        return None
    length = ((b[i + 3] & 3) << 11) | (b[i + 4] << 3) | (b[i + 5] >> 5)
    if length < 7:
        return None
    blocks = (b[i + 6] & 3) + 1
    return length, _AAC_RATES[sr_idx], 1024 * blocks


def frame_at(b: bytes, i: int, fmt: str) -> Optional[Tuple[int, int, int]]:
    if fmt == "mp3":
        return mp3_frame(b, i)
    if fmt == "aac":
        return adts_frame(b, i)
    return None


def find_sync(b: bytes, start: int, fmt: str, limit: int = 8192) -> int:
    """Начало ближайшего настоящего кадра от start (проверяется и следующий кадр). -1 — не найдено."""
    if fmt not in ("mp3", "aac"):
        return start
    end = min(len(b), start + limit)
    i = max(0, start)
    while i < end:
        i = b.find(b"\xff", i, end)
        if i < 0:
            return -1
        f = frame_at(b, i, fmt)
        if f:
            nxt = i + f[0]
            if nxt + 4 > len(b) or frame_at(b, nxt, fmt):
                return i
        i += 1
    return -1


def estimate_bps(b: bytes, fmt: str) -> int:
    """Байт в секунду по первым кадрам (0 — не удалось)."""
    if fmt not in ("mp3", "aac"):
        return 0
    i = find_sync(b, 0, fmt, limit=len(b))
    if i < 0:
        return 0
    total_bytes = total_samples = 0
    sr = 0
    frames = 0
    while frames < 400:
        f = frame_at(b, i, fmt)
        if not f or i + f[0] > len(b):
            break
        total_bytes += f[0]
        total_samples += f[2]
        sr = f[1]
        frames += 1
        i += f[0]
    if frames < 5 or not total_samples:
        return 0
    return int(total_bytes * sr / total_samples)


def sniff_format(content_type: str, head: bytes) -> str:
    """mp3 / aac / ogg / flac / m4a / ts — по заголовку Content-Type и первым байтам."""
    ct = (content_type or "").lower()
    if head[:4] == b"OggS":
        return "ogg"
    if head[:4] == b"fLaC":
        return "flac"
    if len(head) >= 8 and head[4:8] in (b"ftyp", b"styp", b"moof"):
        return "m4a"
    if head[:1] == b"\x47" and (len(head) < 189 or head[188:189] == b"\x47"):
        return "ts"
    if "aac" in ct or "mp4a" in ct:
        return "aac"
    if "ogg" in ct or "opus" in ct or "vorbis" in ct:
        return "ogg"
    if "flac" in ct:
        return "flac"
    if "mpeg" in ct or "mp3" in ct:
        return "mp3"
    data = head[skip_id3(head):]
    mp3 = find_sync(data, 0, "mp3", limit=4096) >= 0
    aac = find_sync(data, 0, "aac", limit=4096) >= 0
    if aac and not mp3:
        return "aac"
    return "mp3"


def skip_id3(b: bytes) -> int:
    """Длина ID3v2-заголовков в начале данных (их может быть несколько подряд)."""
    i = 0
    while len(b) >= i + 10 and b[i:i + 3] == b"ID3":
        size = (b[i + 6] << 21) | (b[i + 7] << 14) | (b[i + 8] << 7) | b[i + 9]
        i += 10 + size + (10 if b[i + 5] & 0x10 else 0)
    return i


EXT = {"mp3": "mp3", "aac": "aac", "ogg": "ogg", "flac": "flac", "m4a": "m4a", "ts": "ts"}


# --------------------------------------------------------------- MPEG-TS → поток аудиокадров
class TsDemuxer:
    """Достаёт аудио (ADTS AAC или MP3) из сегментов MPEG-TS (HLS). Состояние сохраняется между сегментами."""

    _TYPES = {0x0F: "aac", 0x03: "mp3", 0x04: "mp3"}

    def __init__(self) -> None:
        self.pmt_pid: Optional[int] = None
        self.audio_pid: Optional[int] = None
        self.fmt = ""
        self._streams: Dict[int, int] = {}

    def feed(self, data: bytes) -> bytes:
        out: List[bytes] = []
        n = len(data) - len(data) % 188
        for off in range(0, n, 188):
            pkt = data[off:off + 188]
            if pkt[0] != 0x47:
                continue
            pusi = bool(pkt[1] & 0x40)
            pid = ((pkt[1] & 0x1F) << 8) | pkt[2]
            afc = (pkt[3] >> 4) & 3
            p = 4
            if afc in (2, 3):
                p += 1 + pkt[4]
            if afc == 2 or p >= 188:
                continue
            payload = pkt[p:]
            if pid == 0 and pusi:
                self._parse_pat(payload)
            elif pid == self.pmt_pid and pusi:
                self._parse_pmt(payload)
            elif pid == self.audio_pid:
                if pusi and payload[:3] == b"\x00\x00\x01" and len(payload) >= 9:
                    payload = payload[9 + payload[8]:]
                out.append(payload)
        return b"".join(out)

    def _parse_pat(self, b: bytes) -> None:
        b = b[1 + b[0]:]  # pointer field
        if len(b) < 8:
            return
        length = ((b[1] & 0x0F) << 8) | b[2]
        entries = b[8:3 + length - 4]
        for i in range(0, len(entries) - 3, 4):
            prog = (entries[i] << 8) | entries[i + 1]
            if prog != 0:
                self.pmt_pid = ((entries[i + 2] & 0x1F) << 8) | entries[i + 3]
                return

    def _parse_pmt(self, b: bytes) -> None:
        b = b[1 + b[0]:]
        if len(b) < 12:
            return
        length = ((b[1] & 0x0F) << 8) | b[2]
        info_len = ((b[10] & 0x0F) << 8) | b[11]
        i = 12 + info_len
        end = 3 + length - 4
        while i + 5 <= min(end, len(b)):
            st = b[i]
            pid = ((b[i + 1] & 0x1F) << 8) | b[i + 2]
            es_len = ((b[i + 3] & 0x0F) << 8) | b[i + 4]
            if st in self._TYPES and self.audio_pid is None:
                self.audio_pid, self.fmt = pid, self._TYPES[st]
            i += 5 + es_len
