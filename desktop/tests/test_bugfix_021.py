"""Регрессионные тесты исправлений 0.2.1: меню трея и единственная копия программы."""
import os
import subprocess
import sys
import tempfile
import textwrap
import time
import unittest
from pathlib import Path

os.environ.setdefault("QT_QPA_PLATFORM", "offscreen")
ROOT = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(ROOT))

from PySide6.QtCore import QObject, Signal  # noqa: E402
from PySide6.QtGui import QIcon  # noqa: E402
from PySide6.QtWidgets import QApplication  # noqa: E402

app = QApplication.instance() or QApplication([])


class _Player(QObject):
    stateChanged = Signal()
    songChanged = Signal()
    stationChanged = Signal()
    modeChanged = Signal()
    queueChanged = Signal()
    trackChanged = Signal()
    navChanged = Signal()
    station = {}
    track = {}
    isPlaying = False
    hasSong = False
    hasMedia = False
    isTrack = False
    hasNext = False
    hasPrev = False
    songTitle = ""
    songArtist = ""

    def toggle(self): ...
    def stop(self): ...
    def next(self): ...
    def prev(self): ...
    def playStation(self, st): self.played = st
    def playLast(self): ...


class _FavModel:
    def __init__(self): self.data = []
    def items(self): return list(self.data)


class _Library(QObject):
    favoritesChanged = Signal()

    def __init__(self):
        super().__init__()
        self.favoritesModel = _FavModel()


class _App(QObject):
    windowHiddenToTray = Signal()


def _process(ms=200):
    end = time.monotonic() + ms / 1000
    while time.monotonic() < end:
        app.processEvents()
        time.sleep(0.01)


class TrayMenuTest(unittest.TestCase):
    """0.7.1: меню трея собирается один раз и потом не меняется вообще (на Windows любые изменения меню,
    поставленного в трей, приводили к тому, что оно мигало и переставало открываться)."""

    def test_menu_is_static(self):
        from app.services.tray import MENU_ITEMS, Tray

        lib, player = _Library(), _Player()
        calls = []
        tray = Tray(QIcon(), player, lib, {}, _App(), lambda: calls.append("show"), lambda: None,
                    lambda: calls.append("quit"))
        installed = []
        tray.tray.setContextMenu = lambda m: installed.append(m)
        menu = tray._menu
        texts = [a.text() for a in menu.actions() if not a.isSeparator()]
        self.assertEqual(tuple(texts), MENU_ITEMS)
        self.assertTrue(all(a.isEnabled() for a in menu.actions()))
        self.assertFalse(any(a.menu() for a in menu.actions()))          # без подменю

        # смена станций, режима, состояния — меню то же самое и не тронуто
        lib.favoritesChanged.emit()
        player.modeChanged.emit()
        player.stateChanged.emit()
        player.songChanged.emit()
        _process()
        self.assertIs(tray._menu, menu)
        self.assertEqual(installed, [])
        self.assertEqual(tuple(a.text() for a in menu.actions() if not a.isSeparator()), MENU_ITEMS)

        tray.actions[0].trigger()
        tray.actions[-1].trigger()
        self.assertEqual(calls, ["show", "quit"])
        tray.hide()


class SingleInstanceTest(unittest.TestCase):
    SCRIPT = textwrap.dedent("""
        import os, sys
        sys.path.insert(0, {root!r})
        from pathlib import Path
        from PySide6.QtCore import QCoreApplication, QTimer
        from app.services.single_instance import SingleInstance
        app = QCoreApplication(sys.argv)
        si = SingleInstance(sys.argv[1], Path(sys.argv[2]))
        ok = si.acquire()
        print("ACQ", ok, flush=True)
        if not ok:
            sys.exit(3)
        QTimer.singleShot(int(float(sys.argv[3]) * 1000), app.quit)
        app.exec()
        si.release()
    """)

    def setUp(self):
        self.dir = Path(tempfile.mkdtemp(prefix="rf-si-"))
        self.script = self.dir / "inst.py"
        self.script.write_text(self.SCRIPT.format(root=str(ROOT)), encoding="utf-8")
        self.key = f"RFTEST-{os.getpid()}-{time.time_ns()}"
        self.pid_file = self.dir / "instance.json"
        self.env = dict(os.environ, QT_QPA_PLATFORM="offscreen")

    def _start(self, seconds):
        return subprocess.Popen([sys.executable, str(self.script), self.key, str(self.pid_file), str(seconds)],
                                stdout=subprocess.PIPE, stderr=subprocess.STDOUT, env=self.env, text=True)

    def _wait_ready(self, proc):
        line = proc.stdout.readline()
        self.assertIn("ACQ True", line)

    def test_second_copy_exits_when_first_responds(self):
        first = self._start(10)
        try:
            self._wait_ready(first)
            second = self._start(1)
            out, _ = second.communicate(timeout=20)
            self.assertEqual(second.returncode, 3, out)
        finally:
            first.kill()
            first.wait()

    @unittest.skipIf(sys.platform == "win32", "SIGSTOP есть только в POSIX")
    def test_hung_copy_is_replaced(self):
        import json
        import signal

        first = self._start(60)
        try:
            self._wait_ready(first)
            os.kill(first.pid, signal.SIGSTOP)  # «зависла»
            # Молодую копию (только запускается) не трогаем…
            young = self._start(1)
            out, _ = young.communicate(timeout=20)
            self.assertEqual(young.returncode, 3, out)
            # …а давно запущенную и не отвечающую — завершаем и стартуем сами.
            data = json.loads(self.pid_file.read_text())
            data["started"] -= 120
            self.pid_file.write_text(json.dumps(data))
            second = self._start(1)
            out, _ = second.communicate(timeout=30)
            self.assertEqual(second.returncode, 0, out)
            self.assertIn("ACQ True", out)
            first.wait(timeout=10)
        finally:
            if first.poll() is None:
                first.kill()
                first.wait()


if __name__ == "__main__":
    unittest.main()
