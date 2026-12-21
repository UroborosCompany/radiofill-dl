"""Скачать libmpv-2.dll (сборка shinchiro/mpv-winbuild-cmake) в папку vendor.

    python scripts/get_libmpv.py          # скачать, если файла ещё нет
    python scripts/get_libmpv.py --force  # обновить

Архив .7z распаковывается встроенным в Windows tar.exe, а если не получилось —
через 7-Zip (7z.exe). Если нет ни того, ни другого, скрипт подскажет, что сделать вручную.
"""

from __future__ import annotations

import os
import shutil
import subprocess
import sys
import tempfile
from pathlib import Path

import requests

ROOT = Path(__file__).resolve().parents[1]
VENDOR = ROOT / "vendor"
API = "https://api.github.com/repos/shinchiro/mpv-winbuild-cmake/releases/latest"
PAGE = "https://github.com/shinchiro/mpv-winbuild-cmake/releases"
DLL = "libmpv-2.dll"


def find_7z() -> str | None:
    exe = shutil.which("7z") or shutil.which("7za")
    if exe:
        return exe
    for base in (os.environ.get("ProgramFiles"), os.environ.get("ProgramFiles(x86)")):
        if base and (Path(base) / "7-Zip" / "7z.exe").exists():
            return str(Path(base) / "7-Zip" / "7z.exe")
    return None


def extract(archive: Path, dest: Path) -> bool:
    tools = []
    tar = shutil.which("bsdtar") or shutil.which("tar")
    if tar:
        tools.append([tar, "-xf", str(archive), "-C", str(dest), DLL])
    sz = find_7z()
    if sz:
        tools.append([sz, "e", "-y", f"-o{dest}", str(archive), DLL])
    for cmd in tools:
        try:
            subprocess.run(cmd, check=True, capture_output=True, timeout=300)
            if (dest / DLL).exists():
                return True
        except (subprocess.SubprocessError, OSError):
            continue
    try:  # py7zr ставит scripts/build.py; при обычной установке его может не быть
        import py7zr

        with py7zr.SevenZipFile(archive, "r") as z:
            z.extract(path=dest, targets=[DLL])
        return (dest / DLL).exists()
    except Exception:  # noqa: BLE001 — нет py7zr или архив не читается
        return False


def main() -> int:
    VENDOR.mkdir(exist_ok=True)
    target = VENDOR / DLL
    if target.exists() and "--force" not in sys.argv:
        print(f"{DLL} уже лежит в {VENDOR}. Для обновления добавьте --force")
        return 0

    print("Ищу последний выпуск mpv-winbuild-cmake…")
    rel = requests.get(API, timeout=30).json()
    asset = next((a for a in rel.get("assets", [])
                  if a["name"].startswith("mpv-dev-x86_64-") and "-v3-" not in a["name"]), None)
    if not asset:
        print(f"Архив mpv-dev-x86_64 не найден. Скачайте вручную: {PAGE}")
        return 1

    with tempfile.TemporaryDirectory() as tmp:
        tmp = Path(tmp)
        archive = tmp / asset["name"]
        print(f"Скачиваю {asset['name']} ({asset['size'] / 1e6:.1f} МБ)…")
        with requests.get(asset["browser_download_url"], stream=True, timeout=300) as r:
            r.raise_for_status()
            with open(archive, "wb") as f:
                for chunk in r.iter_content(1 << 20):
                    f.write(chunk)
        if not extract(archive, tmp):
            keep = VENDOR / asset["name"]
            shutil.copy2(archive, keep)
            print("Не удалось распаковать архив автоматически.\n"
                  f"Архив сохранён: {keep}\n"
                  f"Откройте его в 7-Zip (https://7-zip.org) и положите {DLL} в папку {VENDOR}")
            return 1
        shutil.move(str(tmp / DLL), target)
    print(f"Готово: {target}")
    return 0


if __name__ == "__main__":
    sys.exit(main())
