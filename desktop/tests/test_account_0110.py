"""Этап 7.3 (v0.11.0): аккаунт YouTube Music — cookies, хранилище, вставка вручную, Catalog с входом,
логика AccountController."""

import json
import os
import sys
import tempfile
import unittest
from pathlib import Path
from unittest import mock

os.environ.setdefault("QT_QPA_PLATFORM", "offscreen")

from PySide6.QtWidgets import QApplication  # noqa: E402

from app.youtube import account as acc  # noqa: E402
from app.youtube import catalog as cat  # noqa: E402
from app.youtube.catalog import Catalog, CatalogError  # noqa: E402

app = QApplication.instance() or QApplication(sys.argv[:1])   # общий для всех тестов (трей требует QApplication)

COOKIE = "SID=s1; HSID=h; SAPISID=sap; __Secure-3PAPISID=sap3; LOGIN_INFO=li"


def sync_run(fn, cb=None, *a, **kw):
    try:
        res, err = fn(*a, **kw), None
    except Exception as exc:  # noqa: BLE001
        res, err = None, exc
    if cb:
        cb(res, err)


class FakeKeyring:
    """Как Credential Manager: значения храним, длинные (> 1280 символов) не принимаем."""

    def __init__(self):
        self.d = {}

    def set_password(self, s, k, v):
        if len(v) > 1280:
            raise RuntimeError("too long")
        self.d[(s, k)] = v

    def get_password(self, s, k):
        return self.d.get((s, k))

    def delete_password(self, s, k):
        if (s, k) not in self.d:
            raise KeyError(k)
        del self.d[(s, k)]


class CookiesTest(unittest.TestCase):
    def test_cookie_header_prefers_youtube_domain_and_dedupes(self):
        cookies = [
            {"name": "SAPISID", "value": "g", "domain": ".google.com"},
            {"name": "SAPISID", "value": "www", "domain": "www.youtube.com"},
            {"name": "SAPISID", "value": "yt", "domain": ".youtube.com"},
            {"name": "__Secure-3PAPISID", "value": "x3", "domain": ".youtube.com"},
            {"name": "VISITOR_INFO1_LIVE", "value": "v", "domain": "music.youtube.com"},
        ]
        h = acc.cookie_header(cookies)
        self.assertIn("SAPISID=yt", h)
        self.assertNotIn("=g", h)
        self.assertIn("VISITOR_INFO1_LIVE=v", h)
        self.assertTrue(acc.has_required(h))

    def test_has_required(self):
        self.assertTrue(acc.has_required(COOKIE))
        self.assertFalse(acc.has_required("SID=1; HSID=2"))
        self.assertFalse(acc.has_required(""))

    def test_headers_work_with_ytmusicapi(self):
        from ytmusicapi import YTMusic
        from ytmusicapi.auth.types import AuthType

        h = acc.build_headers({"cookie": COOKIE, "authuser": "1"})
        self.assertEqual(h["x-goog-authuser"], "1")
        self.assertEqual(h["origin"], "https://music.youtube.com")
        h["X-Goog-Visitor-Id"] = "test"      # иначе YTMusic пойдёт в сеть за visitorId
        y = YTMusic(auth=h)
        self.assertEqual(y.auth_type, AuthType.BROWSER)
        self.assertTrue(y.headers["authorization"].startswith("SAPISIDHASH "))
        self.assertEqual(y.sapisid, "sap3")

    def test_chrome_user_agent(self):
        from app.youtube.login_window import LOGIN_URL, chrome_user_agent

        ua = "Mozilla/5.0 (X11) AppleWebKit/537.36 (KHTML, like Gecko) QtWebEngine/6.12.0 Chrome/140.0 Safari/537.36"
        self.assertNotIn("QtWebEngine", chrome_user_agent(ua))
        self.assertIn("Chrome/140.0", chrome_user_agent(ua))
        self.assertIn("music.youtube.com", LOGIN_URL.replace("%252F", "/").replace("%253A", ":"))


class StoreTest(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.path = Path(self.tmp.name) / "account.bin"

    def tearDown(self):
        self.tmp.cleanup()

    def test_file_roundtrip_and_clear(self):
        st = acc.AccountStore(self.path, use_keyring=False)
        data = {"cookie": COOKIE, "authuser": "0", "name": "Тест"}
        backend = st.save(data)
        self.assertIn(backend, ("file", "dpapi"))
        self.assertTrue(self.path.exists())
        self.assertNotIn("Тест".encode(), self.path.read_bytes())       # не открытым текстом
        st2 = acc.AccountStore(self.path, use_keyring=False)
        self.assertEqual(st2.load(), data)
        st2.clear()
        self.assertFalse(self.path.exists())
        self.assertIsNone(acc.AccountStore(self.path, use_keyring=False).load())

    def test_keyring_chunks_long_cookie(self):
        kr = FakeKeyring()
        long_cookie = COOKIE + "; " + "; ".join(f"C{i}={'x' * 90}" for i in range(40))   # ~4 КБ
        st = acc.AccountStore(self.path)
        with mock.patch.object(acc.AccountStore, "_keyring", return_value=kr):
            self.assertEqual(st.save({"cookie": long_cookie}), "keyring")
            self.assertGreater(int(kr.d[(acc.SERVICE, acc.KEY + ".n")]), 3)
            self.assertFalse(self.path.exists())
            self.assertEqual(acc.AccountStore(self.path).load()["cookie"], long_cookie)
            # сохранили короче — лишние части удалены
            st.save({"cookie": COOKIE})
            self.assertEqual(int(kr.d[(acc.SERVICE, acc.KEY + ".n")]), 1)
            self.assertEqual(len(kr.d), 2)
            st.clear()
            self.assertEqual(kr.d, {})

    def test_keyring_failure_falls_back_to_file(self):
        class Broken(FakeKeyring):
            def set_password(self, s, k, v):
                raise RuntimeError("locked")

        st = acc.AccountStore(self.path)
        with mock.patch.object(acc.AccountStore, "_keyring", return_value=Broken()):
            self.assertIn(st.save({"cookie": COOKIE}), ("file", "dpapi"))
        self.assertEqual(acc.AccountStore(self.path, use_keyring=False).load()["cookie"], COOKIE)

    def test_load_rejects_incomplete(self):
        st = acc.AccountStore(self.path, use_keyring=False)
        st.save({"cookie": "SID=1"})
        self.assertIsNone(st.load())


class PasteTest(unittest.TestCase):
    def test_curl_bash(self):
        text = ("curl 'https://music.youtube.com/youtubei/v1/browse?prettyPrint=false' \\\n"
                "  -H 'accept: */*' \\\n  -H 'cookie: " + COOKIE + "' \\\n"
                "  -H 'x-goog-authuser: 2' \\\n  --data-raw '{}'")
        d = acc.parse_pasted(text)
        self.assertEqual(d["cookie"], COOKIE)
        self.assertEqual(d["authuser"], "2")

    def test_curl_cmd_with_b(self):
        d = acc.parse_pasted('curl "https://music.youtube.com/youtubei/v1/browse" -b "' + COOKIE + '" -H "x-goog-authuser: 0"')
        self.assertEqual(d["cookie"], COOKIE)

    def test_raw_headers_one_line(self):
        text = "accept: */*\nCookie: " + COOKIE + "\nX-Goog-AuthUser: 1\nuser-agent: Mozilla/5.0 Test"
        d = acc.parse_pasted(text)
        self.assertEqual((d["cookie"], d["authuser"], d["userAgent"]), (COOKIE, "1", "Mozilla/5.0 Test"))

    def test_raw_headers_two_lines(self):     # Chrome «Заголовки запроса»: имя и значение на разных строках
        text = "accept\n*/*\ncookie\n" + COOKIE + "\nx-goog-authuser\n3"
        d = acc.parse_pasted(text)
        self.assertEqual(d["cookie"], COOKIE)
        self.assertEqual(d["authuser"], "3")

    def test_plain_cookie_and_json(self):
        self.assertEqual(acc.parse_pasted(COOKIE)["cookie"], COOKIE)
        d = acc.parse_pasted(json.dumps({"Cookie": COOKIE, "X-Goog-AuthUser": "0"}))
        self.assertEqual(d["cookie"], COOKIE)

    def test_rejects_garbage(self):
        for t in ("", "привет", "SID=1; HSID=2", "{bad json"):
            self.assertIsNone(acc.parse_pasted(t), t)


class FakeClient:
    def __init__(self, auth=None, fail=None):
        self.auth = auth
        self.fail = fail
        self.calls = []

    def __getattr__(self, name):
        def fn(*a, **kw):
            self.calls.append((name, a, kw))
            if self.fail:
                raise self.fail
            return {"who": "auth" if self.auth else "anon", "name": name}
        return fn


class CatalogAuthTest(unittest.TestCase):
    def make(self, fail_auth=None):
        c = Catalog()
        made = []

        def mk(localized, location, auth=None):
            cl = FakeClient(auth, fail_auth if auth else None)
            made.append(cl)
            return cl

        c._make_client = mk
        return c, made

    def test_requires_sign_in(self):
        c, _ = self.make()
        with self.assertRaises(CatalogError) as cm:
            c.rate("dQw4w9WgXcQ", True)
        self.assertTrue(cm.exception.auth)
        self.assertFalse(cm.exception.update_hint)

    def test_authed_and_anonymous_clients_are_separate(self):
        c, made = self.make()
        c.set_auth({"cookie": COOKIE})
        self.assertEqual(c._call_auth(False, "get_history")["who"], "auth")
        self.assertEqual(c._call(False, "search", "x")["who"], "anon")
        self.assertEqual(c._call_maybe_auth(True, "get_home")["who"], "auth")
        c.set_auth(None)
        self.assertEqual(c._call_maybe_auth(True, "get_home")["who"], "anon")

    def test_expired_login_reports_and_falls_back(self):
        c, _ = self.make(fail_auth=Exception("Server returned HTTP 401: Unauthorized."))
        fired = []
        c.on_auth_failed = lambda: fired.append(1)
        c.set_auth({"cookie": COOKIE})
        with self.assertRaises(CatalogError) as cm:
            c._call_auth(False, "get_history")
        self.assertTrue(cm.exception.auth)
        self.assertEqual(fired, [1])
        # главная: вход сломан → всё равно показываем анонимную
        self.assertEqual(c._call_maybe_auth(True, "get_home")["who"], "anon")

    def test_rate_arguments(self):
        c, made = self.make()
        c.set_auth({"cookie": COOKIE})
        c.rate("dQw4w9WgXcQ", True)
        c.rate("dQw4w9WgXcQ", False)
        calls = [x for cl in made for x in cl.calls if x[0] == "rate_song"]
        self.assertEqual([a[1] for _, a, _ in calls], ["LIKE", "INDIFFERENT"])

    def test_own_playlist(self):
        self.assertTrue(cat._own_playlist({"playlistId": "PLx", "owned": True}))
        self.assertFalse(cat._own_playlist({"playlistId": "PLx", "owned": False}))
        self.assertFalse(cat._own_playlist({"playlistId": "RDCLAK5", "owned": True}))
        self.assertTrue(cat._own_playlist({"playlistId": "PLx", "author": [{"name": "You"}]}))
        self.assertFalse(cat._own_playlist({"playlistId": "PLx", "author": [{"name": "Spinnin'"}]}))

    def test_library_aggregates_and_skips_failed_part(self):
        c = Catalog()
        c.set_auth({"cookie": COOKIE})
        c.liked_preview = lambda: {"browseId": "LM", "title": "Понравившиеся"}
        c.library_playlists = lambda: [{"browseId": "PL1", "editable": True}]
        c.library_albums = mock.Mock(side_effect=CatalogError("parse"))
        c.library_artists = lambda: []
        c.history = lambda: [{"kind": "track", "videoId": "a"}]
        lib = c.library()
        self.assertEqual(lib["liked"]["browseId"], "LM")
        self.assertEqual(lib["albums"], [])
        self.assertEqual(len(lib["history"]), 1)
        c.history = mock.Mock(side_effect=CatalogError("x", auth=True))
        with self.assertRaises(CatalogError):
            c.library()

    def test_library_playlists_normalizes(self):
        c = Catalog()
        c.set_auth({"cookie": COOKIE})
        raw = [{"playlistId": "LM", "title": "Liked Music"},
               {"playlistId": "PLmine", "title": "Мой", "count": "12", "owned": True},
               {"playlistId": "PLother", "title": "Чужой", "author": [{"name": "Label"}], "owned": False}]
        with mock.patch.object(Catalog, "_call_auth", return_value=raw):
            items = c.library_playlists()
        self.assertEqual([p["browseId"] for p in items], ["PLmine", "PLother"])
        self.assertEqual([p["editable"] for p in items], [True, False])


class FakeApp:
    def __init__(self):
        self.toasts = []

    def toast(self, t):
        self.toasts.append(t)


class FakeCat:
    ui_language, location = "ru", ""

    def __init__(self):
        self.auth = None
        self.on_auth_failed = None
        self.rated = []
        self.added = []

    def set_auth(self, h):
        self.auth = h

    def account_info(self):
        return {"name": "Иван", "handle": "@ivan", "photo": ""}

    def library(self):
        return {"liked": {"browseId": "LM"}, "playlists": [{"browseId": "PL1", "title": "Мой", "editable": True},
                                                           {"browseId": "PL2", "title": "Чужой", "editable": False}],
                "albums": [], "artists": [], "history": []}

    def rate(self, vid, like):
        self.rated.append((vid, like))

    def add_to_playlist(self, pid, ids):
        self.added.append((pid, ids))


class FakeSettings(dict):
    def get(self, k, d=None):
        return super().get(k, d)


class ControllerTest(unittest.TestCase):
    def setUp(self):
        from app.ui.bridge import account_controller as ac

        self.ac = ac
        self.tmp = tempfile.TemporaryDirectory()
        self.store = acc.AccountStore(Path(self.tmp.name) / "a.bin", use_keyring=False)
        self.cat = FakeCat()
        self.app_ = FakeApp()
        self.settings = FakeSettings(ytSyncLikes=True)
        p1 = mock.patch.object(ac, "run_async", sync_run)
        p2 = mock.patch.object(ac, "Catalog", lambda *a: _ProbeCatalog())
        p1.start()
        p2.start()
        self.addCleanup(p1.stop)
        self.addCleanup(p2.stop)

    def tearDown(self):
        self.tmp.cleanup()

    def make(self):
        c = self.ac.AccountController(self.cat, self.settings, self.app_, store=self.store, launcher=lambda out: None)
        app.processEvents()
        return c

    def test_login_flow_saves_and_signs_in(self):
        c = self.make()
        self.assertFalse(c.signedIn)
        seen = []
        c.signedInChanged.connect(seen.append)
        c.login_result({"ok": True, "cookie": COOKIE, "authuser": "0", "userAgent": "UA"})
        self.assertTrue(c.signedIn)
        self.assertEqual(c.name, "Иван")
        self.assertEqual(seen, [True])
        self.assertEqual(self.cat.auth["cookie"], COOKIE)
        self.assertEqual(self.store.load()["name"], "Иван")
        self.assertEqual([p["browseId"] for p in c.myPlaylists], ["PL1"])
        # перезапуск программы — вход восстанавливается из хранилища
        cat2 = FakeCat()
        self.cat = cat2
        c2 = self.make()
        self.assertTrue(c2.signedIn)
        self.assertEqual(cat2.auth["cookie"], COOKIE)

    def test_cancel_and_webengine_errors(self):
        c = self.make()
        c.login_result({"ok": False, "error": "cancelled"})
        self.assertEqual((c.signedIn, c.error), (False, ""))
        c.login_result({"ok": False, "error": "webengine", "detail": "x"})
        self.assertIn("вручную", c.error)
        self.assertFalse(c.webEngine)

    def test_paste_login(self):
        c = self.make()
        self.assertFalse(c.signInWithText("SID=1"))
        self.assertTrue(c.error)
        self.assertTrue(c.signInWithText("cookie: " + COOKIE))
        self.assertTrue(c.signedIn)

    def test_like_sync_and_add(self):
        c = self.make()
        c.on_like({"videoId": "dQw4w9WgXcQ"}, True)
        self.assertEqual(self.cat.rated, [])                      # не вошли — ничего
        c.login_result({"ok": True, "cookie": COOKIE})
        c.on_like({"videoId": "dQw4w9WgXcQ"}, True)
        c.on_like({"videoId": "rec:12"}, True)                    # запись эфира — не YouTube
        self.settings["ytSyncLikes"] = False
        c.on_like({"videoId": "dQw4w9WgXcQ"}, False)
        self.assertEqual(self.cat.rated, [("dQw4w9WgXcQ", True)])
        c.addToPlaylist("PL1", "Мой", [{"videoId": "dQw4w9WgXcQ"}, {"videoId": "rec:1"}])
        self.assertEqual(self.cat.added, [("PL1", ["dQw4w9WgXcQ"])])
        self.assertTrue(c.isYouTubeTrack({"videoId": "dQw4w9WgXcQ"}))
        self.assertFalse(c.isYouTubeTrack({"videoId": "rec:1"}))

    def test_expired_and_sign_out(self):
        c = self.make()
        c.login_result({"ok": True, "cookie": COOKIE})
        seen = []
        c.signedInChanged.connect(seen.append)
        c._on_auth_failed()
        self.assertFalse(c.signedIn)
        self.assertIn("истёк", c.status)
        self.assertIsNone(self.cat.auth)
        self.assertIsNone(self.store.load())
        self.assertEqual(seen, [False])
        c.login_result({"ok": True, "cookie": COOKIE})
        c.signOut()
        self.assertFalse(c.signedIn)
        self.assertEqual(c.library, {})
        self.assertIsNone(self.store.load())


class _ProbeCatalog:
    def set_auth(self, h):
        if not acc.has_required(h["cookie"]):
            raise AssertionError

    def account_info(self):
        return {"name": "Иван", "handle": "@ivan", "photo": ""}


if __name__ == "__main__":
    unittest.main()
