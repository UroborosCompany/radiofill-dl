"""Настройки программы, доступные из QML (хранятся в SQLite)."""

from __future__ import annotations

from typing import Any, Dict

from PySide6.QtCore import Property, QLocale, QObject, Signal

from ...core.db import Database


def _system_country() -> str:
    try:
        code = QLocale.territoryToCode(QLocale.system().territory())
        if code and len(code) == 2:
            return code.upper()
    except Exception:  # noqa: BLE001
        pass
    return "DE"


def _acc(name: str):
    def getter(self) -> Any:
        return self._values[name]

    def setter(self, value: Any) -> None:
        if self._values.get(name) == value:
            return
        self._values[name] = value
        self._db.set_setting("s." + name, value)
        getattr(self, name + "Changed").emit()
        self.changed.emit(name)

    return getter, setter


class SettingsController(QObject):
    changed = Signal(str)

    themeChanged = Signal()
    volumeCurveChanged = Signal()
    fadeEnabledChanged = Signal()
    allowBoostChanged = Signal()
    closeToTrayChanged = Signal()
    countryChanged = Signal()
    countryNameChanged = Signal()
    startLastStationChanged = Signal()
    rightPanelChanged = Signal()
    endlessMixChanged = Signal()
    rememberPositionsChanged = Signal()
    audioQualityChanged = Signal()
    autoUpdateDepsChanged = Signal()
    autoUpdateAppChanged = Signal()
    lyricsModeChanged = Signal()
    lyricsFontSizeChanged = Signal()
    lyricsBlurCoverChanged = Signal()
    radioDelayChanged = Signal()
    returnToRadioChanged = Signal()
    recordDirChanged = Signal()
    recordModeChanged = Signal()
    recordFormatChanged = Signal()
    recordSongTemplateChanged = Signal()
    recordFullTemplateChanged = Signal()
    recordMinSongChanged = Signal()
    recordOffsetChanged = Signal()
    recordIncompleteChanged = Signal()
    recordDuplicatesChanged = Signal()
    recordMaxMinutesChanged = Signal()
    recordMaxMbChanged = Signal()
    recordMaxSessionsChanged = Signal()
    miniOnHideChanged = Signal()
    notifyEnabledChanged = Signal()
    notifyRadioChanged = Signal()
    notifyTrackChanged = Signal()
    notifyRecordChanged = Signal()
    notifyWhenChanged = Signal()
    notifyCornerChanged = Signal()
    notifyScreenChanged = Signal()
    notifyDurationChanged = Signal()
    notifyQuietChanged = Signal()
    notifyHideWithMiniChanged = Signal()
    ytSyncLikesChanged = Signal()
    languageChanged = Signal()

    def __init__(self, db: Database, parent=None) -> None:
        super().__init__(parent)
        self._db = db
        defaults: Dict[str, Any] = {
            "theme": "dark",            # dark | light | system
            "volumeCurve": "natural",   # natural | linear
            "fadeEnabled": True,
            "allowBoost": False,        # разрешить громкость до 150 %
            "closeToTray": True,
            "country": _system_country(),
            "countryName": "",
            "startLastStation": False,
            "rightPanel": True,
            "endlessMix": True,         # когда очередь YouTube кончается — подгружать похожие треки
            "rememberPositions": True,  # помнить позицию в треках длиннее 10 минут
            "audioQuality": "best",     # best | saver
            "autoUpdateDeps": True,     # раз в сутки проверять обновления yt-dlp
            "autoUpdateApp": True,
            "lyricsMode": "words",      # lines | words | vocals
            "lyricsFontSize": 30,       # размер текущей строки, px
            "lyricsBlurCover": True,    # фон текста — размытая обложка
            "returnToRadio": True,      # трек, включённый из эфира, доиграл — вернуться на станцию
            "radioDelay": 0.0,          # радио: на сколько секунд звук отстаёт от смены названия (по умолчанию)
            "recordDir": "",  # папка записей; пусто — Музыка\\RadioFill DL\\Записи
            "recordMode": "songs",  # full | songs | starred — режим по умолчанию (⏺, Ctrl+R)
            "recordFormat": "original",  # original | mp3 | flac | opus (через FFmpeg)
            "recordSongTemplate": "{artist} - {title}",  # имя файла песни
            "recordFullTemplate": "{station} {date} {time}",  # имя файла «Весь эфир»
            "recordMinSong": 60,  # короче — реклама/джингл, не сохраняем (с)
            "recordOffset": 0.0,  # сдвиг точки разреза, с (− раньше, + позже)
            "recordIncomplete": "mark",  # mark | delete | keep — первая/последняя песня сеанса
            "recordDuplicates": "skip",  # skip | number
            "recordMaxMinutes": 0,  # автостоп по времени, мин (0 — нет)
            "recordMaxMb": 0,  # автостоп по размеру, МБ (0 — нет)
            "recordMaxSessions": 3,  # одновременных записей
            "miniOnHide": True,  # свернули/закрыли окно, а музыка играет — показать мини-плеер
            "notifyEnabled": True,  # свои уведомления в углу экрана
            "notifyRadio": True,  # новая песня в эфире
            "notifyTrack": True,  # новый трек YouTube
            "notifyRecord": True,  # песня сохранена из записи
            "notifyWhen": "inactive",  # always | inactive (окно не в фокусе) | hidden (свёрнуто, в трее, мини-плеер)
            "notifyCorner": "br",  # br | bl | tr | tl
            "notifyScreen": "primary",  # primary | window (экран, где окно программы)
            "notifyDuration": 6,  # секунд на экране
            "notifyQuiet": True,  # не показывать поверх полноэкранных игр, фильмов, презентаций
            "notifyHideWithMini": False,  # не показывать, пока открыт мини-плеер
            "ytSyncLikes": True,  # ♡ в программе ставит лайк и в аккаунте YouTube Music (если вошли)
            "language": "system",  # system | ru | en — применяется после перезапуска (app/i18n.py)
        }
        self._values = {k: db.get_setting("s." + k, v) for k, v in defaults.items()}

    def get(self, name: str) -> Any:
        return self._values.get(name)

    theme = Property(str, *_acc("theme"), notify=themeChanged)
    volumeCurve = Property(str, *_acc("volumeCurve"), notify=volumeCurveChanged)
    fadeEnabled = Property(bool, *_acc("fadeEnabled"), notify=fadeEnabledChanged)
    allowBoost = Property(bool, *_acc("allowBoost"), notify=allowBoostChanged)
    closeToTray = Property(bool, *_acc("closeToTray"), notify=closeToTrayChanged)
    country = Property(str, *_acc("country"), notify=countryChanged)
    countryName = Property(str, *_acc("countryName"), notify=countryNameChanged)
    startLastStation = Property(bool, *_acc("startLastStation"), notify=startLastStationChanged)
    rightPanel = Property(bool, *_acc("rightPanel"), notify=rightPanelChanged)
    endlessMix = Property(bool, *_acc("endlessMix"), notify=endlessMixChanged)
    rememberPositions = Property(bool, *_acc("rememberPositions"), notify=rememberPositionsChanged)
    audioQuality = Property(str, *_acc("audioQuality"), notify=audioQualityChanged)
    autoUpdateDeps = Property(bool, *_acc("autoUpdateDeps"), notify=autoUpdateDepsChanged)
    autoUpdateApp = Property(bool, *_acc("autoUpdateApp"), notify=autoUpdateAppChanged)
    lyricsMode = Property(str, *_acc("lyricsMode"), notify=lyricsModeChanged)
    lyricsFontSize = Property(int, *_acc("lyricsFontSize"), notify=lyricsFontSizeChanged)
    lyricsBlurCover = Property(bool, *_acc("lyricsBlurCover"), notify=lyricsBlurCoverChanged)
    radioDelay = Property(float, *_acc("radioDelay"), notify=radioDelayChanged)
    returnToRadio = Property(bool, *_acc("returnToRadio"), notify=returnToRadioChanged)
    recordDir = Property(str, *_acc("recordDir"), notify=recordDirChanged)
    recordMode = Property(str, *_acc("recordMode"), notify=recordModeChanged)
    recordFormat = Property(str, *_acc("recordFormat"), notify=recordFormatChanged)
    recordSongTemplate = Property(str, *_acc("recordSongTemplate"), notify=recordSongTemplateChanged)
    recordFullTemplate = Property(str, *_acc("recordFullTemplate"), notify=recordFullTemplateChanged)
    recordMinSong = Property(int, *_acc("recordMinSong"), notify=recordMinSongChanged)
    recordOffset = Property(float, *_acc("recordOffset"), notify=recordOffsetChanged)
    recordIncomplete = Property(str, *_acc("recordIncomplete"), notify=recordIncompleteChanged)
    recordDuplicates = Property(str, *_acc("recordDuplicates"), notify=recordDuplicatesChanged)
    recordMaxMinutes = Property(int, *_acc("recordMaxMinutes"), notify=recordMaxMinutesChanged)
    recordMaxMb = Property(int, *_acc("recordMaxMb"), notify=recordMaxMbChanged)
    recordMaxSessions = Property(int, *_acc("recordMaxSessions"), notify=recordMaxSessionsChanged)
    miniOnHide = Property(bool, *_acc("miniOnHide"), notify=miniOnHideChanged)
    notifyEnabled = Property(bool, *_acc("notifyEnabled"), notify=notifyEnabledChanged)
    notifyRadio = Property(bool, *_acc("notifyRadio"), notify=notifyRadioChanged)
    notifyTrack = Property(bool, *_acc("notifyTrack"), notify=notifyTrackChanged)
    notifyRecord = Property(bool, *_acc("notifyRecord"), notify=notifyRecordChanged)
    notifyWhen = Property(str, *_acc("notifyWhen"), notify=notifyWhenChanged)
    notifyCorner = Property(str, *_acc("notifyCorner"), notify=notifyCornerChanged)
    notifyScreen = Property(str, *_acc("notifyScreen"), notify=notifyScreenChanged)
    notifyDuration = Property(int, *_acc("notifyDuration"), notify=notifyDurationChanged)
    notifyQuiet = Property(bool, *_acc("notifyQuiet"), notify=notifyQuietChanged)
    notifyHideWithMini = Property(bool, *_acc("notifyHideWithMini"), notify=notifyHideWithMiniChanged)
    ytSyncLikes = Property(bool, *_acc("ytSyncLikes"), notify=ytSyncLikesChanged)
    language = Property(str, *_acc("language"), notify=languageChanged)

    @Property(str, constant=True)
    def activeLanguage(self) -> str:
        """Язык, на котором программа запущена сейчас (ru | en)."""
        from ... import i18n

        return i18n.language()

    @Property(str, constant=True)
    def systemLanguage(self) -> str:
        """Каким был бы язык при «Как в системе» (ru | en)."""
        from ... import i18n

        return i18n.system_language()
