"""Запуск блокирующих задач (сеть, диск) в фоне с возвратом результата в главный поток Qt."""

from __future__ import annotations

import logging
from concurrent.futures import ThreadPoolExecutor
from typing import Any, Callable, Optional

from PySide6.QtCore import QObject, Signal, Slot

log = logging.getLogger(__name__)

Callback = Callable[[Any, Optional[BaseException]], None]


class _Invoker(QObject):
    """Живёт в главном потоке; сигнал из рабочего потока доставляется в очередь событий Qt."""

    done = Signal(object, object, object)

    def __init__(self) -> None:
        super().__init__()
        self.done.connect(self._call)

    @Slot(object, object, object)
    def _call(self, callback: Callback, result: Any, error: Optional[BaseException]) -> None:
        try:
            callback(result, error)
        except Exception:  # noqa: BLE001 — ошибка в обработчике не должна ронять программу
            log.exception("Ошибка в обработчике фоновой задачи")


_executor = ThreadPoolExecutor(max_workers=6, thread_name_prefix="rf-worker")
_invoker: Optional[_Invoker] = None


def init() -> None:
    """Вызвать один раз из главного потока после создания QApplication."""
    global _invoker
    if _invoker is None:
        _invoker = _Invoker()


def run_async(fn: Callable[..., Any], callback: Optional[Callback] = None, *args: Any, **kwargs: Any) -> None:
    """Выполнить fn(*args, **kwargs) в фоне, затем callback(result, error) в главном потоке."""
    assert _invoker is not None, "async_runner.init() не был вызван"

    def task() -> None:
        try:
            result, error = fn(*args, **kwargs), None
        except BaseException as exc:  # noqa: BLE001
            result, error = None, exc
            log.debug("Фоновая задача %s завершилась ошибкой: %s", getattr(fn, "__name__", fn), exc)
        if callback is not None and _invoker is not None:
            _invoker.done.emit(callback, result, error)

    _executor.submit(task)


def shutdown() -> None:
    _executor.shutdown(wait=False, cancel_futures=True)
