"""Собрать все переводимые строки: qsTr("…") в QML и tr("…") в Python.

python scripts/i18n_keys.py            — сколько строк и сколько без перевода в resources/i18n/en.json
python scripts/i18n_keys.py --missing  — напечатать непереведённые (JSON)
"""
from __future__ import annotations

import ast
import json
import re
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
APP = ROOT / "app"
# Формы множественного числа, которые Python передаёт в i18n.plural() кортежами
PLURAL_FORMS = [("трек", "трека", "треков"), ("плейлист", "плейлиста", "плейлистов"),
                ("просмотр", "просмотра", "просмотров")]

_QS = re.compile(r'qsTr\(\s*("(?:[^"\\]|\\.)*"|\'(?:[^\'\\]|\\.)*\')\s*[,)]')


def _js_unescape(lit: str) -> str:
    body = lit[1:-1]
    if lit[0] == "'":
        body = body.replace("\\'", "'").replace('"', '\\"')
    return json.loads('"' + body + '"')


def qml_keys() -> dict:
    out = {}
    for p in sorted((APP / "ui" / "qml").rglob("*.qml")):
        src = p.read_text(encoding="utf-8")
        for m in _QS.finditer(src):
            out.setdefault(_js_unescape(m.group(1)), f"{p.relative_to(ROOT)}:{src.count(chr(10), 0, m.start()) + 1}")
    return out


def py_keys() -> dict:
    out = {}
    for p in sorted(APP.rglob("*.py")):
        if "__pycache__" in p.parts:
            continue
        tree = ast.parse(p.read_text(encoding="utf-8"))
        for node in ast.walk(tree):
            if (isinstance(node, ast.Call) and isinstance(node.func, ast.Name) and node.func.id == "tr"
                    and node.args and isinstance(node.args[0], ast.Constant) and isinstance(node.args[0].value, str)):
                out.setdefault(node.args[0].value, f"{p.relative_to(ROOT)}:{node.lineno}")
    for forms in PLURAL_FORMS:
        out.setdefault("|".join(forms), "plural")
    return out


def all_keys() -> dict:
    keys = qml_keys()
    for k, v in py_keys().items():
        keys.setdefault(k, v)
    keys.pop("", None)
    return keys


if __name__ == "__main__":
    keys = all_keys()
    dict_file = ROOT / "resources" / "i18n" / "en.json"
    have = json.loads(dict_file.read_text(encoding="utf-8")) if dict_file.exists() else {}
    missing = {k: v for k, v in keys.items() if not have.get(k)}
    unused = [k for k in have if not k.startswith("@") and k not in keys]
    if "--missing" in sys.argv:
        print(json.dumps(missing, ensure_ascii=False, indent=1))
    else:
        print(f"строк: {len(keys)}, без перевода: {len(missing)}, лишних в словаре: {len(unused)}")
        for k in unused[:20]:
            print("  лишняя:", k[:80])
