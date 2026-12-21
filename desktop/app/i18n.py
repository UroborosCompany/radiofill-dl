"""Язык интерфейса: русский (исходный) и английский.

* Тексты в программе пишутся по-русски. В QML они обёрнуты в qsTr("…"), в Python — в tr("…").
* Английский перевод — словарь resources/i18n/en.json: {"русский текст": "English text"}.
  Для qsTr его подставляет свой QTranslator (install()), для Python — tr().
* Язык выбирается в «Настройки → Язык» (system | ru | en) и применяется после перезапуска:
  тексты, которые Python уже отдал интерфейсу (подписи, ошибки), «на лету» не поменять.
* Язык определяется лениво при первом обращении — из настройки в базе (s.language), поэтому
  tr() работает и в константах модулей, которые импортируются до создания окна.
  RADIOFILL_LANG=ru|en — принудительно (тесты).

Множественное число: plural(n, ("трек", "трека", "треков")) → «5 треков» / «5 tracks»
(английские формы — в словаре по ключу «трек|трека|треков» → «track|tracks»,
а если его нет — переводы «трек» и «треков» по отдельности).
"""

from __future__ import annotations

import json
import logging
import os
import sqlite3
from pathlib import Path
from typing import Dict, Optional, Sequence

log = logging.getLogger(__name__)

LANGS = ("ru", "en")
RU_FAMILY = ("ru", "uk", "be", "kk", "ky", "uz", "tg", "hy", "az", "ka", "tt", "ba", "cv", "sah", "os", "ab")

_lang: Optional[str] = None
_en: Dict[str, str] = {}
_translator = None


def dict_path() -> Path:
    return Path(__file__).resolve().parent.parent / "resources" / "i18n" / "en.json"


def system_language() -> str:
    """ru — если язык системы русский или близкий (жители СНГ чаще читают по-русски), иначе en."""
    code = ""
    try:
        from PySide6.QtCore import QLocale

        code = QLocale.system().name().split("_")[0].lower()
    except Exception:  # noqa: BLE001
        pass
    if not code:
        import locale

        code = (locale.getlocale()[0] or "ru").split("_")[0].lower()
    return "ru" if code in RU_FAMILY else "en"


def resolve(setting: Optional[str]) -> str:
    return setting if setting in LANGS else system_language()


def _setting_from_db() -> Optional[str]:
    try:
        from .paths import data_dir

        path = data_dir() / "radiofill.db"
        if not path.exists():
            return None
        con = sqlite3.connect(f"file:{path}?mode=ro", uri=True, timeout=2)
        try:
            row = con.execute("SELECT value FROM settings WHERE key='s.language'").fetchone()
        finally:
            con.close()
        return json.loads(row[0]) if row else None
    except Exception:  # noqa: BLE001
        return None


def load_dictionary() -> Dict[str, str]:
    try:
        data = json.loads(dict_path().read_text(encoding="utf-8"))
        return {k: v for k, v in data.items() if isinstance(v, str) and v and not k.startswith("@")}
    except Exception as exc:  # noqa: BLE001
        log.warning("Словарь перевода не загружен: %s", exc)
        return {}


def set_language(lang: str) -> None:
    global _lang, _en
    _lang = lang if lang in LANGS else "ru"
    _en = load_dictionary() if _lang == "en" else {}


def language() -> str:
    if _lang is None:
        forced = os.environ.get("RADIOFILL_LANG")
        set_language(forced if forced in LANGS else resolve(_setting_from_db()))
    return _lang  # type: ignore[return-value]


def is_en() -> bool:
    return language() == "en"


def tr(text: str) -> str:
    if language() == "ru" or not text:
        return text
    return _en.get(text) or text


def plural_word(n: int, forms: Sequence[str]) -> str:
    """Слово в нужной форме: forms — русские («трек», «трека», «треков»)."""
    n = abs(int(n or 0))
    if language() == "en":
        en = (_en.get("|".join(forms)) or "").split("|")
        if len(en) == 2:
            return en[0] if n == 1 else en[1]
        # нет ключа «а|б|в» — переводим формы по отдельности: 1 → первая, иначе — третья
        return tr(forms[0]) if n == 1 else tr(forms[2])
    if n % 10 == 1 and n % 100 != 11:
        return forms[0]
    if 2 <= n % 10 <= 4 and not 12 <= n % 100 <= 14:
        return forms[1]
    return forms[2]


def plural(n: int, forms: Sequence[str]) -> str:
    return f"{int(n or 0)} {plural_word(n, forms)}"


def install(app) -> None:
    """Подключить перевод к qsTr (вызывать после создания QApplication, до загрузки QML)."""
    global _translator
    if language() != "en" or _translator is not None:
        return
    from PySide6.QtCore import QTranslator

    class _Dict(QTranslator):
        def translate(self, context, source, disambiguation=None, n=-1):  # noqa: D401, N802
            return _en.get(source)           # None (нет перевода) → Qt покажет исходный текст

        def isEmpty(self) -> bool:  # noqa: N802
            return False

    _translator = _Dict(app)
    app.installTranslator(_translator)
    log.info("Язык интерфейса: English (%d строк)", len(_en))
