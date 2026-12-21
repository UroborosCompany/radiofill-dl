"""v0.3.1: устойчивый поиск YouTube Music и поиск видео YouTube."""

import unittest
from unittest import mock

from app.youtube import catalog as cat
from app.youtube.videosearch import fmt_count, norm_video


class FakeClient:
    def __init__(self, results=None, fail=None):
        self.results = results or {}
        self.fail = fail or {}
        self.calls = []

    def search(self, query, filter=None, limit=20):  # noqa: A002
        self.calls.append(filter)
        err = self.fail.get(filter)
        if err:
            raise err
        return self.results.get(filter, [])


def song(vid, title="T", artist="A"):
    return {"resultType": "song", "videoId": vid, "title": title, "artists": [{"name": artist, "id": "UC1"}],
            "duration": "3:00", "duration_seconds": 180, "thumbnails": [{"url": "https://x/a=w60-h60", "width": 60}]}


class CatalogResilienceTest(unittest.TestCase):
    def make(self, client):
        c = cat.Catalog()
        c._client = lambda localized=False, fresh=False: client  # noqa: SLF001
        c._make_client = lambda localized, location: client  # noqa: SLF001
        return c

    def test_missing_ytmusicapi_is_reported(self):
        c = cat.Catalog()

        def boom(localized=False, fresh=False):
            raise ModuleNotFoundError("No module named 'ytmusicapi'")

        c._client = boom  # noqa: SLF001
        with self.assertRaises(cat.CatalogError) as ctx:
            c.search_all("opening")
        self.assertTrue(ctx.exception.missing)
        self.assertIn("ytmusicapi", str(ctx.exception))

    def test_unfiltered_failure_falls_back_to_songs(self):
        client = FakeClient(results={"songs": [song("aaaaaaaaaaa", "Wind")]}, fail={None: KeyError("contents")})
        res = self.make(client).search_all("opening")
        self.assertEqual([t["title"] for t in res["tracks"]], ["Wind"])
        self.assertEqual(res["top"]["videoId"], "aaaaaaaaaaa")

    def test_both_failing_raises_with_cause(self):
        client = FakeClient(fail={None: KeyError("contents"), "songs": IndexError("x")})
        with self.assertRaises(cat.CatalogError) as ctx:
            self.make(client).search_all("opening")
        self.assertFalse(ctx.exception.missing)
        self.assertIn("KeyError", str(ctx.exception))

    def test_retry_with_fresh_client(self):
        good = FakeClient(results={"songs": [song("bbbbbbbbbbb")]})
        bad = FakeClient(fail={"songs": KeyError("tabs")})
        c = cat.Catalog()
        c._client = lambda localized=False, fresh=False: good if fresh else bad  # noqa: SLF001
        res = c._call(False, "search", "q", filter="songs")  # noqa: SLF001
        self.assertEqual(res[0]["videoId"], "bbbbbbbbbbb")

    def test_network_error_not_retried(self):
        client = FakeClient(fail={"songs": ConnectionError("Max retries exceeded")})
        c = self.make(client)
        with self.assertRaises(cat.CatalogError) as ctx:
            c._call(False, "search", "q", filter="songs")  # noqa: SLF001
        self.assertIn("Нет связи", str(ctx.exception))
        self.assertEqual(len(client.calls), 1)


class VideoNormTest(unittest.TestCase):
    def test_regular_video(self):
        v = norm_video({"_type": "url", "ie_key": "Youtube", "id": "xblHqlj2JDM", "title": "Opening",
                        "url": "https://www.youtube.com/watch?v=xblHqlj2JDM", "duration": 241,
                        "channel": "Ed Sheeran", "view_count": 1234567})
        self.assertEqual(v["duration"], "4:01")
        self.assertEqual(v["durationSec"], 241)
        self.assertTrue(v["isVideo"])
        self.assertFalse(v["isLive"])
        self.assertEqual(v["artist"], "Ed Sheeran")
        self.assertEqual(v["info"], "1,2 млн просмотров")
        self.assertIn("mqdefault", v["thumb"])

    def test_live_and_upcoming(self):
        live = norm_video({"ie_key": "Youtube", "id": "rFZHOHl-L8A", "title": "lofi", "live_status": "is_live",
                           "concurrent_view_count": 8230, "channel": "Lofi Girl"})
        self.assertTrue(live["isLive"])
        self.assertEqual(live["durationSec"], 0)
        self.assertEqual(live["duration"], "LIVE")
        self.assertEqual(live["info"], "8,2 тыс. смотрят")
        self.assertIsNone(norm_video({"ie_key": "Youtube", "id": "rFZHOHl-L8A", "live_status": "is_upcoming"}))

    def test_skip_channels_and_playlists(self):
        self.assertIsNone(norm_video({"ie_key": "YoutubeTab", "id": "UCSJ4gkVC6NrvII8umztf0Ow"}))
        self.assertIsNone(norm_video({"ie_key": "Youtube", "id": "short"}))

    def test_counts(self):
        self.assertEqual(fmt_count(950), "950")
        self.assertEqual(fmt_count(45_600), "46 тыс.")
        self.assertEqual(fmt_count(1_000_000), "1 млн")
        self.assertEqual(fmt_count(2_500_000_000), "2,5 млрд")


class DepsMissingTest(unittest.TestCase):
    def test_missing_lists_modules(self):
        from app.youtube import deps

        real = deps.importlib.util.find_spec
        with mock.patch.object(deps.importlib.util, "find_spec",
                               side_effect=lambda m: None if m == "ytmusicapi" else real(m)), \
                mock.patch.object(deps, "find_deno", return_value="deno"):
            self.assertIn("ytmusicapi", deps.missing())


if __name__ == "__main__":
    unittest.main()
