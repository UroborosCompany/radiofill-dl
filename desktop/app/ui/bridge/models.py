"""Универсальная модель списка словарей для QML + оформление станций."""

from __future__ import annotations

from typing import Any, Callable, Dict, Iterable, List

from PySide6.QtCore import QAbstractListModel, QByteArray, QModelIndex, Property, Qt, Signal, Slot
from ...i18n import tr

STATION_KEYS = [
    "uuid", "name", "url", "homepage", "favicon", "tags", "tagsText", "country", "countrycode",
    "language", "codec", "bitrate", "votes", "clicks", "hls", "subtitle", "metaText", "isFav",
]


def decorate_station(st: Dict[str, Any], fav_uuids: set) -> Dict[str, Any]:
    """Добавить вычисляемые поля для интерфейса."""
    st = dict(st)
    tags = st.get("tags") or []
    st["tagsText"] = ", ".join(tags[:4])
    codec = st.get("codec") or ""
    br = int(st.get("bitrate") or 0)
    st["metaText"] = " · ".join(x for x in (codec, tr("{br} кбит/с").format(br=br) if br else "") if x)
    sub = st["tagsText"] or st.get("country") or ""
    if st.get("country") and st["tagsText"]:
        sub = f"{st['tagsText']} · {st['countrycode'] or st['country']}"
    st["subtitle"] = sub
    st["isFav"] = st.get("uuid") in fav_uuids
    return st


class DictListModel(QAbstractListModel):
    countChanged = Signal()

    def __init__(self, keys: Iterable[str], parent=None) -> None:
        super().__init__(parent)
        self._keys: List[str] = list(keys)
        self._role_of: Dict[str, int] = {k: Qt.ItemDataRole.UserRole + 1 + i for i, k in enumerate(self._keys)}
        self._key_of: Dict[int, str] = {v: k for k, v in self._role_of.items()}
        self._items: List[Dict[str, Any]] = []

    # --- API Qt ---
    def roleNames(self):  # noqa: N802
        return {role: QByteArray(key.encode()) for role, key in self._key_of.items()}

    def rowCount(self, parent=QModelIndex()):  # noqa: N802
        return 0 if parent.isValid() else len(self._items)

    def data(self, index, role=Qt.ItemDataRole.DisplayRole):
        if not index.isValid() or not (0 <= index.row() < len(self._items)):
            return None
        key = self._key_of.get(role)
        return self._items[index.row()].get(key) if key else None

    # --- API Python ---
    def items(self) -> List[Dict[str, Any]]:
        return self._items

    def set_items(self, items: Iterable[Dict[str, Any]]) -> None:
        self.beginResetModel()
        self._items = list(items)
        self.endResetModel()
        self.countChanged.emit()

    def append_items(self, items: Iterable[Dict[str, Any]]) -> None:
        items = list(items)
        if not items:
            return
        first = len(self._items)
        self.beginInsertRows(QModelIndex(), first, first + len(items) - 1)
        self._items.extend(items)
        self.endInsertRows()
        self.countChanged.emit()

    def prepend_item(self, item: Dict[str, Any], max_len: int = 0) -> None:
        self.beginInsertRows(QModelIndex(), 0, 0)
        self._items.insert(0, item)
        self.endInsertRows()
        if max_len and len(self._items) > max_len:
            self.beginRemoveRows(QModelIndex(), max_len, len(self._items) - 1)
            del self._items[max_len:]
            self.endRemoveRows()
        self.countChanged.emit()

    def update_where(self, key: str, fn: Callable[[Dict[str, Any]], Any]) -> None:
        """Пересчитать поле key у всех элементов; оповестить QML только об изменившихся."""
        role = self._role_of[key]
        for row, item in enumerate(self._items):
            new = fn(item)
            if item.get(key) != new:
                item[key] = new
                idx = self.index(row, 0)
                self.dataChanged.emit(idx, idx, [role])

    def sync_items(self, items: Iterable[Dict[str, Any]], key: str = "uuid") -> None:
        """Привести список к новому содержимому точечными изменениями (без сброса модели).

        Сброс модели (beginResetModel) уничтожает все делегаты разом — если в этот момент
        выполняется обработчик клика одного из них, на Windows это может уронить процесс.
        Поэтому удаляем/вставляем только изменившиеся строки, а остальные обновляем через dataChanged.
        """
        new = list(items)
        new_keys = [it.get(key) for it in new]
        if len(set(new_keys)) != len(new_keys) or any(k is None for k in new_keys):
            self.set_items(new)
            return
        wanted = set(new_keys)
        changed_count = False
        # 1) удалить пропавшие (с конца, чтобы индексы не съезжали)
        for row in range(len(self._items) - 1, -1, -1):
            if self._items[row].get(key) not in wanted:
                self.beginRemoveRows(QModelIndex(), row, row)
                del self._items[row]
                self.endRemoveRows()
                changed_count = True
        # 2) вставить новые на свои места
        have = {it.get(key) for it in self._items}
        for row, it in enumerate(new):
            if it.get(key) not in have:
                row = min(row, len(self._items))
                self.beginInsertRows(QModelIndex(), row, row)
                self._items.insert(row, dict(it))
                self.endInsertRows()
                have.add(it.get(key))
                changed_count = True
        # 3) если порядок всё равно отличается — переставить строки по одной
        for target, k in enumerate(new_keys):
            cur = next(i for i, it in enumerate(self._items) if it.get(key) == k)
            if cur != target:
                # beginMoveRows: строку cur переносим перед target (cur > target всегда)
                if self.beginMoveRows(QModelIndex(), cur, cur, QModelIndex(), target):
                    self._items.insert(target, self._items.pop(cur))
                    self.endMoveRows()
                else:  # pragma: no cover - на всякий случай
                    self.set_items(new)
                    return
        # 4) обновить содержимое изменившихся строк
        for row, it in enumerate(new):
            old = self._items[row]
            if old != it:
                roles = [self._role_of[k] for k in self._keys if old.get(k) != it.get(k)]
                self._items[row] = dict(it)
                if roles:
                    idx = self.index(row, 0)
                    self.dataChanged.emit(idx, idx, roles)
        if changed_count:
            self.countChanged.emit()

    def clear(self) -> None:
        self.set_items([])

    # --- API QML ---
    @Slot(int, result="QVariant")
    def get(self, row: int):
        if 0 <= row < len(self._items):
            return dict(self._items[row])
        return {}

    def _count(self) -> int:
        return len(self._items)

    count = Property(int, _count, notify=countChanged)
