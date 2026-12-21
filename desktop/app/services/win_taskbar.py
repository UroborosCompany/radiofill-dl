"""Кнопка программы на панели задач Windows: кнопки ⏮ ⏯ ⏭ под эскизом окна и прогресс трека (этап 5.3).

Работает через COM-интерфейс ITaskbarList3 напрямую (ctypes, без pywin32). Кнопки можно добавить только после
того, как окно получило сообщение «TaskbarButtonCreated» (оно же приходит снова, если Проводник перезапустился или
окно спрятали в трей и показали). Нажатия приходят окну как WM_COMMAND с HIWORD(wParam) == THBN_CLICKED.
На других ОС все методы — пустышки.
"""

from __future__ import annotations

import logging
import sys
from typing import Dict, List, Optional, Tuple
from ..i18n import tr

log = logging.getLogger(__name__)
IS_WINDOWS = sys.platform == "win32"

WM_COMMAND = 0x0111
THBN_CLICKED = 0x1800

THB_ICON, THB_TOOLTIP, THB_FLAGS = 0x2, 0x4, 0x8
THBF_ENABLED, THBF_DISABLED, THBF_DISMISSONCLICK, THBF_NOBACKGROUND, THBF_HIDDEN = 0, 1, 2, 4, 8
TBPF_NOPROGRESS, TBPF_INDETERMINATE, TBPF_NORMAL, TBPF_ERROR, TBPF_PAUSED = 0, 1, 2, 4, 8

BTN_PREV, BTN_TOGGLE, BTN_NEXT = 101, 102, 103
BUTTON_IDS = (BTN_PREV, BTN_TOGGLE, BTN_NEXT)

CLSID_TASKBARLIST = "{56FDF344-FD6D-11d0-958A-006097C9A090}"
IID_ITASKBARLIST3 = "{EA1AFB91-9E28-4B86-90E9-9E9F8A5EEFAF}"

# номера методов в таблице ITaskbarList3 (IUnknown 0–2, ITaskbarList 3–7, ITaskbarList2 8)
_HRINIT, _SET_PROGRESS_VALUE, _SET_PROGRESS_STATE = 3, 9, 10
_THUMBBAR_ADD, _THUMBBAR_UPDATE, _SET_THUMB_TOOLTIP = 15, 16, 19


def parse_command(wparam: int) -> Optional[int]:
    """WM_COMMAND от кнопки под эскизом → её id, иначе None."""
    if (wparam >> 16) & 0xFFFF == THBN_CLICKED:
        bid = wparam & 0xFFFF
        if bid in BUTTON_IDS:
            return bid
    return None


def progress_state(mode: str, state: str, has_media: bool, pos: float = 0.0, dur: float = 0.0) -> Tuple[int, float]:
    """(флаг прогресса, доля 0…1) для значка на панели задач.
    Трек играет — обычный (зелёный); на паузе — жёлтый; радио и стоп — без прогресса; ошибка — красный."""
    if not has_media:
        return TBPF_NOPROGRESS, 0.0
    if state == "error":
        return TBPF_ERROR, 1.0
    if mode != "track" or dur <= 0:
        return TBPF_NOPROGRESS, 0.0
    frac = max(0.0, min(1.0, pos / dur))
    if state == "paused":
        return TBPF_PAUSED, frac
    if state in ("playing", "buffering", "connecting", "reconnecting"):
        return TBPF_NORMAL, frac
    return TBPF_NOPROGRESS, 0.0


if IS_WINDOWS:  # pragma: no cover - только Windows
    import ctypes
    from ctypes import wintypes

    class GUID(ctypes.Structure):
        _fields_ = [("Data1", wintypes.DWORD), ("Data2", wintypes.WORD), ("Data3", wintypes.WORD),
                    ("Data4", ctypes.c_ubyte * 8)]

    class THUMBBUTTON(ctypes.Structure):
        _fields_ = [("dwMask", wintypes.DWORD), ("iId", wintypes.UINT), ("iBitmap", wintypes.UINT),
                    ("hIcon", wintypes.HICON), ("szTip", wintypes.WCHAR * 260), ("dwFlags", wintypes.DWORD)]

    _ole32 = ctypes.OleDLL("ole32")
    _user32 = ctypes.WinDLL("user32", use_last_error=True)
    _user32.RegisterWindowMessageW.restype = wintypes.UINT
    _user32.RegisterWindowMessageW.argtypes = [wintypes.LPCWSTR]
    _user32.DestroyIcon.argtypes = [wintypes.HICON]
    _user32.CreateIconIndirect.restype = wintypes.HICON

    class ICONINFO(ctypes.Structure):
        _fields_ = [("fIcon", wintypes.BOOL), ("xHotspot", wintypes.DWORD), ("yHotspot", wintypes.DWORD),
                    ("hbmMask", wintypes.HBITMAP), ("hbmColor", wintypes.HBITMAP)]

    def _guid(text: str) -> "GUID":
        g = GUID()
        _ole32.CLSIDFromString(ctypes.c_wchar_p(text), ctypes.byref(g))
        return g


def _hicon_from_qimage(img) -> int:
    """QImage (ARGB32) → HICON. Сначала штатный QImage.toHICON (Qt для Windows), иначе — вручную."""
    try:
        if hasattr(img, "toHICON"):
            h = img.toHICON()
            if h:
                return int(h)
    except Exception:  # noqa: BLE001
        pass
    from PySide6.QtGui import QImage
    img = img.convertToFormat(QImage.Format.Format_ARGB32)
    w, h = img.width(), img.height()
    gdi32 = ctypes.WinDLL("gdi32")
    gdi32.CreateBitmap.restype = wintypes.HBITMAP
    gdi32.CreateBitmap.argtypes = [ctypes.c_int, ctypes.c_int, wintypes.UINT, wintypes.UINT, ctypes.c_void_p]
    gdi32.DeleteObject.argtypes = [wintypes.HGDIOBJ]
    bits = bytes(img.constBits())[: w * h * 4]          # BGRA, сверху вниз
    color = gdi32.CreateBitmap(w, h, 1, 32, bits)
    mask = gdi32.CreateBitmap(w, h, 1, 1, bytes(((w + 15) // 16) * 2 * h))
    info = ICONINFO(True, 0, 0, mask, color)
    hicon = _user32.CreateIconIndirect(ctypes.byref(info))
    gdi32.DeleteObject(color)
    gdi32.DeleteObject(mask)
    return int(hicon or 0)


class TaskbarButtons:
    """Кнопки под эскизом окна и прогресс на значке. hwnd — окно верхнего уровня (QWindow.winId())."""

    TIPS = {BTN_PREV: tr("Предыдущий"), BTN_TOGGLE: tr("Воспроизвести"), BTN_NEXT: tr("Следующий")}

    def __init__(self) -> None:
        self._ptr = None
        self._hwnd = 0
        self._added = False
        self._icons: Dict[str, int] = {}
        self._state: Dict[int, Tuple[str, str, bool]] = {}
        self._progress: Tuple[int, int] = (-1, -1)
        self.msg_button_created = 0
        if not IS_WINDOWS:
            return
        try:
            self.msg_button_created = int(_user32.RegisterWindowMessageW("TaskbarButtonCreated"))
            ptr = ctypes.c_void_p()
            _ole32.CoCreateInstance(ctypes.byref(_guid(CLSID_TASKBARLIST)), None, 1,   # CLSCTX_INPROC_SERVER
                                    ctypes.byref(_guid(IID_ITASKBARLIST3)), ctypes.byref(ptr))
            self._ptr = ptr
            self._call(_HRINIT, [])
            log.info("Панель задач: ITaskbarList3 готов")
        except Exception as e:  # noqa: BLE001
            log.warning("Панель задач: ITaskbarList3 недоступен: %s", e)
            self._ptr = None

    @property
    def available(self) -> bool:
        return self._ptr is not None

    # ---------- COM ----------
    def _call(self, index: int, args: List[Tuple[object, object]]):
        vtbl = ctypes.cast(self._ptr, ctypes.POINTER(ctypes.POINTER(ctypes.c_void_p)))[0]
        proto = ctypes.WINFUNCTYPE(ctypes.HRESULT, ctypes.c_void_p, *[t for t, _ in args])
        fn = proto(vtbl[index])
        return fn(self._ptr, *[v for _, v in args])

    def _icon(self, name: str) -> int:
        if name not in self._icons:
            from ..ui.icons import render_svg, svg_document
            self._icons[name] = _hicon_from_qimage(render_svg(svg_document(name, "#FFFFFF"), 16, 16))
        return self._icons[name]

    def _buttons(self) -> "ctypes.Array":
        arr = (THUMBBUTTON * 3)()
        for i, bid in enumerate(BUTTON_IDS):
            icon, tip, enabled = self._state.get(bid) or ({BTN_PREV: "prev", BTN_TOGGLE: "play", BTN_NEXT: "next"}[bid],
                                                          self.TIPS[bid], True)
            b = arr[i]
            b.dwMask = THB_ICON | THB_TOOLTIP | THB_FLAGS
            b.iId = bid
            b.hIcon = self._icon(icon)
            b.szTip = tip[:259]
            b.dwFlags = THBF_ENABLED if enabled else THBF_DISABLED
        return arr

    # ---------- публичное ----------
    def on_button_created(self, hwnd: int) -> None:
        """Окно получило TaskbarButtonCreated: (пере)создать кнопки и прогресс."""
        if not self._ptr:
            return
        self._hwnd = int(hwnd)
        try:
            arr = self._buttons()
            self._call(_THUMBBAR_ADD, [(wintypes.HWND, self._hwnd), (wintypes.UINT, 3),
                                       (ctypes.POINTER(THUMBBUTTON), arr)])
            self._added = True
            log.info("Панель задач: кнопки ⏮ ⏯ ⏭ добавлены")
        except OSError as e:
            # кнопки уже были добавлены этому окну — тогда достаточно обновить
            self._added = True
            log.debug("ThumbBarAddButtons: %s — обновляю", e)
            self._update()
        p = self._progress
        self._progress = (-1, -1)
        if p != (-1, -1):
            self.set_progress(p[0], p[1] / 1000.0)

    def set_buttons(self, playing: bool, can_prev: bool, can_next: bool, has_media: bool) -> None:
        new = {
            BTN_PREV: ("prev", tr("Предыдущий"), can_prev),
            BTN_TOGGLE: ("pause" if playing else "play", tr("Пауза") if playing else tr("Воспроизвести"), has_media),
            BTN_NEXT: ("next", tr("Следующий"), can_next),
        }
        if new == self._state:
            return
        self._state = new
        self._update()

    def _update(self) -> None:
        if not (self._ptr and self._added and self._hwnd):
            return
        try:
            self._call(_THUMBBAR_UPDATE, [(wintypes.HWND, self._hwnd), (wintypes.UINT, 3),
                                          (ctypes.POINTER(THUMBBUTTON), self._buttons())])
        except OSError as e:
            log.debug("ThumbBarUpdateButtons: %s", e)

    def set_progress(self, flag: int, fraction: float) -> None:
        """flag — TBPF_*; fraction 0…1 (для NORMAL/PAUSED/ERROR)."""
        value = int(max(0.0, min(1.0, fraction)) * 1000)
        key = (flag, value)
        if key == self._progress:
            return
        self._progress = key
        if not (self._ptr and self._hwnd):
            return
        try:
            self._call(_SET_PROGRESS_STATE, [(wintypes.HWND, self._hwnd), (ctypes.c_int, flag)])
            if flag in (TBPF_NORMAL, TBPF_PAUSED, TBPF_ERROR):
                self._call(_SET_PROGRESS_VALUE, [(wintypes.HWND, self._hwnd), (ctypes.c_ulonglong, value),
                                                 (ctypes.c_ulonglong, 1000)])
        except OSError as e:
            log.debug("SetProgress: %s", e)

    def close(self) -> None:
        if not IS_WINDOWS:
            return
        try:
            if self._ptr and self._hwnd:
                self._call(_SET_PROGRESS_STATE, [(wintypes.HWND, self._hwnd), (ctypes.c_int, TBPF_NOPROGRESS)])
        except OSError:
            pass
        for h in self._icons.values():
            try:
                if h:
                    _user32.DestroyIcon(h)
            except Exception:  # noqa: BLE001
                pass
        self._icons.clear()
        if self._ptr:
            try:
                self._call(2, [])   # Release
            except Exception:  # noqa: BLE001
                pass
            self._ptr = None
