"""Интеграция с Windows: цвет заголовка окна, запрет сна, AppUserModelID.

На других системах функции ничего не делают — программу можно запускать и проверять на Linux.
"""

from __future__ import annotations

import ctypes
import logging
import sys

log = logging.getLogger(__name__)

IS_WINDOWS = sys.platform == "win32"

_DWMWA_USE_IMMERSIVE_DARK_MODE = 20
_DWMWA_USE_IMMERSIVE_DARK_MODE_OLD = 19
_DWMWA_CAPTION_COLOR = 35
_DWMWA_TEXT_COLOR = 36

_ES_CONTINUOUS = 0x80000000
_ES_SYSTEM_REQUIRED = 0x00000001

_awake = False


def _colorref(hex_color: str) -> int:
    h = hex_color.lstrip("#")[-6:]
    r, g, b = int(h[0:2], 16), int(h[2:4], 16), int(h[4:6], 16)
    return r | (g << 8) | (b << 16)


def set_app_id(app_id: str) -> bool:
    """Своя группа программы на панели задач (а не «pythonw.exe»). Вызывать до создания окон."""
    if not IS_WINDOWS:
        return False
    try:
        fn = ctypes.windll.shell32.SetCurrentProcessExplicitAppUserModelID
        fn.argtypes = [ctypes.c_wchar_p]
        fn.restype = ctypes.c_long
        hr = fn(app_id)
        log.info("AppUserModelID %s: %s", app_id, "ok" if hr == 0 else f"HRESULT {hr & 0xFFFFFFFF:#x}")
        return hr == 0
    except Exception:  # noqa: BLE001
        log.debug("SetCurrentProcessExplicitAppUserModelID недоступен", exc_info=True)
        return False


# ---------------------------------------------------------------- значок и «личность» окна на панели задач
class _GUID(ctypes.Structure):
    _fields_ = [("Data1", ctypes.c_uint32), ("Data2", ctypes.c_ushort), ("Data3", ctypes.c_ushort),
                ("Data4", ctypes.c_ubyte * 8)]

    @classmethod
    def parse(cls, text: str) -> "_GUID":
        import uuid

        u = uuid.UUID(text)
        g = cls()
        g.Data1, g.Data2, g.Data3 = u.fields[0], u.fields[1], u.fields[2]
        g.Data4[:] = list(u.bytes[8:])
        return g


class _PROPERTYKEY(ctypes.Structure):
    _fields_ = [("fmtid", _GUID), ("pid", ctypes.c_uint32)]


class _PROPVARIANT(ctypes.Structure):
    class _V(ctypes.Union):
        _fields_ = [("pwszVal", ctypes.c_wchar_p), ("boolVal", ctypes.c_short),
                    ("_pad", ctypes.c_ulonglong * 2)]

    _fields_ = [("vt", ctypes.c_ushort), ("r1", ctypes.c_ushort), ("r2", ctypes.c_ushort), ("r3", ctypes.c_ushort),
                ("v", _V)]


_VT_LPWSTR = 31
_AUMID_FMT = "{9F4C2855-9F79-4B39-A8D0-E1D42DE1D5F3}"
_PKEY_ID, _PKEY_RELAUNCH_CMD, _PKEY_RELAUNCH_ICON, _PKEY_RELAUNCH_NAME = 5, 2, 3, 4
_IID_IPROPERTYSTORE = "{886D8EEB-8CF2-4446-8D02-CDBA1DBDCF99}"
_icons: dict = {}        # HICON держим живыми, пока жив процесс


def _load_icon(path: str, size: int):
    key = (path, size)
    if key not in _icons:
        u32 = ctypes.windll.user32
        u32.LoadImageW.argtypes = [ctypes.c_void_p, ctypes.c_wchar_p, ctypes.c_uint, ctypes.c_int, ctypes.c_int,
                                   ctypes.c_uint]
        u32.LoadImageW.restype = ctypes.c_void_p
        _icons[key] = u32.LoadImageW(None, path, 1, size, size, 0x10)     # IMAGE_ICON, LR_LOADFROMFILE
    return _icons[key]


def set_window_icon(hwnd: int, ico_path: str) -> None:
    """Значок окна из .ico (все размеры) — им Windows рисует кнопку на панели задач и Alt+Tab."""
    if not IS_WINDOWS or not hwnd:
        return
    try:
        u32 = ctypes.windll.user32
        u32.SendMessageW.argtypes = [ctypes.c_void_p, ctypes.c_uint, ctypes.c_size_t, ctypes.c_void_p]
        u32.SendMessageW.restype = ctypes.c_void_p
        big = u32.GetSystemMetrics(11) or 32      # SM_CXICON (с учётом масштаба)
        small = u32.GetSystemMetrics(49) or 16    # SM_CXSMICON
        for which, size in ((1, big), (0, small)):          # ICON_BIG, ICON_SMALL
            h = _load_icon(ico_path, size)
            if h:
                u32.SendMessageW(ctypes.c_void_p(hwnd), 0x0080, which, h)   # WM_SETICON
    except Exception:  # noqa: BLE001
        log.debug("WM_SETICON не удался", exc_info=True)


def set_window_identity(hwnd: int, app_id: str, ico_path: str, relaunch_cmd: str, name: str) -> bool:
    """Окно — «своя» программа на панели задач: AppUserModelID окна, значок и команда перезапуска
    (закреплённая кнопка запускает RadioFill DL, а не голый pythonw.exe)."""
    if not IS_WINDOWS or not hwnd:
        return False
    store = ctypes.c_void_p()
    try:
        ole32 = ctypes.windll.ole32
        ole32.CoInitializeEx(None, 0x2)           # STA; если COM уже инициализирован — не страшно
        shell32 = ctypes.windll.shell32
        shell32.SHGetPropertyStoreForWindow.argtypes = [ctypes.c_void_p, ctypes.POINTER(_GUID),
                                                        ctypes.POINTER(ctypes.c_void_p)]
        shell32.SHGetPropertyStoreForWindow.restype = ctypes.c_long
        iid = _GUID.parse(_IID_IPROPERTYSTORE)
        hr = shell32.SHGetPropertyStoreForWindow(ctypes.c_void_p(hwnd), ctypes.byref(iid), ctypes.byref(store))
        if hr != 0 or not store:
            log.info("Свойства окна недоступны: HRESULT %#x", hr & 0xFFFFFFFF)
            return False
        vtbl = ctypes.cast(ctypes.cast(store, ctypes.POINTER(ctypes.c_void_p))[0], ctypes.POINTER(ctypes.c_void_p))
        set_value = ctypes.WINFUNCTYPE(ctypes.c_long, ctypes.c_void_p, ctypes.POINTER(_PROPERTYKEY),
                                       ctypes.POINTER(_PROPVARIANT))(vtbl[6])
        commit = ctypes.WINFUNCTYPE(ctypes.c_long, ctypes.c_void_p)(vtbl[7])
        fmt = _GUID.parse(_AUMID_FMT)
        ok = True
        # Сначала свойства перезапуска, AppUserModelID — последним (так советует документация)
        for pid, value in ((_PKEY_RELAUNCH_CMD, relaunch_cmd), (_PKEY_RELAUNCH_NAME, name),
                           (_PKEY_RELAUNCH_ICON, f"{ico_path},0"), (_PKEY_ID, app_id)):
            key = _PROPERTYKEY(fmt, pid)
            var = _PROPVARIANT()
            var.vt = _VT_LPWSTR
            var.v.pwszVal = value
            r = set_value(store, ctypes.byref(key), ctypes.byref(var))
            if r != 0:
                ok = False
                log.info("Свойство окна %s: HRESULT %#x", pid, r & 0xFFFFFFFF)
        commit(store)
        log.info("Окно на панели задач: %s, значок %s", app_id, ico_path)
        return ok
    except Exception:  # noqa: BLE001
        log.warning("Не удалось задать свойства окна для панели задач", exc_info=True)
        return False
    finally:
        if store:
            try:
                vt = ctypes.cast(ctypes.cast(store, ctypes.POINTER(ctypes.c_void_p))[0], ctypes.POINTER(ctypes.c_void_p))
                ctypes.WINFUNCTYPE(ctypes.c_ulong, ctypes.c_void_p)(vt[2])(store)     # Release
            except Exception:  # noqa: BLE001
                pass


def allow_foreground(pid: int) -> None:
    """Разрешить процессу pid вывести своё окно на передний план (перезапуск программы)."""
    if not IS_WINDOWS:
        return
    try:
        ctypes.windll.user32.AllowSetForegroundWindow(ctypes.c_ulong(pid))
    except Exception:  # noqa: BLE001
        pass


def relaunch_command() -> str:
    """Команда, которой Windows запустит программу с закреплённой кнопки."""
    import os

    if getattr(sys, "frozen", False):
        return f'"{sys.executable}"'
    exe = sys.executable
    if exe.lower().endswith("python.exe"):
        cand = exe[:-len("python.exe")] + "pythonw.exe"
        if os.path.exists(cand):
            exe = cand
    run_py = os.path.join(os.path.dirname(os.path.dirname(os.path.dirname(os.path.abspath(__file__)))), "run.py")
    return f'"{exe}" "{run_py}"'


def style_title_bar(hwnd: int, dark: bool, caption: str | None = None, text: str | None = None) -> None:
    """Тёмный/светлый заголовок окна (Windows 10 1809+) и его цвет (Windows 11)."""
    if not IS_WINDOWS or not hwnd:
        return
    try:
        dwm = ctypes.windll.dwmapi
        handle = ctypes.c_void_p(hwnd)
        value = ctypes.c_int(1 if dark else 0)
        for attr in (_DWMWA_USE_IMMERSIVE_DARK_MODE, _DWMWA_USE_IMMERSIVE_DARK_MODE_OLD):
            if dwm.DwmSetWindowAttribute(handle, attr, ctypes.byref(value), ctypes.sizeof(value)) == 0:
                break
        if caption:
            c = ctypes.c_uint(_colorref(caption))
            dwm.DwmSetWindowAttribute(handle, _DWMWA_CAPTION_COLOR, ctypes.byref(c), ctypes.sizeof(c))
        if text:
            t = ctypes.c_uint(_colorref(text))
            dwm.DwmSetWindowAttribute(handle, _DWMWA_TEXT_COLOR, ctypes.byref(t), ctypes.sizeof(t))
    except Exception:  # noqa: BLE001
        log.debug("Не удалось оформить заголовок окна", exc_info=True)


_awake_reasons: set = set()


def keep_awake(on: bool, reason: str = "play") -> None:
    """Не давать Windows уходить в сон, пока играет радио или идёт запись (причины складываются)."""
    global _awake
    if on:
        _awake_reasons.add(reason)
    else:
        _awake_reasons.discard(reason)
    want = bool(_awake_reasons)
    if not IS_WINDOWS or want == _awake:
        return
    try:
        flags = _ES_CONTINUOUS | (_ES_SYSTEM_REQUIRED if want else 0)
        ctypes.windll.kernel32.SetThreadExecutionState(flags)
        _awake = want
    except Exception:  # noqa: BLE001
        log.debug("SetThreadExecutionState недоступен")


def wake_display() -> None:
    """Включить экран (после пробуждения таймером Windows держит его выключенным) — для будильника."""
    if not IS_WINDOWS:
        return
    try:
        ctypes.windll.kernel32.SetThreadExecutionState(0x00000002 | 0x00000001)   # DISPLAY | SYSTEM, разово
    except Exception:  # noqa: BLE001
        log.debug("SetThreadExecutionState недоступен")


# SHQueryUserNotificationState: 1 — экран заблокирован / заставка, 2 — полноэкранная программа или режим презентации,
# 3 — полноэкранная игра (Direct3D), 4 — режим презентации, 5 — можно, 6 — «тихий час» после установки Windows,
# 7 — полноэкранное приложение из Магазина.
_QUNS_BLOCKED = (1, 2, 3, 4, 7)


def notification_state() -> int:
    """Код состояния уведомлений Windows (0 — неизвестно / не Windows)."""
    if not IS_WINDOWS:
        return 0
    try:
        state = ctypes.c_int(0)
        if ctypes.windll.shell32.SHQueryUserNotificationState(ctypes.byref(state)) != 0:
            return 0
        return int(state.value)
    except Exception:  # noqa: BLE001
        return 0


def notifications_blocked() -> bool:
    """Сейчас не время для всплывающих окон: игра или фильм на весь экран, презентация, экран заблокирован."""
    return notification_state() in _QUNS_BLOCKED


_running_mutex = None


def mark_running(name: str) -> None:
    """Именованный mutex «программа запущена»: по нему установщик (AppMutex) просит закрыть программу."""
    global _running_mutex
    if sys.platform != "win32" or _running_mutex:
        return
    try:
        k32 = ctypes.windll.kernel32
        k32.CreateMutexW.restype = ctypes.c_void_p
        k32.CreateMutexW.argtypes = [ctypes.c_void_p, ctypes.c_int, ctypes.c_wchar_p]
        _running_mutex = k32.CreateMutexW(None, 0, name)
    except Exception as exc:  # noqa: BLE001
        log.debug("mutex: %s", exc)
