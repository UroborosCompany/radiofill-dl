"""Проверка этапа 5.1 без экрана: ⭐ песни из эфира, «Услышано на радио», «Включить на YouTube», возврат на радио.

RADIOFILL_AO=null python scripts/smoke_heard.py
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

from PySide6.QtCore import QTimer  # noqa: E402
from PySide6.QtWidgets import QApplication  # noqa: E402

from app.main import Application, setup_logging  # noqa: E402
from app.utils import async_runner  # noqa: E402

OUT = Path(os.environ.get("SMOKE_OUT", "/tmp/rf_shots"))
OUT.mkdir(parents=True, exist_ok=True)

setup_logging()
qapp = QApplication(sys.argv)
async_runner.init()
a = Application(qapp)
win = a.window
win.resize(1400, 860)
P, H = a.player, a.heard
STATION = {"uuid": "smoke-1", "name": "Smoke FM", "url": "http://127.0.0.1:9/none", "favicon": "", "tags": "pop",
           "country": "", "countrycode": "DE", "codec": "MP3", "bitrate": 128}
steps = []


def shot(name):
    img = win.grabWindow()
    img.save(str(OUT / f"{name}.png"))
    print("SHOT", name, flush=True)


def step(ms, fn):
    steps.append((ms, fn))


def meta(raw):
    P._mode = "radio"
    P._on_meta(raw)


def start():
    P.playStation(STATION)


step(1500, start)
step(2500, lambda: meta("Daft Punk - Get Lucky"))
step(2700, lambda: (print("song", P.songArtist, "|", P.songTitle, "starred", H.currentStarred), H.toggleCurrent()))
step(2800, lambda: meta("Кино - Группа крови"))
step(2900, lambda: H.toggleCurrent())
step(3000, lambda: meta("Smoke FM - Лучшая музыка"))   # слоган станции — не песня
step(3100, lambda: (print("slogan -> hasSong", P.hasSong), meta("[Ad] Купите слона")))
step(3200, lambda: (print("ad -> hasSong", P.hasSong), meta("Rammstein - Du hast [NEW]")))
step(3300, lambda: H.toggle("Несуществующий артист Ыыы", "Песня которой нет 12345", "Smoke FM", "smoke-1"))
step(3400, lambda: meta("The Weeknd - Blinding Lights"))
step(4000, lambda: shot("51_rightpanel_onair"))
step(12000, lambda: (print("heard", H.count, "found", H.foundCount,
                           [(r["artist"], r["title"], r.get("match_state")) for r in a.db.list_starred()]),
                     win.setProperty("page", "heard")))
step(13000, lambda: shot("52_heard_page"))
step(13500, lambda: win.setProperty("page", "history"))
step(14000, lambda: shot("53_history"))
step(14200, lambda: (a.library.filterSongs("кино"), print("filter кино ->", a.library.songsModel.count)))
step(14800, lambda: shot("54_history_filter"))
step(15000, lambda: (a.library.filterSongs(""), print("filter off ->", a.library.songsModel.count)))
step(15200, lambda: H.play("The Weeknd", "Blinding Lights"))   # → YouTube, станция запомнится для возврата
step(18000, lambda: shot("55a_playerbar_back"))
step(22000, lambda: (print("mode track", P.isTrack, "track", P.track.get("title"), P.track.get("artist"),
                           "return", P.returnStation.get("name")), win.setProperty("page", "heard"), shot("55_from_radio")))
step(22500, lambda: P._advance(True))
step(24000, lambda: (print("after end: isTrack", P.isTrack, "station", P.station.get("name")), shot("56_returned")))
step(24500, lambda: H.play("Несуществующий артист Ыыы", "Песня которой нет 12345"))
step(30000, lambda: (print("page", win.property("page")), shot("57_not_found_search")))
step(30500, lambda: H.createPlaylist())
step(33000, lambda: (print("playlists", [(p["name"], p.get("count")) for p in a.db.list_playlists()]), a.quit()))

for ms, fn in steps:
    QTimer.singleShot(ms, fn)
QTimer.singleShot(45000, a.quit)
sys.exit(qapp.exec())
