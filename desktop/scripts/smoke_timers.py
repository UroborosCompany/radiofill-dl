"""Смоук этапа 5.3: ⏮/⏭ по «Моим станциям», таймер сна, будильник (проверка), мини-плеер, панель в плеере.

Запуск: xvfb-run -a -s "-screen 0 1600x1000x24" python3 -u scripts/smoke_timers.py
"""
import os
import subprocess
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
from PySide6.QtGui import QWheelEvent  # noqa: E402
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
win.resize(1080, 760)
P, T, M, L = a.player, a.timers, a.mini, a.library
ST1 = {"uuid": "soma-gs", "name": "SomaFM Groove Salad", "url": "https://ice1.somafm.com/groovesalad-128-mp3",
       "favicon": "", "tags": "ambient", "countrycode": "US"}
ST2 = {"uuid": "soma-df", "name": "SomaFM Drone Zone", "url": "https://ice1.somafm.com/dronezone-128-mp3",
       "favicon": "", "tags": "ambient", "countrycode": "US"}
fails = []
shot_n = [0]


def check(name, cond):
    print(("OK   " if cond else "FAIL ") + name, flush=True)
    if not cond:
        fails.append(name)


def shot(name, w=None):
    shot_n[0] += 1
    (w or win).grabWindow().save(str(OUT / f"t{shot_n[0]:02d}_{name}.png"))


def wait(ms):
    end = time.monotonic() + ms / 1000
    while time.monotonic() < end:
        qapp.processEvents()
        time.sleep(0.01)


def wait_for(cond, ms=15000):
    end = time.monotonic() + ms / 1000
    while time.monotonic() < end:
        if cond():
            return True
        qapp.processEvents()
        time.sleep(0.02)
    return cond()


def key(k, w=None):
    wid = str(int((w or win).winId()))
    subprocess.Popen(["xdotool", "windowfocus", "--sync", wid, "key", "--window", wid, "--clearmodifiers", k])
    wait(700)


def find(cls, pred=lambda it: True, root=None):
    out = []

    def walk(it):
        if it.metaObject().className().startswith(cls) and it.isVisible() and pred(it):
            out.append(it)
        for c in it.childItems():
            walk(c)
    ci = (root or win).contentItem()
    walk(ci.parentItem() or ci)      # корень окна: и страницы, и всплывающие окна (Overlay)
    return out


def click_item(it, w=None, double=False):
    p = it.mapToScene(QPointF(it.width() / 2, it.height() / 2))
    pt = QPoint(int(p.x()), int(p.y()))
    if double:
        QTest.mouseDClick(w or win, Qt.LeftButton, Qt.NoModifier, pt)
    else:
        QTest.mouseClick(w or win, Qt.LeftButton, Qt.NoModifier, pt)
    wait(250)


def by_text(cls, text, root=None):
    return find(cls, lambda it: it.property("text") == text, root)


def mini_window():
    for w in qapp.topLevelWindows():
        if w.objectName() == "miniPlayer":
            return w
    return None


def main():
    wait(1500)
    # ---------- ⏮ / ⏭ по «Моим станциям» ----------
    L.toggleFavorite(ST1)
    L.toggleFavorite(ST2)
    P.playStation(ST1)
    wait(500)
    check("радио: ⏭ доступна при двух станциях в «Мои станции»", P.hasNext and P.hasPrev)
    P.next()
    check("⏭ переключает на следующую станцию", P.station.get("uuid") == "soma-df")
    P.next()
    check("⏭ по кругу возвращается к первой", P.station.get("uuid") == "soma-gs")
    P.prev()
    check("⏮ — предыдущая (по кругу)", P.station.get("uuid") == "soma-df")
    wait_for(lambda: P.state == "playing", 15000)
    check("станция играет", P.state == "playing")
    wait(1500)
    shot("bar_1080")

    # ---------- кнопки в плеере ----------
    check("кнопка будильника в плеере видна", bool(find("IconButton", lambda it: it.objectName() == "alarmButton")))
    check("кнопка мини-плеера в плеере видна", bool(find("IconButton", lambda it: it.objectName() == "miniButton")))
    check("таймера сна больше нет", not hasattr(T, "startSleep"))

    # ---------- будильник: редактор ----------
    btn = find("IconButton", lambda it: it.objectName() == "alarmButton")
    if btn:
        click_item(btn[0])
    wait(500)
    shot("alarm_list_empty")
    add = by_text("PillButton", "Добавить")
    check("окно будильников: «Добавить»", bool(add))
    if add:
        click_item(add[0])
    wait(500)
    check("редактор будильника открыт", bool(find("", lambda it: it.property("text") == "Новый будильник")))
    shot("alarm_editor")
    save = by_text("PillButton", "Добавить")
    if save:
        click_item(save[0])
    wait(400)
    check("будильник сохранён", len(T.alarms) == 1 and T.alarms[0]["time"] == "07:00")
    check("текст «Будильник: …» появился", T.nextAlarmText.startswith("Будильник:"))
    shot("alarm_list")
    close = by_text("PillButton", "Закрыть")
    if close:
        click_item(close[0])

    # ---------- будильник: звонок (проверка) ----------
    P.setVolume(50)
    T.testAlarm({"label": "Подъём", "source": {"kind": "station", "station": ST1}, "volume": 33})
    wait(300)
    check("звонит: окно будильника", T.ringing and bool(find("", lambda it: it.property("text") == "Подъём")))
    check("громкость будильника 33 %", abs(P.volume - 33) < 0.01)
    check("звук начинается тихо", a.engine_audio._master < 0.2)
    shot("alarm_ring")
    wait_for(lambda: P.state == "playing", 15000)
    wait(6000)
    m1 = a.engine_audio._master
    check(f"громкость нарастает ({m1:.2f})", 0.15 < m1 < 1.0)
    sn = find("", lambda it: str(it.property("text")).startswith("Отложить на"))
    if sn:
        click_item(sn[0])
    wait(400)
    check("«Отложить» — окно скрыто, проверка не откладывается", not T.ringing and not T.snoozed)
    wait(1200)
    check("после «Отложить» множитель громкости восстановлен", abs(a.engine_audio._master - 1.0) < 1e-6)

    # ---------- мини-плеер ----------
    P.playStation(ST2)
    wait_for(lambda: P.state == "playing", 15000)
    M.open()
    wait(800)
    mw = mini_window()
    check("мини-плеер открыт", mw is not None and mw.isVisible())
    check("главное окно спрятано", not win.isVisible())
    if mw:
        check("размер карточки 380×110", (mw.width(), mw.height()) == (380, 110))
        wait(600)
        shot("mini_card", mw)
        v0 = P.volume
        pos = QPointF(200, 30)
        ev = QWheelEvent(pos, mw.mapToGlobal(pos), QPoint(0, 0), QPoint(0, 120), Qt.NoButton, Qt.NoModifier,
                         Qt.NoScrollPhase, False)
        QApplication.sendEvent(mw, ev)
        wait(200)
        check("колесо над мини-плеером: +1 %", abs(P.volume - (v0 + 1)) < 0.01)
        shot("mini_card_wheel", mw)
        M.setCompact(True)
        wait(500)
        check("полоска 320×48", (mw.width(), mw.height()) == (320, 48))
        shot("mini_strip", mw)
        M.setCompact(False)
        a.settings.theme = "light"
        wait(600)
        shot("mini_card_light", mw)
        a.settings.theme = "dark"
        wait(300)
        # двойной клик по пустому месту → главное окно
        QTest.mouseDClick(mw, Qt.LeftButton, Qt.NoModifier, QPoint(200, 22))
        wait(600)
        check("двойной клик: мини-плеер закрыт", not mw.isVisible() and not M.active)
        check("двойной клик: главное окно показано", win.isVisible())

    # ---------- мини-плеер сам: сворачивание / закрытие, когда играет ----------
    wait_for(lambda: P.isPlaying, 10000)
    win.showMinimized()
    wait(900)
    check("свернули окно при игре → мини-плеер", M.active and mw.isVisible() and not win.isVisible())
    M.close()
    wait(700)
    check("из мини-плеера окно вернулось не свёрнутым", win.isVisible() and
          not (win.windowStates() & Qt.WindowState.WindowMinimized))
    win.close()
    wait(700)
    check("закрыли окно при игре → мини-плеер", M.active and not win.isVisible())
    M.close()
    wait(500)
    P.toggle()                    # пауза
    wait_for(lambda: P.state == "paused", 3000)
    win.showMinimized()
    wait(800)
    check("на паузе свернули → мини-плеер НЕ появляется", not M.active)
    a.show_window()
    wait(500)
    a.settings.miniOnHide = False
    P.toggle()
    wait_for(lambda: P.isPlaying, 5000)
    win.showMinimized()
    wait(800)
    check("настройка выключена → мини-плеер не появляется", not M.active)
    a.show_window()
    a.settings.miniOnHide = True
    wait(500)
    # ✕ на мини-плеере без трея → выход (подменяем выход, чтобы смоук не закрылся)
    quits = []
    a.quit = lambda: quits.append(1)
    M.open()
    wait(500)
    xb = find("IconButton", lambda it: it.property("icon") == "close", mw)
    check("на мини-плеере есть ✕", bool(xb))
    if xb:
        click_item(xb[0], mw)
    check("✕ без трея → выход", quits == [1])
    a.show_window()
    wait(400)

    # ---------- настройки ----------
    win.resize(1320, 840)
    key("ctrl+5")
    page = find("Flickable", lambda it: it.objectName() == "settingsPage")
    if page:
        page[0].setProperty("contentY", max(0.0, page[0].property("contentHeight") - page[0].height()))
    wait(600)
    check("настройки: раздел «Windows»", bool(find("", lambda it: it.property("text") == "Windows")))
    shot("settings_windows")

    print(f"\nИТОГО: {'всё OK' if not fails else str(len(fails)) + ' ошибок: ' + ', '.join(fails)}", flush=True)
    qapp.exit(1 if fails else 0)


QTimer.singleShot(200, main)
code = qapp.exec()
a.shutdown()
sys.exit(code)
