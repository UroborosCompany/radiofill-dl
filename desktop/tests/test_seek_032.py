"""v0.3.2: перемотка в сетях без HTTP Range."""

import unittest

from app.core.player import AudioEngine, _fmt_time


class SeekHelpersTest(unittest.TestCase):
    def test_fmt_time(self):
        self.assertEqual(_fmt_time(0), "0:00")
        self.assertEqual(_fmt_time(179.6), "2:59")
        self.assertEqual(_fmt_time(3725), "1:02:05")

    def test_track_options_enable_seeking_without_range(self):
        o = AudioEngine.TRACK_FILE_OPTS
        self.assertEqual(o["force_seekable"], "yes")
        self.assertTrue(o["demuxer_max_back_bytes"].endswith("MiB"))
        self.assertGreaterEqual(int(o["demuxer_max_bytes"][:-3]), 64)


if __name__ == "__main__":
    unittest.main()
