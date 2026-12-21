#!/usr/bin/env python3
"""Иконки ПК-версии (линейный набор из макета, viewBox 24×24) → VectorDrawable Android.

Берёт объект `const I={…}` из RadioFill_DL_Android_mockup.html, переводит circle/rect/line/polyline/polygon
в path и пишет app/src/main/res/drawable/ic_<имя>.xml. Запуск: python3 build-tools/make_icons.py
"""
import re
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
MOCKUP = Path(sys.argv[1]) if len(sys.argv) > 1 else ROOT.parent / "RadioFill_DL_Android_mockup.html"
OUT = ROOT / "app/src/main/res/drawable"

ATTR = re.compile(r'([\w-]+)="([^"]*)"')


def f(v):
    return float(v)


def n(x):
    s = f"{x:.3f}".rstrip("0").rstrip(".")
    return s if s not in ("-0", "") else "0"


def circle(a):
    cx, cy, r = f(a["cx"]), f(a["cy"]), f(a["r"])
    return (f"M{n(cx - r)},{n(cy)}a{n(r)},{n(r)} 0 1,0 {n(2 * r)},0"
            f"a{n(r)},{n(r)} 0 1,0 {n(-2 * r)},0z")


def rect(a):
    x, y, w, h = f(a["x"]), f(a["y"]), f(a["width"]), f(a["height"])
    rx = f(a.get("rx", 0))
    if rx <= 0:
        return f"M{n(x)},{n(y)}h{n(w)}v{n(h)}h{n(-w)}z"
    rx = min(rx, w / 2, h / 2)
    return (f"M{n(x + rx)},{n(y)}h{n(w - 2 * rx)}a{n(rx)},{n(rx)} 0 0,1 {n(rx)},{n(rx)}"
            f"v{n(h - 2 * rx)}a{n(rx)},{n(rx)} 0 0,1 {n(-rx)},{n(rx)}"
            f"h{n(-(w - 2 * rx))}a{n(rx)},{n(rx)} 0 0,1 {n(-rx)},{n(-rx)}"
            f"v{n(-(h - 2 * rx))}a{n(rx)},{n(rx)} 0 0,1 {n(rx)},{n(-rx)}z")


def line(a):
    return f"M{n(f(a['x1']))},{n(f(a['y1']))}L{n(f(a['x2']))},{n(f(a['y2']))}"


def poly(a, close):
    nums = [f(v) for v in re.split(r"[\s,]+", a["points"].strip()) if v]
    pts = list(zip(nums[::2], nums[1::2]))
    d = "M" + " L".join(f"{n(x)},{n(y)}" for x, y in pts)
    return d + ("z" if close else "")


def convert(markup, filled_all):
    paths = []
    for tag, attrs in re.findall(r"<(\w+)([^>]*)/>", markup):
        a = dict(ATTR.findall(attrs))
        if tag == "circle":
            d = circle(a)
        elif tag == "rect":
            d = rect(a)
        elif tag == "line":
            d = line(a)
        elif tag == "polyline":
            d = poly(a, False)
        elif tag == "polygon":
            d = poly(a, True)
        elif tag == "path":
            d = a["d"]
        else:
            continue
        fill = filled_all or a.get("fill") == "currentColor"
        closed_shape = tag in ("circle", "rect", "polygon") or d.strip().lower().endswith("z")
        paths.append((d, fill and closed_shape or (fill and tag == "path")))
    return paths


def vector(paths):
    out = ['<?xml version="1.0" encoding="utf-8"?>',
           '<!-- Создано build-tools/make_icons.py из иконок ПК-версии. Не править вручную. -->',
           '<vector xmlns:android="http://schemas.android.com/apk/res/android"',
           '    android:width="24dp" android:height="24dp"',
           '    android:viewportWidth="24" android:viewportHeight="24">']
    for d, fill in paths:
        attrs = [f'android:pathData="{d}"',
                 'android:strokeColor="#FFFFFFFF"', 'android:strokeWidth="2"',
                 'android:strokeLineCap="round"', 'android:strokeLineJoin="round"']
        if fill:
            attrs.insert(1, 'android:fillColor="#FFFFFFFF"')
        out.append("    <path " + "\n        ".join(attrs) + "/>")
    out.append("</vector>")
    return "\n".join(out) + "\n"


def main():
    html = MOCKUP.read_text(encoding="utf-8")
    block = html[html.index("const I={"):]
    block = block[:block.index("};")]
    count = 0
    for name, markup, flag in re.findall(r"\s(\w+):S\('(.*?)'(,1)?\)", block):
        OUT.mkdir(parents=True, exist_ok=True)
        (OUT / f"ic_{name}.xml").write_text(vector(convert(markup, bool(flag))), encoding="utf-8")
        count += 1
    print(f"иконок: {count}")


if __name__ == "__main__":
    main()
