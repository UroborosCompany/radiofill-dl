"""Будильник — чистая логика без Qt (этап 5.3).

Будильник: time_min (минуты от полуночи), days (маска Пн=1 … Вс=64; 0 — разово, тогда once_date 'YYYY-MM-DD'),
enabled, last_run (ключ последнего срабатывания 'YYYY-MM-DD HH:MM' — чтобы не звонить дважды).
"""

from __future__ import annotations

from datetime import date, datetime, timedelta
from typing import Any, Dict, Optional
from ..i18n import tr

DAY_NAMES = [tr("Пн"), tr("Вт"), tr("Ср"), tr("Чт"), tr("Пт"), tr("Сб"), tr("Вс")]
ALL_DAYS = 0b1111111
WEEKDAYS = 0b0011111
WEEKEND = 0b1100000
MISSED_GRACE_SEC = 15 * 60      # компьютер проснулся с опозданием — звоним, если опоздали не больше чем на 15 мин


def parse_hhmm(text: str) -> Optional[int]:
    """'7:05' / '07:05' → 425; неверное время → None."""
    try:
        h, m = str(text).strip().split(":")
        h, m = int(h), int(m)
    except (ValueError, AttributeError):
        return None
    if 0 <= h <= 23 and 0 <= m <= 59:
        return h * 60 + m
    return None


def hhmm(minutes: int) -> str:
    return f"{int(minutes) // 60:02d}:{int(minutes) % 60:02d}"


def _day_matches(a: Dict[str, Any], day: date) -> bool:
    days = int(a.get("days") or 0)
    if days == 0:
        return (a.get("once_date") or "") == day.isoformat()
    return bool(days & (1 << day.weekday()))


def run_key(when: datetime) -> str:
    return when.strftime("%Y-%m-%d %H:%M")


def next_ring(a: Dict[str, Any], now: datetime) -> Optional[datetime]:
    """Ближайшее будущее срабатывание (строго позже now) или None."""
    if not int(a.get("enabled", 1)):
        return None
    t = int(a.get("time_min") or 0)
    for ahead in range(0, 8):
        day = now.date() + timedelta(days=ahead)
        if not _day_matches(a, day):
            continue
        when = datetime.combine(day, datetime.min.time()) + timedelta(minutes=t)
        if when > now:
            return when
    return None


def due(a: Dict[str, Any], now: datetime, grace: float = MISSED_GRACE_SEC) -> Optional[datetime]:
    """Если будильник должен звонить сейчас (время наступило не больше grace секунд назад и ещё не звонил) —
    момент срабатывания, иначе None. Учитывает и «вчерашнее» срабатывание около полуночи."""
    if not int(a.get("enabled", 1)):
        return None
    t = int(a.get("time_min") or 0)
    for back in (0, 1):
        day = now.date() - timedelta(days=back)
        if not _day_matches(a, day):
            continue
        when = datetime.combine(day, datetime.min.time()) + timedelta(minutes=t)
        if when <= now and (now - when).total_seconds() <= grace and a.get("last_run") != run_key(when):
            return when
    return None


def default_once_date(time_min: int, now: datetime) -> str:
    """Для разового будильника: сегодня, если время ещё не прошло, иначе завтра."""
    today = datetime.combine(now.date(), datetime.min.time()) + timedelta(minutes=time_min)
    return (now.date() if today > now else now.date() + timedelta(days=1)).isoformat()


def days_text(days: int, once_date: str = "") -> str:
    days = int(days or 0)
    if days == 0:
        try:
            d = datetime.strptime(once_date or "", "%Y-%m-%d").date()
        except ValueError:
            return tr("один раз")
        today = date.today()
        if d == today:
            return tr("сегодня")
        if d == today + timedelta(days=1):
            return tr("завтра")
        return tr("один раз, ") + d.strftime("%d.%m")
    if days == ALL_DAYS:
        return tr("каждый день")
    if days == WEEKDAYS:
        return tr("по будням")
    if days == WEEKEND:
        return tr("по выходным")
    return ", ".join(n for i, n in enumerate(DAY_NAMES) if days & (1 << i))


def until_text(when: Optional[datetime], now: datetime) -> str:
    """«через 7 ч 15 мин» / «через 3 мин»."""
    if when is None:
        return ""
    sec = max(0, int((when - now).total_seconds()))
    d, rem = divmod(sec, 86400)
    h, rem = divmod(rem, 3600)
    m = (rem + 59) // 60
    if m == 60:
        h, m = h + 1, 0
    if d:
        return tr("через {d} д {h} ч").format(d=d, h=h) if h else tr("через {d} д").format(d=d)
    if h:
        return tr("через {h} ч {m} мин").format(h=h, m=m) if m else tr("через {h} ч").format(h=h)
    return tr("через {v1} мин").format(v1=max(1, m))


def when_text(when: Optional[datetime], now: datetime) -> str:
    """«сегодня в 07:00» / «завтра в 07:00» / «пт в 07:00»."""
    if when is None:
        return ""
    t = when.strftime("%H:%M")
    if when.date() == now.date():
        return tr("сегодня в {t}").format(t=t)
    if when.date() == now.date() + timedelta(days=1):
        return tr("завтра в {t}").format(t=t)
    return tr("{v0} в {t}").format(v0=DAY_NAMES[when.weekday()].lower(), t=t)


# ------------------------------------------------------------------ громкость
def alarm_factor(elapsed: float, fade_sec: float, start: float = 0.08) -> float:
    """Множитель громкости будильника: от start (почти тихо) до 1 за fade_sec."""
    if fade_sec <= 0 or elapsed >= fade_sec:
        return 1.0
    x = max(0.0, elapsed) / fade_sec
    return start + (1 - start) * x * x  # медленно в начале — не пугает
