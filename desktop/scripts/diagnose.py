"""Диагностика окружения RadioFill DL. Результат — в консоли и в файле diagnose.txt.

    python scripts/diagnose.py
"""

from __future__ import annotations

import os
import platform
import sys
import traceback
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(ROOT))
OUT = ROOT / "diagnose.txt"
lines: list[str] = []


def say(text: str = "") -> None:
    print(text, flush=True)
    lines.append(text)


def main() -> int:
    say(f"Windows: {platform.platform()}")
    say(f"Папка программы: {ROOT}")
    try:
        from app import VERSION
        say(f"RadioFill DL {VERSION}")
    except Exception:  # noqa: BLE001
        say("Не удалось импортировать пакет app:\n" + traceback.format_exc())

    from app.services import qt_dlls

    problems = qt_dlls.prepare()
    say("Предзагрузка Qt: " + ("OK" if not problems else "; ".join(problems)))
    say(qt_dlls.report())

    # пробный импорт модулей QML
    say("\n--- Пробная загрузка QML ---")
    os.environ.setdefault("QT_QUICK_CONTROLS_STYLE", "Basic")
    try:
        from PySide6.QtCore import QByteArray, QUrl
        from PySide6.QtGui import QGuiApplication
        from PySide6.QtQml import QQmlComponent, QQmlEngine

        app = QGuiApplication.instance() or QGuiApplication(sys.argv)  # noqa: F841
        engine = QQmlEngine()
        for imp in ("QtQuick", "QtQuick.Window", "QtQuick.Controls", "QtQuick.Layouts"):
            comp = QQmlComponent(engine)
            comp.setData(QByteArray(f"import QtQuick\nimport {imp}\nItem {{}}".encode()), QUrl("inline.qml"))
            if comp.isError():
                say(f"{imp}: ОШИБКА")
                for e in comp.errors():
                    say("   " + e.toString())
            else:
                say(f"{imp}: OK")
    except Exception:  # noqa: BLE001
        say("Сбой проверки QML:\n" + traceback.format_exc())

    # libmpv
    say("\n--- libmpv ---")
    vendor = ROOT / "vendor" / "libmpv-2.dll"
    say(f"vendor\\libmpv-2.dll: {'есть' if vendor.exists() else 'НЕТ'}"
        + (f" ({vendor.stat().st_size / 1e6:.0f} МБ)" if vendor.exists() else ""))
    try:
        from app.core.player import load_mpv_module

        mpv = load_mpv_module()
        m = mpv.MPV(video=False, ytdl=False, ao="null")
        say(f"libmpv загружается: OK ({m.mpv_version})")
        m.terminate()
    except Exception as exc:  # noqa: BLE001
        say(f"libmpv: ОШИБКА — {exc}")
        if vendor.exists():
            try:
                miss = [x for x in qt_dlls.find_missing(vendor) if "vulkan" in x.lower() or "Qt" not in x]
                if miss:
                    say("Не найдены зависимости libmpv: " + ", ".join(miss[:10]))
            except Exception:  # noqa: BLE001
                pass

    # сеть
    say("\n--- Интеграция с Windows (этапы 5.3 и 6) ---")
    try:
        from app.services import smtc as _smtc
        err = _smtc.import_error()
        say("Пакеты winrt (системная панель мультимедиа): " + ("OK" if not err else "нет — " + err))
        from app.services.wake import WakeTimer
        wt = WakeTimer()
        say("Таймер пробуждения: " + ("OK" if wt.available else "недоступен " + wt.last_error))
        wt.close()
        from app.services import windows as _win
        names = {0: "неизвестно", 1: "экран заблокирован", 2: "полноэкранная программа / презентация",
                 3: "полноэкранная игра", 4: "режим презентации", 5: "можно показывать", 6: "тихий час Windows",
                 7: "полноэкранное приложение"}
        code = _win.notification_state()
        say(f"Уведомления (этап 6): сейчас — {names.get(code, code)}"
            + (" → программа промолчит (если включено «Не показывать поверх игр»)" if _win.notifications_blocked() else ""))
    except Exception as exc:  # noqa: BLE001
        say(f"Проверка не удалась: {exc}")

    say("\n--- Сеть ---")
    try:
        from app.radio.api import RadioBrowser

        rb = RadioBrowser(timeout=8)
        say(f"radio-browser.info: OK, станций в тестовом запросе: {len(rb.browse(kind='top', limit=3))}")
    except Exception as exc:  # noqa: BLE001
        say(f"radio-browser.info: ОШИБКА — {exc}")

    # «За голосом»
    say("\n--- «За голосом» (numpy, PyAV) ---")
    try:
        from app.lyrics import vocals_deps

        miss = vocals_deps.missing()
        if miss:
            say("НЕТ: " + ", ".join(miss) + " — программа предложит скачать их при включении режима")
        else:
            import av
            import numpy

            say(f"numpy {numpy.__version__} · PyAV {av.__version__}")
    except Exception as exc:  # noqa: BLE001
        say(f"ОШИБКА — {exc}")

    # YouTube
    say("\n--- YouTube ---")
    try:
        from app.youtube import deps

        deps.activate()
        v = deps.versions()
        say(f"yt-dlp {v['ytdlp'] or 'НЕТ'} · yt-dlp-ejs {v['ejs'] or 'НЕТ'} · ytmusicapi {v['ytmusicapi'] or 'НЕТ'}")
        say(f"Deno: {v['deno'] or 'НЕ НАЙДЕН — запустите setup.bat'} {v['denoPath']}")
        from app.youtube.catalog import Catalog

        try:
            found = Catalog().search("Queen Bohemian Rhapsody", "tracks")[:1]
            say("YouTube Music поиск: " + ("OK" if found else "пусто"))
        except Exception as exc:  # noqa: BLE001
            found = []
            say(f"YouTube Music поиск: ОШИБКА — {exc} (причина: {exc.__cause__!r})")
        from app.youtube.videosearch import VideoSearch

        try:
            vids = VideoSearch().search("opening", 5)
            say(f"Поиск видео YouTube: {'OK' if vids else 'пусто'} ({len(vids)})")
            if not found and vids:
                found = vids
        except Exception as exc:  # noqa: BLE001
            say(f"Поиск видео YouTube: ОШИБКА — {exc}")
        if found and "--no-stream" not in sys.argv:
            from app.youtube.resolver import Resolver

            r = Resolver().resolve(found[0]["videoId"])
            say(f"Получение звука: OK ({r.get('codec', '')}, {r.get('abr', 0):.0f} кбит/с)")
    except Exception as exc:  # noqa: BLE001
        say(f"YouTube: ОШИБКА — {exc}")

    # аккаунт YouTube Music (этап 7.3) — без самих данных входа
    say("\n--- Аккаунт YouTube Music ---")
    try:
        from app.ui.bridge.account_controller import webengine_available

        say("Встроенный браузер (QtWebEngine): " + ("есть" if webengine_available() else "НЕТ — доступен только вход вручную"))
        try:
            import keyring

            say(f"keyring: {type(keyring.get_keyring()).__module__}")
        except Exception as exc:  # noqa: BLE001
            say(f"keyring: НЕТ ({exc}) — данные входа будут в зашифрованном файле")
        from app.youtube.account import AccountStore, describe_backend

        st = AccountStore()
        data = st.load()
        say("Вход: " + (f"выполнен ({data.get('name') or 'без имени'}), хранится: {describe_backend(st.backend)}"
                         if data else "не выполнен"))
    except Exception as exc:  # noqa: BLE001
        say(f"Аккаунт: ОШИБКА — {exc}")

    # журналы прошлых запусков
    try:
        from app.paths import data_dir

        for name, n in (("crash.log", 60), ("radiofill.log", 80)):
            path = data_dir() / name
            say(f"\n--- {name} (последние {n} строк) ---")
            if path.exists():
                tail = path.read_text(encoding="utf-8", errors="replace").splitlines()[-n:]
                for line in tail:
                    say(line)
            else:
                say("(файла нет)")
    except Exception as exc:  # noqa: BLE001
        say(f"Журналы прочитать не удалось: {exc}")

    OUT.write_text("\n".join(lines), encoding="utf-8")
    print(f"\nОтчёт сохранён: {OUT}")
    return 0


if __name__ == "__main__":
    sys.exit(main())
