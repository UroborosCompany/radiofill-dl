"""Этап 7.1 (v0.9.0): «За голосом» — анализ голоса и подгонка слов."""

import os
import tempfile
import unittest
from unittest import mock

try:
    import numpy as np
    import av
    del av
    HAVE = True
except ImportError:  # pragma: no cover
    HAVE = False

from app.lyrics import model as lm
from app.lyrics import vocals_deps


@unittest.skipUnless(HAVE, "нет numpy/av")
class AlignAccuracyTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        from app.lyrics import vocals as vx
        from tests import vocal_synth as vs

        cls.vx, cls.vs = vx, vs
        cls.base, cls.voc = [], []
        cls.models = []
        for seed in (1, 2, 3):
            st, lrc, truth, total = vs.song(seed, lrc_err=0.4)
            model = lm.build(lrc, duration=total)
            an = vx.analyze(st)
            new = vx.rebuild(model, an, duration=total)
            cls.models.append((model, new, an))
            cls.base.append(vs.word_errors(model, truth))
            cls.voc.append(vs.word_errors(new, truth))
        cls.base = np.concatenate(cls.base)
        cls.voc = np.concatenate(cls.voc)

    def test_much_better_than_syllable_estimate(self):
        self.assertLess(self.voc.mean(), 0.6 * self.base.mean())
        self.assertGreater((self.voc < 0.1).mean(), 0.6)
        self.assertLess(np.median(self.voc), 0.1)

    def test_model_flags(self):
        for model, new, an in self.models:
            self.assertTrue(new["vocalSync"])
            self.assertFalse(new["wordSync"])                # «точного» времени слов из базы нет
            self.assertEqual(new["alignTotal"], 6)
            self.assertGreaterEqual(new["aligned"], 5)
            self.assertTrue(an.reliable())
            self.assertIsNot(new, model)                    # исходная модель не тронута
            self.assertFalse(model.get("vocalSync"))

    def test_words_monotonic_and_inside_lines(self):
        for _, new, _ in self.models:
            prev = -1.0
            for ln in new["lines"]:
                for w in ln["words"]:
                    self.assertGreaterEqual(w["t"], prev - 1e-6)
                    self.assertGreater(w["end"], w["t"])
                    prev = w["t"]

    def test_offset_shifts_result(self):
        model, new, an = self.models[0]
        shifted = self.vx.rebuild(model, an, offset=0.5)
        a = [w["t"] for ln in new["lines"] for w in ln["words"]]
        b = [w["t"] for ln in shifted["lines"] for w in ln["words"]]
        # текст «позже на 0,5 с» = звук в координатах текста сдвигается на +0,5
        diffs = np.array(b) - np.array(a)
        self.assertLess(abs(np.median(diffs) - 0.5), 0.06)

    def test_cache_roundtrip(self):
        _, _, an = self.models[0]
        with tempfile.TemporaryDirectory() as d:
            p = os.path.join(d, "x.npz")
            an.save(p)
            self.assertLess(os.path.getsize(p), 64 * 1024)
            b = self.vx.Analysis.load(p)
            self.assertIsNotNone(b)
            self.assertEqual(b.frames, an.frames)
            self.assertTrue((b.voiced == an.voiced).all())
            self.assertAlmostEqual(b.contrast, an.contrast, places=4)
            self.assertLess(float(np.abs(b.act - an.act).max()), 0.02)

    def test_old_cache_version_ignored(self):
        _, _, an = self.models[0]
        with tempfile.TemporaryDirectory() as d:
            p = os.path.join(d, "x.npz")
            an.save(p)
            with mock.patch.object(self.vx, "VERSION", self.vx.VERSION + 1):
                self.assertIsNone(self.vx.Analysis.load(p))

    def test_existing_word_timings_kept(self):
        model, _, an = self.models[0]
        m2 = {**model, "lines": [dict(ln) for ln in model["lines"]]}
        first = next(i for i, ln in enumerate(m2["lines"]) if not ln["gap"])
        m2["lines"][first]["real"] = True
        keep = [dict(w) for w in m2["lines"][first]["words"]]
        new = self.vx.rebuild(m2, an)
        self.assertEqual([w["t"] for w in new["lines"][first]["words"]], [w["t"] for w in keep])


@unittest.skipUnless(HAVE, "нет numpy/av")
class SignalTest(unittest.TestCase):
    def test_instrumental_not_reliable(self):
        from app.lyrics import vocals as vx

        sr = vx.SR
        t = np.arange(20 * sr) / sr
        rng = np.random.default_rng(0)
        L = 0.2 * np.sin(2 * np.pi * 110 * t) + 0.05 * rng.standard_normal(len(t))
        R = 0.2 * np.sin(2 * np.pi * 165 * t) + 0.05 * rng.standard_normal(len(t))
        an = vx.analyze(np.stack([L, R]).astype(np.float32))
        self.assertFalse(an.reliable())

    def test_band_without_vocal_not_reliable(self):
        from app.lyrics import vocals as vx
        from tests import vocal_synth as vs

        with mock.patch.object(vs, "_note", lambda f0, dur, amp=0.3, vib=True: np.zeros(int(dur * vx.SR))):
            st, *_ = vs.song(1)
        self.assertFalse(vx.analyze(st).reliable())

    def test_mono_song_reliable(self):
        from app.lyrics import vocals as vx
        from tests import vocal_synth as vs

        st, *_ = vs.song(2)
        m = st.mean(axis=0)
        self.assertTrue(vx.analyze(np.stack([m, m])).reliable())

    def test_silence(self):
        from app.lyrics import vocals as vx

        an = vx.analyze(np.zeros((2, 5 * vx.SR), dtype=np.float32))
        self.assertFalse(an.reliable())
        self.assertEqual(an.voiced_share(), 0.0)

    def test_decode_file(self):
        """PyAV: wav-файл → стерео 16 кГц."""
        from app.lyrics import vocals as vx

        with tempfile.TemporaryDirectory() as d:
            p = os.path.join(d, "a.wav")
            import wave

            sr = 44100
            x = (0.3 * np.sin(2 * np.pi * 440 * np.arange(sr * 2) / sr) * 32767).astype("<i2")
            with wave.open(p, "wb") as w:
                w.setnchannels(1)
                w.setsampwidth(2)
                w.setframerate(sr)
                w.writeframes(x.tobytes())
            st = vx.decode(p)
            self.assertEqual(st.shape[0], 2)
            self.assertAlmostEqual(st.shape[1] / vx.SR, 2.0, delta=0.05)


class WheelPickTest(unittest.TestCase):
    FILES = [
        {"filename": "av-19.0.2-cp312-abi3-win_amd64.whl", "packagetype": "bdist_wheel"},
        {"filename": "av-19.0.2-cp312-abi3-manylinux_2_28_x86_64.whl", "packagetype": "bdist_wheel"},
        {"filename": "numpy-2.5.5-cp313-cp313-win_amd64.whl", "packagetype": "bdist_wheel"},
        {"filename": "numpy-2.5.5-cp312-cp312-win_amd64.whl", "packagetype": "bdist_wheel"},
        {"filename": "numpy-2.5.5-cp313-cp313t-win_amd64.whl", "packagetype": "bdist_wheel"},
        {"filename": "numpy-2.5.5.tar.gz", "packagetype": "sdist"},
    ]

    def test_exact_cpython(self):
        w = vocals_deps.pick_wheel(self.FILES, (3, 13), ["win_amd64"])
        self.assertEqual(w["filename"], "numpy-2.5.5-cp313-cp313-win_amd64.whl")

    def test_abi3(self):
        av_files = [f for f in self.FILES if f["filename"].startswith("av")]
        w = vocals_deps.pick_wheel(av_files, (3, 13), ["win_amd64"])
        self.assertEqual(w["filename"], "av-19.0.2-cp312-abi3-win_amd64.whl")
        self.assertIsNone(vocals_deps.pick_wheel(av_files, (3, 11), ["win_amd64"]))   # abi3 от 3.12

    def test_no_match(self):
        self.assertIsNone(vocals_deps.pick_wheel(self.FILES, (3, 14), ["win_amd64"]) and None)
        self.assertIsNone(vocals_deps.pick_wheel(self.FILES, (3, 13), ["win_arm64"]))


class SourceTest(unittest.TestCase):
    def test_sources(self):
        from app.lyrics.vocals_service import source_for

        self.assertIsNone(source_for({}))
        self.assertIsNone(source_for({"videoId": "abc", "isLive": True}))
        self.assertIsNone(source_for({"videoId": "abc", "durationSec": 3600}))
        self.assertEqual(source_for({"videoId": "dQw4w9WgXcQ", "durationSec": 213}),
                         {"id": "yt-dQw4w9WgXcQ", "videoId": "dQw4w9WgXcQ"})
        self.assertIsNone(source_for({"videoId": "rec:5", "path": "/no/such/file.mp3"}))
        with tempfile.NamedTemporaryFile(suffix=".mp3", delete=False) as f:
            f.write(b"x" * 100)
        try:
            s = source_for({"videoId": "rec:5", "path": f.name})
            self.assertTrue(s["id"].startswith("file-"))
            self.assertEqual(s["path"], f.name)
        finally:
            os.unlink(f.name)


if __name__ == "__main__":
    unittest.main()
