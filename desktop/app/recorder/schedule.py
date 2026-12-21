"""Запись по расписанию: «станция X с 20:00 до 22:00» — разово, ежедневно или по дням недели (ТЗ §5.1)."""

from __future__ import annotations

from datetime import date, datetime, timedelta
from typing import Any, Dict, Optional, Tuple
from ..i18n import tr

DAY_NAMES = [tr("Пн"), tr("Вт"), tr("Ср"), tr("Чт"), tr("Пт"), tr("Сб"), tr("Вс")]
ALL_DAYS = 0b1111111


def occurrence(s: Dict[str, Any], now: datetime) -> Optional[Tuple[str, float]]:
    """Если сейчас идёт окно записи и оно ещё не запускалось — (ключ запуска, время окончания), иначе None.

    s: start_min, end_min (минуты от полуночи), days (битовая маска Пн=1 … Вс=64; 0 — разово),
    once_date ('YYYY-MM-DD' для разовой), enabled, last_run (ключ последнего запуска).
    Окно через полночь (22:00–02:00) относится к дню начала.
    """
    if not s.get("enabled", 1):
        return None
    start, end = int(s.get("start_min", 0)), int(s.get("end_min", 0))
    length = (end - start) % 1440 or 1440
    for back in (0, 1):                     # окно, начавшееся сегодня или вчера (через полночь)
        day = now.date() - timedelta(days=back)
        if not _day_matches(s, day):
            continue
        t0 = datetime.combine(day, datetime.min.time()) + timedelta(minutes=start)
        t1 = t0 + timedelta(minutes=length)
        if t0 <= now < t1:
            key = day.isoformat()
            if s.get("last_run") == key:
                return None
            return key, t1.timestamp()
    return None


def _day_matches(s: Dict[str, Any], day: date) -> bool:
    days = int(s.get("days", 0) or 0)
    if days == 0:
        return (s.get("once_date") or "") == day.isoformat()
    return bool(days & (1 << day.weekday()))


def next_start(s: Dict[str, Any], now: datetime) -> Optional[datetime]:
    """Ближайший будущий запуск (для подписи «следующая: …»)."""
    if not s.get("enabled", 1):
        return None
    start = int(s.get("start_min", 0))
    for ahead in range(0, 8):
        day = now.date() + timedelta(days=ahead)
        if not _day_matches(s, day):
            continue
        t0 = datetime.combine(day, datetime.min.time()) + timedelta(minutes=start)
        if t0 > now or (occurrence(s, now) and ahead == 0):
            return t0
    return None


def describe(s: Dict[str, Any]) -> str:
    def hm(m: int) -> str:
        return f"{m // 60:02d}:{m % 60:02d}"

    days = int(s.get("days", 0) or 0)
    if days == 0:
        try:
            d = datetime.strptime(s.get("once_date") or "", "%Y-%m-%d")
            when = d.strftime("%d.%m")
        except ValueError:
            when = tr("разово")
    elif days == ALL_DAYS:
        when = tr("ежедневно")
    elif days == 0b0011111:
        when = tr("по будням")
    elif days == 0b1100000:
        when = tr("по выходным")
    else:
        when = ", ".join(n for i, n in enumerate(DAY_NAMES) if days & (1 << i))
    return f"{when}, {hm(int(s.get('start_min', 0)))}–{hm(int(s.get('end_min', 0)))}"
