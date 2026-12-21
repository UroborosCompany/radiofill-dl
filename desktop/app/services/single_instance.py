"""Запуск только одной копии программы: повторный запуск просто показывает окно.

Если первая копия зависла (окна нет, а процесс остался), она не ответит на запрос
«покажи окно». Тогда новая копия завершает зависший процесс и запускается сама —
программа больше не может «перестать открываться».
"""

from __future__ import annotations

import json
import logging
import os
import sys
import time
from pathlib import Path

from PySide6.QtCore import QObject, Signal
from PySide6.QtNetwork import QLocalServer, QLocalSocket

log = logging.getLogger(__name__)

REPLY_TIMEOUT_MS = 3000
STARTUP_GRACE_S = 40


def _pid_alive(pid: int) -> bool:
    if pid <= 0:
        return False
    if sys.platform == "win32":
        import ctypes
        from ctypes import wintypes

        k32 = ctypes.WinDLL("kernel32", use_last_error=True)
        k32.OpenProcess.restype = wintypes.HANDLE
        h = k32.OpenProcess(0x1000, False, pid)  # PROCESS_QUERY_LIMITED_INFORMATION
        if not h:
            return False
        try:
            code = wintypes.DWORD()
            if k32.GetExitCodeProcess(h, ctypes.byref(code)):
                return code.value == 259  # STILL_ACTIVE
            return False
        finally:
            k32.CloseHandle(h)
    try:
        os.kill(pid, 0)
    except OSError:
        return False
    return True


def _process_image(pid: int) -> str:
    """Путь к exe процесса (для проверки, что это действительно наш Python)."""
    try:
        if sys.platform == "win32":
            import ctypes
            from ctypes import wintypes

            k32 = ctypes.WinDLL("kernel32", use_last_error=True)
            k32.OpenProcess.restype = wintypes.HANDLE
            h = k32.OpenProcess(0x1000, False, pid)
            if not h:
                return ""
            try:
                buf = ctypes.create_unicode_buffer(1024)
                size = wintypes.DWORD(1024)
                if k32.QueryFullProcessImageNameW(h, 0, buf, ctypes.byref(size)):
                    return buf.value
            finally:
                k32.CloseHandle(h)
            return ""
        return Path(f"/proc/{pid}/cmdline").read_bytes().replace(b"\0", b" ").decode(errors="replace")
    except Exception:  # noqa: BLE001
        return ""


def _kill(pid: int) -> bool:
    try:
        if sys.platform == "win32":
            import ctypes
            from ctypes import wintypes

            k32 = ctypes.WinDLL("kernel32", use_last_error=True)
            k32.OpenProcess.restype = wintypes.HANDLE
            h = k32.OpenProcess(0x0001 | 0x00100000, False, pid)  # PROCESS_TERMINATE | SYNCHRONIZE
            if not h:
                return False
            try:
                k32.TerminateProcess(h, 1)
                k32.WaitForSingleObject(h, 3000)
            finally:
                k32.CloseHandle(h)
        else:
            import signal

            os.kill(pid, signal.SIGKILL)
            for _ in range(30):
                if not _pid_alive(pid):
                    break
                time.sleep(0.1)
        return not _pid_alive(pid)
    except Exception:  # noqa: BLE001
        log.debug("Не удалось завершить процесс %s", pid, exc_info=True)
        return False


class SingleInstance(QObject):
    activated = Signal()

    def __init__(self, key: str, pid_file: Path | None = None, parent=None) -> None:
        super().__init__(parent)
        self._key = key
        self._pid_file = pid_file
        self._server: QLocalServer | None = None

    # ---------- запуск ----------
    def acquire(self) -> bool:
        """True — мы единственная копия (в т.ч. после завершения зависшей).
        False — работающая копия ответила и показала своё окно."""
        sock = QLocalSocket()
        sock.connectToServer(self._key)
        if sock.waitForConnected(500):
            answered = False
            try:
                sock.write(b"show\n")
                sock.flush()
                sock.waitForBytesWritten(500)
                deadline = time.monotonic() + REPLY_TIMEOUT_MS / 1000
                data = b""
                while time.monotonic() < deadline and b"ok" not in data:
                    if sock.waitForReadyRead(200):
                        data += bytes(sock.readAll())
                    elif sock.state() != QLocalSocket.LocalSocketState.ConnectedState:
                        break
                answered = b"ok" in data
            finally:
                sock.abort()
            if answered:
                return False
            info = self._read_pid()
            if time.time() - float(info.get("started") or 0) < STARTUP_GRACE_S:
                # первая копия ещё только загружается (двойной щелчок по ярлыку) — не мешаем ей
                log.info("Программа уже запускается — ждём её окно")
                return False
            log.warning("Запущенная копия не отвечает — похоже, она зависла")
            self._kill_stale()
        self._listen()
        return True

    def _kill_stale(self) -> None:
        info = self._read_pid()
        pid = int(info.get("pid") or 0)
        if not pid or pid == os.getpid() or not _pid_alive(pid):
            return
        image = _process_image(pid).lower()
        if image and not any(x in image for x in ("python", "radiofill")):
            log.warning("PID %s принадлежит другой программе (%s) — не трогаем", pid, image)
            return
        ok = _kill(pid)
        log.warning("Зависшая копия (PID %s) %s", pid, "завершена" if ok else "не завершилась")

    def _listen(self) -> None:
        QLocalServer.removeServer(self._key)
        self._server = QLocalServer(self)
        self._server.setSocketOptions(QLocalServer.SocketOption.UserAccessOption)
        self._server.newConnection.connect(self._on_connection)
        if not self._server.listen(self._key):
            # канал занят чужим (например, зависшим старым) процессом — работаем без него
            log.warning("Не удалось открыть канал единственной копии: %s", self._server.errorString())
            return
        self._write_pid()

    # ---------- PID-файл ----------
    def _read_pid(self) -> dict:
        if not self._pid_file:
            return {}
        try:
            return json.loads(self._pid_file.read_text(encoding="utf-8"))
        except Exception:  # noqa: BLE001
            return {}

    def _write_pid(self) -> None:
        if not self._pid_file:
            return
        try:
            self._pid_file.write_text(json.dumps({"pid": os.getpid(), "started": time.time(),
                                                  "exe": sys.executable}), encoding="utf-8")
        except OSError:
            pass

    def release(self) -> None:
        if self._server is not None:
            self._server.close()
            self._server = None
        if self._pid_file and int(self._read_pid().get("pid") or 0) == os.getpid():
            try:
                self._pid_file.unlink()
            except OSError:
                pass

    # ---------- сервер ----------
    def _on_connection(self) -> None:
        while self._server and self._server.hasPendingConnections():
            conn = self._server.nextPendingConnection()
            if conn is None:
                break
            conn.readyRead.connect(lambda c=conn: self._on_ready(c))
            conn.disconnected.connect(conn.deleteLater)
            if conn.bytesAvailable():
                self._on_ready(conn)

    def _on_ready(self, conn: QLocalSocket) -> None:
        data = bytes(conn.readAll())
        if b"show" in data:
            conn.write(b"ok\n")
            conn.flush()
            self.activated.emit()
