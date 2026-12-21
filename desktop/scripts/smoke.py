"""Проверка запуска без экрана: грузит интерфейс, делает снимки окна, включает станцию.

QT_QPA_PLATFORM=offscreen RADIOFILL_AO=null python scripts/smoke.py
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
steps = []


def shot(name):
    img = win.grabWindow()
    img.save(str(OUT / f"{name}.png"))
    print("SHOT", name, img.width(), img.height(), flush=True)


def step(ms, fn):
    steps.append((ms, fn))


def set_page(p, args=None):
    win.setProperty("page", p)
    if p == "browse":
        from PySide6.QtCore import QMetaObject, Q_ARG  # noqa
        win.metaObject()  # noqa
        # вызвать JS-функцию navigate
        QMetaObject.invokeMethod(win, "navigate", Q_ARG("QVariant", p), Q_ARG("QVariant", args or {}))


step(7000, lambda: shot("01_home_dark"))
def play_first():
    m = a.radio.homeTopModel
    print("top count", m.count, "local", a.radio.homeLocalModel.count, "trend", a.radio.homeTrendingModel.count)
    if m.count:
        st = m.get(0)
        print("playing", st["name"], st["url"])
        a.player.playStation(st)
        a.library.toggleFavorite(m.get(1))
        a.library.toggleFavorite(m.get(2))
step(7200, play_first)
step(9000, lambda: (a.player.setVolume(42.5), print("vol", a.player.volume)))
step(15000, lambda: (print("state", a.player.state, "song", a.player.songArtist, "|", a.player.songTitle,
                          "codec", a.player.codec, a.player.bitrate), shot("02_playing")))
step(15500, lambda: set_page("browse", {}))
step(21000, lambda: shot("03_browse"))
step(21500, lambda: (a.radio.search("jazz"), win.setProperty("page", "search")))
step(26000, lambda: shot("04_search"))
step(26500, lambda: (a.theme.toggle(), win.setProperty("page", "home")))
step(28000, lambda: shot("05_home_light"))
step(28500, lambda: win.setProperty("page", "settings"))
step(29500, lambda: shot("06_settings_light"))
step(30000, lambda: (a.theme.toggle(), win.setProperty("page", "history")))
step(31000, lambda: shot("07_history"))
step(31500, lambda: win.setProperty("page", "favorites"))
step(32500, lambda: shot("08_favorites"))
# этап 2: эквалайзер (Rock + своя правка), окно над плеером, затем настройки звука
def eq_open():
    from PySide6.QtCore import QObject
    win.setProperty("page", "home")
    a.eq.applyPreset("Rock")
    a.eq.setGain(5, 2.5)
    win.findChild(QObject, "eqPopup").open()
step(33000, eq_open)
step(34200, lambda: shot("09_eq_dark"))
step(34400, lambda: a.theme.toggle())
step(35400, lambda: shot("10_eq_light"))
def sound_settings():
    from PySide6.QtCore import QObject
    win.findChild(QObject, "eqPopup").close()
    a.theme.toggle()
    win.setProperty("page", "settings")
    a.eq.setBalance(-0.2)
    a.eq.setWidth(0.3)
step(35600, sound_settings)
step(36200, lambda: win.findChild(__import__("PySide6.QtCore", fromlist=["QObject"]).QObject, "settingsPage").setProperty("contentY", 300))
step(37000, lambda: (shot("11_settings_sound"), print("af:", a.engine_audio._af_set[:120], "...")))
# этап 4: текст песни поверх центральной части
step(37200, lambda: (win.setProperty("page", "home"), win.setProperty("lyricsOpen", True)))
step(39500, lambda: (shot("12_lyrics"), print("lyrics:", a.lyrics.status, a.lyrics.title, "|", a.lyrics.sourceText)))
step(40000, a.quit)

for ms, fn in steps:
    QTimer.singleShot(ms, fn)
sys.exit(qapp.exec())
