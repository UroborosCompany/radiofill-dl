"""v0.3.3: ytmusicapi переключает локаль процесса (на Windows — на русскую), libmpv ломается на дробных числах."""

import locale
import sys
import types
import unittest
from unittest import mock

from app.utils.c_locale import ensure_c_numeric, preserve_locale

def _find_ru():
    saved = locale.setlocale(locale.LC_ALL)
    try:
        for name in ("ru_RU.UTF-8", "ru_RU.utf8", "Russian_Russia.1251", "ru"):
            try:
                locale.setlocale(locale.LC_NUMERIC, name)
                if locale.localeconv()["decimal_point"] == ",":
                    return name
            except locale.Error:
                continue
        return None
    finally:
        locale.setlocale(locale.LC_ALL, saved)


RU = _find_ru()


@unittest.skipIf(RU is None, "в системе нет русской локали")
class LocaleTest(unittest.TestCase):
    def tearDown(self):
        locale.setlocale(locale.LC_NUMERIC, "C")

    def test_ensure_c_numeric_restores(self):
        locale.setlocale(locale.LC_ALL, RU)
        self.assertTrue(ensure_c_numeric())
        self.assertEqual(locale.setlocale(locale.LC_NUMERIC), "C")
        self.assertEqual(locale.localeconv()["decimal_point"], ".")
        self.assertFalse(ensure_c_numeric())

    def test_preserve_locale(self):
        with preserve_locale():
            locale.setlocale(locale.LC_ALL, RU)
        self.assertEqual(locale.localeconv()["decimal_point"], ".")

    def test_catalog_client_does_not_leak_locale(self):
        class FakeYTMusic:  # ведёт себя как ytmusicapi.YTMusic на Windows
            def __init__(self, language="en", location=""):
                locale.setlocale(locale.LC_ALL, RU)

        fake = types.ModuleType("ytmusicapi")
        fake.YTMusic = FakeYTMusic
        with mock.patch.dict(sys.modules, {"ytmusicapi": fake}):
            from app.youtube.catalog import Catalog

            Catalog(ui_language="ru")._client(localized=True)
        self.assertEqual(locale.localeconv()["decimal_point"], ".")
        self.assertEqual(locale.setlocale(locale.LC_NUMERIC), "C")


if __name__ == "__main__":
    unittest.main()
