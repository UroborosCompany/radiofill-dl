"""«Что это за песня?» (этап 7.2): отпечаток звука в формате Shazam и запрос к его неофициальному API.

Алгоритм отпечатка — перенос открытого SongRec (github.com/marin-m/SongRec, GPL-3): звук 16 кГц моно,
БПФ 2048 с шагом 128 отсчётов, «растекание» максимумов по частоте и времени, поиск пиков спектра
в четырёх полосах, упаковка пиков в двоичное сообщение с CRC32 → data-URI. Сервер отвечает песней
и смещением (`offset`) — с какой секунды песни начинался наш фрагмент.

Зависит только от numpy (и requests для запроса); импорт ленивый.
"""

from __future__ import annotations

import base64
import binascii
import io
import logging
import math
import random
import struct
import time
import uuid
from dataclasses import dataclass, field
from typing import Any, Callable, Dict, List, Optional
from ..i18n import tr

log = logging.getLogger(__name__)

SR = 16000
DATA_URI_PREFIX = "data:audio/vnd.shazam.sig;base64,"
MAX_SECONDS = 12.0
ENDPOINT = ("https://amp.shazam.com/discovery/v5/{lang}/{country}/{device}/-/tag/{u1}/{u2}"
            "?sync=true&webv3=true&sampling=true&connected=&shazamapiversion=v3&sharehub=true"
            "&hubv5minorversion=v5.1&hidelb=true&video=v3")
USER_AGENTS = [
    "Dalvik/2.1.0 (Linux; U; Android 13; SM-S908B Build/TP1A.220624.014)",
    "Dalvik/2.1.0 (Linux; U; Android 14; Pixel 7 Build/UQ1A.240205.002)",
    "Dalvik/2.1.0 (Linux; U; Android 12; M2101K6G Build/SKQ1.210908.001)",
]

# полосы частот (номер полосы в сообщении)
BANDS = ((250.0, 520.0, 0), (520.0, 1450.0, 1), (1450.0, 3500.0, 2))
SAMPLE_RATE_ID = {8000: 1, 11025: 2, 16000: 3, 32000: 4, 44100: 5, 48000: 6}


class RecognizeError(RuntimeError):
    pass


# ====================================================================== отпечаток
@dataclass
class Signature:
    number_samples: int = 0
    sample_rate: int = SR
    peaks: Dict[int, List[tuple]] = field(default_factory=dict)   # полоса → [(fft_pass, magnitude, bin)]

    @property
    def seconds(self) -> float:
        return self.number_samples / self.sample_rate

    def peak_count(self) -> int:
        return sum(len(v) for v in self.peaks.values())

    def encode(self) -> bytes:
        contents = io.BytesIO()
        for band in sorted(self.peaks):
            buf = io.BytesIO()
            last = 0
            for fft_pass, mag, fbin in self.peaks[band]:
                if fft_pass - last >= 255:
                    buf.write(b"\xff")
                    buf.write(struct.pack("<I", fft_pass))
                    last = fft_pass
                buf.write(bytes([fft_pass - last]))
                buf.write(struct.pack("<HH", mag & 0xFFFF, fbin & 0xFFFF))
                last = fft_pass
            data = buf.getvalue()
            contents.write(struct.pack("<II", 0x60030040 + band, len(data)))
            contents.write(data)
            contents.write(b"\x00" * (-len(data) % 4))
        body = contents.getvalue()
        size = len(body) + 8

        def header(crc: int) -> bytes:
            return struct.pack("<IIII3II2III", 0xCAFE2580, crc, size, 0x94119C00, 0, 0, 0,
                               SAMPLE_RATE_ID[self.sample_rate] << 27, 0, 0,
                               int(self.number_samples + self.sample_rate * 0.24), (15 << 19) + 0x40000)

        tail = struct.pack("<II", 0x40000000, size) + body
        crc = binascii.crc32(header(0)[8:] + tail) & 0xFFFFFFFF
        return header(crc) + tail

    def uri(self) -> str:
        return DATA_URI_PREFIX + base64.b64encode(self.encode()).decode("ascii")


def signature(samples, cancelled: Callable[[], bool] = lambda: False) -> Signature:
    """Моно 16 кГц (float −1…1 или int16) → отпечаток. Берёт не больше MAX_SECONDS."""
    import numpy as np

    x = np.asarray(samples)
    if x.dtype.kind == "f":
        x = np.clip(x, -1.0, 1.0) * 32767.0
    x = x.astype(np.float64)[: int(MAX_SECONDS * SR)]
    n_chunks = len(x) // 128
    sig = Signature(number_samples=n_chunks * 128)
    if n_chunks == 0:
        return sig

    window = np.hanning(2050)[1:-1]
    ring = np.zeros(2048)                       # кольцо последних 2048 отсчётов
    ring_pos = 0
    fft_out = np.zeros((256, 1025))             # спектры
    spread = np.zeros((256, 1025))              # «растёкшиеся» спектры
    written = 0                                 # сколько спектров записано
    bins = np.arange(10, 1015)
    nb_off = np.array([-10, -7, -3, 1, 2, 5, 8])
    other_off = np.array([-53, -45, 165, 172, 179, 186, 193, 200, 214, 221, 228, 235, 242, 249])

    for c in range(n_chunks):
        if c % 200 == 0 and cancelled():
            raise InterruptedError
        ring[ring_pos:ring_pos + 128] = x[c * 128:(c + 1) * 128]
        ring_pos = (ring_pos + 128) % 2048
        frame = np.concatenate([ring[ring_pos:], ring[:ring_pos]])
        f = np.fft.rfft(window * frame)
        mag = np.maximum((f.real ** 2 + f.imag ** 2) / (1 << 17), 1e-10)
        pos = written % 256
        fft_out[pos] = mag

        # растекание по частоте: максимум из трёх соседних полос
        s = mag.copy()
        s[:1023] = np.maximum(np.maximum(mag[:1023], mag[1:1024]), mag[2:1025])
        # растекание по времени: в прошлые спектры (−1, −3, −6) цепочкой
        mv = s
        for back in (1, 3, 6):
            k = (pos - back) % 256
            spread[k] = np.maximum(spread[k], mv)
            mv = spread[k]
        spread[pos] = s
        written += 1

        if written < 46:
            continue
        # поиск пиков в спектре 46 шагов назад
        f46 = fft_out[(written - 46) % 256]
        s49 = spread[(written - 49) % 256]
        v = f46[bins]
        ok = (v >= 1 / 64) & (v >= s49[bins - 1])
        if not ok.any():
            continue
        cand = bins[ok]
        vc = f46[cand]
        nmax = np.max(s49[cand[:, None] + nb_off[None, :]], axis=1)
        good = vc > nmax
        if not good.any():
            continue
        cand, vc, nmax = cand[good], vc[good], nmax[good]
        other_rows = spread[(written + other_off) % 256]          # (14, 1025)
        omax = np.maximum(np.max(other_rows[:, cand - 1], axis=0), nmax)
        good = vc > omax
        if not good.any():
            continue
        fft_pass = written - 46
        for b in cand[good]:
            m = math.log(max(1 / 64, f46[b])) * 1477.3 + 6144
            mb = math.log(max(1 / 64, f46[b - 1])) * 1477.3 + 6144
            ma = math.log(max(1 / 64, f46[b + 1])) * 1477.3 + 6144
            var1 = m * 2 - mb - ma
            if var1 <= 0:
                continue
            var2 = (ma - mb) * 32 / var1
            corrected = b * 64 + var2
            hz = corrected * (SR / 2 / 1024 / 64)
            for lo, hi, band in BANDS:
                if lo < hz < hi:
                    sig.peaks.setdefault(band, []).append((fft_pass, int(m), int(corrected)))
                    break
    return sig


# ====================================================================== запрос
@dataclass
class Match:
    title: str
    artist: str
    album: str = ""
    year: str = ""
    label: str = ""
    cover: str = ""
    url: str = ""                 # страница на shazam.com
    isrc: str = ""
    offset: float = 0.0           # с какой секунды песни начинался фрагмент
    key: str = ""

    def to_dict(self) -> Dict[str, Any]:
        return dict(self.__dict__)


def parse_response(data: Dict[str, Any]) -> Optional[Match]:
    matches = data.get("matches") or []
    track = data.get("track") or {}
    if not matches or not track:
        return None
    meta = {}
    for sec in track.get("sections") or []:
        if sec.get("type") == "SONG":
            for m in sec.get("metadata") or []:
                meta[str(m.get("title", "")).lower()] = str(m.get("text", ""))
    images = track.get("images") or {}
    return Match(
        title=str(track.get("title") or ""),
        artist=str(track.get("subtitle") or ""),
        album=meta.get("album", ""),
        year=meta.get("released", ""),
        label=meta.get("label", ""),
        cover=str(images.get("coverarthq") or images.get("coverart") or ""),
        url=str(track.get("url") or (track.get("share") or {}).get("href") or ""),
        isrc=str(track.get("isrc") or ""),
        offset=float(matches[0].get("offset") or 0.0),
        key=str(track.get("key") or ""),
    )


def recognize(samples, *, session=None, lang: str = "en-US", country: str = "US", tz: str = "Europe/Moscow",
              cancelled: Callable[[], bool] = lambda: False) -> Optional[Match]:
    """Моно 16 кГц → Match или None (не узнали). Бросает RecognizeError при сетевых ошибках."""
    sig = signature(samples, cancelled)
    if sig.peak_count() < 20:
        log.info("Распознавание: в фрагменте почти нет звука (%d пиков)", sig.peak_count())
        return None
    if session is None:
        import requests

        session = requests.Session()
    url = ENDPOINT.format(lang=lang, country=country, device=random.choice(["android", "iphone"]),
                          u1=str(uuid.uuid4()).upper(), u2=str(uuid.uuid4()).upper())
    body = {
        "timezone": tz,
        "signature": {"uri": sig.uri(), "samplems": int(sig.seconds * 1000)},
        "timestamp": int(time.time() * 1000),
        "context": {},
        "geolocation": {},
    }
    headers = {"X-Shazam-Platform": "IPHONE", "X-Shazam-AppVersion": "14.1.0", "Accept": "*/*",
               "Accept-Language": lang.split("-")[0], "Content-Type": "application/json",
               "User-Agent": random.choice(USER_AGENTS)}
    try:
        r = session.post(url, json=body, headers=headers, timeout=(10, 20))
    except Exception as exc:  # noqa: BLE001
        raise RecognizeError(tr("сервис распознавания недоступен: {exc}").format(exc=exc)) from exc
    if r.status_code == 429:
        raise RecognizeError(tr("сервис распознавания просит подождать — попробуйте через минуту"))
    if r.status_code >= 400:
        raise RecognizeError(tr("сервис распознавания ответил ошибкой {status_code}").format(status_code=r.status_code))
    try:
        data = r.json()
    except ValueError as exc:
        raise RecognizeError(tr("непонятный ответ сервиса распознавания")) from exc
    m = parse_response(data)
    log.info("Распознавание: %s (%d пиков, %.1f с)", f"{m.artist} — {m.title} @ {m.offset:.1f} с" if m else "не узнали",
             sig.peak_count(), sig.seconds)
    return m
