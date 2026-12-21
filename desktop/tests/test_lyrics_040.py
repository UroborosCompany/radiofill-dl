"""Этап 4: текст песни — разбор LRC и Lyricsfile, оценка слов, пропуски, подбор в LRCLIB, кэш."""

import os
import tempfile
import unittest
from unittest import mock

from app.core.db import Database
from app.lyrics import lrclib as lr
from app.lyrics import model as lm
from app.lyrics.lyricsfile import parse_lyricsfile, parse_yaml
from app.lyrics.service import LyricsService, build_model, queries, raw_from_record, song_key

LYRICSFILE = """version: '1.0'
metadata:
  title: Группа крови
  artist: Кино
  duration_ms: 284000
  instrumental: false
lines:
- text: Тёплое место, но улицы ждут
  start_ms: 45570
  end_ms: 49085
  words:
  - text: 'Тёплое '
    start_ms: 45570
  - text: 'место, '
    start_ms: 46630
  - text: no
    start_ms: 47400
- text: "It's \\"quoted\\""
  start_ms: 70000
  end_ms: 72000
plain: |
  Тёплое место, но улицы ждут

  It's "quoted"
"""


class LrcTest(unittest.TestCase):
    def test_multi_stamps_offset_gaps(self):
        text = "[ar:X]\n[offset:+500]\n[00:05.00][00:40.00]Hello, world\n[00:09.50]\n[00:12.00]Line two\n"
        m = lm.from_lrc(text, 60)
        texts = [(round(l["t"], 2), l["text"], l["gap"]) for l in m["lines"]]
        self.assertIn((4.5, "Hello, world", False), texts)
        self.assertIn((39.5, "Hello, world", False), texts)
        self.assertIn((9.0, lm.GAP_TEXT, True), texts)
        self.assertTrue(m["synced"])
        self.assertFalse(m["wordSync"])

    def test_enhanced_lrc_words(self):
        m = lm.from_lrc("[00:30.00]<00:30.00>Word <00:30.50>by <00:31.00>word<00:32.00>\n")
        ln = [l for l in m["lines"] if not l["gap"]][0]
        self.assertTrue(ln["real"])
        self.assertEqual([w["text"].strip() for w in ln["words"]], ["Word", "by", "word"])
        self.assertAlmostEqual(ln["words"][-1]["end"], 32.0)

    def test_old_style_and_comma_stamps(self):
        p = lm.parse_lrc("[01:02:50]a\n[00:03,25]b\n")
        self.assertEqual([round(t, 2) for t, _, _ in p["lines"]], [3.25, 62.5])

    def test_intro_and_long_break_gaps(self):
        m = lm.from_lrc("[00:20.00]first line here\n[01:00.00]after a long solo\n", 90)
        kinds = [l["gap"] for l in m["lines"]]
        self.assertEqual(kinds, [True, False, True, False])

    def test_line_index(self):
        lines = [{"t": 1.0}, {"t": 5.0}, {"t": 9.0}]
        self.assertEqual(lm.line_index(lines, 0.5), -1)
        self.assertEqual(lm.line_index(lines, 5.0), 1)
        self.assertEqual(lm.line_index(lines, 100), 2)


class WordEstimateTest(unittest.TestCase):
    def test_syllables(self):
        self.assertEqual(lm.syllables("молоко"), 3)
        self.assertEqual(lm.syllables("Straße", "de"), 2)  # в немецком конечное e — слог
        self.assertEqual(lm.syllables("Liebe", "de"), 2)
        self.assertEqual(lm.guess_lang("Ich will dich"), "de")
        self.assertEqual(lm.guess_lang("I love you"), "en")
        self.assertEqual(lm.guess_lang("Группа крови"), "ru")
        self.assertEqual(lm.syllables("time"), 1)
        self.assertEqual(lm.syllables("hello"), 2)
        self.assertGreaterEqual(lm.syllables("ok!"), 1)

    def test_words_are_ordered_and_pause_after_punctuation(self):
        ws, end = lm.estimate_words("Раз, два три", 10.0, 14.0)
        self.assertEqual(len(ws), 3)
        self.assertTrue(all(ws[i]["end"] <= ws[i + 1]["t"] + 1e-6 for i in range(2)))
        self.assertGreater(ws[1]["t"] - ws[0]["end"], 0.01)  # пауза после запятой
        self.assertLessEqual(end, 14.0)

    def test_long_gap_does_not_stretch_line(self):
        ws, end = lm.estimate_words("коротко", 0.0, 30.0)
        self.assertLess(end, 3.0)


class LyricsfileTest(unittest.TestCase):
    def test_parse(self):
        doc = parse_lyricsfile(LYRICSFILE)
        self.assertEqual(len(doc["lines"]), 2)
        self.assertEqual(doc["lines"][0]["words"][2]["text"], "no")  # YAML 1.2: «no» — строка, не False
        self.assertEqual(doc["lines"][1]["text"], "It's \"quoted\"")
        self.assertIn("\n\nIt's", doc["plain"])
        self.assertEqual(parse_yaml(LYRICSFILE)["metadata"]["duration_ms"], 284000)

    def test_model_real_words(self):
        m = build_model({"kind": "lyricsfile", "text": LYRICSFILE}, 284)
        self.assertTrue(m["wordSync"])
        first = [l for l in m["lines"] if not l["gap"]][0]
        self.assertTrue(first["real"])
        self.assertAlmostEqual(first["words"][1]["t"], 46.63)
        self.assertTrue(m["lines"][0]["gap"])  # вступление 45 с


class MatchTest(unittest.TestCase):
    def test_queries_for_video_titles(self):
        q = queries({"title": "Ed Sheeran - Shape of You (Official Music Video)", "artist": "Ed Sheeran VEVO", "isVideo": True})
        self.assertEqual(q[0], ("Shape of You", "Ed Sheeran"))

    def test_clean_track(self):
        self.assertEqual(lr.clean_track("Song (Remastered 2011) [4K]"), "Song")
        self.assertEqual(lr.clean_track("Song - Remastered 2009"), "Song")
        self.assertEqual(lr.clean_track("Song feat. Someone"), "Song")

    def test_best_prefers_duration_and_sync(self):
        cands = [
            {"id": 1, "trackName": "Song", "artistName": "Artist", "duration": 300, "syncedLyrics": "[00:01.00]x"},
            {"id": 2, "trackName": "Song", "artistName": "Artist", "duration": 241, "syncedLyrics": "[00:01.00]x"},
            {"id": 3, "trackName": "Song", "artistName": "Artist", "duration": 240, "plainLyrics": "x"},
            {"id": 4, "trackName": "Other", "artistName": "Else", "duration": 240, "syncedLyrics": "[00:01.00]x"},
        ]
        self.assertEqual(lr.best(cands, "Song", "Artist", 240)["id"], 2)
        self.assertIsNone(lr.best(cands[3:], "Song", "Artist", 240))

    def test_raw_from_record(self):
        self.assertEqual(raw_from_record({"instrumental": True})["kind"], "instrumental")
        self.assertEqual(raw_from_record({"hasWordSync": True, "lyricsfile": "x", "syncedLyrics": "y"})["kind"], "lyricsfile")
        self.assertEqual(raw_from_record({"syncedLyrics": "[00:01.00]a"})["kind"], "lrc")
        self.assertIsNone(raw_from_record({}))


class _Resp:
    def __init__(self, status, data=None, ctype="application/json", headers=None, text=""):
        self.status_code = status
        self._data = data
        self.headers = {"Content-Type": ctype, **(headers or {})}
        self.text = text

    def json(self):
        if self._data is None:
            raise ValueError("no json")
        return self._data


class ClientTest(unittest.TestCase):
    def _client(self, responses):
        c = lr.LrclibClient()
        c.session = mock.Mock()
        c.session.get.side_effect = responses
        return c

    def test_404_is_none(self):
        with mock.patch.object(lr, "MIN_INTERVAL", 0):
            self.assertIsNone(self._client([_Resp(404, {"code": 404})]).get("a", "b", duration=100))

    def test_plain_text_400(self):
        with mock.patch.object(lr, "MIN_INTERVAL", 0):
            with self.assertRaises(lr.LrclibError):
                self._client([_Resp(400, None, "text/plain", text="Failed to deserialize")]).get("a", "b")

    def test_non_json_200(self):
        with mock.patch.object(lr, "MIN_INTERVAL", 0):
            with self.assertRaises(lr.LrclibError):
                self._client([_Resp(200, None, "text/html")]).search(q="x")

    def test_429_retry_after(self):
        with mock.patch.object(lr, "MIN_INTERVAL", 0), mock.patch.object(lr.time, "sleep") as sl, \
                mock.patch.object(lr.random, "uniform", return_value=0.1):
            c = self._client([_Resp(429, {}, headers={"Retry-After": "1"}), _Resp(200, [{"id": 5}])])
            self.assertEqual(c.search(q="x"), [{"id": 5}])
            self.assertTrue(any(call.args[0] >= 1.0 for call in sl.call_args_list))

    def test_user_agent(self):
        c = lr.LrclibClient()
        self.assertIn("RadioFillDL", c.session.headers["User-Agent"])


class ServiceTest(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.mkdtemp()
        self.db = Database(os.path.join(self.tmp, "t.db"))
        self.client = mock.Mock()
        self.svc = LyricsService(self.db, None, self.client)

    def tearDown(self):
        self.db.close()

    def test_lookup_get_then_cache(self):
        self.client.get.return_value = {"id": 7, "trackName": "S", "artistName": "A", "duration": 200,
                                        "syncedLyrics": "[00:01.00]hi"}
        req = {"videoId": "abc", "title": "S", "artist": "A", "duration": 200}
        res = self.svc.lookup(req)
        self.assertEqual((res["status"], res["source"], res["raw"]["kind"]), ("ready", "lrclib", "lrc"))
        self.client.get.reset_mock()
        self.assertEqual(self.svc.lookup(req)["status"], "ready")
        self.client.get.assert_not_called()

    def test_lookup_falls_back_to_search(self):
        self.client.get.return_value = None
        self.client.search.return_value = [{"id": 9, "trackName": "Song", "artistName": "Band", "duration": 181,
                                            "syncedLyrics": "[00:01.00]x"}]
        res = self.svc.lookup({"title": "Song", "artist": "Band", "duration": 180})
        self.assertEqual(res["raw"]["id"], 9)

    def test_not_found_is_cached(self):
        self.client.get.return_value = None
        self.client.search.return_value = []
        req = {"title": "zz", "artist": "qq"}
        self.assertEqual(self.svc.lookup(req)["status"], "notfound")
        self.client.get.reset_mock()
        self.assertEqual(self.svc.lookup(req)["status"], "notfound")
        self.client.get.assert_not_called()
        self.assertEqual(self.db.get_lyrics(song_key(req))["source"], "none")

    def test_network_error_not_cached(self):
        self.client.get.side_effect = lr.LrclibError("Нет связи")
        res = self.svc.lookup({"title": "x", "artist": "y"})
        self.assertEqual(res["status"], "error")
        self.assertIsNone(self.db.get_lyrics(song_key({"title": "x", "artist": "y"})))

    def test_offsets_survive_cache_clear(self):
        key = "yt:abc"
        self.db.set_lyrics(key, "lrclib", {"kind": "lrc", "text": "[00:01.00]x"})
        self.svc.set_offset(key, 1.5)
        self.db.clear_lyrics_cache()
        self.assertEqual(self.svc.offset(key), 1.5)
        self.assertIsNone(self.db.get_lyrics(key)["data"])

    def test_load_file_cp1251(self):
        path = os.path.join(self.tmp, "song.lrc")
        with open(path, "wb") as f:
            f.write("[00:01.00]Привет\n[00:03.00]мир\n".encode("cp1251"))
        raw = self.svc.load_file("s:a|b", path)
        m = build_model(raw)
        self.assertEqual([l["text"] for l in m["lines"]], ["Привет", "мир"])
        self.assertEqual(self.db.get_lyrics("s:a|b")["source"], "file")

    def test_song_key(self):
        self.assertEqual(song_key({"videoId": "x1"}), "yt:x1")
        self.assertEqual(song_key({"artist": "Кино", "title": "Группа крови (Live)"}), "s:кино|группа крови")


if __name__ == "__main__":
    unittest.main()
