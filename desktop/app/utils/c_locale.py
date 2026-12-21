"""Числовая локаль «C» для libmpv.

libmpv разбирает числа (громкость, позиция перемотки, параметры эквалайзера) функциями C, которые зависят
от текущей локали процесса. Если какая-то библиотека переключит локаль на русскую (десятичный разделитель —
запятая), mpv перестаёт понимать «10.5» и молча отказывается перематывать и менять громкость.

Так делает ytmusicapi: ``YTMusic(language="ru")`` вызывает ``locale.setlocale(locale.LC_ALL, "ru")``.
На Linux имя «ru» недопустимо и вызов ни на что не влияет, а на Windows он успешно включает русскую локаль
для всего процесса (CRT общая у Python и libmpv).
"""

from __future__ import annotations

import locale
import logging
import threading
from contextlib import contextmanager
from typing import Iterator

log = logging.getLogger(__name__)

_lock = threading.RLock()
_warned = False


def ensure_c_numeric() -> bool:
    """Вернуть LC_NUMERIC="C", если её кто-то поменял. True — пришлось исправлять."""
    global _warned
    try:
        current = locale.setlocale(locale.LC_NUMERIC)
        if current == "C":
            return False
        with _lock:
            locale.setlocale(locale.LC_NUMERIC, "C")
        if not _warned:
            _warned = True
            log.warning("Числовая локаль была «%s» — возвращена «C» (иначе libmpv не понимает дробные числа)",
                        current)
        return True
    except (locale.Error, ValueError):
        return False


@contextmanager
def preserve_locale() -> Iterator[None]:
    """Выполнить код, который может переключить локаль процесса, и вернуть её как было (числовую — «C»)."""
    with _lock:
        try:
            saved = locale.setlocale(locale.LC_ALL)
        except (locale.Error, ValueError):
            saved = None
        try:
            yield
        finally:
            try:
                if saved is not None:
                    locale.setlocale(locale.LC_ALL, saved)
            except (locale.Error, ValueError):
                pass
            try:
                locale.setlocale(locale.LC_NUMERIC, "C")
            except (locale.Error, ValueError):
                pass
