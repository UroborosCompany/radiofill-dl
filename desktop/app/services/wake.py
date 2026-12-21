"""Таймер пробуждения Windows: будит компьютер из сна к будильнику (этап 5.3).

Используется ждущий таймер (CreateWaitableTimerW + SetWaitableTimer с fResume=TRUE). Пока дескриптор открыт и
программа запущена, Windows выведет компьютер из сна (S3 / Modern Standby) в указанный момент — если в схеме
электропитания разрешены «таймеры пробуждения». В гибернации и при закрытой крышке ноутбука это зависит от
оборудования. На других ОС — ничего не делает.
"""

from __future__ import annotations

import logging
import sys
import time
from typing import Optional

log = logging.getLogger(__name__)
IS_WINDOWS = sys.platform == "win32"

EPOCH_DIFF = 11644473600          # секунд между 1601-01-01 и 1970-01-01


def to_filetime(ts: float) -> int:
    """UNIX-время → FILETIME (100-нс интервалы с 1601 г., UTC)."""
    return int((ts + EPOCH_DIFF) * 10_000_000)


class WakeTimer:
    def __init__(self) -> None:
        self._handle = None
        self._due: Optional[float] = None
        self.last_error = ""
        if IS_WINDOWS:
            try:
                import ctypes
                from ctypes import wintypes
                k32 = ctypes.WinDLL("kernel32", use_last_error=True)
                k32.CreateWaitableTimerW.restype = wintypes.HANDLE
                k32.CreateWaitableTimerW.argtypes = [ctypes.c_void_p, wintypes.BOOL, wintypes.LPCWSTR]
                k32.SetWaitableTimer.restype = wintypes.BOOL
                k32.SetWaitableTimer.argtypes = [wintypes.HANDLE, ctypes.POINTER(ctypes.c_longlong), wintypes.LONG,
                                                 ctypes.c_void_p, ctypes.c_void_p, wintypes.BOOL]
                k32.CancelWaitableTimer.argtypes = [wintypes.HANDLE]
                k32.CloseHandle.argtypes = [wintypes.HANDLE]
                self._k32 = k32
                self._ctypes = ctypes
                self._handle = k32.CreateWaitableTimerW(None, True, None)
                if not self._handle:
                    self.last_error = f"CreateWaitableTimer: {ctypes.get_last_error()}"
                    log.warning("Таймер пробуждения недоступен: %s", self.last_error)
            except Exception as e:  # noqa: BLE001
                self.last_error = str(e)
                log.warning("Таймер пробуждения недоступен: %s", e)
                self._handle = None

    @property
    def available(self) -> bool:
        return bool(self._handle)

    @property
    def due(self) -> Optional[float]:
        return self._due

    def set(self, ts: Optional[float]) -> bool:
        """Разбудить компьютер в момент ts (UNIX-время); None — отменить. True — таймер установлен."""
        if ts is not None and ts <= time.time():
            ts = None
        if ts == self._due:
            return ts is not None and self.available
        self._due = ts
        if not self._handle:
            return False
        try:
            if ts is None:
                self._k32.CancelWaitableTimer(self._handle)
                log.info("Таймер пробуждения снят")
                return False
            due = self._ctypes.c_longlong(to_filetime(ts))      # положительное — абсолютное время UTC
            ok = self._k32.SetWaitableTimer(self._handle, self._ctypes.byref(due), 0, None, None, True)
            if not ok:
                self.last_error = f"SetWaitableTimer: {self._ctypes.get_last_error()}"
                log.warning("Не удалось поставить таймер пробуждения: %s", self.last_error)
                return False
            log.info("Таймер пробуждения: %s", time.strftime("%Y-%m-%d %H:%M:%S", time.localtime(ts)))
            return True
        except Exception as e:  # noqa: BLE001
            self.last_error = str(e)
            log.warning("Таймер пробуждения: %s", e)
            return False

    def close(self) -> None:
        if self._handle:
            try:
                self._k32.CancelWaitableTimer(self._handle)
                self._k32.CloseHandle(self._handle)
            except Exception:  # noqa: BLE001
                pass
            self._handle = None
