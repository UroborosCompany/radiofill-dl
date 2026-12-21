"""Поиск песни из эфира на YouTube Music: «Исполнитель — Название» → лучший трек (ТЗ §8).

Берутся результаты поиска с фильтром «песни» (а не клипы), кандидаты оцениваются по сходству названия и
исполнителя; каверы, караоке, ремиксы, live и «sped up» штрафуются, если их нет в самом названии из эфира.
"""

from __future__ import annotations

import re
from typing import Any, Dict, List, Optional

from ..lyrics.lrclib import clean_track, norm

_VARIANT_WORDS = ("cover", "karaoke", "караоке", "instrumental", "минус", "remix", "ремикс", "live", "концерт",
                  "sped up", "slowed", "nightcore", "8d", "reverb", "acoustic", "piano version", "tribute",
                  "кавер", "rehearsal", "demo")


def _tokens(s: str) -> set:
    return set(norm(s).split())


def similarity(a: str, b: str) -> float:
    a, b = norm(a), norm(b)
    if not a or not b:
        return 0.0
    if a == b:
        return 1.0
    if a in b or b in a:
        short, long_ = sorted((a, b), key=len)
        return 0.75 + 0.2 * len(short) / max(1, len(long_))
    ta, tb = set(a.split()), set(b.split())
    return len(ta & tb) / max(1, len(ta | tb))


def _artists(s: str) -> List[str]:
    parts = re.split(r"\s*(?:,|&|\bfeat\.?|\bft\.?|\bx\b|\band\b|\bи\b|/|;)\s*", s or "", flags=re.IGNORECASE)
    return [p for p in (x.strip() for x in parts) if p]


def score(track: Dict[str, Any], artist: str, title: str) -> float:
    t_title = str(track.get("title") or "")
    t_artist = str(track.get("artist") or "")
    s = 4.0 * max(similarity(clean_track(title), clean_track(t_title)), similarity(title, t_title))
    if artist:
        best = 0.0
        for a in _artists(artist) or [artist]:
            for b in _artists(t_artist) or [t_artist]:
                best = max(best, similarity(a, b))
        best = max(best, similarity(artist, t_artist))
        s += 3.0 * best
    else:
        s += 1.0
    wanted = (artist + " " + title).lower()
    have = (t_title + " " + str(track.get("album") or "")).lower()
    for w in _VARIANT_WORDS:
        if w in have and w not in wanted:
            s -= 1.5
        elif w in wanted and w not in have:
            s -= 1.0   # в эфире ремикс / live — оригинал хуже подходит
    if not track.get("isVideo"):
        s += 0.6   # трек-песня, а не клип
    if track.get("isLive") or track.get("isShort"):
        s -= 3.0
    return s


def pick(cands: List[Dict[str, Any]], artist: str, title: str, min_score: float = 4.6) -> Optional[Dict[str, Any]]:
    best, best_s = None, -1e9
    for i, t in enumerate(cands):
        if not t.get("videoId"):
            continue
        sc = score(t, artist, title) - 0.05 * i  # при равенстве — выше в выдаче
        if sc > best_s:
            best, best_s = t, sc
    return best if best is not None and best_s >= min_score else None


def find(catalog, artist: str, title: str) -> Optional[Dict[str, Any]]:
    """Лучший трек YouTube Music для песни из эфира или None."""
    clean = clean_track(title) or title
    variant = any(w in title.lower() for w in _VARIANT_WORDS)
    # в эфире ремикс / live — ищем с полным названием, иначе поиск вернёт только оригинал
    queries = [title, clean] if variant else [clean, title]
    seen, hit = set(), None
    for t in queries:
        query = " ".join(x for x in (artist, t) if x).strip()
        if not query or query.lower() in seen:
            continue
        seen.add(query.lower())
        hit = pick(catalog.search(query, "tracks", limit=10), artist, title)
        if hit is not None:
            break
    return hit


def song_key(artist: str, title: str) -> str:
    return norm(artist) + "|" + norm(clean_track(title) or title)
