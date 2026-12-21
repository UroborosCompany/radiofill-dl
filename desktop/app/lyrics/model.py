"""Модель текста песни: разбор LRC, построение строк, оценка времени слов.

Внутренний формат (его же получает QML)::

    {
      "synced": bool,          # есть время строк
      "wordSync": bool,        # есть настоящее время слов (LRCLIB Lyricsfile или Enhanced LRC)
      "plain": str,            # простой текст (для режима без синхронизации)
      "lines": [               # только для synced
        {"t": 12.3, "end": 15.1, "text": "...", "gap": False,
         "words": [{"text": "Слово ", "t": 12.3, "end": 12.9}], "real": False}
      ]
    }

«По словам» без настоящей разметки — оценка по слогам: длительность строки делится между словами
пропорционально числу гласных (ru/en/de), знаки препинания добавляют паузу. Строка не растягивается
на весь промежуток до следующей: если дальше долгий проигрыш, заливка заканчивается раньше,
а между строками появляется пропуск «• • •».
"""

from __future__ import annotations

import re
from typing import Any, Dict, List, Optional, Tuple

GAP_TEXT = "• • •"
MIN_GAP = 6.0            # секунд тишины, после которых показывается «• • •»
SEC_PER_SYL_MAX = 0.55   # дольше певец обычно не тянет слог (оценка конца строки)
SEC_PER_SYL_MIN = 0.12
LINE_TAIL = 0.15

_VOWELS = set("aeiouyAEIOUYäöüÄÖÜáéíóúàèìòùâêîôûåæøœ"
              "аеёиоуыэюяАЕЁИОУЫЭЮЯіїєІЇЄ")
_STAMP = re.compile(r"\[(\d{1,3}):(\d{1,2}(?:[.,:]\d{1,3})?)\]")
_WORD_STAMP = re.compile(r"<(\d{1,3}):(\d{1,2}(?:[.,:]\d{1,3})?)>")
_TAG = re.compile(r"^\[([a-zA-Z#]+):(.*)\]\s*$")


def _ts(m: str, s: str) -> float:
    s = s.replace(",", ".")
    if s.count(":") == 1:  # [mm:ss:xx] — встречается в старых файлах
        a, b = s.split(":")
        s = f"{a}.{b}"
    return int(m) * 60 + float(s)


_DE_WORDS = {"ich", "und", "die", "der", "das", "nicht", "ist", "du", "mein", "dein", "wir", "ein", "eine", "mich",
             "dich", "sie", "es", "zu", "auf", "mit", "noch", "kein", "nur", "wie", "was", "wenn", "habe", "bin"}
_EN_WORDS = {"the", "you", "and", "i", "my", "me", "to", "it", "is", "your", "we", "are", "in", "of", "on", "that",
             "all", "love", "don't", "i'm", "be", "for", "with", "so", "this", "know", "just", "like", "can"}


def guess_lang(text: str) -> str:
    """ru / de / en / '' — нужно только для «немого e» в английском (в немецком конечное e — слог: «Liebe»)."""
    low = text.lower()
    if re.search("[а-яё]", low):
        return "ru"
    if re.search("[äöüß]", low):
        return "de"
    words = re.findall(r"[a-z']+", low)
    de = sum(1 for w in words if w in _DE_WORDS)
    en = sum(1 for w in words if w in _EN_WORDS)
    if de > en:
        return "de"
    return "en" if en or words else ""


def syllables(word: str, lang: str = "en") -> int:
    """Грубый счёт слогов: группы гласных. Для ru/de/en этого достаточно для оценки длительности."""
    n, prev = 0, False
    for ch in word:
        v = ch in _VOWELS
        if v and not prev:
            n += 1
        prev = v
    if lang == "en" and n > 1 and word.lower().rstrip(".,!?;:\"')»…-").endswith("e") and re.search("[a-z]", word.lower()):
        n -= 1  # английское немое «e»: «make», «time»
    letters = sum(1 for ch in word if ch.isalnum())
    if n == 0:
        return 1 if letters else 0
    return n


def _pause_after(word: str) -> float:
    """Пауза после слова в «слогах»."""
    w = word.rstrip()
    if not w:
        return 0.0
    c = w[-1]
    if c in ".!?…":
        return 1.0
    if c in ",;:—–-":
        return 0.6
    return 0.0


def split_words(text: str) -> List[str]:
    """Слова с хвостовыми пробелами (склейка даёт исходную строку)."""
    return re.findall(r"\S+\s*", text.strip())


def estimate_words(text: str, t: float, end: float) -> Tuple[List[Dict[str, Any]], float]:
    """→ (слова с t/end, оценочный конец пения строки)."""
    words = split_words(text)
    if not words:
        return [], t
    lang = guess_lang(text)
    syl = [max(1, syllables(w, lang)) for w in words]
    pause = [_pause_after(w) for w in words]
    pause[-1] = 0.0
    total = sum(syl) + sum(pause)
    avail = max(0.3, end - t - LINE_TAIL)
    dur = min(avail, total * SEC_PER_SYL_MAX + 0.3)
    dur = max(dur, min(avail, total * SEC_PER_SYL_MIN))
    unit = dur / total if total else dur
    out, cur = [], t
    for w, s, p in zip(words, syl, pause):
        wd = s * unit
        out.append({"text": w, "t": round(cur, 3), "end": round(cur + wd, 3)})
        cur += wd + p * unit
    return out, t + dur


def parse_lrc(text: str) -> Dict[str, Any]:
    """LRC → {"lines": [(t, text, words|None)], "tags": {...}}. Поддерживает несколько меток в строке,
    [offset:±мс], Enhanced LRC (<mm:ss.xx> перед словами), пустые строки (= пропуски)."""
    tags: Dict[str, str] = {}
    rows: List[Tuple[float, str, Optional[List[Dict[str, Any]]]]] = []
    for raw in (text or "").replace("\r\n", "\n").replace("\r", "\n").split("\n"):
        line = raw.strip().lstrip("\ufeff")
        if not line:
            continue
        stamps = []
        pos = 0
        while True:
            m = _STAMP.match(line, pos)
            if not m:
                break
            stamps.append(_ts(m.group(1), m.group(2)))
            pos = m.end()
        if not stamps:
            tm = _TAG.match(line)
            if tm:
                tags[tm.group(1).lower()] = tm.group(2).strip()
            continue
        body = line[pos:].strip()
        words = None
        if _WORD_STAMP.search(body):
            parts = _WORD_STAMP.split(body)
            # parts: [до первой метки, m, s, текст, m, s, текст, ...]
            words = []
            lead = parts[0]
            for i in range(1, len(parts) - 2, 3):
                wt = _ts(parts[i], parts[i + 1])
                wtext = parts[i + 2]
                if i == 1 and lead.strip():
                    wtext = lead + wtext
                if wtext.strip():
                    words.append({"text": re.sub(r"\s+", " ", wtext.lstrip()), "t": wt, "end": None})
                elif words and words[-1]["end"] is None:
                    words[-1]["end"] = wt  # метка в конце — конец последнего слова
            body = "".join(w["text"] for w in words).strip()
            if not words:
                words = None
        for st in stamps:
            rows.append((st, body, [dict(w) for w in words] if words else None))
    off = 0.0
    try:
        off = float(tags.get("offset", "0") or 0) / 1000.0
    except ValueError:
        off = 0.0
    if off:
        # положительный offset — текст показывается раньше
        rows = [(max(0.0, t - off), b, [dict(w, t=max(0.0, w["t"] - off),
                                              end=None if w["end"] is None else max(0.0, w["end"] - off))
                                         for w in ws] if ws else None) for t, b, ws in rows]
    rows.sort(key=lambda r: r[0])
    return {"lines": rows, "tags": tags}


def looks_like_lrc(text: str) -> bool:
    return bool(_STAMP.search(text or ""))


def build(lines: List[Dict[str, Any]], duration: float = 0.0, plain: str = "") -> Dict[str, Any]:
    """Строки вида {"t", "text", "end"?, "words"?} → внутренний формат с пропусками и словами."""
    src = [dict(x) for x in lines if x.get("t") is not None]
    src.sort(key=lambda x: x["t"])
    out: List[Dict[str, Any]] = []
    any_real = False
    for i, ln in enumerate(src):
        text = re.sub(r"\s+", " ", str(ln.get("text") or "")).strip()
        nxt = src[i + 1]["t"] if i + 1 < len(src) else (duration if duration and duration > ln["t"] else ln["t"] + 8.0)
        end_hint = ln.get("end")
        limit = nxt if end_hint is None else min(nxt, max(end_hint, ln["t"] + 0.3))
        if not text:
            out.append({"t": ln["t"], "end": nxt, "text": GAP_TEXT, "gap": True, "words": [], "real": False})
            continue
        words = ln.get("words") or []
        real = bool(words)
        if real:
            any_real = True
            ws = []
            for k, w in enumerate(words):
                wend = w.get("end")
                if wend is None:
                    wend = words[k + 1]["t"] if k + 1 < len(words) else limit
                ws.append({"text": w["text"], "t": float(w["t"]), "end": float(max(wend, w["t"] + 0.05))})
            sung_end = end_hint if end_hint is not None else ws[-1]["end"]
        else:
            ws, sung_end = estimate_words(text, ln["t"], limit)
            if end_hint is not None:
                sung_end = max(sung_end, min(end_hint, nxt))
        out.append({"t": ln["t"], "end": sung_end, "text": text, "gap": False, "words": ws, "real": real})
    # пропуски «• • •»: вступление и длинные проигрыши, если их нет в самом тексте
    res: List[Dict[str, Any]] = []
    if out and out[0]["t"] >= MIN_GAP and not out[0]["gap"]:
        res.append({"t": 0.0, "end": out[0]["t"], "text": GAP_TEXT, "gap": True, "words": [], "real": False})
    for i, ln in enumerate(out):
        res.append(ln)
        if ln["gap"]:
            continue
        nxt = out[i + 1]["t"] if i + 1 < len(out) else None
        if nxt is not None and not out[i + 1]["gap"] and nxt - ln["end"] >= MIN_GAP:
            res.append({"t": round(ln["end"] + 0.4, 3), "end": nxt, "text": GAP_TEXT, "gap": True,
                        "words": [], "real": False})
    # подряд идущие пропуски — один
    clean: List[Dict[str, Any]] = []
    for ln in res:
        if ln["gap"] and clean and clean[-1]["gap"]:
            clean[-1]["end"] = ln["end"]
            continue
        clean.append(ln)
    if not plain:
        plain = "\n".join("" if ln["gap"] else ln["text"] for ln in clean)
    return {"synced": bool(clean), "wordSync": any_real, "plain": plain.strip(), "lines": clean}


def from_lrc(text: str, duration: float = 0.0, plain: str = "") -> Dict[str, Any]:
    p = parse_lrc(text)
    lines = [{"t": t, "text": b, "words": ws} for t, b, ws in p["lines"]]
    return build(lines, duration=duration, plain=plain)


def from_plain(text: str) -> Dict[str, Any]:
    plain = "\n".join(l.rstrip() for l in (text or "").replace("\r\n", "\n").split("\n")).strip()
    return {"synced": False, "wordSync": False, "plain": plain, "lines": []}


def from_lyricsfile(doc: Dict[str, Any], duration: float = 0.0) -> Dict[str, Any]:
    lines = [{"t": ln["start"], "end": ln.get("end"), "text": ln["text"],
              "words": [{"text": w["text"], "t": w["start"], "end": w.get("end")} for w in ln.get("words") or []]}
             for ln in doc.get("lines") or []]
    return build(lines, duration=duration, plain=doc.get("plain") or "")


def to_lrc(model: Dict[str, Any]) -> str:
    """Обратно в LRC (для сохранения своего файла)."""
    out = []
    for ln in model.get("lines") or []:
        m, s = divmod(max(0.0, ln["t"]), 60)
        out.append(f"[{int(m):02d}:{s:05.2f}]{'' if ln['gap'] else ln['text']}")
    return "\n".join(out)


def line_index(lines: List[Dict[str, Any]], t: float) -> int:
    """Индекс текущей строки (последняя с началом ≤ t), −1 до первой."""
    lo, hi = 0, len(lines) - 1
    idx = -1
    while lo <= hi:
        mid = (lo + hi) // 2
        if lines[mid]["t"] <= t:
            idx = mid
            lo = mid + 1
        else:
            hi = mid - 1
    return idx
