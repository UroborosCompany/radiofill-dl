"""Этап 7.2: «Что это за песня?» — сквозная проверка в окне программы на настоящем эфире.

Станция по умолчанию — Европа Плюс (не передаёт названия песен). SMOKE_STATION_URL — другая.
"""
import os
import sys
import tempfile
import time
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(ROOT))
os.environ.setdefault("RADIOFILL_AO", "null")
os.environ.setdefault("RADIOFILL_DATA_DIR", tempfile.mkdtemp(prefix="rf-data-"))
os.environ.setdefault("RADIOFILL_CACHE_DIR", tempfile.mkdtemp(prefix="rf-cache-"))
os.environ["QT_QUICK_CONTROLS_STYLE"] = "Basic"

from PySide6.QtCore import QPoint, QPointF, Qt, QTimer  # noqa: E402
from PySide6.QtTest import QTest  # noqa: E402
from PySide6.QtWidgets import QApplication  # noqa: E402

from app.main import Application, setup_logging  # noqa: E402
from app.utils import async_runner  # noqa: E402

URL = os.environ.get("SMOKE_STATION_URL", "https://ep256.hostingradio.ru:8052/europaplus256.mp3")
OUT = Path(os.environ.get("SMOKE_OUT", "/tmp/rf_shots"))
OUT.mkdir(parents=True, exist_ok=True)
setup_logging()
qapp = QApplication(sys.argv)
async_runner.init()
a = Application(qapp)
win = a.window
win.resize(1400, 860)
P, S, R, L = a.player, a.settings, a.recognize, a.lyrics
S.rightPanel = True
STATION = {"uuid": "smoke-ep", "name": "Европа Плюс", "url": URL, "favicon": "", "tags": "pop", "countrycode": "RU"}
fails = []


def check(name, cond):
    print(("OK   " if cond else "FAIL ") + name, flush=True)
    if not cond:
        fails.append(name)


def find(name):
    out = []

    def walk(it):
        if it.objectName() == name and it.isVisible():
            out.append(it)
        for c in it.childItems():
            walk(c)
    walk(win.contentItem().parentItem() or win.contentItem())
    return out


def click(it):
    p = it.mapToScene(QPointF(it.width() / 2, it.height() / 2))
    QTest.mouseClick(win, Qt.LeftButton, Qt.NoModifier, QPoint(int(p.x()), int(p.y())))


def shot(name):
    win.grabWindow().save(str(OUT / name))


t0 = [0.0]


def start():
    P.playStation(dict(STATION))


def press():
    shot("93_no_title_panel.png")
    btn = find("identifyButton")
    check("кнопка «Что это за песня?» в панели плеера", bool(btn))
    check("в правой панели — подсказка и кнопка для станции без названий", bool(find("identifyPanel")) or P.hasSong)
    t0[0] = time.time()
    click(btn[0])
    QTimer.singleShot(400, lambda: (check("идёт прослушивание (или уже узнали)", R.property("state") in ("listening", "found")),
                                    check("карточка видна", bool(find("recognizeCard"))),
                                    shot("94_listening.png")))
    QTimer.singleShot(500, lambda: wait(80))


def wait(left):
    st = R.property("state")
    if st in ("found", "notfound", "error") or left <= 0:
        result()
        return
    QTimer.singleShot(500, lambda: wait(left - 1))


def result():
    st = R.property("state")
    res = R.property("result") or {}
    print("   state", st, R.property("text"), {k: res.get(k) for k in ("artist", "title", "album", "offset")}, flush=True)
    check(f"песня узнана за {time.time() - t0[0]:.1f} с", st == "found")
    if st != "found":
        finish()
        return
    check("карточка с названием", any(t.property("text") == res.get("title") for t in find("recognizeTitle")))
    if not res.get("sameAsMeta"):
        check("песня стала текущей песней станции", P.songTitle == res.get("title") and P.songRecognized)
        check("начало песни известно (текст пойдёт синхронно)", P.songStartKnown)
        items = P.recentSongsModel.items()
        check("попала в «Недавно в эфире»", bool(items) and items[0]["title"] == res.get("title"))
        check("попала в историю", any(r["title"] == res.get("title") for r in a.db.recent_songs(5)))
    shot("95_found.png")
    QTimer.singleShot(300, step_lyrics)


def step_lyrics():
    win.setProperty("lyricsOpen", True)
    QTimer.singleShot(6000, lambda: (shot("96_lyrics_after_recognize.png"),
                                     print("   lyrics status", L.property("status"), "timeKnown", L.property("timeKnown"),
                                           "offset", L.property("offset"), flush=True),
                                     check("смещение текста для узнанной песни = 0", abs(L.property("offset")) < 0.01),
                                     dump_lines(),
                                     step_track()))


def dump_lines():
    el = time.time() - P.songStartedAt / 1000.0
    lines = L.property("lines")
    i = L.lineAt(el)
    print(f"   сейчас {el:.1f} с песни, строка {i}:",
          [(round(x['t'], 1), x['text'][:30]) for x in lines[max(0, i - 1):i + 2]], flush=True)
    first = next((x["t"] for x in lines if not x.get("gap")), None)
    if L.property("status") == "ready" and first is not None and el > first + 1:
        check("по времени песни есть текущая строка", i >= 0)
    else:
        print("   (текста нет или первая строка ещё не началась — проверка строки пропущена)", flush=True)


def step_track():
    win.setProperty("lyricsOpen", False)
    R.dismiss()
    QTimer.singleShot(300, lambda: (check("карточка закрывается", not find("recognizeCard")), finish()))


def finish():
    print("FAILS:", fails if fails else "нет", flush=True)
    qapp.exit(1 if fails else 0)


QTimer.singleShot(1000, start)
QTimer.singleShot(9000, press)
QTimer.singleShot(150000, finish)
sys.exit(qapp.exec())
