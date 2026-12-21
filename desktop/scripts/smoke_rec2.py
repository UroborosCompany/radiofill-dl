"""Этап 5.2, часть 2: «только ⭐», FLAC через FFmpeg, HLS, переименование/удаление, вкладка расписания, Ctrl+R.

RADIOFILL_AO=null RADIOFILL_DEPS_DIR=<папка с ffmpeg> python scripts/smoke_rec2.py
"""
import os
import subprocess
import sys
import tempfile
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

OUT = Path(os.environ.get("SMOKE_OUT", "/tmp/rf_shots"))
OUT.mkdir(parents=True, exist_ok=True)
REC_DIR = tempfile.mkdtemp(prefix="rf-rec2-")

setup_logging()
qapp = QApplication(sys.argv)
async_runner.init()
a = Application(qapp)
win = a.window
win.resize(1400, 860)
P, R, S, H = a.player, a.rec, a.settings, a.heard
MP3 = {"uuid": "soma-mp3", "name": "SomaFM Groove Salad", "url": "https://ice1.somafm.com/groovesalad-128-mp3",
       "favicon": "", "tags": "ambient", "countrycode": "US"}
HLS = {"uuid": "rtl", "name": "RTL HLS", "url": "https://live.m6radio.quortex.io/webM89Hc99XApzgfhXNX8ASN5/grouprtl/national/short/audio-64000/index.m3u8",
       "favicon": "", "tags": "", "countrycode": "FR"}


def shot(name):
    win.grabWindow().save(str(OUT / f"{name}.png"))
    print("SHOT", name, flush=True)


def xkey(k):
    # без оконного менеджера windowactivate не работает — фокус напрямую; Popen, чтобы не блокировать цикл Qt
    wid = str(int(win.winId()))
    subprocess.Popen(["xdotool", "windowfocus", "--sync", wid, "key", "--window", wid, "--clearmodifiers", k])


def files():
    return sorted((str(p.relative_to(REC_DIR)), p.stat().st_size) for p in Path(REC_DIR).rglob("*") if p.is_file() and ".temp" not in p.parts)


def setup():
    S.recordDir = REC_DIR
    S.recordMinSong = 0
    S.recordIncomplete = "keep"
    S.recordFormat = "flac"
    print("ffmpeg", R.ffmpegVersion)
    P.playStation(MP3)


def star_now():
    s = [x for x in R.activeModel.items() if x["mode"] == "starred"][0]
    print("starring", s["artist"], "-", s["title"])
    R.starSession(s["id"])


steps = [
    (1500, setup),
    (5000, lambda: R.startCurrent("starred")),
    (5200, lambda: R.startStation(HLS, "full")),
    (6000, lambda: print("active", [(x["station"], x["mode"], x["stateText"]) for x in R.activeModel.items()])),
    (12000, star_now),
    (16000, lambda: (print("active2", [(x["station"], x["mode"], x["elapsed"], x["size"], x["fmt"], x["starred"]) for x in R.activeModel.items()]),
                     win.setProperty("page", "recordings"))),
    (17000, lambda: shot("70_rec2_active")),
    (18000, lambda: xkey("ctrl+r")),            # Ctrl+R — остановить запись текущей станции
    (19500, lambda: print("after ctrl+r current", R.currentActive, R.activeCount)),
    (20000, lambda: R.stopAll()),
    (30000, lambda: (print("files", files()), print("rows", [(r["kind"], r["title"], r["fmt"], r["incomplete"], os.path.basename(r["path"])) for r in a.db.list_recordings()]))),
    (30500, lambda: shot("71_rec2_list")),
]


def rename_remove():
    rows = a.db.list_recordings()
    full = [r for r in rows if r["kind"] == "full"]
    if full:
        err = R.rename(full[0]["id"], "Утренний эфир RTL")
        print("rename err", repr(err), "->", os.path.basename(a.db.get_recording(full[0]["id"])["path"]),
              os.path.exists(a.db.get_recording(full[0]["id"])["path"]))
        print("bad rename", repr(R.rename(full[0]["id"], "   ")))
    songs = [r for r in rows if r["kind"] == "song"]
    if songs:
        R.remove(songs[0]["id"])
        print("removed; exists", os.path.exists(songs[0]["path"]), "rows", len(a.db.list_recordings()))


steps += [
    (31000, rename_remove),
    (32000, lambda: R.saveSchedule({"station": MP3, "start": "07:00", "end": "09:30", "days": 0b0011111, "mode": "songs"})),
    (32200, lambda: R.saveSchedule({"station": HLS, "start": "23:00", "end": "01:00", "days": 0, "mode": "full"})),
    (32500, lambda: print("bad sched", repr(R.saveSchedule({"station": MP3, "start": "25:00", "end": "09:30", "days": 127, "mode": "full"})),
                          repr(R.saveSchedule({"station": MP3, "start": "10:00", "end": "10:00", "days": 127, "mode": "full"})))),
    (33000, lambda: shot("72_rec2_renamed")),
]


def sched_tab():
    def walk(it):
        if it.metaObject().className().startswith("RecordingsPage"):
            it.setProperty("tab", "schedule")
            print("tab set")
        for c in it.childItems():
            walk(c)
    walk(win.contentItem())


steps += [
    (33500, sched_tab),
    (34500, lambda: shot("73_rec2_schedule_tab")),
    (35000, a.quit),
]
for ms, fn in steps:
    QTimer.singleShot(ms, fn)
QTimer.singleShot(50000, a.quit)
sys.exit(qapp.exec())
