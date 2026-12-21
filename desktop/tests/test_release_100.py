"""1.0.0 (этап 8 «Выпуск»): запуск из собранной программы, портативный режим, приоритет встроенных
и скачанных компонентов, согласованность файлов сборки (spec / iss / bat)."""
import json
import os
import re
import sys
import tempfile
import unittest
from pathlib import Path
from unittest import mock

ROOT = Path(__file__).resolve().parent.parent

from app import VERSION, WIN_APP_ID, frozen, paths  # noqa: E402
from app.recorder import ffmpeg  # noqa: E402
from app.youtube import deps  # noqa: E402


class FrozenEnv:
    """Имитация собранной программы: sys.frozen + exe в указанной папке."""

    def __init__(self, exe_dir: Path, meipass: Path = None):
        self.exe_dir, self.meipass = exe_dir, meipass or exe_dir / "_internal"

    def __enter__(self):
        self._p = [mock.patch.object(sys, "frozen", True, create=True),
                   mock.patch.object(sys, "executable", str(self.exe_dir / "RadioFill DL.exe")),
                   mock.patch.object(sys, "_MEIPASS", str(self.meipass), create=True)]
        for p in self._p:
            p.start()
        return self

    def __exit__(self, *a):
        for p in reversed(self._p):
            p.stop()


class TestDispatch(unittest.TestCase):
    def test_login_window_command_source(self):
        prog, args = frozen.login_window_command("out.json")
        self.assertEqual(prog, sys.executable)
        self.assertEqual(args, ["-m", "app.youtube.login_window", "--out", "out.json"])

    def test_login_window_command_frozen(self):
        with tempfile.TemporaryDirectory() as d, FrozenEnv(Path(d)):
            prog, args = frozen.login_window_command("o.json")
            self.assertTrue(prog.endswith("RadioFill DL.exe"))
            self.assertEqual(args, ["--login-window", "--out", "o.json"])

    def test_dispatch_routes(self):
        with mock.patch("app.youtube.login_window.main", return_value=7) as lw:
            self.assertEqual(frozen.dispatch(["--login-window", "--out", "x.json"]), 7)
            lw.assert_called_once_with(["--out", "x.json"])
        with mock.patch.object(frozen, "self_test", return_value=0) as st:
            frozen.dispatch(["--self-test", "r.json"])
            st.assert_called_once_with("r.json")
        with mock.patch("app.main.main", return_value=0) as m:
            frozen.dispatch([])
            m.assert_called_once()

    def test_setup_paths_appends_pylib(self):
        with tempfile.TemporaryDirectory() as d:
            lib = Path(d) / "_internal" / "pylib"
            lib.mkdir(parents=True)
            old = list(sys.path)
            try:
                with FrozenEnv(Path(d)):
                    frozen.setup_paths()
                self.assertEqual(sys.path[-1], str(lib))   # в конец: папка обновлений (в начале) важнее
            finally:
                sys.path[:] = old

    def test_self_test_writes_json(self):
        with tempfile.TemporaryDirectory() as d:
            out = Path(d) / "r.json"
            with mock.patch.object(frozen, "_check", side_effect=lambda res, name, fn, critical=True:
                                   res.append({"name": name, "ok": name != "Deno", "info": "", "critical": critical})):
                rc = frozen.self_test(str(out))
            data = json.loads(out.read_text("utf-8"))
            self.assertEqual(rc, 1)                     # критичная проверка не прошла
            self.assertEqual(data["version"], VERSION)
            self.assertGreaterEqual(len(data["results"]), 10)


class TestPortable(unittest.TestCase):
    def setUp(self):
        self._env = mock.patch.dict(os.environ, {}, clear=False)
        self._env.start()
        for k in ("RADIOFILL_DATA_DIR", "RADIOFILL_CACHE_DIR", "RADIOFILL_DEPS_DIR"):
            os.environ.pop(k, None)

    def tearDown(self):
        self._env.stop()

    def test_marker_moves_data_next_to_exe(self):
        with tempfile.TemporaryDirectory() as d:
            exe_dir = Path(d)
            (exe_dir / paths.PORTABLE_MARKER).write_text("x")
            with FrozenEnv(exe_dir):
                self.assertEqual(paths.data_dir(), exe_dir.resolve() / "UserData")
                self.assertEqual(paths.cache_dir(), exe_dir.resolve() / "UserData" / "cache")
                self.assertEqual(paths.deps_dir(), exe_dir.resolve() / "UserData" / "deps")

    def test_no_marker_no_portable(self):
        with tempfile.TemporaryDirectory() as d:
            with FrozenEnv(Path(d)):
                self.assertIsNone(paths.portable_root())

    def test_source_run_never_portable(self):
        self.assertIsNone(paths.portable_root())

    def test_base_dir_frozen(self):
        with tempfile.TemporaryDirectory() as d:
            with FrozenEnv(Path(d)) as env:
                self.assertEqual(paths.base_dir(), env.meipass)
                self.assertEqual(paths.vendor_dir(), env.meipass / "vendor")


class TestBundledVsDownloaded(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.deps = Path(self.tmp.name)
        self._env = mock.patch.dict(os.environ, {"RADIOFILL_DEPS_DIR": str(self.deps)})
        self._env.start()
        self._old_path = list(sys.path)
        deps._active_dir = None

    def tearDown(self):
        sys.path[:] = self._old_path
        deps._active_dir = None
        deps._deno_pick.clear()
        self._env.stop()
        self.tmp.cleanup()

    def _fake_ytdlp(self, name: str, ver: str) -> None:
        pkg = self.deps / name / "yt_dlp"
        pkg.mkdir(parents=True)
        (pkg / "__init__.py").write_text("")
        (pkg / "version.py").write_text(f"__version__ = '{ver}'\n")

    def test_older_than_bundled(self):
        self.assertTrue(deps._older_than_bundled("x", "2026.01.01", "2026.11.23"))
        self.assertFalse(deps._older_than_bundled("x", "2026.12.01", "2026.11.23"))
        self.assertFalse(deps._older_than_bundled("x", "", "2026.11.23"))

    def test_old_download_ignored_after_upgrade(self):
        self._fake_ytdlp("py-old", "2000.01.01")
        deps.save_state({"pyDir": "py-old", "pending": "2000.01.01"})
        self.assertIsNone(deps.activate())
        self.assertEqual(deps.load_state().get("pyDir"), "")
        self.assertFalse((self.deps / "py-old").exists())   # старая папка удалена

    def test_new_download_wins(self):
        self._fake_ytdlp("py-new", "2999.01.01")
        deps.save_state({"pyDir": "py-new"})
        self.assertEqual(deps.activate(), self.deps / "py-new")
        self.assertEqual(sys.path[0], str(self.deps / "py-new"))

    def test_ytm_dir_version(self):
        d = self.deps / "ytm-1"
        (d / "ytmusicapi-1.11.0.dist-info").mkdir(parents=True)
        self.assertEqual(deps._ytm_dir_version(d), "1.11.0")

    def test_deno_newer_bundled_wins(self):
        with tempfile.TemporaryDirectory() as v:
            dl = self.deps / "deno" / deps._deno_exe_name()
            dl.parent.mkdir(parents=True)
            dl.write_text("")
            bundled = Path(v) / deps._deno_exe_name()
            bundled.write_text("")
            vers = {str(dl): "2.3.1", str(bundled): "2.9.0"}
            with mock.patch.object(deps, "vendor_dir", return_value=Path(v)), \
                    mock.patch.object(deps, "deno_version", side_effect=lambda p: vers[str(p)]):
                self.assertEqual(deps.find_deno(), bundled)
                deps._deno_pick.clear()
                vers[str(dl)] = "3.0.0"
                self.assertEqual(deps.find_deno(), dl)


class TestFfmpegBundled(unittest.TestCase):
    def test_vendor_fallback(self):
        with tempfile.TemporaryDirectory() as d, tempfile.TemporaryDirectory() as v:
            exe = Path(v) / ffmpeg._exe_name()
            exe.write_text("")
            with mock.patch.dict(os.environ, {"RADIOFILL_DEPS_DIR": d}), \
                    mock.patch.object(ffmpeg, "vendor_dir", return_value=Path(v)):
                self.assertEqual(ffmpeg.find(), str(exe))


class TestBuildFiles(unittest.TestCase):
    def test_iss_matches_app(self):
        raw = (ROOT / "installer" / "radiofill_dl.iss").read_bytes()
        self.assertTrue(raw.startswith(b"\xef\xbb\xbf"), "iss: нужен UTF-8 с BOM (кириллица)")
        self.assertIn(b"\r\n", raw)
        text = raw.decode("utf-8-sig")
        self.assertIn(f'#define AppUserModelID "{WIN_APP_ID}"', text)
        from app import main as M

        self.assertIn(f'#define AppMutexName "{M.RUNNING_MUTEX}"', text)
        self.assertIn("PrivilegesRequired=lowest", text)
        self.assertRegex(text, r"AppId=\{\{[0-9A-F]{8}-[0-9A-F]{4}-[0-9A-F]{4}-[0-9A-F]{4}-[0-9A-F]{12}\}")

    def test_bat_crlf(self):
        for name in ("build.bat", "setup.bat"):
            raw = (ROOT / name).read_bytes()
            self.assertEqual(raw.count(b"\n"), raw.count(b"\r\n"), name)

    def test_build_script_importable(self):
        sys.path.insert(0, str(ROOT / "scripts"))
        try:
            import build
        finally:
            sys.path.pop(0)
        self.assertEqual(build.app_version(), VERSION)
        with tempfile.TemporaryDirectory() as d, mock.patch.object(build, "BUILD", Path(d)):
            text = build.version_info_file("1.2.3").read_text("utf-8")
        self.assertIn("filevers=(1, 2, 3, 0)", text)
        self.assertIn("StringStruct('FileDescription', 'RadioFill DL')", text)

    def test_spec_keeps_webengine_deps(self):
        text = (ROOT / "installer" / "radiofill_dl.spec").read_text("utf-8")
        trim = re.search(r"TRIM_PARTS = \((.*?)\)\n", text, re.S).group(1).lower()
        for needed in ("positioning", "webchannel", "printsupport", "quickwidgets", "webengine"):
            self.assertNotIn(needed, trim, needed)

    def test_guide_exists(self):
        raw = (ROOT / "docs" / "ИНСТРУКЦИЯ.txt").read_bytes()
        self.assertTrue(raw.startswith(b"\xef\xbb\xbf"))
        self.assertIn("Выполнить в любом случае".encode(), raw)


if __name__ == "__main__":
    unittest.main()
