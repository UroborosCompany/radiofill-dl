"""Этап 5.1: «Услышано на радио», сопоставление с YouTube Music, история, очистка метаданных."""

import os
import sqlite3
import tempfile
import unittest

from app.core.db import SCHEMA_VERSION, Database
from app.radio.metadata import parse_title
from app.youtube import match


def T(title, artist, **kw):
    d = {"kind": "track", "videoId": kw.pop("vid", title[:11]), "title": title, "artist": artist,
         "isVideo": False, "durationSec": 200}
    d.update(kw)
    return d


class StarredDbTest(unittest.TestCase):
    def setUp(self):
        self.dir = tempfile.mkdtemp()
        self.db = Database(os.path.join(self.dir, "t.db"))

    def tearDown(self):
        self.db.close()

    def test_schema_version(self):
        self.assertGreaterEqual(SCHEMA_VERSION, 5)
        v = self.db.conn.execute("PRAGMA user_version").fetchone()[0]
        self.assertEqual(v, SCHEMA_VERSION)

    def test_migration_from_v4(self):
        path = os.path.join(self.dir, "old.db")
        c = sqlite3.connect(path)
        c.execute("CREATE TABLE settings(key TEXT PRIMARY KEY, value TEXT)")
        c.execute("PRAGMA user_version=4")
        c.commit()
        c.close()
        db = Database(path)
        try:
            self.assertEqual(db.list_starred(), [])
            db.star_song("a|b", "A", "B", "A - B", {"uuid": "u", "name": "S"})
            self.assertEqual(len(db.list_starred()), 1)
            self.assertEqual(db.conn.execute("PRAGMA user_version").fetchone()[0], SCHEMA_VERSION)
        finally:
            db.close()

    def test_star_upsert_and_match(self):
        st1 = {"uuid": "u1", "name": "Радио 1", "url": "http://x", "obj": object()}
        i1 = self.db.star_song("кино|группа крови", "Кино", "Группа крови", "Кино - Группа крови", st1)
        i2 = self.db.star_song("кино|группа крови", "Кино", "Группа крови", "raw", {"uuid": "u2", "name": "Радио 2"})
        self.assertEqual(i1, i2)
        rows = self.db.list_starred()
        self.assertEqual(len(rows), 1)
        self.assertEqual(rows[0]["station_name"], "Радио 2")
        self.assertEqual(rows[0]["match_state"] or "", "")
        self.assertEqual(self.db.starred_keys(), {"кино|группа крови"})

        self.db.set_star_match("кино|группа крови", T("Группа крови", "Кино", vid="abc"))
        r = self.db.list_starred()[0]
        self.assertEqual(r["match_state"], "found")
        self.assertEqual(r["match"]["videoId"], "abc")
        self.db.set_star_match("кино|группа крови", None)
        r = self.db.list_starred()[0]
        self.assertEqual(r["match_state"], "none")
        self.assertIsNone(r["match"])

        self.db.unstar_song("кино|группа крови")
        self.assertEqual(self.db.list_starred(), [])
        self.db.star_song("a|b", "A", "B", "", {})
        self.db.clear_starred()
        self.assertEqual(self.db.starred_keys(), set())

    def test_history_query_cyrillic_case(self):
        st = {"uuid": "u", "name": "Наше Радио"}
        self.db.add_song("Кино", "Группа крови", "Кино - Группа крови", st)
        self.db.add_song("Daft Punk", "Get Lucky", "Daft Punk - Get Lucky", {"uuid": "v", "name": "Hit FM"})
        self.assertEqual(len(self.db.recent_songs(50)), 2)
        self.assertEqual([r["title"] for r in self.db.recent_songs(50, query="КИНО")], ["Группа крови"])
        self.assertEqual([r["title"] for r in self.db.recent_songs(50, query="наше")], ["Группа крови"])
        self.assertEqual([r["artist"] for r in self.db.recent_songs(50, query="lucky")], ["Daft Punk"])
        self.assertEqual(self.db.recent_songs(50, query="ничего"), [])


class MatchTest(unittest.TestCase):
    def test_song_key(self):
        self.assertEqual(match.song_key("Кино", "Группа крови"), match.song_key("КИНО", "группа  крови"))
        self.assertNotEqual(match.song_key("A", "B"), match.song_key("A", "C"))

    def test_pick_prefers_original(self):
        cands = [
            T("Get Lucky (Cover)", "Some Band", vid="cover"),
            T("Get Lucky (Live)", "Daft Punk", vid="live"),
            T("Get Lucky", "Daft Punk", vid="orig"),
        ]
        self.assertEqual(match.pick(cands, "Daft Punk", "Get Lucky")["videoId"], "orig")

    def test_pick_remix_when_wanted(self):
        cands = [T("Blue", "Eiffel 65", vid="orig"), T("Blue (Gabry Ponte Remix)", "Eiffel 65", vid="rmx")]
        self.assertEqual(match.pick(cands, "Eiffel 65", "Blue (Gabry Ponte Remix)")["videoId"], "rmx")

    def test_pick_song_over_video(self):
        cands = [T("Du hast", "Rammstein", vid="video", isVideo=True), T("Du hast", "Rammstein", vid="song")]
        self.assertEqual(match.pick(cands, "Rammstein", "Du hast")["videoId"], "song")

    def test_pick_rejects_wrong(self):
        cands = [T("Something Else", "Other Artist"), T("Hello", "Adele")]
        self.assertIsNone(match.pick(cands, "Кино", "Группа крови"))
        self.assertIsNone(match.pick([], "A", "B"))

    def test_score_order(self):
        good = match.score(T("Группа крови", "Кино"), "Кино", "Группа крови")
        bad = match.score(T("Группа крови", "Кто-то"), "Кино", "Группа крови")
        self.assertGreater(good, bad)

    def test_find_with_fake_catalog(self):
        class Cat:
            def __init__(self):
                self.queries = []

            def search(self, q, scope="tracks", limit=10):
                self.queries.append(q)
                return [T("Pedro", "Jaxomy, Agatino Romero, Raffaella Carrà", vid="p")]

        cat = Cat()
        self.assertEqual(match.find(cat, "Jaxomy", "Pedro")["videoId"], "p")
        self.assertTrue(cat.queries)


class MetadataTest(unittest.TestCase):
    def test_junk(self):
        self.assertIsNone(parse_title("[Ad] Купите слона"))
        self.assertIsNone(parse_title("(Advertisement) Buy"))
        self.assertIsNone(parse_title("Ad: shop now"))
        self.assertIsNone(parse_title("Hit FM", "Hit FM"))
        self.assertIsNone(parse_title("Hit FM - Лучшие хиты", "Hit FM"))
        self.assertIsNone(parse_title(" - "))
        self.assertIsNone(parse_title("kaiserpermanente.org | Ein bisschen Verbraucherinformationen"))
        self.assertEqual(parse_title("Will.i.am - Scream & Shout"), ("Will.i.am", "Scream & Shout"))

    def test_tidy(self):
        self.assertEqual(parse_title("Kino - Gruppa krovi [NEW]"), ("Kino", "Gruppa krovi"))
        self.assertEqual(parse_title("Artist - Song (03:45)"), ("Artist", "Song"))
        self.assertEqual(parse_title("Hit FM - Kino - Звезда", "Hit FM"), ("Kino", "Звезда"))
        self.assertEqual(parse_title("Adele - Hello"), ("Adele", "Hello"))
        self.assertEqual(parse_title("Song (Radio Edit)"), ("", "Song (Radio Edit)"))


if __name__ == "__main__":
    unittest.main()
