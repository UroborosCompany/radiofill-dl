"""0.12.0: английский язык интерфейса — словарь полный, подстановки совпадают, множественное число."""
import json
import os
import re
import sys
import unittest
from pathlib import Path

os.environ.setdefault("QT_QPA_PLATFORM", "offscreen")
ROOT = Path(__file__).resolve().parent.parent
sys.path.insert(0, str(ROOT / "scripts"))

from app import i18n  # noqa: E402
import i18n_keys  # noqa: E402

PH = re.compile(r"\{[^{}]*\}|%\d|%[a-zA-Z]|<b>|</b>|<br>")


class TestDictionary(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.keys = i18n_keys.all_keys()
        cls.en = json.loads(i18n.dict_path().read_text(encoding="utf-8"))

    def test_every_string_translated(self):
        missing = [k for k in self.keys if not self.en.get(k)]
        self.assertEqual(missing, [], "нет перевода: " + "; ".join(m[:50] for m in missing[:10]))

    def test_placeholders_and_lines_match(self):
        for k, where in self.keys.items():
            v = self.en.get(k, "")
            if "|" in k:
                self.assertEqual(len(v.split("|")), 2, k)
                continue
            self.assertEqual(sorted(PH.findall(k)), sorted(PH.findall(v)), f"{where}: {k[:60]}")
            self.assertEqual(k.count("\n"), v.count("\n"), f"{where}: {k[:60]}")

    def test_no_cyrillic_in_english(self):
        bad = [v for k, v in self.en.items() if not k.startswith("@") and re.search(r"[А-Яа-яЁё]", v)]
        self.assertEqual(bad, [])

    def test_format_strings_still_format(self):
        sample = {"n": 3, "name": "X", "title": "T", "exc": "E", "err": "E", "v1": "a", "v3": "b", "v5": "c"}
        for k in self.keys:
            if "{" in k and "|" not in k:
                names = re.findall(r"\{(\w+)", k)
                kw = {n: 1.5 for n in names}
                kw.update({n: sample[n] for n in names if n in sample and ":" not in k})
                try:
                    k.format(**kw)
                except (ValueError, KeyError, IndexError):
                    continue           # не format-строка (например, шаблон имени файла)
                self.en[k].format(**kw)


class TestRuntime(unittest.TestCase):
    def tearDown(self):
        i18n.set_language("ru")

    def test_ru_is_identity(self):
        i18n.set_language("ru")
        self.assertEqual(i18n.tr("Пауза"), "Пауза")
        self.assertEqual(i18n.plural(5, ("трек", "трека", "треков")), "5 треков")
        self.assertEqual(i18n.plural(22, ("трек", "трека", "треков")), "22 трека")

    def test_en(self):
        i18n.set_language("en")
        self.assertEqual(i18n.tr("Пауза"), "Pause")
        self.assertEqual(i18n.tr("Нет такой строки"), "Нет такой строки")
        self.assertEqual(i18n.plural(1, ("трек", "трека", "треков")), "1 track")
        self.assertEqual(i18n.plural(21, ("трек", "трека", "треков")), "21 tracks")
        self.assertEqual(i18n.plural(3, ("песня", "песни", "песен")), "3 songs")   # формы по отдельности

    def test_system_language_mapping(self):
        self.assertEqual(i18n.resolve("en"), "en")
        self.assertEqual(i18n.resolve("ru"), "ru")
        self.assertIn(i18n.resolve("system"), i18n.LANGS)

    def test_qt_translator(self):
        from PySide6.QtCore import QCoreApplication
        from PySide6.QtWidgets import QApplication

        app = QApplication.instance() or QApplication([])
        i18n.set_language("en")
        old, i18n._translator = i18n._translator, None
        try:
            i18n.install(app)
            self.assertEqual(QCoreApplication.translate("Main", "Настройки"), "Settings")
            self.assertEqual(QCoreApplication.translate("Main", "Нет такой"), "Нет такой")
        finally:
            if i18n._translator is not None:
                app.removeTranslator(i18n._translator)
            i18n._translator = old


if __name__ == "__main__":
    unittest.main()
