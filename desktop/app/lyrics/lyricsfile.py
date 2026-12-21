"""Разбор Lyricsfile — YAML-формата LRCLIB с временем строк и (не всегда) каждого слова.

Пример::

    version: '1.0'
    metadata:
      title: Группа крови
      duration_ms: 284000
    lines:
    - text: Тёплое место, но улицы ждут
      start_ms: 45570
      end_ms: 49085
      words:
      - text: 'Тёплое '
        start_ms: 45570

Полноценная библиотека YAML для этого не нужна (и не входит в зависимости программы): разбирается только
то подмножество YAML, которое использует Lyricsfile — словари, списки, строки в кавычках и без, числа.
"""

from __future__ import annotations

import re
from typing import Any, Dict, List, Optional, Tuple

_KEY = re.compile(r"^([A-Za-z_][\w-]*):(?:\s+(.*))?$")


def _scalar(raw: str) -> Any:
    s = raw.strip()
    if not s:
        return ""
    if s[0] == "'":
        end = len(s) - 1 if s.endswith("'") and len(s) > 1 else len(s)
        return s[1:end].replace("''", "'")
    if s[0] == '"':
        body = s[1:-1] if s.endswith('"') and len(s) > 1 else s[1:]
        try:
            import json

            return json.loads('"' + body + '"')
        except ValueError:
            return body.replace('\\"', '"')
    # комментарий в конце строки
    s = re.sub(r"\s+#.*$", "", s)
    low = s.lower()
    # YAML 1.2 (core schema): yes/no/on/off — обычные строки (в тексте песен это слова!)
    if low == "true":
        return True
    if low == "false":
        return False
    if low in ("null", "~"):
        return None
    if re.fullmatch(r"-?\d+", s):
        return int(s)
    if re.fullmatch(r"-?\d+\.\d*(e-?\d+)?", low):
        return float(s)
    return s


class _Parser:
    def __init__(self, text: str) -> None:
        self.rows: List[Tuple[int, str]] = []
        for line in text.replace("\r\n", "\n").replace("\r", "\n").split("\n"):
            if not line.strip() or line.lstrip().startswith("#"):
                self.rows.append((-1, line))  # пустые строки нужны для блочных скаляров
                continue
            self.rows.append((len(line) - len(line.lstrip(" ")), line.strip()))
        self.i = 0

    def _skip_blank(self) -> None:
        while self.i < len(self.rows) and self.rows[self.i][0] < 0:
            self.i += 1

    def _peek(self) -> Optional[Tuple[int, str]]:
        self._skip_blank()
        return self.rows[self.i] if self.i < len(self.rows) else None

    def parse_block(self, indent: int) -> Any:
        row = self._peek()
        if row is None or row[0] < indent:
            return None
        if row[1].startswith("- ") or row[1] == "-":
            return self._parse_list(row[0])
        return self._parse_map(row[0])

    def _block_scalar(self, parent_indent: int, folded: bool) -> str:
        out: List[str] = []
        block_indent: Optional[int] = None
        while self.i < len(self.rows):
            ind, raw = self.rows[self.i]
            if ind >= 0 and ind <= parent_indent:
                break
            self.i += 1
            if ind < 0:
                out.append("")
                continue
            if block_indent is None:
                block_indent = ind
            full = self._raw_line(self.i - 1)
            out.append(full[block_indent:] if len(full) >= block_indent else full.strip())
        while out and out[-1] == "":
            out.pop()
        return (" " if folded else "\n").join(out)

    def _raw_line(self, idx: int) -> str:
        ind, s = self.rows[idx]
        return " " * max(0, ind) + s

    def _value(self, rest: Optional[str], indent: int) -> Any:
        if rest is None or rest == "":
            row = self._peek()
            if row is not None and (row[0] > indent or (row[0] == indent and row[1].startswith("-"))):
                return self.parse_block(row[0])
            return ""
        if rest in ("|", "|-", "|+", ">", ">-", ">+"):
            return self._block_scalar(indent, rest.startswith(">"))
        if rest == "[]":
            return []
        if rest == "{}":
            return {}
        return _scalar(rest)

    def _parse_map(self, indent: int, first: Optional[str] = None) -> Dict[str, Any]:
        out: Dict[str, Any] = {}
        if first is not None:
            m = _KEY.match(first)
            if m:
                out[m.group(1)] = self._value(m.group(2), indent)
        while True:
            row = self._peek()
            if row is None or row[0] != indent or row[1].startswith("- "):
                break
            m = _KEY.match(row[1])
            if not m:
                self.i += 1
                continue
            self.i += 1
            out[m.group(1)] = self._value(m.group(2), indent)
        return out

    def _parse_list(self, indent: int) -> List[Any]:
        out: List[Any] = []
        while True:
            row = self._peek()
            if row is None or row[0] != indent or not (row[1].startswith("- ") or row[1] == "-"):
                break
            self.i += 1
            item = row[1][2:].strip() if row[1] != "-" else ""
            if not item:
                nxt = self._peek()
                out.append(self.parse_block(nxt[0]) if nxt and nxt[0] > indent else None)
            elif _KEY.match(item):
                out.append(self._parse_map(indent + 2, first=item))
            else:
                out.append(_scalar(item))
        return out


def parse_yaml(text: str) -> Any:
    p = _Parser(text or "")
    row = p._peek()  # noqa: SLF001
    return p.parse_block(row[0]) if row else None


def _txt(v: Any) -> str:
    if isinstance(v, bool):
        return "true" if v else "false"
    return "" if v is None else str(v)


def parse_lyricsfile(text: str) -> Dict[str, Any]:
    """→ {"metadata": {...}, "lines": [{"text", "start", "end", "words": [{"text", "start"}]}], "plain": str}
    Время — в секундах. Строки без времени пропускаются."""
    doc = parse_yaml(text)
    if not isinstance(doc, dict):
        return {"metadata": {}, "lines": [], "plain": ""}
    lines = []
    for ln in doc.get("lines") or []:
        if not isinstance(ln, dict) or ln.get("start_ms") is None:
            continue
        words = []
        for w in ln.get("words") or []:
            if isinstance(w, dict) and w.get("start_ms") is not None and _txt(w.get("text")) != "":
                words.append({"text": _txt(w.get("text")), "start": float(w["start_ms"]) / 1000,
                              "end": float(w["end_ms"]) / 1000 if w.get("end_ms") is not None else None})
        lines.append({"text": _txt(ln.get("text")), "start": float(ln["start_ms"]) / 1000,
                      "end": float(ln["end_ms"]) / 1000 if ln.get("end_ms") is not None else None,
                      "words": words})
    lines.sort(key=lambda x: x["start"])
    plain = doc.get("plain")
    return {"metadata": doc.get("metadata") if isinstance(doc.get("metadata"), dict) else {},
            "lines": lines, "plain": plain if isinstance(plain, str) else ""}
