import hashlib
import os
import sys
import tempfile
import unittest
from pathlib import Path
from unittest import mock

from app import VERSION
from app.services import app_update


def rel(name, size=1, digest="", draft=False, pre=False, url="u"):
    return {"draft": draft, "prerelease": pre, "html_url": "page/" + name,
            "assets": [{"name": name, "browser_download_url": url, "size": size, "digest": digest}]}


class TestPick(unittest.TestCase):
    def test_newest_setup_only(self):
        data = [rel("RadioFill_DL_9.0.0_android.apk"), rel("RadioFill_DL_1.0.10_setup.exe", url="a"),
                rel("RadioFill_DL_1.0.9_setup.exe"), rel("RadioFill_DL_5.0.0_setup.exe", draft=True),
                rel("RadioFill_DL_4.0.0_setup.exe", pre=True), rel("RadioFill_DL_1.0.10_portable.zip")]
        r = app_update.pick_latest(data)
        self.assertEqual((r["version"], r["url"]), ("1.0.10", "a"))
        self.assertIsNone(app_update.pick_latest([]))

    def test_compare(self):
        self.assertGreater(app_update.compare("1.0.10", "1.0.9"), 0)
        self.assertEqual(app_update.compare("1.1", "1.1.0"), 0)
        self.assertLess(app_update.compare("1.0.1", "1.1.0"), 0)
        self.assertTrue(app_update.is_newer({"version": "99.0"}))
        self.assertFalse(app_update.is_newer({"version": VERSION}))
        self.assertFalse(app_update.is_newer(None))

    def test_digest(self):
        r = app_update.pick_latest([rel("RadioFill_DL_2.0.0_setup.exe", digest="sha256:ABC")])
        self.assertEqual(r["sha256"], "abc")


class TestFiles(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.p = mock.patch.object(app_update, "updates_dir", lambda: Path(self.tmp.name))
        self.p.start()

    def tearDown(self):
        self.p.stop()
        self.tmp.cleanup()

    def test_valid_and_ready(self):
        body = b"MZ" + b"x" * 100
        f = Path(self.tmp.name) / "RadioFill_DL_99.0.0_setup.exe"
        f.write_bytes(body)
        good = {"size": len(body), "sha256": hashlib.sha256(body).hexdigest()}
        self.assertTrue(app_update._valid(f, good))
        self.assertFalse(app_update._valid(f, dict(good, sha256="00")))
        self.assertFalse(app_update._valid(f, dict(good, size=5)))
        (Path(self.tmp.name) / "RadioFill_DL_0.0.1_setup.exe").write_bytes(body)
        self.assertEqual(app_update.ready_installer(), f)
        app_update.cleanup()
        self.assertEqual(sorted(p.name for p in Path(self.tmp.name).iterdir()), [f.name])

    def test_download_checks_hash(self):
        body = b"MZ" + b"y" * 5000

        class Resp:
            headers = {"Content-Length": str(len(body))}
            def __enter__(self): return self
            def __exit__(self, *a): pass
            def raise_for_status(self): pass
            def iter_content(self, n): yield body[:2000]; yield body[2000:]

        r = {"name": "RadioFill_DL_99.0.0_setup.exe", "url": "x", "size": len(body),
             "sha256": hashlib.sha256(body).hexdigest()}
        seen = []
        with mock.patch.object(app_update.requests, "get", return_value=Resp()):
            out = app_update.download(r, seen.append)
            self.assertEqual(out.read_bytes(), body)
            self.assertEqual(seen[-1], 100)
            with self.assertRaises(IOError):
                (Path(self.tmp.name) / r["name"]).unlink()
                app_update.download(dict(r, sha256="bad"))


class TestInstall(unittest.TestCase):
    def test_command_quotes_path(self):
        cmd = app_update.installer_command(Path("C:/Users/O'Neil/RadioFill_DL_2.0.0_setup.exe"), 4242)
        self.assertEqual(cmd[0], "powershell")
        script = cmd[-1]
        self.assertIn("Wait-Process -Id 4242", script)
        self.assertIn("O''Neil", script)
        self.assertIn("'/VERYSILENT'", script)

    def test_self_install_only_when_installed(self):
        self.assertFalse(app_update.can_self_install())
        with tempfile.TemporaryDirectory() as d:
            exe = Path(d) / "RadioFill DL.exe"
            with mock.patch.object(sys, "platform", "win32"), \
                    mock.patch.object(sys, "frozen", True, create=True), \
                    mock.patch.object(sys, "executable", str(exe)):
                self.assertFalse(app_update.can_self_install())
                (Path(d) / "unins000.exe").write_bytes(b"")
                self.assertTrue(app_update.can_self_install())
                (Path(d) / "portable.txt").write_text("")
                self.assertFalse(app_update.can_self_install())


class TestController(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        os.environ.setdefault("QT_QPA_PLATFORM", "offscreen")
        from PySide6.QtCore import QCoreApplication
        cls.qapp = QCoreApplication.instance() or QCoreApplication([])
        from app.utils import async_runner
        async_runner.init()

    def test_status_flow(self):
        from app.ui.bridge.update_controller import UpdateController

        class Db(dict):
            def get_setting(self, k, d=None): return self.get(k, d)
            def set_setting(self, k, v): self[k] = v

        class Settings:
            def get(self, k): return True

        class App:
            toasts = []
            def toast(self, t): self.toasts.append(t)
            def openUrl(self, u): pass

        app = App()
        with tempfile.TemporaryDirectory() as d, mock.patch.object(app_update, "updates_dir", lambda: Path(d)):
            c = UpdateController(Db(), Settings(), app)
            with mock.patch.object(app_update, "fetch_latest", return_value={"version": "99.0.0", "page": "p"}):
                c.check()
                for _ in range(100):
                    self.qapp.processEvents()
                    if not c.busy:
                        break
                    import time; time.sleep(0.02)
            self.assertIn("99.0.0", c.status)
            self.assertIn("GitHub", c.status)
            self.assertEqual(c.available, "99.0.0")
            with mock.patch.object(app_update, "fetch_latest", return_value={"version": "0.0.1", "page": "p"}):
                c.check()
                for _ in range(100):
                    self.qapp.processEvents()
                    if not c.busy:
                        break
                    import time; time.sleep(0.02)
            self.assertEqual(c.status, "Установлена последняя версия")


if __name__ == "__main__":
    unittest.main()
