"""Очередь воспроизведения: порядок, перемешивание, повтор, «играть следующим», «добавить в конец».

Хранит треки в исходном порядке (items) и порядок воспроизведения (order — индексы в items).
При перемешивании меняется только order, поэтому выключение перемешивания возвращает исходный порядок,
а текущий трек остаётся на месте.
"""

from __future__ import annotations

import random
from typing import Any, Dict, Iterable, List, Optional

REPEAT_OFF = "off"
REPEAT_ALL = "all"
REPEAT_ONE = "one"
REPEAT_CYCLE = {REPEAT_OFF: REPEAT_ALL, REPEAT_ALL: REPEAT_ONE, REPEAT_ONE: REPEAT_OFF}

Track = Dict[str, Any]


class PlayQueue:
    def __init__(self, rng: Optional[random.Random] = None) -> None:
        self._items: List[Track] = []
        self._order: List[int] = []
        self._pos: int = -1          # позиция в order
        self.shuffle: bool = False
        self.repeat: str = REPEAT_OFF
        self._rng = rng or random.Random()
        self._uid = 0                # уникальный ключ строки (один трек может стоять в очереди дважды)
        self.source: Dict[str, Any] = {}  # откуда очередь (альбом, плейлист, микс…) — для подписи

    # ---------- состояние ----------
    def __len__(self) -> int:
        return len(self._order)

    @property
    def position(self) -> int:
        return self._pos

    def current(self) -> Optional[Track]:
        if 0 <= self._pos < len(self._order):
            return self._items[self._order[self._pos]]
        return None

    def ordered(self) -> List[Track]:
        """Треки в порядке воспроизведения."""
        return [self._items[i] for i in self._order]

    def upcoming(self) -> List[Track]:
        return self.ordered()[self._pos + 1:]

    def has_next(self) -> bool:
        return bool(self._order) and (self._pos + 1 < len(self._order) or self.repeat == REPEAT_ALL)

    def has_prev(self) -> bool:
        return bool(self._order) and (self._pos > 0 or self.repeat == REPEAT_ALL)

    def _tag(self, t: Track) -> Track:
        t = dict(t)
        self._uid += 1
        t["qid"] = self._uid
        return t

    # ---------- наполнение ----------
    def set(self, tracks: Iterable[Track], start: int = 0, shuffle: Optional[bool] = None,
            source: Optional[Dict[str, Any]] = None) -> Optional[Track]:
        self._items = [self._tag(t) for t in tracks]
        self._order = list(range(len(self._items)))
        self.source = dict(source or {})
        if shuffle is not None:
            self.shuffle = shuffle
        if not self._items:
            self._pos = -1
            return None
        start = max(0, min(start, len(self._items) - 1))
        self._pos = start
        if self.shuffle:
            self._shuffle_keep(start if start >= 0 else None, random_start=shuffle is True and start == 0)
        return self.current()

    def _shuffle_keep(self, keep_item: Optional[int], random_start: bool = False) -> None:
        """Перемешать; трек keep_item (индекс в items) ставится первым."""
        rest = [i for i in range(len(self._items)) if i != keep_item]
        self._rng.shuffle(rest)
        if keep_item is None or random_start:
            if keep_item is not None:
                rest.append(keep_item)
                self._rng.shuffle(rest)
            self._order, self._pos = rest, 0
        else:
            self._order, self._pos = [keep_item] + rest, 0

    def add(self, tracks: Iterable[Track]) -> int:
        """Добавить в конец очереди."""
        new = [self._tag(t) for t in tracks]
        base = len(self._items)
        self._items.extend(new)
        idx = list(range(base, base + len(new)))
        if self.shuffle and self._pos >= 0:
            # новые треки перемешиваются среди ещё не сыгранных
            tail = self._order[self._pos + 1:] + idx
            self._rng.shuffle(tail)
            self._order = self._order[:self._pos + 1] + tail
        else:
            self._order.extend(idx)
        if self._pos < 0 and self._order:
            self._pos = 0
        return len(new)

    def play_next(self, tracks: Iterable[Track]) -> int:
        """Вставить сразу после текущего."""
        new = [self._tag(t) for t in tracks]
        base = len(self._items)
        self._items.extend(new)
        idx = list(range(base, base + len(new)))
        at = self._pos + 1 if self._pos >= 0 else 0
        self._order[at:at] = idx
        if self._pos < 0 and self._order:
            self._pos = 0
        return len(new)

    def remove(self, pos: int) -> bool:
        """Убрать трек на позиции pos (в порядке воспроизведения). Текущий не удаляется."""
        if not (0 <= pos < len(self._order)) or pos == self._pos:
            return False
        del self._order[pos]
        if pos < self._pos:
            self._pos -= 1
        return True

    def move(self, src: int, dst: int) -> bool:
        n = len(self._order)
        if not (0 <= src < n and 0 <= dst < n) or src == dst:
            return False
        item = self._order.pop(src)
        self._order.insert(dst, item)
        if src == self._pos:
            self._pos = dst
        elif src < self._pos <= dst:
            self._pos -= 1
        elif dst <= self._pos < src:
            self._pos += 1
        return True

    def clear_upcoming(self) -> None:
        if self._pos >= 0:
            self._order = self._order[:self._pos + 1]

    def clear(self) -> None:
        self._items, self._order, self._pos = [], [], -1
        self.source = {}

    # ---------- переходы ----------
    def jump(self, pos: int) -> Optional[Track]:
        if 0 <= pos < len(self._order):
            self._pos = pos
            return self.current()
        return None

    def next(self, auto: bool = False) -> Optional[Track]:
        """Следующий трек. auto=True — трек доиграл сам (учитывается «повтор трека»)."""
        if not self._order:
            return None
        if auto and self.repeat == REPEAT_ONE:
            return self.current()
        if self._pos + 1 < len(self._order):
            self._pos += 1
            return self.current()
        if self.repeat in (REPEAT_ALL, REPEAT_ONE) and (self.repeat == REPEAT_ALL or not auto):
            if self.shuffle and len(self._order) > 2:
                last = self._order[self._pos]
                self._rng.shuffle(self._order)
                if self._order[0] == last:  # не повторять тот же трек подряд
                    self._order.append(self._order.pop(0))
            self._pos = 0
            return self.current()
        return None

    def prev(self) -> Optional[Track]:
        if not self._order:
            return None
        if self._pos > 0:
            self._pos -= 1
            return self.current()
        if self.repeat == REPEAT_ALL:
            self._pos = len(self._order) - 1
            return self.current()
        return None

    def set_shuffle(self, on: bool) -> None:
        if on == self.shuffle:
            return
        self.shuffle = on
        if not self._order:
            return
        cur = self._order[self._pos] if self._pos >= 0 else None
        if on:
            played = self._order[:self._pos]
            rest = [i for i in self._order[self._pos + 1:]]
            self._rng.shuffle(rest)
            self._order = played + ([cur] if cur is not None else []) + rest
        else:
            # исходный порядок; убранные из очереди треки не возвращаем
            present = set(self._order)
            self._order = [i for i in range(len(self._items)) if i in present]
            self._pos = self._order.index(cur) if cur is not None else 0

    def cycle_repeat(self) -> str:
        self.repeat = REPEAT_CYCLE.get(self.repeat, REPEAT_OFF)
        return self.repeat

    # ---------- сохранение ----------
    def snapshot(self, limit: int = 300) -> Dict[str, Any]:
        tracks = self.ordered()
        pos = self._pos
        if len(tracks) > limit:  # храним окно вокруг текущего
            start = max(0, min(pos - 50, len(tracks) - limit))
            tracks, pos = tracks[start:start + limit], pos - start
        clean = [{k: v for k, v in t.items() if k != "qid"} for t in tracks]
        return {"tracks": clean, "pos": pos, "repeat": self.repeat, "source": self.source}

    def restore(self, snap: Dict[str, Any]) -> Optional[Track]:
        snap = snap if isinstance(snap, dict) else {}
        tracks = [t for t in snap.get("tracks") or [] if isinstance(t, dict) and t.get("videoId")]
        self.repeat = snap.get("repeat") if snap.get("repeat") in REPEAT_CYCLE else REPEAT_OFF
        self.shuffle = False  # порядок уже сохранён «как играл»
        return self.set(tracks, int(snap.get("pos") or 0), shuffle=False, source=snap.get("source") or {})
