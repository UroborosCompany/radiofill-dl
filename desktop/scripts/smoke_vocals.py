"""Этап 7.1: «За голосом» — сквозная проверка в окне программы.

Нужны: аудиофайл песни и её LRC (по умолчанию /tmp/rick.webm и /tmp/rick.lrc; можно задать
SMOKE_AUDIO / SMOKE_LRC). Трек играет как «запись с диска», текст подставляется из файла.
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

from PySide6.QtCore import QTimer  # noqa: E402
from PySide6.QtWidgets import QApplication  # noqa: E402

from app.main import Application, setup_logging  # noqa: E402
from app.utils import async_runner  # noqa: E402

AUDIO = os.environ.get("SMOKE_AUDIO", "/tmp/rick.webm")
LRC = os.environ.get("SMOKE_LRC", "/tmp/rick.lrc")
OUT = Path(os.environ.get("SMOKE_OUT", "/tmp/rf_shots"))
OUT.mkdir(parents=True, exist_ok=True)
setup_logging()
qapp = QApplication(sys.argv)
async_runner.init()
a = Application(qapp)
win = a.window
win.resize(1400, 860)
P, S, L = a.player, a.settings, a.lyrics
fails = []
TRACK = {"kind": "track", "videoId": "rec:9001", "path": AUDIO, "title": "Never Gonna Give You Up",
         "artist": "Rick Astley", "album": "Тест", "durationSec": 213, "duration": "3:33", "thumb": "",
         "cover": "", "isVideo": False, "local": True}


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


def shot(name):
    win.grabWindow().save(str(OUT / name))


# текст — из файла, без сети
L._svc.lookup = lambda req, force=False, cancelled=None: {
    "key": "k", "status": "ready", "raw": {"kind": "lrc", "text": open(LRC, encoding="utf-8").read()}, "source": "file"}

t_start = [0.0]


def start():
    S.lyricsMode = "vocals"
    P.playTrack(dict(TRACK))
    win.setProperty("lyricsOpen", True)
    t_start[0] = time.time()


def wait_ready(left=60):
    st = L.property("vocalsState")
    if st == "ready" or left <= 0:
        after_ready()
        return
    if st == "work" and left % 4 == 0:
        print("   …", L.property("vocalsText"), flush=True)
        if left == 56:
            shot("90_vocals_progress.png")
    QTimer.singleShot(500, lambda: wait_ready(left - 1))


def after_ready():
    took = time.time() - t_start[0]
    check(f"анализ завершён ({took:.1f} с): {L.property('vocalsText')}", L.property("vocalsState") == "ready")
    check("вкладка «За голосом» включена", L.property("vocalsActive"))
    lines = L.property("lines")
    first = next((ln for ln in lines if not ln.get("gap")), None)
    check("первая строка начинается там, где вступает голос (18,6–18,9 с)", first and 18.6 <= first["t"] <= 18.9)
    love = first["words"][-1] if first else None
    check("«love» — около 19,9 с, а не 22 с как по слогам", love and 19.6 <= love["t"] <= 20.8)
    bars = find("vocalsBar")
    check("плашка состояния видна", bool(bars))
    P.seek(19.5)
    QTimer.singleShot(1200, lambda: (shot("91_vocals_ready.png"), step_offset()))


def step_offset():
    before = [w["t"] for w in next(ln for ln in L.property("lines") if not ln.get("gap"))["words"]]
    L.nudgeOffset(0.5)

    def later():
        after = [w["t"] for w in next(ln for ln in L.property("lines") if not ln.get("gap"))["words"]]
        check("сдвиг +0,5 с переносит слова на 0,5 с", abs((after[0] - before[0]) - 0.5) < 0.05)
        L.nudgeOffset(-0.5)
        QTimer.singleShot(800, step_words)
    QTimer.singleShot(900, later)


def step_words():
    S.lyricsMode = "words"
    QTimer.singleShot(300, lambda: (
        check("режим «По словам» — снова оценка по слогам", not L.property("vocalsActive")),
        check("плашка скрыта", not find("vocalsBar")),
        step_cached()))


def step_cached():
    t0 = time.time()
    S.lyricsMode = "vocals"

    def later():
        check(f"повторно — из кэша ({time.time() - t0:.2f} с)", L.property("vocalsState") == "ready")
        win.setProperty("page", "settings")
        win.setProperty("lyricsOpen", False)
        QTimer.singleShot(800, step_radio)
    QTimer.singleShot(900, later)


def step_radio():
    shot("92_settings.png")
    P.playStation({"uuid": "x", "name": "Тест", "url": "http://127.0.0.1:9/none", "favicon": "", "tags": "",
                   "countrycode": ""})
    QTimer.singleShot(1500, lambda: (
        check("радио → «По словам» с пояснением", L.property("vocalsState") in ("radio", "wait", "nolines")),
        finish()))


def finish():
    print("FAILS:", fails if fails else "нет", flush=True)
    a.shutdown() if hasattr(a, "shutdown") else None
    qapp.exit(1 if fails else 0)


QTimer.singleShot(1500, start)
QTimer.singleShot(3000, wait_ready)
QTimer.singleShot(150000, finish)
sys.exit(qapp.exec())
