"""«За голосом»: откуда взять звук трека, скачивание, анализ в фоне и кэш результатов анализа.

Кэш — файлы .npz в %LOCALAPPDATA%\\RadioFillDL\\cache\\vocals\\ (по 10–40 КБ на трек): повторно трек
не скачивается и не анализируется. Подгонка слов (vocals.rebuild) — быстрая, считается заново
при каждой смене текста или сдвига.
"""

from __future__ import annotations

import hashlib
import logging
import os
import time
from pathlib import Path
from typing import Any, Callable, Dict, Optional

from ..paths import cache_dir
from ..i18n import tr

log = logging.getLogger(__name__)

MAX_TRACK_SEC = 15 * 60          # длиннее — не анализируем (миксы, концерты)
CACHE_FILES = 500

Progress = Callable[[str, float], None]


def vocals_cache_dir() -> Path:
    d = cache_dir() / "vocals"
    d.mkdir(parents=True, exist_ok=True)
    return d


def source_for(track: Dict[str, Any]) -> Optional[Dict[str, Any]]:
    """Трек плеера → {"id", "path"} или {"id", "videoId"}; None — анализ невозможен (эфир, слишком длинный)."""
    if not track or track.get("isLive"):
        return None
    dur = float(track.get("durationSec") or 0)
    if dur > MAX_TRACK_SEC:
        return None
    path = track.get("path") or ""
    if path:
        try:
            st = os.stat(path)
        except OSError:
            return None
        h = hashlib.sha1(f"{os.path.abspath(path)}|{st.st_size}|{int(st.st_mtime)}".encode()).hexdigest()[:20]
        return {"id": "file-" + h, "path": path}
    vid = str(track.get("videoId") or "")
    if not vid or vid.startswith("rec:"):
        return None
    return {"id": "yt-" + "".join(c for c in vid if c.isalnum() or c in "-_"), "videoId": vid}


def cache_path(source_id: str) -> Path:
    return vocals_cache_dir() / f"{source_id}.npz"


def load_cached(source_id: str):
    from .vocals import Analysis

    p = cache_path(source_id)
    if not p.exists():
        return None
    an = Analysis.load(p)
    if an is not None:
        try:
            os.utime(p)                   # для очистки «давно не нужных»
        except OSError:
            pass
    return an


def _trim_cache() -> None:
    try:
        files = sorted(vocals_cache_dir().glob("*.npz"), key=lambda p: p.stat().st_mtime)
        for p in files[:-CACHE_FILES]:
            p.unlink()
    except OSError:
        pass


def analyze_source(source: Dict[str, Any], resolver=None, progress: Optional[Progress] = None,
                   cancelled: Callable[[], bool] = lambda: False):
    """Скачать (если нужно), декодировать, проанализировать и сохранить в кэш. Блокирующая — для потока."""
    from . import vocals as vx

    sid = source["id"]
    hit = load_cached(sid)
    if hit is not None:
        return hit
    prog = progress or (lambda *_: None)
    tmp: Optional[Path] = None
    t0 = time.time()
    try:
        if source.get("path"):
            path = source["path"]
        else:
            if resolver is None:
                raise RuntimeError(tr("нет доступа к YouTube"))
            prog(tr("Загружаем звук"), 0.0)
            tmpdir = vocals_cache_dir() / "tmp"
            path = resolver.download_audio(source["videoId"], tmpdir,
                                           lambda frac: prog(tr("Загружаем звук"), frac * 0.6), cancelled)
            tmp = Path(path)
        prog(tr("Слушаем голос"), 0.65)
        stereo = vx.decode(path, cancelled)
        if cancelled():
            raise InterruptedError
        prog(tr("Слушаем голос"), 0.8)
        an = vx.analyze(stereo, cancelled)
        del stereo
        try:
            an.save(cache_path(sid))
            _trim_cache()
        except OSError:
            log.debug("Не удалось сохранить анализ голоса", exc_info=True)
        log.info("«За голосом»: %s проанализирован за %.1f с (%.0f с звука, поёт %.0f %%)", sid, time.time() - t0,
                 an.duration, an.voiced_share() * 100)
        return an
    finally:
        if tmp is not None:
            for p in tmp.parent.glob(tmp.stem + ".*"):     # и недокачанные .part
                try:
                    p.unlink()
                except OSError:
                    pass
