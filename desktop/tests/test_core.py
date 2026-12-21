"""Быстрые проверки ядра:  python -m unittest discover tests"""

import tempfile
import unittest
from pathlib import Path

from app.core.db import Database
from app.core.volume import CURVE_LINEAR, CURVE_NATURAL, gain, round_volume, ui_to_mpv
from app.radio.metadata import fix_mojibake, parse_title


class VolumeTest(unittest.TestCase):
    def test_round(self):
        self.assertEqual(round_volume(42.26), 42.5)
        self.assertEqual(round_volume(42.2), 42.0)
        self.assertEqual(round_volume(-3), 0.0)
        self.assertEqual(round_volume(130), 100.0)
        self.assertEqual(round_volume(130, 150), 130.0)

    def test_curves(self):
        self.assertEqual(ui_to_mpv(37, CURVE_NATURAL), 37)
        self.assertAlmostEqual(gain(50, CURVE_LINEAR), 0.5, places=6)
        self.assertAlmostEqual(gain(100, CURVE_NATURAL), 1.0)
        self.assertLess(gain(1, CURVE_NATURAL), gain(1, CURVE_LINEAR))


class MetadataTest(unittest.TestCase):
    def test_basic(self):
        self.assertEqual(parse_title("Dua Lipa - Blow Your Mind (Mwah)"), ("Dua Lipa", "Blow Your Mind (Mwah)"))

    def test_junk(self):
        self.assertIsNone(parse_title("", "Radio X"))
        self.assertIsNone(parse_title("Radio X", "Radio X"))

    def test_mojibake(self):
        broken = "Кино".encode("utf-8").decode("latin-1")
        self.assertEqual(fix_mojibake(broken), "Кино")


class DatabaseTest(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.db = Database(Path(self.tmp.name) / "t.db")

    def tearDown(self):
        self.db.close()
        self.tmp.cleanup()

    def test_settings(self):
        self.db.set_setting("volume", 42.5)
        self.assertEqual(self.db.get_setting("volume"), 42.5)
        self.assertEqual(self.db.get_setting("nope", 7), 7)

    def test_favorites_and_songs(self):
        st = {"uuid": "u1", "name": "Test FM", "url": "http://x/stream", "tags": ["pop"]}
        self.db.add_favorite(st)
        self.assertIn("u1", self.db.favorite_uuids())
        self.assertEqual(self.db.list_favorites()[0]["name"], "Test FM")
        self.assertIsNotNone(self.db.add_song("A", "B", "A - B", st))
        self.assertIsNone(self.db.add_song("A", "B", "A - B", st))  # повтор в течение 10 минут
        self.assertEqual(len(self.db.recent_songs(10)), 1)
        self.db.remove_favorite("u1")
        self.assertNotIn("u1", self.db.favorite_uuids())


if __name__ == "__main__":
    unittest.main()
