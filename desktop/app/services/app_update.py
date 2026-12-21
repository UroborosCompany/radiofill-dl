from __future__ import annotations

import hashlib
import logging
import os
import re
import subprocess
import sys
from pathlib import Path
from typing import Callable, List, Optional

import requests

from .. import USER_AGENT, VERSION
from ..paths import cache_dir, portable_root

log = logging.getLogger(__name__)

REPO = "UroborosCompany/radiofill-dl"
REPO_URL = f"https://github.com/{REPO}"
RELEASES_URL = f"{REPO_URL}/releases"
COMPANY_URL = "https://github.com/UroborosCompany"
API = f"https://api.github.com/repos/{REPO}/releases?per_page=30"
SETUP_RE = re.compile(r"RadioFill_DL_(\d+(?:\.\d+){1,3})_setup\.exe")
SILENT_ARGS = ["/VERYSILENT", "/SUPPRESSMSGBOXES", "/NORESTART", "/SP-"]


def parse_version(v: str) -> tuple:
    return tuple(int(x) if x.isdigit() else 0 for x in str(v).split("."))


def compare(a: str, b: str) -> int:
    x, y = list(parse_version(a)), list(parse_version(b))
    n = max(len(x), len(y))
    x += [0] * (n - len(x))
    y += [0] * (n - len(y))
    return (x > y) - (x < y)


def pick_latest(releases: List[dict]) -> Optional[dict]:
    best: Optional[dict] = None
    for r in releases or []:
        if r.get("draft") or r.get("prerelease"):
            continue
        for a in r.get("assets") or []:
            m = SETUP_RE.fullmatch(a.get("name") or "")
            if not m:
                continue
            v = m.group(1)
            if best is None or compare(v, best["version"]) > 0:
                digest = a.get("digest") or ""
                best = {
                    "version": v,
                    "url": a.get("browser_download_url") or "",
                    "size": int(a.get("size") or 0),
                    "sha256": digest[7:].lower() if digest.startswith("sha256:") else "",
                    "page": r.get("html_url") or RELEASES_URL,
                    "name": a.get("name"),
                }
    return best


def is_newer(rel: Optional[dict], current: str = VERSION) -> bool:
    return bool(rel) and compare(rel["version"], current) > 0


def can_self_install() -> bool:
    if sys.platform != "win32" or not getattr(sys, "frozen", False) or portable_root() is not None:
        return False
    return (Path(sys.executable).resolve().parent / "unins000.exe").is_file()


def updates_dir() -> Path:
    d = cache_dir().parent / "updates"
    d.mkdir(parents=True, exist_ok=True)
    return d


def fetch_latest(timeout: float = 20) -> Optional[dict]:
    r = requests.get(API, timeout=timeout, headers={"Accept": "application/vnd.github+json", "User-Agent": USER_AGENT})
    r.raise_for_status()
    return pick_latest(r.json())


def _sha256(p: Path) -> str:
    h = hashlib.sha256()
    with p.open("rb") as f:
        for chunk in iter(lambda: f.read(1 << 16), b""):
            h.update(chunk)
    return h.hexdigest()


def _valid(p: Path, rel: dict) -> bool:
    if not p.is_file():
        return False
    if rel.get("size") and p.stat().st_size != rel["size"]:
        return False
    with p.open("rb") as f:
        if f.read(2) != b"MZ":
            return False
    return not rel.get("sha256") or _sha256(p) == rel["sha256"]


def download(rel: dict, progress: Optional[Callable[[int], None]] = None) -> Path:
    out = updates_dir() / rel["name"]
    if _valid(out, rel):
        return out
    part = out.with_name(out.name + ".part")
    with requests.get(rel["url"], stream=True, timeout=30, headers={"User-Agent": USER_AGENT}) as r:
        r.raise_for_status()
        total = int(r.headers.get("Content-Length") or rel.get("size") or 0)
        done, shown = 0, -1
        with part.open("wb") as f:
            for chunk in r.iter_content(1 << 16):
                f.write(chunk)
                done += len(chunk)
                pct = done * 100 // total if total else 0
                if progress and pct != shown:
                    shown = pct
                    progress(pct)
    if not _valid(part, rel):
        part.unlink(missing_ok=True)
        raise IOError("downloaded file is damaged")
    out.unlink(missing_ok=True)
    part.rename(out)
    return out


def cleanup() -> None:
    try:
        for f in updates_dir().iterdir():
            m = SETUP_RE.search(f.name)
            if not m or compare(m.group(1), VERSION) <= 0:
                f.unlink(missing_ok=True)
    except OSError:
        log.debug("cleanup", exc_info=True)


def ready_installer() -> Optional[Path]:
    best: Optional[Path] = None
    for f in updates_dir().glob("RadioFill_DL_*_setup.exe"):
        m = SETUP_RE.fullmatch(f.name)
        if m and compare(m.group(1), VERSION) > 0:
            if best is None or compare(m.group(1), SETUP_RE.fullmatch(best.name).group(1)) > 0:
                best = f
    return best


def installer_command(setup: Path, pid: int) -> List[str]:
    path = str(setup).replace("'", "''")
    args = ",".join(f"'{a}'" for a in SILENT_ARGS)
    script = (f"Wait-Process -Id {pid} -ErrorAction SilentlyContinue; "
              f"Start-Process -FilePath '{path}' -ArgumentList {args}")
    return ["powershell", "-NoProfile", "-NonInteractive", "-WindowStyle", "Hidden",
            "-ExecutionPolicy", "Bypass", "-Command", script]


def launch_installer(setup: Path) -> bool:
    if sys.platform != "win32":
        return False
    flags = 0x00000008 | 0x00000200 | 0x08000000
    try:
        subprocess.Popen(installer_command(setup, os.getpid()), creationflags=flags, close_fds=True,
                         stdin=subprocess.DEVNULL, stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
        log.info("Обновление %s поставится после выхода", setup.name)
        return True
    except OSError:
        log.exception("Не удалось запустить установку обновления")
        return False
