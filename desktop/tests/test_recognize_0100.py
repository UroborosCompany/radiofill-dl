"""Этап 7.2 (v0.10.0): «Что это за песня?» — отпечаток Shazam, разбор ответа, логика контроллера."""

import base64
import binascii
import struct
import sys
import unittest
from unittest import mock

from PySide6.QtCore import QCoreApplication, QObject, Signal

from app.core.player import clip_window
from app.recognize import shazam
from app.ui.bridge import recognize_controller as rc

try:
    import numpy as np
    HAVE_NP = True
except ImportError:  # pragma: no cover
    HAVE_NP = False

app = QCoreApplication.instance() or QCoreApplication(sys.argv)


def decode_sig(data: bytes):
    """Обратный разбор сообщения — для проверки формата."""
    magic1, crc, size, magic2 = struct.unpack_from("<IIII", data, 0)
    sr_id = struct.unpack_from("<I", data, 28)[0] >> 27
    nsamples = struct.unpack_from("<I", data, 40)[0]
    fixed = struct.unpack_from("<I", data, 44)[0]
    assert binascii.crc32(data[8:]) & 0xFFFFFFFF == crc
    tag, size2 = struct.unpack_from("<II", data, 48)
    assert tag == 0x40000000 and size2 == size == len(data) - 48
    pos, bands = 56, {}
    while pos < len(data):
        btag, blen = struct.unpack_from("<II", data, pos)
        pos += 8
        chunk = data[pos:pos + blen]
        pos += blen + (-blen % 4)
        peaks, i, fft = [], 0, 0
        while i < len(chunk):
            if chunk[i] == 0xFF:
                fft = struct.unpack_from("<I", chunk, i + 1)[0]
                i += 5
            fft += chunk[i]
            mag, fbin = struct.unpack_from("<HH", chunk, i + 1)
            peaks.append((fft, mag, fbin))
            i += 5
        bands[btag - 0x60030040] = peaks
    return {"magic": (magic1, magic2), "sr_id": sr_id, "nsamples": nsamples, "fixed": fixed, "bands": bands}


class SignatureFormatTest(unittest.TestCase):
    def test_header_and_roundtrip(self):
        peaks = {0: [(10, 6000, 3000), (12, 6100, 3100), (400, 5000, 3200)],   # 400−12 ≥ 255 → escape
                 2: [(50, 7000, 20000)]}
        sig = shazam.Signature(number_samples=16000 * 12, peaks=peaks)
        data = sig.encode()
        d = decode_sig(data)
        self.assertEqual(d["magic"], (0xCAFE2580, 0x94119C00))
        self.assertEqual(d["sr_id"], 3)                          # 16 кГц
        self.assertEqual(d["nsamples"], int(16000 * 12 + 16000 * 0.24))
        self.assertEqual(d["fixed"], (15 << 19) + 0x40000)
        self.assertEqual(d["bands"], peaks)

    def test_uri(self):
        sig = shazam.Signature(number_samples=1280, peaks={1: [(0, 6000, 5000)]})
        uri = sig.uri()
        self.assertTrue(uri.startswith("data:audio/vnd.shazam.sig;base64,"))
        self.assertEqual(base64.b64decode(uri.split(",", 1)[1]), sig.encode())

    def test_empty(self):
        self.assertEqual(len(shazam.Signature(number_samples=0).encode()), 56)


@unittest.skipUnless(HAVE_NP, "нет numpy")
class SignatureAlgoTest(unittest.TestCase):
    def tone_sig(self, freqs, seconds=6.0):
        t = np.arange(int(seconds * 16000)) / 16000
        x = sum(np.sin(2 * np.pi * f * t) * (0.5 + 0.5 * (np.sin(2 * np.pi * 0.7 * t + i) > 0))
                for i, f in enumerate(freqs)) * 0.2
        return shazam.signature(x)

    def test_peaks_land_in_right_bands(self):
        sig = self.tone_sig([440.0, 1000.0, 2500.0])
        self.assertEqual(set(sig.peaks), {0, 1, 2})
        for band, target in ((0, 440.0), (1, 1000.0), (2, 2500.0)):
            hz = [p[2] * 16000 / 2 / 1024 / 64 for p in sig.peaks[band]]
            self.assertLess(abs(np.median(hz) - target), 15, (band, np.median(hz)))
        for band, peaks in sig.peaks.items():
            passes = [p[0] for p in peaks]
            self.assertEqual(passes, sorted(passes))             # формат требует неубывающих номеров

    def test_silence_no_peaks(self):
        sig = shazam.signature(np.zeros(16000 * 5))
        self.assertEqual(sig.peak_count(), 0)
        self.assertIsNone(shazam.recognize(np.zeros(16000 * 5), session=mock.Mock()))

    def test_length_capped(self):
        sig = shazam.signature(np.zeros(16000 * 30))
        self.assertAlmostEqual(sig.seconds, shazam.MAX_SECONDS, delta=0.01)


RESPONSE = {
    "matches": [{"id": "1", "offset": 47.25, "timeskew": 0.0, "frequencyskew": 0.0}],
    "track": {
        "key": "357027", "title": "Never Gonna Give You Up", "subtitle": "Rick Astley",
        "images": {"coverart": "https://x/cover.jpg", "coverarthq": "https://x/cover_hq.jpg"},
        "url": "https://www.shazam.com/track/357027/never-gonna-give-you-up", "isrc": "GBARL9300135",
        "sections": [{"type": "SONG", "metadata": [{"title": "Album", "text": "Whenever You Need Somebody"},
                                                   {"title": "Label", "text": "RCA"},
                                                   {"title": "Released", "text": "1987"}]},
                     {"type": "LYRICS", "text": ["..."]}],
    },
}


class ResponseTest(unittest.TestCase):
    def test_parse(self):
        m = shazam.parse_response(RESPONSE)
        self.assertEqual((m.artist, m.title, m.album, m.year, m.label), (
            "Rick Astley", "Never Gonna Give You Up", "Whenever You Need Somebody", "1987", "RCA"))
        self.assertEqual(m.cover, "https://x/cover_hq.jpg")
        self.assertEqual(m.offset, 47.25)
        self.assertIn("shazam.com", m.url)

    def test_no_match(self):
        self.assertIsNone(shazam.parse_response({"matches": [], "retryms": 3000}))
        self.assertIsNone(shazam.parse_response({}))

    @unittest.skipUnless(HAVE_NP, "нет numpy")
    def test_request_body_and_errors(self):
        rng = np.random.default_rng(1)
        x = np.zeros(16000 * 8)
        n = 4000                                    # «ноты» по 0,25 с на случайных частотах
        for i in range(0, len(x) - n, n):
            tt = np.arange(n) / 16000
            for f in rng.uniform(300, 3000, 3):
                x[i:i + n] += 0.1 * np.sin(2 * np.pi * f * tt) * np.hanning(n)
        sess = mock.Mock()
        sess.post.return_value = mock.Mock(status_code=200, json=lambda: RESPONSE)
        m = shazam.recognize(x, session=sess)
        self.assertEqual(m.title, "Never Gonna Give You Up")
        url = sess.post.call_args[0][0]
        body = sess.post.call_args[1]["json"]
        self.assertIn("amp.shazam.com/discovery/v5/", url)
        self.assertTrue(body["signature"]["uri"].startswith(shazam.DATA_URI_PREFIX))
        self.assertEqual(body["signature"]["samplems"], 8000)
        sess.post.return_value = mock.Mock(status_code=429)
        with self.assertRaises(shazam.RecognizeError):
            shazam.recognize(x, session=sess)
        sess.post.side_effect = OSError("нет сети")
        with self.assertRaises(shazam.RecognizeError):
            shazam.recognize(x, session=sess)


class ClipWindowTest(unittest.TestCase):
    def test_before_and_after(self):
        w = clip_window(30.0, [{"start": 0.0, "end": 45.0}])
        self.assertEqual((w["start"], w["end"], w["short"]), (22.0, 34.0, False))

    def test_just_started_uses_future_buffer(self):
        w = clip_window(2.0, [{"start": 0.0, "end": 16.0}])
        self.assertEqual((w["start"], w["end"]), (0.0, 12.0))

    def test_little_cache_is_short(self):
        self.assertTrue(clip_window(1.0, [{"start": 0.0, "end": 4.0}])["short"])

    def test_outside_cache(self):
        self.assertIsNone(clip_window(100.0, [{"start": 0.0, "end": 20.0}]))
        self.assertIsNone(clip_window(5.0, []))


class LooseSameTest(unittest.TestCase):
    def test_variants(self):
        self.assertTrue(rc._loose_same("Rick Astley", "Never Gonna Give You Up",
                                       "Rick Astley", "Never Gonna Give You Up (2022 Remaster)"))
        self.assertTrue(rc._loose_same("Axwell & Ingrosso", "More Than You Know",
                                       "Axwell Λ Ingrosso, Axwell & Sebastian Ingrosso", "More Than You Know"))
        self.assertFalse(rc._loose_same("Rick Astley", "Together Forever", "Rick Astley", "Never Gonna Give You Up"))
        self.assertFalse(rc._loose_same("ABBA", "SOS", "Muse", "Supermassive Black Hole"))


class _Player(QObject):
    stationChanged = Signal()
    modeChanged = Signal()

    def __init__(self, artist="", title=""):
        super().__init__()
        self.hasStation, self.isTrack = True, False
        self.station = {"uuid": "s1", "name": "Тест", "url": "http://x"}
        self.songArtist, self.songTitle = artist, title
        self.hasSong = bool(title)
        self.applied = None

    def apply_recognized(self, artist, title, pos):
        self.applied = (artist, title, pos)


class _Lyrics:
    def __init__(self):
        self.synced = None

    def sync_position(self, pos):
        self.synced = pos


class _App:
    def toast(self, text):
        pass


class ControllerTest(unittest.TestCase):
    def make(self, artist="", title=""):
        p, ly = _Player(artist, title), _Lyrics()
        c = rc.RecognizeController(p, ly, {"country": "DE"}, _App())
        return c, p, ly

    def test_station_without_title_gets_song(self):
        c, p, ly = self.make()
        c._found({"artist": "Rick Astley", "title": "Never Gonna Give You Up", "songPosAt": (50.0, 0.0)})
        self.assertEqual(c.property("state"), "found")
        self.assertEqual(p.applied[:2], ("Rick Astley", "Never Gonna Give You Up"))
        self.assertGreater(p.applied[2], 50.0)          # + время с момента снятия звука
        self.assertIsNone(ly.synced)
        self.assertFalse(c.property("result")["sameAsMeta"])

    def test_same_song_only_syncs_lyrics(self):
        c, p, ly = self.make("Rick Astley", "Never Gonna Give You Up")
        import time
        c._found({"artist": "Rick Astley", "title": "Never Gonna Give You Up (2022 Remaster)",
                  "songPosAt": (40.0, time.time())})
        self.assertIsNone(p.applied)
        self.assertAlmostEqual(ly.synced, 40.0, delta=0.5)
        self.assertTrue(c.property("result")["sameAsMeta"])

    def test_wrong_metadata_replaced(self):
        c, p, ly = self.make("Станция", "Утреннее шоу")
        c._found({"artist": "ABBA", "title": "SOS"})
        self.assertEqual(p.applied, ("ABBA", "SOS", None))   # звук не из кэша — позиция неизвестна

    def test_youtube_not_supported_and_station_change_cancels(self):
        c, p, _ = self.make()
        p.isTrack = True
        c.start()
        self.assertEqual(c.property("state"), "idle")
        p.isTrack = False
        c._set("found", "", {"title": "x"})
        p.station = {"uuid": "s2"}
        c._station_uuid = "s1"
        p.stationChanged.emit()
        self.assertEqual(c.property("state"), "idle")

    def test_missing_components(self):
        c, p, _ = self.make()
        with mock.patch.object(rc.vocals_deps, "missing", return_value=["numpy"]):
            c.start()
        self.assertEqual(c.property("state"), "missing")


if __name__ == "__main__":
    unittest.main()
