"""Поиск текста песни: кэш → LRCLIB (точный запрос, затем поиск) → YouTube Music. Работает в фоновом потоке.

Исходник текста хранится в кэше «как есть» (LRC / Lyricsfile / простой текст), модель строк и слов строится
при загрузке — так улучшения оценки слов сразу действуют и на старые записи.
"""

from __future__ import annotations

import logging
import re
import time
from pathlib import Path
from typing import Any, Callable, Dict, List, Optional, Tuple

from . import lrclib as lr
from . import model as lm
from .lyricsfile import parse_lyricsfile
from ..i18n import tr

log = logging.getLogger(__name__)

NOT_FOUND_TTL = 3 * 24 * 3600  # «не найдено» перепроверяем через 3 дня
_ARTIST_JUNK = re.compile(r"\s*(-\s*topic|vevo|official( channel)?|offizieller kanal|официальный( канал)?)\s*$",
                          re.IGNORECASE)


def song_key(req: Dict[str, Any]) -> str:
    vid = str(req.get("videoId") or "")
    if vid:
        return "yt:" + vid
    return "s:" + lr.norm(req.get("artist") or "") + "|" + lr.norm(req.get("title") or "")


def queries(req: Dict[str, Any]) -> List[Tuple[str, str]]:
    """Варианты (название, исполнитель) для поиска. У видео YouTube название часто «Исполнитель - Песня (Official Video)»,
    а «исполнитель» — это канал."""
    title = str(req.get("title") or "").strip()
    artist = _ARTIST_JUNK.sub("", str(req.get("artist") or "")).strip()
    out: List[Tuple[str, str]] = []
    for sep in (" - ", " – ", " — ", " | "):
        if sep in title:
            left, right = title.split(sep, 1)
            if left.strip() and right.strip():
                out.append((lr.clean_track(right), left.strip()))
                break
    clean = lr.clean_track(title)
    if clean:
        out.insert(0 if not req.get("isVideo") else len(out), (clean, artist))
    seen, res = set(), []
    for t, a in out:
        k = (t.lower(), a.lower())
        if t and k not in seen:
            seen.add(k)
            res.append((t, a))
    return res


def raw_from_record(rec: Dict[str, Any]) -> Optional[Dict[str, Any]]:
    """Запись LRCLIB → исходник для кэша."""
    base = {"id": rec.get("id"), "duration": rec.get("duration") or 0,
            "trackName": rec.get("trackName") or rec.get("name") or "", "artistName": rec.get("artistName") or ""}
    if rec.get("instrumental"):
        return dict(base, kind="instrumental", text="")
    if rec.get("hasWordSync") and rec.get("lyricsfile"):
        return dict(base, kind="lyricsfile", text=rec["lyricsfile"], plain=rec.get("plainLyrics") or "")
    if rec.get("syncedLyrics"):
        return dict(base, kind="lrc", text=rec["syncedLyrics"], plain=rec.get("plainLyrics") or "")
    if rec.get("plainLyrics"):
        return dict(base, kind="plain", text=rec["plainLyrics"])
    return None


def build_model(raw: Dict[str, Any], duration: float = 0.0) -> Dict[str, Any]:
    kind = raw.get("kind")
    text = raw.get("text") or ""
    dur = float(duration or raw.get("duration") or 0)
    if kind == "instrumental":
        return {"synced": False, "wordSync": False, "plain": "", "lines": [], "instrumental": True}
    if kind == "lyricsfile":
        doc = parse_lyricsfile(text)
        if doc["lines"]:
            m = lm.from_lyricsfile(doc, dur)
            if not m["plain"] and raw.get("plain"):
                m["plain"] = raw["plain"]
            return m
        return lm.from_plain(doc.get("plain") or raw.get("plain") or "")
    if kind == "lrc" or (kind in ("file", "manual") and lm.looks_like_lrc(text)):
        m = lm.from_lrc(text, dur, plain=raw.get("plain") or "")
        if m["lines"]:
            return m
        return lm.from_plain(raw.get("plain") or text)
    if kind == "timed":
        lines = raw.get("lines") or []
        return lm.build([{"t": x["t"], "end": x.get("end"), "text": x.get("text") or ""} for x in lines], dur,
                        plain=raw.get("plain") or "")
    return lm.from_plain(text)


def read_text_file(path: str) -> str:
    data = Path(path).read_bytes()
    for enc in ("utf-8-sig", "utf-16"):
        try:
            if enc == "utf-16" and not data[:2] in (b"\xff\xfe", b"\xfe\xff"):
                continue
            return data.decode(enc)
        except UnicodeError:
            continue
    try:
        return data.decode("cp1251")
    except UnicodeError:
        return data.decode("latin-1")


class LyricsService:
    def __init__(self, db, catalog=None, client: Optional[lr.LrclibClient] = None) -> None:
        self.db = db
        self.catalog = catalog
        self.client = client or lr.LrclibClient()

    # ---------- кэш ----------
    def cached(self, key: str) -> Optional[Dict[str, Any]]:
        return self.db.get_lyrics(key)

    def offset(self, key: str) -> float:
        row = self.db.get_lyrics(key)
        return float(row["offset"]) if row else 0.0

    def set_offset(self, key: str, value: float) -> None:
        self.db.set_lyrics_offset(key, value)

    # ---------- поиск ----------
    def lookup(self, req: Dict[str, Any], force: bool = False,
               cancelled: Callable[[], bool] = lambda: False) -> Dict[str, Any]:
        """→ {"key", "status": ready|notfound|error, "raw", "source", "error"}"""
        key = song_key(req)
        if not force:
            row = self.db.get_lyrics(key)
            if row and row.get("data"):
                return {"key": key, "status": "ready", "raw": row["data"], "source": row["source"]}
            if row and row.get("source") == "none" and time.time() - row["updatedAt"] < NOT_FOUND_TTL:
                return {"key": key, "status": "notfound", "raw": None, "source": "none"}
        error = ""
        duration = float(req.get("duration") or 0)
        # 1) LRCLIB
        try:
            rec = self._lrclib_find(req, duration, cancelled)
        except lr.LrclibError as exc:
            log.warning("LRCLIB: %s", exc)
            rec, error = None, str(exc)
        if cancelled():
            return {"key": key, "status": "cancelled"}
        raw = raw_from_record(rec) if rec else None
        source = "lrclib"
        # 2) YouTube Music — если в LRCLIB нет или там только простой текст
        if (raw is None or raw["kind"] == "plain") and req.get("videoId") and self.catalog is not None:
            try:
                yt = self.catalog.lyrics(str(req["videoId"]))
            except Exception as exc:  # noqa: BLE001
                log.info("Текст из YouTube Music не получен: %s", exc)
                yt = None
            if yt:
                if yt.get("lines"):
                    raw, source = {"kind": "timed", "lines": yt["lines"], "plain": yt["plain"],
                                   "provider": yt.get("source") or ""}, "ytmusic"
                elif raw is None:
                    raw, source = {"kind": "plain", "text": yt["plain"], "provider": yt.get("source") or ""}, "ytmusic"
        if cancelled():
            return {"key": key, "status": "cancelled"}
        if raw is None:
            if not error:
                self.db.set_lyrics(key, "none", None)
                return {"key": key, "status": "notfound", "raw": None, "source": "none"}
            return {"key": key, "status": "error", "raw": None, "source": "", "error": error}
        self.db.set_lyrics(key, source, raw)
        return {"key": key, "status": "ready", "raw": raw, "source": source}

    def _lrclib_find(self, req: Dict[str, Any], duration: float,
                     cancelled: Callable[[], bool]) -> Optional[Dict[str, Any]]:
        variants = queries(req)
        album = str(req.get("album") or "") if not req.get("isVideo") else ""
        if not variants:
            return None
        # точный запрос (нужна длительность — без неё LRCLIB тоже отвечает, но реже точно)
        for title, artist in variants[:2]:
            if not artist or cancelled():
                continue
            rec = self.client.get(title, artist, album=album, duration=duration)
            if rec and (rec.get("syncedLyrics") or rec.get("instrumental")):
                return rec
            if rec and rec.get("plainLyrics"):
                plain_rec = rec
                break
        else:
            plain_rec = None
        # поиск с подбором по длительности
        cands: List[Dict[str, Any]] = []
        best_rec = None
        for title, artist in variants[:2]:
            if cancelled():
                return None
            cands = self.client.search(track=title, artist=artist) if artist else self.client.search(q=title)
            best_rec = lr.best(cands, title, artist, duration)
            if best_rec and best_rec.get("syncedLyrics"):
                return best_rec
        if not best_rec and variants:
            title, artist = variants[0]
            if artist and not cancelled():
                cands = self.client.search(q=f"{artist} {title}")
                best_rec = lr.best(cands, title, artist, duration)
        return best_rec or plain_rec

    def search(self, query: str, duration: float = 0.0) -> List[Dict[str, Any]]:
        """Ручной поиск: варианты для выбора пользователем."""
        query = (query or "").strip()
        if not query:
            return []
        cands = self.client.search(q=query)
        out = []
        for rec in cands:
            raw = raw_from_record(rec)
            if not raw:
                continue
            first = ""
            for ln in (rec.get("plainLyrics") or "").splitlines():
                if ln.strip():
                    first = ln.strip()
                    break
            dur = float(rec.get("duration") or 0)
            out.append({
                "id": int(rec.get("id") or 0), "title": rec.get("trackName") or rec.get("name") or "",
                "artist": rec.get("artistName") or "", "album": rec.get("albumName") or "",
                "duration": dur, "durationText": f"{int(dur) // 60}:{int(dur) % 60:02d}" if dur else "",
                "synced": bool(rec.get("syncedLyrics")), "wordSync": bool(rec.get("hasWordSync")),
                "instrumental": bool(rec.get("instrumental")), "preview": first[:90],
                "durationMatch": bool(duration and dur and abs(dur - duration) <= 3),
            })
        # синхронизированные и близкие по длительности — выше
        out.sort(key=lambda c: (not c["durationMatch"], not c["synced"], not c["wordSync"]))
        return out

    def choose(self, key: str, rec_id: int) -> Optional[Dict[str, Any]]:
        rec = self.client.get_by_id(rec_id)
        raw = raw_from_record(rec) if rec else None
        if raw:
            self.db.set_lyrics(key, "manual", raw)
        return raw

    def load_file(self, key: str, path: str) -> Dict[str, Any]:
        text = read_text_file(path)
        if not text.strip():
            raise ValueError(tr("Файл пустой"))
        raw = {"kind": "lrc" if lm.looks_like_lrc(text) else "plain", "text": text, "file": Path(path).name}
        self.db.set_lyrics(key, "file", raw)
        return raw
