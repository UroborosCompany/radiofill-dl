"""0.12.1: перезапуск после смены языка и значок на панели задач Windows."""
import ctypes
import os
import subprocess
import sys
import threading
import time
import unittest
import uuid
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent

from app import WIN_APP_ID  # noqa: E402
from app import main as M  # noqa: E402
from app.services import windows  # noqa: E402


class TestWinStructs(unittest.TestCase):
    def test_sizes_match_winapi(self):
        self.assertEqual(ctypes.sizeof(windows._GUID), 16)
        self.assertEqual(ctypes.sizeof(windows._PROPERTYKEY), 20)
        if ctypes.sizeof(ctypes.c_void_p) == 8:
            self.assertEqual(ctypes.sizeof(windows._PROPVARIANT), 24)

    def test_guid_parse(self):
        text = "{9F4C2855-9F79-4B39-A8D0-E1D42DE1D5F3}"
        g = windows._GUID.parse(text)
        self.assertEqual(bytes(g), uuid.UUID(text).bytes_le)

    def test_noop_off_windows(self):
        if windows.IS_WINDOWS:
            self.skipTest("Windows")
        self.assertFalse(windows.set_window_identity(1, WIN_APP_ID, "x.ico", "cmd", "RadioFill DL"))
        windows.set_window_icon(1, "x.ico")
        windows.allow_foreground(1)
        self.assertFalse(windows.set_app_id(WIN_APP_ID))

    def test_relaunch_command_runs_program(self):
        cmd = windows.relaunch_command()
        self.assertIn("run.py", cmd)
        self.assertTrue(cmd.startswith('"'))

    def test_app_id_format(self):
        self.assertLessEqual(len(WIN_APP_ID), 128)
        self.assertNotIn(" ", WIN_APP_ID)


class TestIcon(unittest.TestCase):
    def test_ico_has_all_sizes(self):
        data = (ROOT / "resources" / "icon.ico").read_bytes()
        count = int.from_bytes(data[4:6], "little")
        sizes = {data[6 + 16 * i] or 256 for i in range(count)}
        for s in (16, 24, 32, 48, 256):
            self.assertIn(s, sizes)


class TestRestart(unittest.TestCase):
    def test_wait_previous_instance(self):
        p = subprocess.Popen([sys.executable, "-c", "import time; time.sleep(0.6)"])
        threading.Thread(target=p.wait, daemon=True).start()      # не оставлять «зомби»
        os.environ["RADIOFILL_RESTART_PID"] = str(p.pid)
        t0 = time.monotonic()
        self.assertTrue(M.wait_previous_instance())
        self.assertGreater(time.monotonic() - t0, 0.3)
        self.assertNotIn("RADIOFILL_RESTART_PID", os.environ)

    def test_not_restarted(self):
        os.environ.pop("RADIOFILL_RESTART_PID", None)
        self.assertFalse(M.wait_previous_instance())


if __name__ == "__main__":
    unittest.main()
