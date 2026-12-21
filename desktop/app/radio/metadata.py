"""Разбор и очистка названий песен из эфира (ICY-метаданные).

Станции присылают что угодно: «Artist - Title», рекламу, название станции, «кракозябры»
в кодировке cp1251, служебные строки вида text="..." song_spot="M". Здесь всё это чистится.
"""

from __future__ import annotations

import re
from typing import Optional, Tuple

_SEPARATORS = (" - ", " – ", " — ", " ~ ", " | ", " / ")

_JUNK_PATTERNS = [
    r"^\W*$",                       # пусто или одни символы
    r"^\d+$",                       # только цифры
    r"https?://|www\.",             # ссылки
    r"\badvert", r"\bcommercial", r"\bjingle", r"\bpromo\b",
    r"\bреклам", r"\bджингл", r"\bанонс\b",
    r"^unknown$", r"^unknown\s*-\s*unknown$", r"^n/?a$", r"^none$", r"^null$",
    r"^\s*-\s*$", r"^track\s*\d*$", r"^untitled$",
    r"^(now\s+)?on\s+air$", r"^live$", r"^в\s+эфире$", r"^прямой\s+эфир$",
    r"[\[(]\s*(ad|ads|advert\w*|spot|commercial)\s*[\])]", r"^ad\s*:", r"\bad\s*break\b",
    r"\b[\w-]{2,}\.(com|org|net|de|ru|info|biz|co\.uk|at|ch)\b",   # реклама с адресом сайта
    r"^(news|новости|погода|weather|traffic)$", r"^station\s*id$", r"^id$",
]
_JUNK_RE = re.compile("|".join(_JUNK_PATTERNS), re.IGNORECASE)


def fix_mojibake(text: str) -> str:
    """Исправить типичные ошибки кодировки (UTF-8 или cp1251, прочитанные как Latin-1)."""
    if not text or not all(ord(ch) < 256 for ch in text):
        return text
    # UTF-8, ошибочно прочитанный как Latin-1: «Ð\x9fÑ\x80Ð¸Ð²ÐµÑ\x82»
    if re.search("[\u00c2-\u00f4][\u0080-\u00bf]", text):
        try:
            fixed = text.encode("latin-1").decode("utf-8")
            if fixed != text:
                return fixed
        except UnicodeError:
            pass
    # cp1251, прочитанный как Latin-1: «Êèíî - Ãðóïïà êðîâè»
    high = sum(1 for ch in text if "\u00c0" <= ch <= "\u00ff")
    letters = sum(1 for ch in text if ch.isalpha())
    if high >= 2 and high >= letters * 0.5:
        try:
            fixed = text.encode("latin-1").decode("cp1251")
            cyr = sum(1 for ch in fixed if "\u0400" <= ch <= "\u04ff")
            if cyr >= high * 0.8:
                return fixed
        except UnicodeError:
            pass
    return text


def clean_title(raw: str) -> str:
    s = fix_mojibake(str(raw or ""))
    s = s.replace("\x00", "").strip()
    m = re.match(r"^StreamTitle='(.*?)';?", s)
    if m:
        s = m.group(1)
    # Формат iHeart: Artist - text="Title" song_spot="M" ...
    m = re.search(r'text="([^"]*)"', s)
    if m:
        artist = s.split(" - text=")[0].strip() if " - text=" in s else ""
        s = f"{artist} - {m.group(1)}" if artist else m.group(1)
    s = re.sub(r"\s+", " ", s).strip(" \"'`«»")
    s = re.sub(r"\s*[-–—|]+\s*$", "", s)   # висящий разделитель в конце
    s = re.sub(r"^\s*[-–—|]+\s*", "", s)   # и в начале
    return s.strip()


def is_junk(text: str, station_name: str = "") -> bool:
    if len(text) < 2 or _JUNK_RE.search(text):
        return True
    if station_name:
        a = re.sub(r"\W+", "", text.lower())
        b = re.sub(r"\W+", "", station_name.lower())
        if a and b and (a == b or (len(b) >= 4 and a.startswith(b) and len(a) - len(b) <= 6)):
            return True
    return False


# мусорные пометки внутри названия: [NEW], *NEW*, (HD), [Explicit], длительность «(03:45)», «#1234»
_TAG_RE = re.compile(r"\s*(?:[\[(](?:new|hd|hq|explicit|clean|премьера|новинка|хит|hit)[\])]|\*new\*|"
                     r"[\[(]\d{1,2}:\d{2}[\])]|#\d{2,})", re.IGNORECASE)


def _tidy(part: str) -> str:
    return re.sub(r"\s+", " ", _TAG_RE.sub("", part)).strip(" -–—|")


def _same(a: str, b: str) -> bool:
    a = re.sub(r"\W+", "", a.lower())
    b = re.sub(r"\W+", "", b.lower())
    return bool(a and b and a == b)


def parse_title(raw: str, station_name: str = "") -> Optional[Tuple[str, str]]:
    """Вернуть (артист, название) или None, если это не песня.

    Если разделителя нет, артист пустой, а вся строка считается названием.
    """
    s = clean_title(raw)
    if not s or is_junk(s, station_name):
        return None
    for sep in _SEPARATORS:
        if sep in s:
            artist, title = (_tidy(part) for part in s.split(sep, 1))
            if station_name and _same(artist, station_name):
                # «Радио Икс - Лучшая музыка» — слоган, а не песня; «Радио Икс - Artist - Title» — песня
                if any(x in title for x in _SEPARATORS):
                    return parse_title(title)
                return None
            if station_name and _same(title, station_name):
                return None
            if artist and title:
                return artist, title
    s = _tidy(s)
    return ("", s) if len(s) >= 2 else None
