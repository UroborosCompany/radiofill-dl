"""Баг 0.6.0: при прослушивании записи щелчок по станции продолжал играть запись вместо эфира.

Сценарий: станция → запись → слушаем запись → щелчок мышью по карточке станции на «Главной» → должен включиться эфир.
"""
import os
import sys
import tempfile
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

OUT = Path(os.environ.get("SMOKE_OUT", "/tmp/rf_shots"))
OUT.mkdir(parents=True, exist_ok=True)
setup_logging()
qapp = QApplication(sys.argv)
async_runner.init()
a = Application(qapp)
win = a.window
win.resize(1400, 860)
P, R, S = a.player, a.rec, a.settings
MP3 = {"uuid": "soma-mp3", "name": "SomaFM Groove Salad", "url": "https://ice1.somafm.com/groovesalad-128-mp3",
       "favicon": "", "tags": "ambient", "countrycode": "US"}
fails = []


def check(name, cond):
    print(("OK   " if cond else "FAIL ") + name, flush=True)
    if not cond:
        fails.append(name)


def find(cls, pred=lambda it: True):
    out = []

    def walk(it):
        if it.metaObject().className().startswith(cls) and it.isVisible() and pred(it):
            out.append(it)
        for c in it.childItems():
            walk(c)
    walk(win.contentItem())
    return out


def click_item(it):
    p = it.mapToScene(QPointF(it.width() / 2, it.height() / 2))
    QTest.mouseClick(win, Qt.LeftButton, Qt.NoModifier, QPoint(int(p.x()), int(p.y())))


def listen_buttons():
    return find("PillButton", lambda it: it.property("text") == "Слушать")


def click_listen():
    b = listen_buttons()
    check("кнопка «Слушать» видна у идущей записи", bool(b))
    if b:
        click_item(b[0])


def setup():
    S.recordDir = tempfile.mkdtemp(prefix="rf-rec3-")
    S.recordMinSong = 0
    P.playStation(MP3)


def play_recording():
    R.stopAll()


def start_listen():
    items = R.recordingsModel.items()
    print("recordings", [(x["kind"], x["title"]) for x in items])
    R.play(items[0]["id"])


def click_card():
    win.setProperty("page", "home")
    cards = find("StationCard", lambda it: it.property("uuid") == "soma-mp3")
    check("карточка станции найдена на «Главной»", bool(cards))
    if cards:
        check("пока играет запись, карточка НЕ считается текущей", cards[0].property("isCurrent") is False)
        click_item(cards[0])


def click_sidebar():
    # «Мои станции» в меню слева: добавить и щёлкнуть, пока играет запись
    rows = [it for it in find("QQuickRectangle") if it.property("cur") is not None and it.height() == 48]
    check("строка в «Моих станциях» найдена", bool(rows))
    if rows:
        check("строка «Моих станций» не текущая во время записи", rows[0].property("cur") is False)
        click_item(rows[0])


steps = [
    (1000, setup),
    (4000, lambda: R.startCurrent("full")),
    (12000, play_recording),
    (14000, start_listen),
    (16500, lambda: (check("играет запись с диска", P.isTrack and bool(P.track.get("local"))),
                     check("кнопка «Вернуться на станцию» доступна", P.returnStation.get("url") == MP3["url"]),
                     check("без автовозврата для записей", P.returnStation.get("autoReturn") is False),
                     win.setProperty("page", "home"))),
    (17000, lambda: win.grabWindow().save(str(OUT / "80_recording_playing_panel.png"))),
    (17500, click_card),
    (19500, lambda: (check("после щелчка по карточке включился эфир", not P.isTrack and P.station.get("uuid") == "soma-mp3"),
                     print("state", P.mode, P.state))),
    # то же через кнопку «Вернуться на …» на панели
    (20000, start_listen),
    (22000, lambda: (check("снова играет запись", P.isTrack), P.returnToRadio())),
    (23500, lambda: check("«Вернуться на станцию» включает эфир", not P.isTrack and P.station.get("uuid") == "soma-mp3")),
    # и через «Мои станции»
    (24000, lambda: (a.library.toggleFavorite(dict(MP3)), start_listen())),
    (26500, click_sidebar),
    (28500, lambda: check("щелчок в «Моих станциях» включает эфир", not P.isTrack)),
    # повторный щелчок по карточке во время эфира — по-прежнему пауза
    (29000, lambda: (win.setProperty("page", "home"))),
    (30000, lambda: (click_item(find("StationCard", lambda it: it.property("uuid") == "soma-mp3")[0]))),
    (31500, lambda: check("щелчок по играющей станции ставит паузу", P.state == "paused")),
    # «Слушать» у идущей записи: станция пишется, а в плеере играет запись с диска
    (32000, lambda: (P.toggle(), R.startStation(dict(MP3), "full"))),
    (34000, start_listen),
    (36000, lambda: win.setProperty("page", "recordings")),
    (37000, lambda: (win.grabWindow().save(str(OUT / "81_listen_button.png")), click_listen())),
    (39000, lambda: (check("«Слушать» у идущей записи включает эфир", not P.isTrack and P.station.get("uuid") == "soma-mp3"),
                     check("кнопка «Слушать» скрыта, когда станция уже играет", not listen_buttons()))),
    (39500, lambda: win.setProperty("page", "home")),
    (40500, lambda: (start_listen())),
    (42500, lambda: win.grabWindow().save(str(OUT / "80_recording_playing_panel.png"))),
    (43000, lambda: (R.stopAll(), print("RESULT", "FAIL" if fails else "ALL OK", fails))),
    (44000, a.quit),
]
for ms, fn in steps:
    QTimer.singleShot(ms, fn)
QTimer.singleShot(55000, a.quit)
sys.exit(qapp.exec())
