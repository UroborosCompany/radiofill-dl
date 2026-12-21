"""Этап 7.3: аккаунт YouTube Music — проверка в окне программы.

Настоящий Google-вход здесь не пройти, поэтому: окно входа запускается по-настоящему (отдельный процесс
QtWebEngine) и закрывается «Отменой»; затем вход подставляется (данные медиатеки — из анонимного
поиска YouTube Music, чтобы были настоящие обложки), проверяются «Моя медиатека», карточка аккаунта,
лайки и выход.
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
os.environ.setdefault("RADIOFILL_NO_KEYRING", "1")
os.environ["QT_QUICK_CONTROLS_STYLE"] = "Basic"

from PySide6.QtCore import QPoint, QPointF, Qt, QTimer  # noqa: E402
from PySide6.QtTest import QTest  # noqa: E402
from PySide6.QtWidgets import QApplication  # noqa: E402

from app.main import Application, setup_logging  # noqa: E402
from app.ui.bridge import account_controller as ac  # noqa: E402
from app.utils import async_runner  # noqa: E402

OUT = Path(os.environ.get("SMOKE_OUT", "/tmp/rf_shots"))
OUT.mkdir(parents=True, exist_ok=True)
setup_logging()
qapp = QApplication(sys.argv)
async_runner.init()
a = Application(qapp)
win = a.window
win.resize(1400, 900)
A, C = a.account, a.catalog
fails = []
COOKIE = "SID=s; SAPISID=sap; __Secure-3PAPISID=sap3"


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


def nav(page):
    win.setProperty("page", page)


# ---- данные «медиатеки» из анонимного поиска (настоящие обложки)
print("готовлю данные…", flush=True)
q = "Daft Punk"
albums = C.search(q, "albums", 10)[:8]
artists = C.search("electronic", "artists", 10)[:8]
pls = C.search("chill mix", "playlists", 10)[:6]
for i, p in enumerate(pls):
    p["editable"] = i < 2
tracks = C.search(q, "tracks", 20)[:12]
LIB = {"liked": {"kind": "playlist", "browseId": "LM", "title": "Понравившиеся", "subtitle": "128 треков",
                 "thumb": tracks[0]["thumb"], "cover": tracks[0]["cover"], "special": "liked"},
       "playlists": pls, "albums": albums, "artists": artists, "history": tracks}
rated = []


class Probe:
    def set_auth(self, h):
        pass

    def account_info(self):
        return {"name": "Иван Петров", "handle": "@ivanp", "photo": artists[0]["thumb"] if artists else ""}


ac.Catalog = lambda *a_, **k: Probe()
C.library = lambda: LIB
C.account_info = Probe().account_info
C.rate = lambda vid, like: rated.append((vid, like))
C.home = lambda limit=8: []          # не ходить за главной с поддельным входом


def step1():
    nav("settings")
    QTimer.singleShot(800, step2)


def step2():
    card = find("accountCard")
    check("карточка аккаунта в «Настройки → YouTube Music»", bool(card))
    if card:
        flick = card[0].parentItem()
        while flick is not None and flick.property("contentY") is None:
            flick = flick.parentItem()
        if flick is not None:
            y = card[0].mapToItem(flick.property("contentItem"), QPointF(0, 0)).y()
            flick.setProperty("contentY", max(0.0, y - 80))
    btn = find("accSignIn")
    check("кнопка «Войти» видна без входа", bool(btn))
    check("встроенный браузер найден", A.webEngine)
    QTimer.singleShot(400, lambda: (shot("a1_settings_signed_out.png"), click(btn[0]) if btn else None,
                                    QTimer.singleShot(9000, step3)))


def step3():
    check("окно входа запущено (busy)", A.busy and A._proc is not None)
    shot("a2_settings_busy.png")
    A.cancelSignIn()
    QTimer.singleShot(2500, step4)


def step4():
    check("«Отмена» — окно входа закрыто, без ошибки", not A.busy and A._proc is None and A.error == "")
    A.login_result({"ok": True, "cookie": COOKIE, "authuser": "0", "userAgent": "UA"})
    QTimer.singleShot(1500, step5)


def step5():
    check("вошли: имя из аккаунта", A.signedIn and A.name == "Иван Петров")
    check("Catalog получил вход", C.signed_in)
    check("свои плейлисты для меню «Добавить в плейлист»", len(A.myPlaylists) == 2)
    check("данные входа сохранены", ac.AccountStore().load() is not None)
    shot("a3_settings_signed_in.png")
    nav("youtube")
    QTimer.singleShot(2500, step6)


def step6():
    check("YouTube: «Моя медиатека»", bool(find("libraryColumn")))
    check("YouTube: полка плейлистов (Понравившиеся + свои)", bool(find("libPlaylists")))
    shot("a4_youtube_library.png")
    t = dict(tracks[1])
    a.playlists.toggleLike(t)
    a.playlists.toggleLike(t)
    QTimer.singleShot(600, step7)


def step7():
    check("♡ → лайк и снятие лайка на YouTube Music", rated == [(tracks[1]["videoId"], True), (tracks[1]["videoId"], False)])
    a.app.trackMenu(tracks[2], {})
    QTimer.singleShot(700, step7b)


def step7b():
    from PySide6.QtCore import QMetaObject, QObject
    m = win.findChild(QObject, "addToMenu")
    if m is not None:
        QMetaObject.invokeMethod(m, "open")
    QTimer.singleShot(500, lambda: step7c(m))


def step7c(m):
    from PySide6.QtCore import Q_ARG, Q_RETURN_ARG, QMetaObject
    texts = []
    if m is not None:
        for i in range(int(m.property("count") or 0)):
            it = QMetaObject.invokeMethod(m, "itemAt", Qt.DirectConnection, Q_RETURN_ARG("QQuickItem*"), Q_ARG(int, i))
            if it is not None and it.isVisible() and it.property("text"):
                texts.append(it.property("text"))
    print("подменю:", texts, flush=True)
    check("подменю: «Новый плейлист на YouTube Music…» и свои плейлисты YouTube Music",
          "Новый плейлист на YouTube Music…" in texts and all(p["title"] in texts for p in pls[:2])
          and pls[2]["title"] not in texts)
    shot("a5_track_menu.png")
    QTest.keyClick(win, Qt.Key_Escape)
    QTimer.singleShot(300, step8)


def step8():
    A.signOut()
    QTimer.singleShot(700, step9)


def step9():
    check("выход: медиатека скрыта", not find("libraryColumn") and not A.signedIn and not C.signed_in)
    check("выход: данные входа удалены", ac.AccountStore().load() is None)
    shot("a6_youtube_signed_out.png")
    print("ИТОГ:", "всё хорошо" if not fails else f"ошибок {len(fails)}: {fails}", flush=True)
    a.quit()
    QTimer.singleShot(500, lambda: qapp.exit(1 if fails else 0))


QTimer.singleShot(1500, step1)
QTimer.singleShot(80000, lambda: (print("TIMEOUT", flush=True), qapp.exit(2)))
sys.exit(qapp.exec())
