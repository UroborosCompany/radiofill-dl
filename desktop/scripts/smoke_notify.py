"""Смоук этапа 6: уведомления в углу экрана — показ, положение, стопка, ✕, наведение, ⭐, условия, мини-плеер, настройки.

Запуск: xvfb-run -a -s "-screen 0 1600x1000x24" python3 -u scripts/smoke_notify.py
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

from PySide6.QtCore import QPoint, QPointF, QRect, Qt  # noqa: E402
from PySide6.QtGui import QGuiApplication  # noqa: E402
from PySide6.QtTest import QTest  # noqa: E402
from PySide6.QtWidgets import QApplication  # noqa: E402

from app.main import Application, setup_logging  # noqa: E402
from app.ui.bridge import notify_controller as nc  # noqa: E402
from app.utils import async_runner  # noqa: E402

OUT = Path(os.environ.get("SMOKE_OUT", "/tmp/rf_shots"))
OUT.mkdir(parents=True, exist_ok=True)
setup_logging()
qapp = QApplication(sys.argv)
async_runner.init()
a = Application(qapp)
win = a.window
win.resize(1180, 800)
P, N, S, M, H = a.player, a.notify, a.settings, a.mini, a.heard
ST1 = {"uuid": "soma-gs", "name": "SomaFM Groove Salad", "url": "https://ice1.somafm.com/groovesalad-128-mp3",
       "favicon": "", "tags": "ambient", "countrycode": "US"}
fails = []
shot_n = [0]


def check(name, cond):
    print(("OK   " if cond else "FAIL ") + name, flush=True)
    if not cond:
        fails.append(name)


def shot(name, w=None):
    shot_n[0] += 1
    (w or win).grabWindow().save(str(OUT / f"n{shot_n[0]:02d}_{name}.png"))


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


def nwins():
    return sorted((w for w in qapp.topLevelWindows() if w.objectName().startswith("notifyWindow")),
                  key=lambda w: w.objectName())


def shown():
    return [w for w in nwins() if w.isVisible()]


def card_rect(w):
    return QRect(w.x() + nc.PAD, w.y() + nc.PAD, nc.CARD_W, nc.CARD_H)


def find_in(w, pred):
    out = []

    def walk(it):
        if it.isVisible() and pred(it):
            out.append(it)
        for c in it.childItems():
            walk(c)
    walk(w.contentItem())
    return out


def click_in(w, it):
    p = it.mapToScene(QPointF(it.width() / 2, it.height() / 2))
    QTest.mouseClick(w, Qt.LeftButton, Qt.NoModifier, QPoint(int(p.x()), int(p.y())))
    wait(250)


def icon_btn(w, icon):
    return find_in(w, lambda it: it.metaObject().className().startswith("IconButton") and it.property("icon") == icon)


def wait_gone(ms=4000):
    return wait_for(lambda: not shown(), ms)


def main():
    wait(1200)
    area = QGuiApplication.primaryScreen().availableGeometry()
    check("окон-слотов уведомлений три", len(nwins()) == 3)
    check("ничего не показано при запуске", not shown())

    # ---------- пример ----------
    S.notifyDuration = 3
    N.test()
    wait(500)
    sw = shown()
    check(f"«Показать пример» — одно уведомление ({len(sw)}, {N.items()})", len(sw) == 1)
    if sw:
        w = sw[0]
        exp = nc.layout_positions(area, "br", 1)[0]
        check(f"правый нижний угол ({card_rect(w).x()},{card_rect(w).y()}) == {exp}",
              (card_rect(w).x(), card_rect(w).y()) == exp)
        check("окно без фокуса и поверх остальных",
              bool(w.flags() & Qt.WindowDoesNotAcceptFocus) and bool(w.flags() & Qt.WindowStaysOnTopHint))
        check("показ без активации (Windows)", w.property("_q_showWithoutActivating") is True)
        check("главное окно не потеряло фокус", not w.isActive())
        shot("example", w)
    check("исчезает само через ~3 с", wait_gone(4500))

    # ---------- радио: смена песни при спрятанном окне ----------
    P.playStation(ST1)
    wait_for(lambda: P.state == "playing", 15000)
    check("станция играет", P.state == "playing")
    a.engine_audio.metadataChanged.disconnect(P._on_meta)    # названия песен подаём сами — настоящие мешают
    S.notifyDuration = 6
    N.clear()
    wait(300)
    win.hide()
    wait(300)
    check("окно спрятано → состояние hidden", a._window_state() == "hidden")
    P._on_meta("Boards of Canada - Roygbiv")
    check("уведомление о песне появилось (после паузы ~1,5 с)", wait_for(lambda: len(shown()) == 1, 4000))
    sw = shown()
    if sw:
        w = sw[0]
        d = N.items()[0]
        check("вид radio, название и исполнитель", (d["kind"], d["title"], d["subtitle"]) ==
              ("radio", "Roygbiv", "Boards of Canada"))
        check("заголовок «В эфире · станция»", d["header"] == "В эфире · SomaFM Groove Salad")
        wait(400)
        shot("radio", w)
        star = icon_btn(w, "star")
        check("кнопка ⭐ видна", bool(star))
        if star:
            click_in(w, star[0])
            check("⭐ отмечает песню из уведомления", H.isStarred("Boards of Canada", "Roygbiv"))
            wait(300)
            check("иконка стала ★", bool(icon_btn(w, "starFill")))
            shot("radio_starred", w)
        # та же песня снова (переподключение) — не повторять
        N.clear()
        wait(200)
        P._on_meta("")
        P._on_meta("Boards of Canada - Roygbiv")
        wait(2200)
        check("повтор той же песни не объявляется", not shown())

    # ---------- наведение мыши держит уведомление ----------
    S.notifyDuration = 2
    P._on_meta("Tycho - Awake")
    check("новая песня — уведомление", wait_for(lambda: len(shown()) == 1, 4000))
    sw = shown()
    if sw:
        w = sw[0]
        QTest.mouseMove(w, QPoint(nc.PAD + 150, nc.PAD + 40))
        wait(3500)
        check("мышь над карточкой — не исчезает", w.isVisible())
        QTest.mouseMove(w, QPoint(2, 2))      # поле вокруг карточки — мышь ушла с неё
        wait(100)
        QTest.mouseMove(win if win.isVisible() else w, QPoint(-50, -50))
        check("мышь ушла — исчезает", wait_gone(5000))

    # ---------- стопка и ✕ ----------
    S.notifyDuration = 20
    N.on_song_saved({"id": 0, "artist": "Tycho", "title": "Awake", "station": {"name": "SomaFM Groove Salad"}})
    N.post("track", {"header": "YouTube Music", "title": "Midnight City", "subtitle": "M83 · Hurry Up, We're Dreaming",
                     "art": "", "artName": "Midnight City", "artKind": "cover", "videoId": "x"}, key="yt-demo", force=True)
    N.info("Программа работает в трее", "Открыть — щелчок по значку, выход — через его меню")
    wait(700)
    sw = shown()
    check("стопка из трёх", len(sw) == 3)
    ys = sorted(card_rect(w).y() for w in sw)
    exp = sorted(y for _, y in nc.layout_positions(area, "br", 3))
    check(f"стопка растёт вверх от угла {ys} == {exp}", ys == exp)
    for w in sw:
        shot("stack_" + (N.slots[int(w.objectName()[-1])].get("kind") or "?"), w)
    nearest = min(sw, key=lambda w: -w.y())                 # самое нижнее = самое новое (info)
    check("самое новое — у угла", N.slots[int(nearest.objectName()[-1])].get("kind") == "info")
    QTest.mouseMove(nearest, QPoint(nc.PAD + 200, nc.PAD + 30))
    wait(300)
    xb = icon_btn(nearest, "close")
    check("✕ на карточке", bool(xb))
    if xb:
        click_in(nearest, xb[0])
        wait(900)
        sw = shown()
        check("✕ закрыл одно — осталось два", len(sw) == 2)
        ys = sorted(card_rect(w).y() for w in sw)
        exp = sorted(y for _, y in nc.layout_positions(area, "br", 2))
        check(f"стопка сдвинулась к углу {ys} == {exp}", ys == exp)
    N.clear()
    wait(300)

    # ---------- угол: левый верхний ----------
    S.notifyCorner = "tl"
    N.test()
    wait(500)
    sw = shown()
    check("левый верхний угол", bool(sw) and (card_rect(sw[0]).x(), card_rect(sw[0]).y()) ==
          (area.x() + nc.MARGIN, area.y() + nc.MARGIN))
    N.clear()
    S.notifyCorner = "br"
    wait(300)

    # ---------- мини-плеер: уведомление не закрывает его ----------
    M.open()
    wait(700)
    mw = next((w for w in qapp.topLevelWindows() if w.objectName() == "miniPlayer"), None)
    P._on_meta("Bonobo - Kerala")
    check("при мини-плеере уведомление есть", wait_for(lambda: len(shown()) == 1, 4000))
    sw = shown()
    if sw and mw:
        check("не перекрывает мини-плеер", not mw.geometry().intersects(card_rect(sw[0])))
        check("стоит прямо над ним", card_rect(sw[0]).bottom() < mw.geometry().top())
        # мини-плеер передвинули — карточка следует за ним (v0.11.1)
        before = card_rect(sw[0])
        area = QGuiApplication.primaryScreen().availableGeometry()
        mw.setY(mw.y() - 260)
        wait(900)
        after = card_rect(shown()[0]) if shown() else before
        check("мини-плеер передвинули — уведомление переставлено", after.y() != before.y()
              and not mw.geometry().intersects(after))
        mw.setPosition(area.x() + 40, area.y() + 40)       # увели в другой угол — карточка возвращается в свой
        wait(900)
        back = card_rect(shown()[0]) if shown() else before
        check("мини-плеер ушёл из угла — уведомление снова в углу",
              back.y() + back.height() >= area.y() + area.height() - 60)
    S.notifyHideWithMini = True
    N.clear()
    P._on_meta("Bonobo - Cirrus")
    wait(2200)
    check("«не показывать при мини-плеере» работает", not shown())
    S.notifyHideWithMini = False

    # ---------- щелчок по карточке открывает окно ----------
    N.test()
    wait(500)
    sw = shown()
    if sw:
        QTest.mouseClick(sw[0], Qt.LeftButton, Qt.NoModifier, QPoint(nc.PAD + 150, nc.PAD + 30))
        wait(800)
        check("щелчок по карточке — главное окно открыто", win.isVisible() and not M.active)
        check("и уведомление ушло", wait_gone(2000))

    # ---------- окно активно: «когда окно не активно» молчит ----------
    win.requestActivate()
    wait(500)
    st = a._window_state()
    print("     состояние окна:", st)
    if st == "active":
        P._on_meta("Nils Frahm - Says")
        wait(2200)
        check("окно в фокусе — уведомлений нет", not shown())
        S.notifyWhen = "always"
        P._on_meta("Nils Frahm - Re")
        check("«Всегда» — показывает и при активном окне", wait_for(lambda: len(shown()) == 1, 4000))
        S.notifyWhen = "inactive"
        N.clear()

    # ---------- запись: щелчок → «Записи» ----------
    N.on_song_saved({"id": 0, "artist": "Tycho", "title": "Awake", "station": {"name": "SomaFM Groove Salad"}})
    wait(100)
    if not shown():
        N.post("record", {"header": "Записано · SomaFM Groove Salad", "title": "Awake", "subtitle": "Tycho",
                          "art": "", "artName": "SomaFM Groove Salad", "artKind": "station", "recId": 0},
               key="record", force=True)
    wait(500)
    sw = shown()
    if sw:
        QTest.mouseClick(sw[0], Qt.LeftButton, Qt.NoModifier, QPoint(nc.PAD + 150, nc.PAD + 30))
        wait(600)
        check("щелчок по «Записано» открывает «Записи»", win.property("page") == "recordings")

    # ---------- светлая тема ----------
    S.theme = "light"
    wait(300)
    N.test()
    wait(600)
    sw = shown()
    if sw:
        shot("light", sw[0])
    N.clear()
    S.theme = "dark"

    # ---------- настройки ----------
    a.app.openPage("settings")
    wait(800)
    sp = None

    def walk(it):
        nonlocal sp
        if it.objectName() == "settingsPage":
            sp = it
        for c in it.childItems():
            walk(c)
    walk(win.contentItem())
    if sp is not None:
        sec = None

        def walk2(it):
            nonlocal sec
            if it.property("text") == "Уведомления" and it.metaObject().className().startswith("Section"):
                sec = it
            for c in it.childItems():
                walk2(c)
        walk2(sp)
        if sec is not None:
            sp.setProperty("contentY", max(0, sec.y() - 8))
        wait(500)
        check("раздел «Уведомления» в настройках", sec is not None)
        shot("settings")
        picker = []

        def walk3(it):
            if it.objectName() == "notifyCornerPicker":
                picker.append(it)
            for c in it.childItems():
                walk3(c)
        walk3(sp)
        check("схема углов экрана есть", bool(picker))
        if picker:
            pk = picker[0]
            p = pk.mapToScene(QPointF(20, 12))           # левый верхний прямоугольник
            QTest.mouseClick(win, Qt.LeftButton, Qt.NoModifier, QPoint(int(p.x()), int(p.y())))
            wait(600)
            check("щелчок по углу схемы — notifyCorner = tl и пример", S.notifyCorner == "tl" and len(shown()) == 1)
            shot("settings_tl")
            N.clear()
            S.notifyCorner = "br"

    print("\nИТОГ:", "всё OK" if not fails else f"ошибок: {len(fails)}: {fails}", flush=True)
    a.quit()


main()
os._exit(1 if fails else 0)
