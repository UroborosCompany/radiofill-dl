"""Эквалайзер, звуковые фильтры, пресеты и модель списка:  python -m unittest discover tests"""

import json
import os
import random
import sqlite3
import sys
import tempfile
import unittest
from dataclasses import replace
from pathlib import Path

from app.core import eq
from app.core.db import SCHEMA_VERSION, Database


class SnapTest(unittest.TestCase):
    def test_snap(self):
        self.assertEqual(eq.snap(3.26), 3.5)
        self.assertEqual(eq.snap(3.2), 3.0)
        self.assertEqual(eq.snap(-30), -12.0)
        self.assertEqual(eq.snap(99), 12.0)
        self.assertEqual(eq.snap("abc"), 0.0)
        self.assertEqual(eq.snap(float("nan")), 0.0)
        self.assertEqual(str(eq.snap(-0.1)), "0.0")  # без «-0.0»

    def test_clean_gains(self):
        self.assertEqual(eq.clean_gains([1, 2]), [1.0, 2.0] + [0.0] * 8)
        self.assertEqual(len(eq.clean_gains(list(range(20)))), 10)


class PresetsTest(unittest.TestCase):
    def test_builtin(self):
        self.assertEqual(len(eq.BUILTIN_PRESETS), 17)  # как в ТЗ
        for pid, (name, gains) in eq.BUILTIN_PRESETS.items():
            self.assertEqual(len(gains), 10, pid)
            self.assertTrue(all(-12 <= g <= 12 for g in gains), pid)
        self.assertEqual(eq.BUILTIN_PRESETS["Flat"][1], [0] * 10)

    def test_export_import_roundtrip(self):
        src = [{"name": "Мой бас", "gains": [6, 5, 4, 0, 0, 0, 0, 0, 1, 2], "preamp": -3}]
        text = eq.export_presets(src)
        data = json.loads(text)
        self.assertEqual(data["format"], eq.EXPORT_FORMAT)
        back = eq.import_presets(text)
        self.assertEqual(back[0]["name"], "Мой бас")
        self.assertEqual(back[0]["gains"][0], 6.0)
        self.assertEqual(back[0]["preamp"], -3.0)

    def test_import_variants(self):
        one = {"name": "X", "gains": [1] * 10}
        self.assertEqual(len(eq.import_presets(json.dumps(one))), 1)
        self.assertEqual(len(eq.import_presets(json.dumps([one, one]))), 2)
        with self.assertRaises(ValueError):
            eq.import_presets(json.dumps({"name": "bad", "gains": [1, 2, 3]}))
        with self.assertRaises(ValueError):
            eq.import_presets("42")


class ResponseTest(unittest.TestCase):
    def test_flat_is_zero(self):
        self.assertTrue(all(abs(v) < 1e-9 for v in eq.response_db(eq.FLAT, eq.curve_freqs(32))))

    def test_single_band_peak(self):
        g = [0.0] * 10
        g[5] = 6.0  # 1 кГц
        r = eq.response_db(g, [1000, 125, 16000])
        self.assertAlmostEqual(r[0], 6.0, places=2)
        self.assertLess(abs(r[1]), 0.3)
        self.assertLess(abs(r[2]), 0.3)

    def test_auto_preamp(self):
        self.assertEqual(eq.auto_preamp(eq.FLAT), 0.0)
        self.assertEqual(eq.auto_preamp([-6] * 10), 0.0)  # только срезы — опускать нечего
        g = [0.0] * 10
        g[3] = 6.0
        self.assertEqual(eq.auto_preamp(g), -6.0)
        # соседние полосы складываются — пик выше одиночной полосы
        self.assertLess(eq.auto_preamp([6, 6, 6, 0, 0, 0, 0, 0, 0, 0]), -6.0)


class FilterChainTest(unittest.TestCase):
    def test_af_string(self):
        st = eq.FilterState(gains=tuple([3.5] + [0.0] * 9), auto_preamp=False)
        s = eq.af_string(st)
        self.assertTrue(s.startswith("@rfeq:lavfi=["))
        self.assertIn("equalizer@b0=f=31:t=o:w=1:g=3.5", s)
        self.assertIn("equalizer@b9=f=16000:t=o:w=1:g=0", s)
        self.assertIn("volume@pre=volume=0dB", s)
        self.assertNotIn("stereotools", s)  # без баланса/моно не трогаем моно-потоки
        self.assertNotIn("rfnorm", s)

    def test_stereo_and_norm(self):
        st = eq.FilterState(balance=-0.25, normalizer="dynaudnorm")
        s = eq.af_string(st)
        self.assertTrue(s.startswith("@rfnorm:lavfi=[dynaudnorm"))
        self.assertIn("stereotools@st=mode=lr>lr:balance_out=-0.25:slev=1", s)
        self.assertIn("mode=lr>l+r", eq.af_string(replace(st, mono=True)))

    def test_effective_values(self):
        g = tuple([6.0] + [0.0] * 9)
        st = eq.FilterState(gains=g, preamp=-2, station_offset=1.5, auto_preamp=False)
        self.assertEqual(st.effective_preamp_db(), -0.5)
        self.assertEqual(replace(st, bypass=True).effective_gains(), eq.FLAT)
        self.assertEqual(replace(st, bypass=True).effective_preamp_db(), 1.5)  # поправка станции остаётся
        self.assertEqual(replace(st, eq_enabled=False).effective_preamp_db(), 1.5)
        self.assertLess(replace(st, auto_preamp=True).effective_preamp_db(), -0.5)

    def test_live_commands(self):
        a = eq.FilterState(auto_preamp=False)
        b = eq.with_gain(a, 2, 4)
        cmds = eq.live_commands(a, b, has_stereo=False)
        self.assertEqual(cmds, [("rfeq", "g", "4", "equalizer@b2")])
        # A/B: все ненулевые полосы → 0
        c = replace(b, bypass=True)
        self.assertEqual(eq.live_commands(b, c, False), [("rfeq", "g", "0", "equalizer@b2")])
        # поправка станции → только volume
        d = replace(b, station_offset=-3)
        self.assertEqual(eq.live_commands(b, d, False), [("rfeq", "volume", "-3dB", "volume@pre")])
        # баланс без stereotools в цепочке — нужна перестройка
        self.assertIsNone(eq.live_commands(b, replace(b, balance=0.5), has_stereo=False))
        cmds = eq.live_commands(b, replace(b, balance=0.5), has_stereo=True)
        self.assertEqual(cmds, [("rfeq", "balance_out", "0.5", "stereotools@st")])
        # смена нормализации — тоже перестройка
        self.assertIsNone(eq.live_commands(b, replace(b, normalizer="loudnorm"), True))
        # полный набор команд при (пере)создании цепочки
        full = eq.live_commands(None, b, has_stereo=True)
        self.assertEqual(len(full), 10 + 1 + 3)


class DbPresetsTest(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.path = Path(self.tmp.name) / "t.db"

    def tearDown(self):
        self.tmp.cleanup()

    def test_presets_and_prefs(self):
        db = Database(self.path)
        db.save_eq_preset("A", [1] * 10, -1)
        db.save_eq_preset("B", [2] * 10)
        db.set_station_pref("u1", eq_preset="A", volume_offset=-2)
        self.assertEqual([p["name"] for p in db.list_eq_presets()], ["A", "B"])
        db.rename_eq_preset("A", "A2")
        self.assertEqual(db.get_station_prefs("u1")["eq_preset"], "A2")
        db.delete_eq_preset("A2")
        prefs = db.get_station_prefs("u1")
        self.assertIsNone(prefs["eq_preset"])
        self.assertEqual(prefs["volume_offset"], -2.0)
        db.set_station_pref("u1", volume_offset=0)  # пустая запись удаляется
        self.assertEqual(db.get_station_prefs("u1"), {"volume_offset": 0.0, "eq_preset": None})
        db.close()

    def test_migration_from_v1(self):
        # база версии 1 (этап 1): поправка громкости хранилась в favorites
        con = sqlite3.connect(self.path)
        con.executescript("""
            CREATE TABLE favorites(uuid TEXT PRIMARY KEY, data TEXT NOT NULL, group_id INTEGER, note TEXT DEFAULT '',
                position INTEGER DEFAULT 0, added_at REAL, last_played REAL, volume_offset REAL DEFAULT 0, eq_preset TEXT);
            INSERT INTO favorites(uuid, data, volume_offset) VALUES('s1', '{}', 3.5);
            INSERT INTO favorites(uuid, data) VALUES('s2', '{}');
            PRAGMA user_version=1;
        """)
        con.commit()
        con.close()
        db = Database(self.path)
        self.assertEqual(db.get_station_prefs("s1")["volume_offset"], 3.5)
        self.assertEqual(db.get_station_prefs("s2")["volume_offset"], 0.0)
        self.assertEqual(db.conn.execute("PRAGMA user_version").fetchone()[0], SCHEMA_VERSION)
        db.close()


class QtModelsTest(unittest.TestCase):
    """Точечная синхронизация списка (исправление вылета при нажатии на сердечко) и логика EqController."""

    @classmethod
    def setUpClass(cls):
        os.environ.setdefault("QT_QPA_PLATFORM", "offscreen")
        from PySide6.QtWidgets import QApplication

        cls.app = QApplication.instance() or QApplication(sys.argv[:1])

    def test_sync_items(self):
        from PySide6.QtTest import QAbstractItemModelTester

        from app.ui.bridge.models import DictListModel

        m = DictListModel(["uuid", "name"])
        QAbstractItemModelTester(m, QAbstractItemModelTester.FailureReportingMode.Fatal)
        resets = []
        m.modelReset.connect(lambda: resets.append(1))
        rnd = random.Random(1)
        for _ in range(200):
            new = [{"uuid": u, "name": f"{u}-{rnd.randint(0, 2)}"} for u in rnd.sample(range(12), rnd.randint(0, 8))]
            m.sync_items(new)
            self.assertEqual(m.items(), new)
        self.assertEqual(resets, [])  # ни одного полного сброса — делегаты не пересоздаются

    def test_eq_controller(self):
        from app.ui.bridge.eq_controller import EqController

        class FakeEngine:
            def __init__(self):
                from PySide6.QtCore import QObject, Signal

                class S(QObject):
                    devicesChanged = Signal()
                self._s = S()
                self.devicesChanged = self._s.devicesChanged
                self.state = None

            def set_filters(self, st):
                self.state = st

            def audio_devices(self):
                return [{"name": "wasapi/x", "description": "Наушники"}]

            def set_audio_device(self, name):
                return True

        class FakeApp:
            def toast(self, text):
                pass

        with tempfile.TemporaryDirectory() as d:
            db = Database(Path(d) / "t.db")
            e = FakeEngine()
            c = EqController(e, db, FakeApp())
            c.applyPreset("Rock")
            self.assertEqual(e.state.gains[0], 5.0)
            self.assertFalse(c.property("modified"))
            c.setGain(0, 7.3)
            self.assertEqual(e.state.gains[0], 7.5)
            self.assertTrue(c.property("modified"))
            self.assertEqual(c.savePresetAs("Rock"), "Так называется встроенный пресет")
            self.assertEqual(c.savePresetAs("Мой рок"), "")
            self.assertEqual(c.property("presetId"), "user:Мой рок")
            self.assertEqual(c.savePresetAs("мой РОК"), "Пресет с таким названием уже есть")

            # автопресет станции: включается на станции и возвращает ручные настройки на другой
            c.applyPreset("Jazz")
            c.on_station({"uuid": "news", "name": "News"})
            c.setStationPreset("Vocal")
            self.assertEqual(e.state.gains[0], -4.0)
            c.setStationOffset(-2.2)
            self.assertEqual(e.state.station_offset, -2.0)
            c.on_station({"uuid": "other", "name": "Other"})
            self.assertEqual(c.property("presetId"), "Jazz")
            self.assertEqual(e.state.station_offset, 0.0)
            c.on_station({"uuid": "news", "name": "News"})
            self.assertEqual(c.property("presetId"), "Vocal")
            self.assertEqual(e.state.station_offset, -2.0)

            # переименование своего пресета обновляет ссылки
            self.assertEqual(c.renamePreset("Мой рок", "Рок 2"), "")
            self.assertIn("user:Рок 2", [p["id"] for p in c.property("presets")])
            # экспорт / импорт
            out = Path(d) / "p.json"
            self.assertEqual(c.export_to(str(out)), 1)
            c.deletePreset("Рок 2")
            self.assertEqual(c.import_from(str(out)), 1)
            self.assertIn("Рок 2", [p["name"] for p in db.list_eq_presets()])
            # A/B не меняет сохранённые полосы
            c.setBypass(True)
            self.assertEqual(e.state.effective_gains(), eq.FLAT)
            self.assertNotEqual(list(e.state.gains), eq.FLAT)
            db.close()


if __name__ == "__main__":
    unittest.main()
