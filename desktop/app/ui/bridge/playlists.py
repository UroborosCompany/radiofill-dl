"""Локальные плейлисты и «Любимые треки» (♡) для QML."""

from __future__ import annotations

from typing import Any, Dict, List

from PySide6.QtCore import Property, QObject, Signal, Slot

from ...core.db import Database
from .app_controller import AppController
from .models import DictListModel
from ...i18n import tr

PLAYLIST_KEYS = ["id", "name", "source", "count", "thumb", "cover", "subtitle"]


def _plain(track: Any) -> Dict[str, Any]:
    """QML передаёт QJSValue/QVariantMap — приводим к обычному словарю."""
    if hasattr(track, "toVariant"):
        track = track.toVariant()
    return dict(track or {})


def _plain_list(tracks: Any) -> List[Dict[str, Any]]:
    if hasattr(tracks, "toVariant"):
        tracks = tracks.toVariant()
    return [dict(t) for t in (tracks or []) if t and dict(t).get("videoId")]


def _count_text(n: int) -> str:
    from ...youtube.catalog import plural

    return plural(n)


class PlaylistsController(QObject):
    likedChanged = Signal()
    likeToggled = Signal(object, bool)       # трек, поставили ли ♡ (для синхронизации с YouTube Music)
    playlistsChanged = Signal()
    playlistContentChanged = Signal(int)   # id плейлиста (0 — «Любимые треки»)

    def __init__(self, db: Database, app: AppController, parent=None) -> None:
        super().__init__(parent)
        self._db = db
        self._app = app
        self._liked = db.liked_ids()
        self._rev = 0
        self._model = DictListModel(PLAYLIST_KEYS, self)
        self._reload()

    # ---------- свойства ----------
    likedRev = Property(int, lambda self: self._rev, notify=likedChanged)
    likedCount = Property(int, lambda self: len(self._liked), notify=likedChanged)
    playlistsModel = Property(QObject, lambda self: self._model, constant=True)

    def _reload(self) -> None:
        items = self._db.list_playlists()
        for it in items:
            it["subtitle"] = _count_text(it["count"])
        self._model.sync_items(items, key="id")
        self.playlistsChanged.emit()

    def playlists(self) -> List[Dict[str, Any]]:
        return self._model.items()

    # ---------- ♡ ----------
    def is_liked(self, video_id: str) -> bool:
        return video_id in self._liked

    @Slot(str, result=bool)
    def isLiked(self, video_id: str) -> bool:  # noqa: N802
        return video_id in self._liked

    @Slot("QVariant")
    def toggleLike(self, track) -> None:  # noqa: N802
        t = _plain(track)
        vid = t.get("videoId")
        if not vid:
            return
        liked = vid not in self._liked
        self._db.set_liked(t, liked)
        if liked:
            self._liked.add(vid)
        else:
            self._liked.discard(vid)
        self._rev += 1
        self.likedChanged.emit()
        self.likeToggled.emit(t, liked)
        self.playlistContentChanged.emit(0)
        self._app.toast(tr("Добавлено в «Любимые треки»") if liked else tr("Убрано из «Любимых треков»"))

    @Slot(result="QVariantList")
    def likedTracks(self) -> List[Dict[str, Any]]:  # noqa: N802
        return self._db.list_liked()

    # ---------- плейлисты ----------
    @Slot(str, result=str)
    def validateName(self, name: str) -> str:  # noqa: N802
        name = (name or "").strip()
        if not name:
            return tr("Введите название")
        if len(name) > 80:
            return tr("Слишком длинное название")
        return ""

    @Slot(str, result=int)
    def createPlaylist(self, name: str) -> int:  # noqa: N802
        if self.validateName(name):
            return 0
        pid = self._db.create_playlist(name.strip())
        self._reload()
        return pid

    @Slot(str, "QVariant", result=int)
    def createWithTracks(self, name: str, tracks) -> int:  # noqa: N802
        pid = self.createPlaylist(name)
        if pid:
            n = self._db.add_to_playlist(pid, _plain_list(tracks))
            self._reload()
            self._app.toast(tr("Плейлист «{v1}» создан").format(v1=name.strip()) + (f" · {_count_text(n)}" if n else ""))
        return pid

    @Slot(int, str, result=str)
    def renamePlaylist(self, pid: int, name: str) -> str:  # noqa: N802
        err = self.validateName(name)
        if err:
            return err
        self._db.rename_playlist(pid, name.strip())
        self._reload()
        self.playlistContentChanged.emit(pid)
        return ""

    @Slot(int)
    def deletePlaylist(self, pid: int) -> None:  # noqa: N802
        p = self._db.get_playlist(pid)
        self._db.delete_playlist(pid)
        self._reload()
        if p:
            self._app.toast(tr("Плейлист «{name}» удалён").format(name=p['name']))

    @Slot(int, "QVariant")
    def addTracks(self, pid: int, tracks) -> None:  # noqa: N802
        lst = _plain_list(tracks)
        p = self._db.get_playlist(pid)
        if not p or not lst:
            return
        n = self._db.add_to_playlist(pid, lst)
        self._reload()
        self.playlistContentChanged.emit(pid)
        if n:
            self._app.toast(tr("Добавлено в «{name}»").format(name=p['name']) + (f": {_count_text(n)}" if len(lst) > 1 else ""))
        else:
            self._app.toast(tr("Уже есть в «{name}»").format(name=p['name']))

    @Slot(int, int)
    def removeTrack(self, pid: int, row_id: int) -> None:  # noqa: N802
        self._db.remove_from_playlist(pid, row_id)
        self._reload()
        self.playlistContentChanged.emit(pid)

    @Slot(int, int, int)
    def moveTrack(self, pid: int, src: int, dst: int) -> None:  # noqa: N802
        self._db.move_in_playlist(pid, src, dst)
        self.playlistContentChanged.emit(pid)

    @Slot(int, result="QVariantList")
    def tracks(self, pid: int) -> List[Dict[str, Any]]:
        return self._db.playlist_tracks(pid)

    @Slot(int, result="QVariantMap")
    def info(self, pid: int) -> Dict[str, Any]:
        for p in self._model.items():
            if p["id"] == pid:
                return dict(p)
        return {}
