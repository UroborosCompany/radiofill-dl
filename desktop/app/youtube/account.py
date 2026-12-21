"""Аккаунт YouTube Music (этап 7.3): хранение данных входа и заголовки для ytmusicapi.

Вход — во встроенном окне браузера (app/youtube/login_window.py, отдельный процесс). Оттуда приходят
cookies сайта youtube.com; пароль программа не видит. Из cookies собираются заголовки «как у браузера»,
с которыми ytmusicapi работает от имени пользователя (подпись SAPISIDHASH ytmusicapi считает сама
к каждому запросу).

Хранение (по убыванию надёжности):
1. keyring → «Диспетчер учётных данных Windows». У него предел ~2,5 КБ на запись, а cookies YouTube
   бывают длиннее — поэтому данные режутся на части (account.0, account.1, …).
2. Нет keyring — файл, зашифрованный Windows DPAPI (расшифровать может только этот пользователь Windows).
3. Не Windows и нет keyring — файл с правами только для владельца.
"""

from __future__ import annotations

import base64
import json
import logging
import os
import sys
import time
from http.cookies import SimpleCookie
from pathlib import Path
from typing import Any, Dict, Iterable, List, Optional

from ..paths import data_dir
from ..i18n import is_en, tr

log = logging.getLogger(__name__)

SERVICE = "RadioFillDL"
KEY = "ytmusic-account"
CHUNK = 1000                         # символов на запись (UTF-16 в Credential Manager → 2000 байт < 2560)
REQUIRED = ("__Secure-3PAPISID", "SAPISID")
ORIGIN = "https://music.youtube.com"
FILE_NAME = "account.bin"


# ====================================================================== cookies → заголовки
def cookie_header(cookies: Iterable[Dict[str, Any]]) -> str:
    """[{name, value, domain}] → строка Cookie для youtube.com (без дублей; приоритет у .youtube.com)."""
    picked: Dict[str, str] = {}
    rank: Dict[str, int] = {}
    for c in cookies:
        name, value, domain = str(c.get("name") or ""), str(c.get("value") or ""), str(c.get("domain") or "")
        if not name or not domain.lstrip(".").endswith("youtube.com"):
            continue
        r = 0 if domain in (".youtube.com", "youtube.com") else 1
        if name not in picked or r < rank[name]:
            picked[name], rank[name] = value, r
    return "; ".join(f"{k}={v}" for k, v in picked.items())


def cookie_names(cookie: str) -> List[str]:
    sc = SimpleCookie()
    try:
        sc.load(cookie.replace('"', ""))
    except Exception:  # noqa: BLE001
        return []
    return list(sc.keys())


def has_required(cookie: str) -> bool:
    names = set(cookie_names(cookie))
    return all(n in names for n in REQUIRED)


def build_headers(data: Dict[str, Any]) -> Dict[str, str]:
    """Данные входа → заголовки для YTMusic(auth=...). authorization — заглушка: по слову SAPISIDHASH
    ytmusicapi понимает, что это вход «как браузер», и сама подписывает каждый запрос."""
    ua = data.get("userAgent") or ("Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 "
                                   "(KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36")
    return {
        "user-agent": ua,
        "accept": "*/*",
        "accept-language": "ru-RU,ru;q=0.9,en;q=0.8" if not is_en() else "en-US,en;q=0.9",
        "content-type": "application/json",
        "x-goog-authuser": str(data.get("authuser") or "0"),
        "x-origin": ORIGIN,
        "origin": ORIGIN,
        "authorization": "SAPISIDHASH 0_0",
        "cookie": data["cookie"],
    }


# ====================================================================== хранилище
def _dpapi(data: bytes, encrypt: bool) -> bytes:
    import ctypes
    from ctypes import wintypes

    class Blob(ctypes.Structure):
        _fields_ = [("cbData", wintypes.DWORD), ("pbData", ctypes.POINTER(ctypes.c_char))]

    buf = ctypes.create_string_buffer(data, len(data))
    src = Blob(len(data), ctypes.cast(buf, ctypes.POINTER(ctypes.c_char)))
    dst = Blob()
    crypt32, kernel32 = ctypes.windll.crypt32, ctypes.windll.kernel32
    fn = crypt32.CryptProtectData if encrypt else crypt32.CryptUnprotectData
    ok = fn(ctypes.byref(src), None, None, None, None, 0x01, ctypes.byref(dst))   # UI_FORBIDDEN
    if not ok:
        raise OSError("DPAPI: " + str(ctypes.GetLastError()))
    try:
        return ctypes.string_at(dst.pbData, dst.cbData)
    finally:
        kernel32.LocalFree(dst.pbData)


class AccountStore:
    """save / load / clear данных входа. backend — где они лежат (для «Настройки» и диагностики)."""

    def __init__(self, path: Optional[Path] = None, use_keyring: bool = True) -> None:
        self.path = path or (data_dir() / FILE_NAME)
        self._use_keyring = use_keyring and not os.environ.get("RADIOFILL_NO_KEYRING")
        self.backend = ""

    def _keyring(self):
        if not self._use_keyring:
            return None
        try:
            import keyring
            from keyring.backends import fail

            kr = keyring.get_keyring()
            if isinstance(kr, fail.Keyring) or "fail" in type(kr).__module__ or "null" in type(kr).__module__:
                return None
            return keyring
        except Exception:  # noqa: BLE001
            return None

    # ---------- keyring, частями ----------
    def _kr_save(self, kr, text: str) -> None:
        parts = [text[i:i + CHUNK] for i in range(0, len(text), CHUNK)] or [""]
        old = self._kr_count(kr)
        for i, p in enumerate(parts):
            kr.set_password(SERVICE, f"{KEY}.{i}", p)
        kr.set_password(SERVICE, f"{KEY}.n", str(len(parts)))
        for i in range(len(parts), old):
            try:
                kr.delete_password(SERVICE, f"{KEY}.{i}")
            except Exception:  # noqa: BLE001
                pass

    def _kr_count(self, kr) -> int:
        try:
            return int(kr.get_password(SERVICE, f"{KEY}.n") or 0)
        except Exception:  # noqa: BLE001
            return 0

    def _kr_load(self, kr) -> Optional[str]:
        n = self._kr_count(kr)
        if n <= 0:
            return None
        parts = []
        for i in range(n):
            p = kr.get_password(SERVICE, f"{KEY}.{i}")
            if p is None:
                return None
            parts.append(p)
        return "".join(parts)

    def _kr_clear(self, kr) -> None:
        n = self._kr_count(kr)
        for name in [f"{KEY}.{i}" for i in range(n)] + [f"{KEY}.n"]:
            try:
                kr.delete_password(SERVICE, name)
            except Exception:  # noqa: BLE001
                pass

    # ---------- файл ----------
    def _file_save(self, text: str) -> None:
        raw = text.encode("utf-8")
        if sys.platform == "win32":
            blob, kind = _dpapi(raw, True), b"D1"
        else:
            blob, kind = raw, b"P1"
        self.path.parent.mkdir(parents=True, exist_ok=True)
        tmp = self.path.with_suffix(".tmp")
        with open(tmp, "wb") as f:
            f.write(kind + base64.b64encode(blob))
        if sys.platform != "win32":
            os.chmod(tmp, 0o600)
        os.replace(tmp, self.path)

    def _file_load(self) -> Optional[str]:
        try:
            data = self.path.read_bytes()
        except OSError:
            return None
        kind, body = data[:2], base64.b64decode(data[2:])
        if kind == b"D1":
            if sys.platform != "win32":
                return None
            return _dpapi(body, False).decode("utf-8")
        if kind == b"P1":
            return body.decode("utf-8")
        return None

    # ---------- общее ----------
    def save(self, data: Dict[str, Any]) -> str:
        text = json.dumps(data, ensure_ascii=False)
        kr = self._keyring()
        if kr is not None:
            try:
                self._kr_save(kr, text)
                if self._kr_load(kr) == text:
                    self.backend = "keyring"
                    try:
                        self.path.unlink()
                    except OSError:
                        pass
                    return self.backend
            except Exception as exc:  # noqa: BLE001
                log.warning("keyring не сохранил данные входа: %s — используем файл", exc)
        self._file_save(text)
        self.backend = "dpapi" if sys.platform == "win32" else "file"
        return self.backend

    def load(self) -> Optional[Dict[str, Any]]:
        text = None
        kr = self._keyring()
        if kr is not None:
            try:
                text = self._kr_load(kr)
                if text:
                    self.backend = "keyring"
            except Exception as exc:  # noqa: BLE001
                log.warning("keyring не прочитал данные входа: %s", exc)
        if not text:
            try:
                text = self._file_load()
            except Exception as exc:  # noqa: BLE001
                log.warning("Не удалось прочитать данные входа: %s", exc)
                text = None
            if text:
                self.backend = "dpapi" if sys.platform == "win32" else "file"
        if not text:
            return None
        try:
            data = json.loads(text)
        except ValueError:
            return None
        if not isinstance(data, dict) or not data.get("cookie") or not has_required(data["cookie"]):
            return None
        return data

    def clear(self) -> None:
        kr = self._keyring()
        if kr is not None:
            self._kr_clear(kr)
        try:
            self.path.unlink()
        except OSError:
            pass
        self.backend = ""


def describe_backend(backend: str) -> str:
    return {"keyring": tr("Диспетчер учётных данных Windows") if sys.platform == "win32" else tr("системное хранилище паролей"),
            "dpapi": tr("зашифрованный файл (Windows DPAPI)"),
            "file": tr("файл, доступный только вам")}.get(backend, "")


def now() -> float:
    return time.time()


# ====================================================================== запасной способ: вставить вручную
def parse_pasted(text: str) -> Optional[Dict[str, Any]]:
    """Если встроенный вход не сработал: пользователь копирует из браузера (F12 → Сеть → запрос к
    music.youtube.com/youtubei/…) заголовки запроса, «Копировать как cURL» или просто строку Cookie.
    → {"cookie", "authuser", "userAgent"} или None."""
    import re

    text = (text or "").strip()
    if not text:
        return None
    cookie = ""
    authuser = "0"
    ua = ""
    if text.startswith("{"):
        try:
            d = {str(k).lower(): v for k, v in json.loads(text).items()}
            cookie, authuser, ua = d.get("cookie", ""), str(d.get("x-goog-authuser", "0")), d.get("user-agent", "")
        except (ValueError, AttributeError):
            return None
    else:
        flat = text.replace("\\\r\n", " ").replace("\\\n", " ")
        m = re.search(r"""(?:-H|--header)\s+(['"])cookie:\s*(.+?)\1""", flat, re.I)
        if m:
            cookie = m.group(2)
        m2 = re.search(r"""(?:-b|--cookie)\s+(['"])(.+?)\1""", flat)
        if not cookie and m2:
            cookie = m2.group(2)
        lines = [ln.strip() for ln in text.splitlines()]
        for i, ln in enumerate(lines):
            low = ln.lower()
            # «Cookie: …» в одну строку или Firefox/Chrome: имя и значение на соседних строках
            if not cookie and (low.startswith("cookie:") or low == "cookie"):
                cookie = ln.split(":", 1)[1].strip() if ":" in ln else (lines[i + 1] if i + 1 < len(lines) else "")
            if low.startswith("x-goog-authuser"):
                v = ln.split(":", 1)[1].strip() if ":" in ln else (lines[i + 1] if i + 1 < len(lines) else "0")
                authuser = v or "0"
            if low.startswith("user-agent"):
                ua = ln.split(":", 1)[1].strip() if ":" in ln else (lines[i + 1] if i + 1 < len(lines) else "")
        m3 = re.search(r"""x-goog-authuser:\s*(\d+)""", flat, re.I)
        if m3:
            authuser = m3.group(1)
        if not cookie and "=" in text and ";" in text and "\n" not in text:
            cookie = text                         # просто строка cookies
    cookie = cookie.strip().strip("'\"")
    if cookie.lower().startswith("cookie:"):
        cookie = cookie[7:].strip()
    if not cookie or not has_required(cookie):
        return None
    return {"cookie": cookie, "authuser": authuser if str(authuser).isdigit() else "0", "userAgent": ua}
