"""Проверка этапа 5.2 без экрана: запись по песням и всего эфира с настоящих станций, «Записи», расписание.

RADIOFILL_AO=null python scripts/smoke_rec.py
"""
import os
import sys
import tempfile
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(ROOT))
os.environ.setdefault("QT_QPA_PLATFORM", "offscreen")
os.environ.setdefault("RADIOFILL_AO", "null")
os.environ.setdefault("RADIOFILL_DATA_DIR", tempfile.mkdtemp(prefix="rf-data-"))
os.environ.setdefault("RADIOFILL_CACHE_DIR", tempfile.mkdtemp(prefix="rf-cache-"))
os.environ["QT_QUICK_CONTROLS_STYLE"] = "Basic"

from PySide6.QtCore import Q_ARG, QMetaObject, QTimer  # noqa: E402
from PySide6.QtWidgets import QApplication  # noqa: E402

from app.main import Application, setup_logging  # noqa: E402
from app.recorder.tags import read_id3_text  # noqa: E402
from app.utils import async_runner  # noqa: E402

OUT = Path(os.environ.get("SMOKE_OUT", "/tmp/rf_shots"))
OUT.mkdir(parents=True, exist_ok=True)
REC_DIR = tempfile.mkdtemp(prefix="rf-rec-")

setup_logging()
qapp = QApplication(sys.argv)
async_runner.init()
a = Application(qapp)
win = a.window
win.resize(1400, 860)
P, R, S = a.player, a.rec, a.settings
MP3 = {"uuid": "soma-mp3", "name": "SomaFM Groove Salad", "url": "https://ice1.somafm.com/groovesalad-128-mp3",
       "favicon": "", "tags": "ambient", "countrycode": "US", "codec": "MP3", "bitrate": 128}
AAC = {"uuid": "soma-aac", "name": "SomaFM Drone Zone", "url": "https://ice2.somafm.com/dronezone-128-aac",
       "favicon": "", "tags": "ambient", "countrycode": "US", "codec": "AAC", "bitrate": 128}
steps = []


def shot(name):
    img = win.grabWindow()
    img.save(str(OUT / f"{name}.png"))
    print("SHOT", name, flush=True)


def step(ms, fn):
    steps.append((ms, fn))


def setup():
    S.recordDir = REC_DIR
    S.recordMinSong = 0        # для проверки сохраняем даже обрывки
    S.recordIncomplete = "mark"
    P.playStation(MP3)


def files():
    out = []
    for p in sorted(Path(REC_DIR).rglob("*")):
        if p.is_file() and ".temp" not in p.parts:
            tags = read_id3_text(p.read_bytes()[:400000])
            out.append((str(p.relative_to(REC_DIR)), p.stat().st_size, tags.get("TPE1"), tags.get("TIT2"),
                        "APIC" in tags))
    return out


step(1500, setup)
step(6000, lambda: (R.toggleCurrent(), R.startStation(AAC, "full"), print("active", R.activeCount, R.currentActive)))
step(9000, lambda: R.startStation(MP3, "full"))     # дубль — должен отказать
step(20000, lambda: (print("tick", R.currentText, "|", R.currentTip.replace("\n", " / ")), shot("60_rec_playerbar")))
step(20500, lambda: win.setProperty("page", "recordings"))
step(21500, lambda: shot("61_rec_active"))
step(22000, lambda: R.stopAll())
step(30000, lambda: (print("files", files()), print("rows", [(r["kind"], r["title"], r["artist"], round(r["duration"]), r["size"], r["incomplete"])
                                                          for r in a.db.list_recordings()]), shot("62_rec_list")))
def play_first():
    items = R.recordingsModel.items()
    song = next((x for x in items if x["kind"] == "song"), items[0] if items else None)
    if song:
        R.play(song["id"])
step(30500, play_first)
step(34000, lambda: (print("playing local", P.isTrack, P.track.get("local"), P.track.get("title"), P.state, "dur", P.duration), shot("63_rec_playing")))
step(35000, lambda: (P.stop(), QMetaObject.invokeMethod(win, "openSchedule", Q_ARG("QVariant", 0))))
step(36000, lambda: shot("64_schedule_dialog"))
def add_sched():
    from datetime import datetime, timedelta
    now = datetime.now()
    s, e = now - timedelta(minutes=1), now + timedelta(minutes=1)
    err = R.saveSchedule({"station": AAC, "start": s.strftime("%H:%M"), "end": e.strftime("%H:%M"), "days": 127, "mode": "full"})
    err2 = R.saveSchedule({"station": MP3, "start": "20:00", "end": "22:00", "days": 0b0011111, "mode": "songs"})
    print("sched errors", repr(err), repr(err2))
step(37000, add_sched)
step(41000, lambda: (print("sched active", R.activeCount, [(x["station"], x["until"], x["scheduled"]) for x in R.activeModel.items()]),
                     print("scheds", [(x["station"], x["text"], x["next"], x["running"]) for x in R.schedulesModel.items()])))
step(41200, lambda: QMetaObject.invokeMethod(win, "openSchedule", Q_ARG("QVariant", -1)))
step(41600, lambda: (print("dlg title (must be new)", [c.property("title") for c in win.findChildren(object) if c.metaObject().className().startswith("ScheduleDialog")]), shot("64b_sched_new")))
def close_dlgs():
    from PySide6.QtQuick import QQuickItem
    for c in win.contentItem().findChildren(QQuickItem):
        pass
step(41800, lambda: [o.setProperty("visible", False) for o in win.findChildren(object) if o.metaObject().className().startswith("ScheduleDialog")])
step(42000, lambda: (QMetaObject.invokeMethod(win, "showRecordSettings"), None))
step(44000, lambda: shot("65_rec_settings"))
step(44500, lambda: (win.setProperty("page", "recordings")))
step(45500, lambda: shot("66_rec_with_sched"))
step(46000, lambda: (R.stopAll()))
step(50000, lambda: (print("final rows", len(a.db.list_recordings())), a.quit()))

for ms, fn in steps:
    QTimer.singleShot(ms, fn)
QTimer.singleShot(60000, a.quit)
sys.exit(qapp.exec())
