"""Точка входа RadioFill DL: создаёт ядро, контроллеры, QML-интерфейс и значок в трее."""

from __future__ import annotations

import faulthandler
import logging
import os
import sys
import time
from logging.handlers import RotatingFileHandler

from PySide6.QtCore import QCoreApplication, QObject, Qt, QtMsgType, QTimer, QUrl, qInstallMessageHandler
from PySide6.QtGui import QGuiApplication
from PySide6.QtQml import QQmlApplicationEngine
from PySide6.QtQuick import QQuickWindow
from PySide6.QtWidgets import QApplication, QMessageBox

from . import APP_ID, APP_NAME, USER_AGENT, VERSION, WIN_APP_ID
from .paths import base_dir, data_dir, qml_dir
from .services import qt_dlls
from .utils import async_runner
from . import i18n
from .i18n import tr

log = logging.getLogger("radiofill")


def setup_logging() -> None:
    fmt = logging.Formatter("%(asctime)s %(levelname)-7s %(name)s: %(message)s")
    root = logging.getLogger()
    root.setLevel(logging.INFO)
    try:
        fh = RotatingFileHandler(data_dir() / "radiofill.log", maxBytes=1_000_000, backupCount=2, encoding="utf-8")
        fh.setFormatter(fmt)
        root.addHandler(fh)
    except OSError:
        pass
    if sys.stderr:
        sh = logging.StreamHandler()
        sh.setFormatter(fmt)
        root.addHandler(sh)

    def excepthook(et, ev, tb):
        logging.getLogger("radiofill").critical(tr("Необработанная ошибка"), exc_info=(et, ev, tb))

    sys.excepthook = excepthook
    setup_crash_log()
    qInstallMessageHandler(_qt_message_handler)


_crash_file = None
_QT_NOISE = ("QQuickImage", "Failed to get image from provider", "QFont::", "Populating font family aliases")


def setup_crash_log() -> None:
    """Аварийные падения внутри Qt/libmpv (access violation и т.п.) Python не ловит.
    faulthandler хотя бы запишет, в какой строке Python это случилось — в crash.log рядом с журналом."""
    global _crash_file
    try:
        path = data_dir() / "crash.log"
        if path.exists() and path.stat().st_size > 512_000:
            path.unlink()
        _crash_file = open(path, "a", encoding="utf-8", buffering=1)  # noqa: SIM115
        _crash_file.write(f"\n=== запуск {time.strftime('%Y-%m-%d %H:%M:%S')}, версия {VERSION} ===\n")
        faulthandler.enable(file=_crash_file, all_threads=True)
    except OSError:
        if sys.stderr:
            faulthandler.enable()


def _qt_message_handler(mode, context, message) -> None:
    qlog = logging.getLogger("qt")
    if mode == QtMsgType.QtFatalMsg:
        qlog.critical("FATAL: %s (%s:%s)", message, context.file, context.line)
        if _crash_file:
            _crash_file.write(f"Qt FATAL: {message}\n")
            _crash_file.flush()
    elif mode == QtMsgType.QtCriticalMsg:
        qlog.error("%s", message)
    elif mode == QtMsgType.QtWarningMsg:
        if not any(n in message for n in _QT_NOISE):
            qlog.warning("%s", message)
    elif mode == QtMsgType.QtInfoMsg:
        qlog.info("%s", message)


MPV_HELP_FROZEN = tr("Не удалось загрузить библиотеку воспроизведения libmpv.\n\n"
                     "Переустановите программу (установщик RadioFill DL) — файл libmpv-2.dll мог удалить антивирус.\n\n"
                     "Если файл на месте, а ошибка остаётся — обновите драйвер видеокарты\n"
                     "(libmpv нужна системная библиотека vulkan-1.dll из драйвера).\n\n"
                     "Подробности: {err}")
MPV_HELP = MPV_HELP_FROZEN if getattr(sys, "frozen", False) else (
    tr("Не найдена библиотека воспроизведения libmpv.\n\n"
    "Скачайте архив mpv-dev-x86_64-*.7z со страницы\n"
    "https://github.com/shinchiro/mpv-winbuild-cmake/releases\n"
    "и положите файл libmpv-2.dll в папку vendor рядом с программой\n"
    "(или запустите setup.bat ещё раз — он скачает её сам).\n\n"
    "Если файл на месте, а ошибка остаётся — обновите драйвер видеокарты\n"
    "(libmpv нужна системная библиотека vulkan-1.dll из драйвера).\n\n"
    "Подробности: {err}")
)


RUNNING_MUTEX = "RadioFillDL.Running"   # то же имя — AppMutex в installer/radiofill_dl.iss


class QmlLoadError(RuntimeError):
    pass


class Application(QObject):
    def __init__(self, qapp: QApplication) -> None:
        super().__init__()
        self.qapp = qapp
        self._quitting = False

        from .core.db import Database
        from .core.player import AudioEngine
        from .radio.api import RadioBrowser
        from .services import windows
        from .services.tray import Tray
        from .ui.bridge.app_controller import AppController
        from .ui.bridge.eq_controller import EqController
        from .ui.bridge.library import LibraryController
        from .ui.bridge.player_controller import PlayerController
        from .ui.bridge.playlists import PlaylistsController
        from .ui.bridge.youtube_controller import YouTubeController, start_auto_update
        from .youtube import deps
        from .youtube.catalog import Catalog
        from .youtube.resolver import Resolver
        from .ui.bridge.radio_controller import RadioController
        from .ui.bridge.settings import SettingsController
        from .ui.bridge.theme import ThemeController
        from .ui.icons import IconProvider, app_icon

        self.windows = windows
        self.icon = app_icon()
        qapp.setWindowIcon(self.icon)

        self.db = Database(data_dir() / "radiofill.db")
        self.api = RadioBrowser()
        self.engine_audio = AudioEngine(USER_AGENT, ao=os.environ.get("RADIOFILL_AO") or None)

        tray_ok = Tray.available() and os.environ.get("QT_QPA_PLATFORM") != "offscreen"
        self.settings = SettingsController(self.db, self)
        self.theme = ThemeController(self.settings, self)
        self.app = AppController(tray_ok, self)
        from .ui.bridge.update_controller import UpdateController

        self.updater = UpdateController(self.db, self.settings, self.app, self)
        self.library = LibraryController(self.db, self.app, self)
        self.radio = RadioController(self.api, self.library, self.settings, self.app, self)

        # YouTube: скачанные обновления yt-dlp имеют приоритет над встроенными
        try:
            deps.activate()
        except Exception:  # noqa: BLE001
            log.exception("Не удалось подключить обновлённые компоненты YouTube")
        try:
            from .lyrics import vocals_deps

            vocals_deps.activate()          # скачанные numpy / PyAV для «За голосом»
        except Exception:  # noqa: BLE001
            log.exception("Не удалось подключить компоненты «За голосом»")
        self.catalog = Catalog(ui_language=i18n.language(), location=self.settings.get("country") or "")
        self.resolver = Resolver(self.settings.get("audioQuality") or "best")
        self.playlists = PlaylistsController(self.db, self.app, self)
        self.player = PlayerController(self.engine_audio, self.db, self.api, self.library, self.settings,
                                       self.app, self, resolver=self.resolver, catalog=self.catalog,
                                       playlists=self.playlists)
        self.yt = YouTubeController(self.catalog, self.db, self.playlists, self.settings, self.app, self)
        self.yt.set_player(self.player)
        # этап 7.3: аккаунт YouTube Music
        from .ui.bridge.account_controller import AccountController

        self.account = AccountController(self.catalog, self.settings, self.app, self)
        self.playlists.likeToggled.connect(self.account.on_like)
        self.account.signedInChanged.connect(self.yt.on_account_changed)
        self.eq = EqController(self.engine_audio, self.db, self.app, self)
        from .lyrics.service import LyricsService
        from .ui.bridge.lyrics_controller import LyricsController

        self.lyrics = LyricsController(LyricsService(self.db, self.catalog), self.player, self.settings, self.app, self,
                                      resolver=self.resolver)
        from .ui.bridge.heard_controller import HeardController

        self.heard = HeardController(self.db, self.catalog, self.player, self.playlists, self.settings, self.app, self)
        from .ui.bridge.recorder_controller import RecorderController

        self.rec = RecorderController(self.db, self.settings, self.player, self.heard, self.catalog, self.app, self)
        # этап 5.3: будильник, мини-плеер, связь с Windows (SMTC, панель задач)
        from .services.media_integration import MediaIntegration
        from .ui.bridge.mini_controller import MiniController
        from .ui.bridge.timers_controller import TimersController

        self.timers = TimersController(self.db, self.player, self.playlists, self.rec, self.app, self)
        self.mini = MiniController(self.db, self)
        self.media = MediaIntegration(self.player, self.heard, self)
        # этап 6: свои уведомления в углу экрана
        from .ui.bridge.notify_controller import NotifyController

        self.notify = NotifyController(self.settings, self.player, self.app, self)
        self.rec.songSaved.connect(self.notify.on_song_saved)
        # этап 7.2: «Что это за песня?»
        from .ui.bridge.recognize_controller import RecognizeController

        self.recognize = RecognizeController(self.player, self.lyrics, self.settings, self.app, self)
        # смена станции → автопресет и поправка громкости (сигнал приходит до запуска потока)
        self.player.stationChanged.connect(lambda: self.eq.on_station(self.player.station))
        self.player.modeChanged.connect(self._on_mode)
        if self.player.isTrack:
            self.eq.on_track()
        elif self.player.hasStation:
            self.eq.on_station(self.player.station)
        self.app.set_quit_handler(self.quit)

        self.qml = QQmlApplicationEngine()
        self.qml.addImageProvider("icon", IconProvider())
        ctx = self.qml.rootContext()
        for name, obj in (("Theme", self.theme), ("Settings", self.settings), ("App", self.app),
                          ("Library", self.library), ("Radio", self.radio), ("Player", self.player),
                          ("Eq", self.eq), ("YT", self.yt), ("Playlists", self.playlists),
                          ("Lyrics", self.lyrics), ("Heard", self.heard),
                          ("Rec", self.rec), ("Timers", self.timers), ("Mini", self.mini),
                          ("Media", self.media), ("Notify", self.notify), ("Recognize", self.recognize),
                          ("Account", self.account), ("Updater", self.updater)):
            ctx.setContextProperty(name, obj)
        ctx.setContextProperty("AppName", APP_NAME)
        ctx.setContextProperty("ResourcesUrl", QUrl.fromLocalFile(str(base_dir() / "resources")).toString() + "/")
        self.qml.setOutputWarningsToStandardError(False)
        self.qml.warnings.connect(self._qml_warnings)
        self.qml.load(QUrl.fromLocalFile(str(qml_dir() / "Main.qml")))
        if not self.qml.rootObjects():
            raise QmlLoadError(tr("Не удалось загрузить интерфейс (Main.qml)"))
        self.window: QQuickWindow = self.qml.rootObjects()[0]

        self.tray = None
        if tray_ok:
            self.tray = Tray(self.icon, self.player, self.library, self.settings, self.app,
                             self.show_window, self.toggle_window, self.quit, self, notify=self.notify.info)
        self.app.showWindowRequested.connect(self.show_window)
        self.mini.hideMainRequested.connect(self._hide_for_mini)
        self.mini.showMainRequested.connect(self.show_window)
        self.mini.closeRequested.connect(self._close_mini)
        self.window.visibilityChanged.connect(self._on_visibility)
        self.timers.showRequested.connect(self.show_window)
        self.media.attach(qapp, self.window)
        self.notify.set_env(window_state=self._window_state, mini_active=lambda: self.mini.active,
                            mini_rect=self._mini_rect, screen_rect=self._notify_screen, on_activate=self._notify_open)
        # мини-плеер передвинули / свернули в полоску / открыли / закрыли — уведомления обходят его заново
        self._notify_relayout = QTimer(self)
        self._notify_relayout.setSingleShot(True)
        self._notify_relayout.setInterval(120)
        self._notify_relayout.timeout.connect(self.notify.relayout)
        mw = self._mini_window()
        if mw is not None:
            for sig in (mw.xChanged, mw.yChanged, mw.widthChanged, mw.heightChanged, mw.visibleChanged):
                sig.connect(lambda *_: self._notify_relayout.start())
        self.mini.activeChanged.connect(lambda: self._notify_relayout.start())
        self.theme.changed.connect(self.style_title_bar)
        self.window.visibleChanged.connect(lambda v: v and QTimer.singleShot(0, self.style_title_bar))
        self.style_title_bar()
        # значок и «личность» на панели задач — и сразу, и после показа (часть сборок Windows
        # берёт значок кнопки в момент показа окна)
        self._taskbar_done = set()
        self.window.visibleChanged.connect(lambda v: v and QTimer.singleShot(0, self.taskbar_identity))
        if mw is not None:
            mw.visibleChanged.connect(lambda v: v and QTimer.singleShot(0, self.taskbar_identity))
        self.taskbar_identity()

        qapp.aboutToQuit.connect(self.shutdown)
        if self.settings.get("startLastStation") and self.player.hasMedia:
            QTimer.singleShot(800, self.player.playLast)
        self._deps_timer = start_auto_update(self.yt, 20000)
        self.updater.start()

    def _on_mode(self) -> None:
        if self.player.isTrack:
            self.eq.on_track()
        else:
            self.eq.on_station(self.player.station)

    @staticmethod
    def _qml_warnings(warnings) -> None:
        for w in warnings:
            text = w.toString()
            if "QQuickImage" in text:  # битые логотипы станций — обычное дело, заменяются буквой
                log.debug("QML: %s", text)
            else:
                log.warning("QML: %s", text)

    # ---------- окно ----------
    def style_title_bar(self) -> None:
        try:
            self.windows.style_title_bar(int(self.window.winId()), self.theme.isDark,
                                         self.theme.color("bar"), self.theme.color("text"))
        except Exception:  # noqa: BLE001
            log.debug("Не удалось оформить заголовок окна", exc_info=True)

    def taskbar_identity(self) -> None:
        """Windows: окно — «RadioFill DL» со своим значком на панели задач, а не pythonw.exe."""
        if not self.windows.IS_WINDOWS:
            return
        from .paths import base_dir

        ico = base_dir() / "resources" / "icon.ico"
        if not ico.exists():
            return
        for w in (self.window, self._mini_window()):
            if w is None:
                continue
            try:
                hwnd = int(w.winId())
                self.windows.set_window_icon(hwnd, str(ico))
                if hwnd not in self._taskbar_done:
                    self._taskbar_done.add(hwnd)
                    self.windows.set_window_identity(hwnd, WIN_APP_ID, str(ico), self.windows.relaunch_command(),
                                                     APP_NAME)
            except Exception:  # noqa: BLE001
                log.debug("Значок на панели задач", exc_info=True)

    def _hide_for_mini(self) -> None:
        self.window.hide()

    def _on_visibility(self, vis) -> None:
        """Окно свернули, а музыка играет — показать мини-плеер (настройка «Мини-плеер при сворачивании»)."""
        if (vis == QQuickWindow.Visibility.Minimized and self.settings.get("miniOnHide")
                and self.player.isPlaying and not self.mini.active and not self._quitting):
            QTimer.singleShot(0, self.mini.open)

    def _close_mini(self) -> None:
        """✕ на мини-плеере: в трей, если он есть и включено «сворачивать в трей», иначе — выход."""
        if self.tray is not None and self.settings.get("closeToTray"):
            self.mini.dismiss()
            self.app.windowHidden()
        else:
            self.quit()

    # ---------- уведомления ----------
    def _window_state(self) -> str:
        """active — окно на экране и в фокусе; inactive — на экране, но работают в другой программе;
        hidden — свёрнуто, в трее или вместо него мини-плеер."""
        w = self.window
        if self.mini.active or not w.isVisible() or w.visibility() == QQuickWindow.Visibility.Minimized:
            return "hidden"
        return "active" if w.isActive() else "inactive"

    def _mini_window(self):
        if not hasattr(self, "_mini_win"):
            self._mini_win = self.window.findChild(QQuickWindow, "miniPlayer")
        return self._mini_win

    def _mini_rect(self):
        mw = self._mini_window()
        return mw.geometry() if mw is not None and mw.isVisible() else None

    def _notify_screen(self):
        scr = None
        if self.settings.get("notifyScreen") == "window":
            mw = self._mini_window()
            scr = mw.screen() if self.mini.active and mw is not None else self.window.screen()
        scr = scr or QGuiApplication.primaryScreen()
        return scr.availableGeometry()

    def _notify_open(self, d) -> None:
        self.show_window()
        if d.get("kind") == "record":
            self.app.openPage("recordings")

    def show_window(self) -> None:
        self.mini.dismiss()
        w = self.window
        if w.windowStates() & Qt.WindowState.WindowMinimized:
            # окно спрятали свёрнутым (мини-плеер) — вернуть в прежнем виде (развёрнутым, если было)
            w.setWindowStates(w.windowStates() & ~Qt.WindowState.WindowMinimized)
        if w.visibility() == QQuickWindow.Visibility.Minimized:
            w.showNormal()
        w.show()
        w.raise_()
        w.requestActivate()

    def toggle_window(self) -> None:
        if self.mini.active:
            self.show_window()
            return
        if self.window.isVisible() and self.window.visibility() != QQuickWindow.Visibility.Minimized:
            self.window.hide()
        else:
            self.show_window()

    # ---------- выход ----------
    def quit(self) -> None:
        if self._quitting:
            return
        self._quitting = True
        if self.app.restartRequested:
            # Новую копию запускаем сразу, а не после остановки: если на выходе что-то зависнет или упадёт,
            # перезапуск всё равно состоится. Новая копия сама дождётся, пока эта завершится.
            respawn()
        self.window.hide()
        self.qapp.quit()

    def shutdown(self) -> None:
        if getattr(self, "_shutdown_done", False):
            return
        self._shutdown_done = True
        log.info("Завершение работы")
        try:
            if self.tray:
                self.tray.hide()
            self.notify.shutdown()
            self.account.shutdown()
            self.lyrics.shutdown()
            self.timers.shutdown()
            self.media.shutdown()
            self.rec.shutdown()
            self.player.shutdown()
        except Exception:  # noqa: BLE001
            log.exception("Ошибка при остановке плеера")
        # Сначала уничтожаем QML (окно и привязки), потом контроллеры —
        # иначе на выходе сыплются предупреждения «Cannot read property … of null».
        try:
            import shiboken6

            self.window.hide()
            if shiboken6.isValid(self.qml):
                shiboken6.delete(self.qml)
        except Exception:  # noqa: BLE001
            log.debug("QML engine delete", exc_info=True)
        try:
            self.updater.apply_on_exit(self.app.restartRequested)
        except Exception:  # noqa: BLE001
            log.exception("Обновление при выходе")
        try:
            self.db.close()
        except Exception:  # noqa: BLE001
            pass
        async_runner.shutdown()
        if _crash_file:
            try:
                _crash_file.write(f"=== нормальный выход {time.strftime('%H:%M:%S')} ===\n")
                _crash_file.flush()
            except Exception:  # noqa: BLE001
                pass


def main() -> int:
    setup_logging()
    log.info("%s %s запускается", APP_NAME, VERSION)
    restarted = wait_previous_instance()
    os.environ.setdefault("QT_QUICK_CONTROLS_STYLE", "Basic")
    QCoreApplication.setApplicationName(APP_NAME)
    QCoreApplication.setOrganizationName(APP_ID)
    QCoreApplication.setApplicationVersion(VERSION)
    QGuiApplication.setHighDpiScaleFactorRoundingPolicy(Qt.HighDpiScaleFactorRoundingPolicy.PassThrough)

    log.info("Python %s · %s", sys.version.split()[0], sys.executable)
    if qt_dlls.is_store_python():
        log.warning("Используется Python из Microsoft Store — рекомендуется Python с python.org")
    qt_dlls.prepare()

    from .services import windows
    windows.set_app_id(WIN_APP_ID)
    if qt_dlls.is_store_python():
        log.info("Python из Microsoft Store: значок на панели задач может остаться значком Python")

    qapp = QApplication(sys.argv)
    from .utils.c_locale import ensure_c_numeric

    ensure_c_numeric()  # libmpv требует числовую локаль «C»
    qapp.setQuitOnLastWindowClosed(False)
    qapp.setApplicationDisplayName(APP_NAME)
    async_runner.init()
    from . import i18n

    i18n.install(qapp)  # английский интерфейс — до загрузки QML
    log.info("Язык интерфейса: %s", i18n.language())

    from .services.single_instance import SingleInstance
    single = SingleInstance("RadioFillDL-" + (os.environ.get("USERNAME") or os.environ.get("USER") or "user"),
                            data_dir() / "instance.json")
    if not os.environ.get("RADIOFILL_ALLOW_MULTI") and not single.acquire():
        log.info("Программа уже запущена — показываем её окно")
        return 0
    windows.mark_running(RUNNING_MUTEX)

    try:
        application = Application(qapp)
    except QmlLoadError as exc:
        log.error("%s\n%s", exc, qt_dlls.report())
        QMessageBox.critical(
            None, APP_NAME,
            tr("{exc}.\n\nЧто можно сделать:\n{v2}\n\nПодробный отчёт записан в\n{v4}").format(exc=exc, v2=qt_dlls.advice(), v4=data_dir() / 'radiofill.log'))
        return 1
    except (OSError, ImportError, AttributeError) as exc:
        log.exception("libmpv не загрузился")
        QMessageBox.critical(None, APP_NAME, MPV_HELP.format(err=exc))
        return 1
    except Exception as exc:  # noqa: BLE001
        log.exception("Ошибка запуска")
        QMessageBox.critical(None, APP_NAME, tr("Не удалось запустить программу:\n{exc}").format(exc=exc))
        return 1

    single.activated.connect(application.show_window)
    if restarted:
        def after_restart() -> None:
            application.window.setProperty("page", "settings")    # туда, где нажали «Перезапустить»
            application.show_window()

        QTimer.singleShot(300, after_restart)
    watchdog = start_watchdog(qapp)
    try:
        rc = qapp.exec()
    finally:
        watchdog.stop()
        faulthandler.cancel_dump_traceback_later()
        single.release()
    return rc


def respawn() -> bool:
    """Запустить новую копию программы тем же способом. Она подождёт, пока эта копия завершится
    (RADIOFILL_RESTART_PID), и только потом займёт «единственный экземпляр»."""
    import subprocess

    if getattr(sys, "frozen", False):
        args = [sys.executable] + sys.argv[1:]
    else:
        exe = sys.executable
        if os.name == "nt" and exe.lower().endswith("python.exe") and os.path.exists(exe[:-10] + "pythonw.exe"):
            exe = exe[:-10] + "pythonw.exe"          # без консольного окна
        args = [exe, os.path.abspath(sys.argv[0])] + sys.argv[1:]
    env = dict(os.environ, RADIOFILL_RESTART_PID=str(os.getpid()))
    kw = {"cwd": os.getcwd(), "env": env, "close_fds": True,
          "stdin": subprocess.DEVNULL, "stdout": subprocess.DEVNULL, "stderr": subprocess.DEVNULL}
    if os.name == "nt":
        detached, new_group, breakaway = 0x00000008, 0x00000200, 0x01000000
        attempts = [detached | new_group | breakaway, detached | new_group, 0]
    else:
        kw["start_new_session"] = True
        attempts = [0]
    for flags in attempts:
        try:
            if os.name == "nt":
                kw["creationflags"] = flags
            proc = subprocess.Popen(args, **kw)
            from .services import windows

            windows.allow_foreground(proc.pid)
            log.info("Перезапуск: PID %s, флаги %#x, %s", proc.pid, flags, args)
            return True
        except OSError as exc:
            log.warning("Перезапуск с флагами %#x не удался: %s", flags, exc)
    log.error("Не удалось перезапустить программу")
    return False


def wait_previous_instance() -> bool:
    """Запуск после «Перезапустить»: дождаться, пока прежняя копия полностью завершится."""
    raw = os.environ.pop("RADIOFILL_RESTART_PID", "")
    if not raw.isdigit():
        return False
    from .services.single_instance import _pid_alive

    pid, t0 = int(raw), time.monotonic()
    while _pid_alive(pid) and time.monotonic() - t0 < 25:
        time.sleep(0.2)
    log.info("Перезапуск: прежняя копия (PID %s) %s за %.1f с", pid,
             "ещё работает" if _pid_alive(pid) else "завершилась", time.monotonic() - t0)
    return True


def start_watchdog(qapp: QApplication) -> QTimer:
    """Если главный поток «замёрзнет» дольше 20 секунд, в crash.log попадёт, где именно —
    с трассировкой всех потоков. Таймер каждые 2 с отодвигает срок."""
    timer = QTimer(qapp)
    timer.setInterval(2000)
    target = _crash_file

    def tick() -> None:
        try:
            if target:
                faulthandler.dump_traceback_later(20, repeat=False, file=target, exit=False)
            else:
                faulthandler.dump_traceback_later(20, repeat=False, exit=False)
        except Exception:  # noqa: BLE001
            pass

    timer.timeout.connect(tick)
    tick()
    timer.start()
    return timer


if __name__ == "__main__":
    sys.exit(main())
