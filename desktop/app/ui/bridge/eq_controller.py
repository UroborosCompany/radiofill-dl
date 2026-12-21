"""Эквалайзер и звук для QML: полосы, пресеты, автопресеты, баланс/моно/стерео, нормализация, устройство вывода."""

from __future__ import annotations

import logging
from pathlib import Path
from typing import Any, Dict, List, Optional

from PySide6.QtCore import Property, QObject, QTimer, Signal, Slot

from ...core import eq as eqm
from ...core.db import Database
from ...core.player import AudioEngine
from .app_controller import AppController
from ...i18n import tr

log = logging.getLogger("radiofill.eq")

USER_PREFIX = "user:"
_CURVE_FREQS = eqm.curve_freqs(96)


def _user_id(name: str) -> str:
    return USER_PREFIX + name


class EqController(QObject):
    changed = Signal()          # полосы / Preamp / вкл / A/B / кривая
    presetsChanged = Signal()
    presetChanged = Signal()    # выбранный пресет / признак «изменён»
    stationChanged = Signal()   # привязки и поправка громкости текущей станции
    soundChanged = Signal()     # баланс, моно, ширина, нормализация, автопресет для радио
    devicesChanged = Signal()

    def __init__(self, engine: AudioEngine, db: Database, app: AppController, parent=None) -> None:
        super().__init__(parent)
        self._e = engine
        self._db = db
        self._app = app

        saved = db.get_setting("eq.state", {}) or {}
        self._gains: List[float] = eqm.clean_gains(saved.get("gains", eqm.FLAT))
        self._preamp = eqm.snap(saved.get("preamp", 0), eqm.PREAMP_MIN, eqm.PREAMP_MAX)
        self._enabled = bool(saved.get("enabled", True))
        self._auto_preamp = bool(saved.get("autoPreamp", True))
        self._preset_id = str(saved.get("presetId", "Flat"))
        self._bypass = False

        snd = db.get_setting("audio.sound", {}) or {}
        self._balance = max(-1.0, min(1.0, float(snd.get("balance", 0) or 0)))
        self._mono = bool(snd.get("mono", False))
        self._width = max(0.0, min(1.0, float(snd.get("width", 0) or 0)))
        self._normalizer = snd.get("normalizer", "off") if snd.get("normalizer") in eqm.NORMALIZERS else "off"
        self._radio_preset = str(snd.get("radioPreset", "") or "")
        self._device = str(db.get_setting("audio.device", "auto") or "auto")

        self._user: List[Dict[str, Any]] = db.list_eq_presets()

        # текущая станция и автопресет
        self._station: Dict[str, Any] = {}
        self._station_offset = 0.0
        self._station_preset = ""
        self._auto_from: Optional[str] = None       # какой автопресет сейчас действует
        self._global: Optional[Dict[str, Any]] = None  # ручные настройки, которые он временно заменил

        self._save_timer = QTimer(self, singleShot=True, interval=600)
        self._save_timer.timeout.connect(self._save)
        engine.devicesChanged.connect(self.devicesChanged)

        if self._device != "auto":
            engine.set_audio_device(self._device)
        self._push()

    # ================= вспомогательное =================
    def _state(self) -> eqm.FilterState:
        return eqm.FilterState(
            gains=tuple(self._gains), preamp=self._preamp, eq_enabled=self._enabled, bypass=self._bypass,
            auto_preamp=self._auto_preamp, station_offset=self._station_offset, balance=self._balance,
            mono=self._mono, width=self._width, normalizer=self._normalizer,
        )

    def _push(self) -> None:
        try:
            self._e.set_filters(self._state())
        except Exception:  # noqa: BLE001
            log.exception("Не удалось применить фильтры")

    def _save(self) -> None:
        if self._auto_from is None:  # автопресет станции не должен затирать ручные настройки
            self._db.set_setting("eq.state", {
                "gains": self._gains, "preamp": self._preamp, "enabled": self._enabled,
                "autoPreamp": self._auto_preamp, "presetId": self._preset_id,
            })
        else:
            g = dict(self._global or {})
            g.update(enabled=self._enabled, autoPreamp=self._auto_preamp)
            self._db.set_setting("eq.state", g)

    def _save_sound(self) -> None:
        self._db.set_setting("audio.sound", {
            "balance": self._balance, "mono": self._mono, "width": self._width,
            "normalizer": self._normalizer, "radioPreset": self._radio_preset,
        })

    def _touched(self) -> None:
        """Пользователь сам подвинул ползунок/Preamp: автопресет перестаёт действовать."""
        if self._auto_from is not None:
            self._auto_from = None
            self._global = None
        self._push()
        self.changed.emit()
        self.presetChanged.emit()
        self._save_timer.start()

    def _preset_values(self, pid: str) -> Optional[Dict[str, Any]]:
        if pid in eqm.BUILTIN_PRESETS:
            return {"gains": [float(x) for x in eqm.BUILTIN_PRESETS[pid][1]], "preamp": 0.0}
        if pid.startswith(USER_PREFIX):
            name = pid[len(USER_PREFIX):]
            for p in self._user:
                if p["name"] == name:
                    return {"gains": list(p["gains"]), "preamp": float(p["preamp"])}
        return None

    def _preset_name(self, pid: str) -> str:
        if pid in eqm.BUILTIN_PRESETS:
            return eqm.BUILTIN_PRESETS[pid][0]
        if pid.startswith(USER_PREFIX):
            return pid[len(USER_PREFIX):]
        return ""

    def _load_values(self, pid: str) -> bool:
        vals = self._preset_values(pid)
        if vals is None:
            return False
        self._gains = eqm.clean_gains(vals["gains"])
        self._preamp = eqm.snap(vals["preamp"], eqm.PREAMP_MIN, eqm.PREAMP_MAX)
        self._preset_id = pid
        return True

    # ================= свойства: полосы =================
    def _modified(self) -> bool:
        vals = self._preset_values(self._preset_id)
        if vals is None:
            return True
        return eqm.clean_gains(vals["gains"]) != self._gains or vals["preamp"] != self._preamp

    def _curve(self) -> List[float]:
        st = self._state()
        if not st.eq_active():
            return [0.0] * len(_CURVE_FREQS)
        return [round(v, 2) for v in eqm.response_db(self._gains, _CURVE_FREQS)]

    def _auto_db(self) -> float:
        return eqm.auto_preamp(self._gains) if self._auto_preamp else 0.0

    def _active(self) -> bool:
        return self._enabled and not self._bypass and (any(self._gains) or self._preamp != 0)

    bandLabels = Property("QVariantList", lambda self: list(eqm.BAND_LABELS), constant=True)
    bandFreqs = Property("QVariantList", lambda self: list(eqm.BANDS), constant=True)
    curveFreqs = Property("QVariantList", lambda self: [round(f, 2) for f in _CURVE_FREQS], constant=True)
    gains = Property("QVariantList", lambda self: list(self._gains), notify=changed)
    preamp = Property(float, lambda self: self._preamp, notify=changed)
    enabled = Property(bool, lambda self: self._enabled, notify=changed)
    bypass = Property(bool, lambda self: self._bypass, notify=changed)
    autoPreamp = Property(bool, lambda self: self._auto_preamp, notify=changed)
    autoPreampDb = Property(float, _auto_db, notify=changed)
    curve = Property("QVariantList", _curve, notify=changed)
    isActive = Property(bool, _active, notify=changed)

    presetId = Property(str, lambda self: self._preset_id, notify=presetChanged)
    presetName = Property(str, lambda self: self._preset_name(self._preset_id), notify=presetChanged)
    modified = Property(bool, _modified, notify=presetChanged)
    isUserPreset = Property(bool, lambda self: self._preset_id.startswith(USER_PREFIX), notify=presetChanged)
    autoPresetFrom = Property(str, lambda self: self._auto_from or "", notify=presetChanged)

    def _presets(self) -> List[Dict[str, Any]]:
        out = [{"id": pid, "name": name, "builtin": True} for pid, (name, _g) in eqm.BUILTIN_PRESETS.items()]
        out += [{"id": _user_id(p["name"]), "name": p["name"], "builtin": False} for p in self._user]
        return out

    presets = Property("QVariantList", _presets, notify=presetsChanged)

    # ================= действия: полосы =================
    @Slot(int, float)
    def setGain(self, band: int, value: float) -> None:  # noqa: N802
        if 0 <= band < len(self._gains):
            v = eqm.snap(value)
            if v != self._gains[band]:
                self._gains[band] = v
                self._touched()

    @Slot(int, float)
    def nudgeGain(self, band: int, delta: float) -> None:  # noqa: N802
        if 0 <= band < len(self._gains):
            self.setGain(band, self._gains[band] + delta)

    @Slot(float)
    def setPreamp(self, value: float) -> None:  # noqa: N802
        v = eqm.snap(value, eqm.PREAMP_MIN, eqm.PREAMP_MAX)
        if v != self._preamp:
            self._preamp = v
            self._touched()

    @Slot(bool)
    def setEnabled(self, on: bool) -> None:  # noqa: N802
        self._enabled = bool(on)
        self._bypass = False
        self._push()
        self.changed.emit()
        self._save_timer.start()

    @Slot(bool)
    def setBypass(self, on: bool) -> None:  # noqa: N802
        if self._bypass != bool(on):
            self._bypass = bool(on)
            self._push()
            self.changed.emit()

    @Slot(bool)
    def setAutoPreamp(self, on: bool) -> None:  # noqa: N802
        self._auto_preamp = bool(on)
        self._push()
        self.changed.emit()
        self._save_timer.start()

    @Slot()
    def resetBands(self) -> None:  # noqa: N802
        self._gains = list(eqm.FLAT)
        self._preamp = 0.0
        self._preset_id = "Flat"
        self._touched()

    @Slot(str)
    def applyPreset(self, pid: str) -> None:  # noqa: N802
        if self._load_values(pid):
            self._enabled = True
            self._bypass = False
            self._touched()

    # ================= свои пресеты =================
    def _name_error(self, name: str, allow: str = "") -> str:
        if not name:
            return tr("Введите название")
        if len(name) > 60:
            return tr("Слишком длинное название")
        if name != allow and any(p["name"].lower() == name.lower() for p in self._user):
            return tr("Пресет с таким названием уже есть")
        if any(n.lower() == name.lower() or pid.lower() == name.lower()
               for pid, (n, _g) in eqm.BUILTIN_PRESETS.items()):
            return tr("Так называется встроенный пресет")
        return ""

    def _reload_user(self) -> None:
        self._user = self._db.list_eq_presets()
        self.presetsChanged.emit()

    @Slot(str, result=str)
    def savePresetAs(self, name: str) -> str:  # noqa: N802
        name = (name or "").strip()
        err = self._name_error(name)
        if err:
            return err
        self._db.save_eq_preset(name, self._gains, self._preamp)
        self._reload_user()
        self._preset_id = _user_id(name)
        self.presetChanged.emit()
        self._save_timer.start()
        self._app.toast(tr("Пресет «{name}» сохранён").format(name=name))
        return ""

    @Slot()
    def updatePreset(self) -> None:  # noqa: N802
        """Перезаписать выбранный свой пресет текущими ползунками."""
        if self._preset_id.startswith(USER_PREFIX):
            name = self._preset_id[len(USER_PREFIX):]
            self._db.save_eq_preset(name, self._gains, self._preamp)
            self._reload_user()
            self.presetChanged.emit()
            self._app.toast(tr("Пресет «{name}» обновлён").format(name=name))

    @Slot(str, str, result=str)
    def renamePreset(self, old: str, new: str) -> str:  # noqa: N802
        new = (new or "").strip()
        if new == old:
            return ""
        err = self._name_error(new, allow=old)
        if err:
            return err
        self._db.rename_eq_preset(old, new)
        for attr in ("_preset_id", "_radio_preset"):
            if getattr(self, attr) == _user_id(old):
                setattr(self, attr, _user_id(new))
        if self._station_preset == _user_id(old):
            self._station_preset = _user_id(new)
        self._reload_user()
        self._save_sound()
        self._save_timer.start()
        self.presetChanged.emit()
        self.stationChanged.emit()
        self.soundChanged.emit()
        return ""

    @Slot(str)
    def deletePreset(self, name: str) -> None:  # noqa: N802
        self._db.delete_eq_preset(name)
        uid = _user_id(name)
        if self._preset_id == uid:
            self._preset_id = ""  # ползунки остаются как были — просто «свои настройки»
        if self._radio_preset == uid:
            self._radio_preset = ""
            self._save_sound()
        if self._station_preset == uid:
            self._station_preset = ""
        self._reload_user()
        self._save_timer.start()
        self.presetChanged.emit()
        self.stationChanged.emit()
        self.soundChanged.emit()
        self._app.toast(tr("Пресет «{name}» удалён").format(name=name))

    @Slot(str, result=str)
    def duplicatePreset(self, pid: str) -> str:  # noqa: N802
        vals = self._preset_values(pid)
        if vals is None:
            return tr("Пресет не найден")
        base = self._preset_name(pid).split(" (")[0]
        n = 2
        name = tr("{base} (копия)").format(base=base)
        while self._name_error(name):
            name = tr("{base} (копия {n})").format(base=base, n=n)
            n += 1
        self._db.save_eq_preset(name, vals["gains"], vals["preamp"])
        self._reload_user()
        self.applyPreset(_user_id(name))
        self._app.toast(tr("Создан пресет «{name}»").format(name=name))
        return name

    # ---------- экспорт / импорт ----------
    def export_to(self, path: str) -> int:
        Path(path).write_text(eqm.export_presets(self._user), encoding="utf-8")
        return len(self._user)

    def import_from(self, path: str) -> int:
        items = eqm.import_presets(Path(path).read_text(encoding="utf-8-sig"))
        for it in items:
            name = it["name"]
            if any(n.lower() == name.lower() for n, _g in eqm.BUILTIN_PRESETS.values()) or name in eqm.BUILTIN_PRESETS:
                name += tr(" (импорт)")
            self._db.save_eq_preset(name, it["gains"], it["preamp"])
        self._reload_user()
        return len(items)

    @Slot()
    def exportPresets(self) -> None:  # noqa: N802
        if not self._user:
            self._app.toast(tr("Своих пресетов пока нет — сначала сохраните хотя бы один"))
            return
        from PySide6.QtWidgets import QFileDialog

        path, _ = QFileDialog.getSaveFileName(None, tr("Экспорт пресетов эквалайзера"),
                                              str(Path.home() / "RadioFill_EQ_presets.json"), "JSON (*.json)")
        if path:
            try:
                n = self.export_to(path)
                self._app.toast(tr("Экспортировано пресетов: {n}").format(n=n))
            except OSError as exc:
                self._app.toast(tr("Не удалось сохранить файл: {exc}").format(exc=exc))

    @Slot()
    def importPresets(self) -> None:  # noqa: N802
        from PySide6.QtWidgets import QFileDialog

        path, _ = QFileDialog.getOpenFileName(None, tr("Импорт пресетов эквалайзера"), str(Path.home()),
                                              tr("JSON (*.json);;Все файлы (*)"))
        if path:
            try:
                n = self.import_from(path)
                self._app.toast(tr("Импортировано пресетов: {n}").format(n=n))
            except (OSError, ValueError) as exc:
                self._app.toast(tr("Не удалось импортировать: {exc}").format(exc=exc))

    # ================= текущая станция: автопресет и поправка громкости =================
    def on_station(self, station: Dict[str, Any]) -> None:
        """Вызывается при смене станции (до запуска потока — чтобы фильтры уже были готовы)."""
        self._station = dict(station or {})
        uuid = self._station.get("uuid") or ""
        prefs = self._db.get_station_prefs(uuid) if uuid else {"volume_offset": 0.0, "eq_preset": None}
        self._station_offset = eqm.snap(prefs["volume_offset"], eqm.OFFSET_MIN, eqm.OFFSET_MAX)
        self._station_preset = prefs["eq_preset"] or ""
        if self._station_preset and self._preset_values(self._station_preset) is None:
            self._station_preset = ""
        target = self._station_preset or self._radio_preset
        if target and self._preset_values(target) is None:
            target = ""
        self._apply_auto(target)
        self._push()
        self.changed.emit()
        self.presetChanged.emit()
        self.stationChanged.emit()

    def on_track(self) -> None:
        """Играет трек YouTube: настройки конкретной станции и пресет «для радио» не действуют."""
        self._station = {}
        self._station_offset = 0.0
        self._station_preset = ""
        self._apply_auto("")
        self._push()
        self.changed.emit()
        self.presetChanged.emit()
        self.stationChanged.emit()

    def _apply_auto(self, target: str) -> None:
        if target:
            if self._auto_from is None:
                self._global = {"gains": list(self._gains), "preamp": self._preamp, "presetId": self._preset_id,
                                "enabled": self._enabled, "autoPreamp": self._auto_preamp}
            self._load_values(target)
            self._auto_from = target
            self._bypass = False
        elif self._auto_from is not None:
            g = self._global or {}
            self._gains = eqm.clean_gains(g.get("gains", eqm.FLAT))
            self._preamp = float(g.get("preamp", 0))
            self._preset_id = str(g.get("presetId", "Flat"))
            self._auto_from = None
            self._global = None

    def _station_name(self) -> str:
        return str(self._station.get("name") or "")

    stationName = Property(str, _station_name, notify=stationChanged)
    hasStation = Property(bool, lambda self: bool(self._station.get("uuid")), notify=stationChanged)
    stationOffset = Property(float, lambda self: self._station_offset, notify=stationChanged)
    stationPreset = Property(str, lambda self: self._station_preset, notify=stationChanged)

    @Slot(float)
    def setStationOffset(self, value: float) -> None:  # noqa: N802
        uuid = self._station.get("uuid")
        if not uuid:
            return
        v = eqm.snap(value, eqm.OFFSET_MIN, eqm.OFFSET_MAX)
        if v != self._station_offset:
            self._station_offset = v
            self._db.set_station_pref(uuid, volume_offset=v)
            self._push()
            self.stationChanged.emit()
            self.changed.emit()

    @Slot(str)
    def setStationPreset(self, pid: str) -> None:  # noqa: N802
        """Привязать пресет к текущей станции ("" — отвязать)."""
        uuid = self._station.get("uuid")
        if not uuid:
            return
        pid = pid if pid and self._preset_values(pid) is not None else ""
        self._station_preset = pid
        self._db.set_station_pref(uuid, eq_preset=pid or None)
        self._apply_auto(pid or self._radio_preset)
        self._push()
        self.changed.emit()
        self.presetChanged.emit()
        self.stationChanged.emit()
        if pid:
            self._app.toast(tr("Для «{v1}» будет включаться «{v3}»").format(v1=self._station_name(), v3=self._preset_name(pid)))

    # ================= вкладка «Звук» =================
    balance = Property(float, lambda self: self._balance, notify=soundChanged)
    mono = Property(bool, lambda self: self._mono, notify=soundChanged)
    width = Property(float, lambda self: self._width, notify=soundChanged)
    normalizer = Property(str, lambda self: self._normalizer, notify=soundChanged)
    radioPreset = Property(str, lambda self: self._radio_preset, notify=soundChanged)

    def _sound_set(self, attr: str, value: Any) -> None:
        if getattr(self, attr) != value:
            setattr(self, attr, value)
            self._push()
            self.soundChanged.emit()
            self._save_sound()

    @Slot(float)
    def setBalance(self, v: float) -> None:  # noqa: N802
        v = round(max(-1.0, min(1.0, float(v))) * 20) / 20  # шаг 5 %
        self._sound_set("_balance", 0.0 if abs(v) < 1e-9 else v)

    @Slot(bool)
    def setMono(self, on: bool) -> None:  # noqa: N802
        self._sound_set("_mono", bool(on))

    @Slot(float)
    def setWidth(self, v: float) -> None:  # noqa: N802
        self._sound_set("_width", round(max(0.0, min(1.0, float(v))) * 20) / 20)

    @Slot(str)
    def setNormalizer(self, mode: str) -> None:  # noqa: N802
        if mode in eqm.NORMALIZERS:
            self._sound_set("_normalizer", mode)

    @Slot(str)
    def setRadioPreset(self, pid: str) -> None:  # noqa: N802
        pid = pid if pid and self._preset_values(pid) is not None else ""
        if pid != self._radio_preset:
            self._radio_preset = pid
            self._save_sound()
            self.soundChanged.emit()
            if self._station:
                self.on_station(self._station)

    # ================= устройство вывода =================
    def _devices(self) -> List[Dict[str, str]]:
        out = [{"name": "auto", "description": tr("Системное по умолчанию")}]
        for d in self._e.audio_devices():
            if d["name"] == "auto":
                continue
            desc = d["description"]
            if d["name"].startswith("wasapi/"):
                desc += " · WASAPI"
            out.append({"name": d["name"], "description": desc})
        return out

    devices = Property("QVariantList", _devices, notify=devicesChanged)
    device = Property(str, lambda self: self._device, notify=devicesChanged)

    @Slot(str)
    def setDevice(self, name: str) -> None:  # noqa: N802
        name = name or "auto"
        if self._e.set_audio_device(name):
            self._device = name
            self._db.set_setting("audio.device", name)
            self.devicesChanged.emit()
            label = next((d["description"] for d in self._devices() if d["name"] == name), name)
            self._app.toast(tr("Звук выводится: {label}").format(label=label))

    @Slot()
    def refreshDevices(self) -> None:  # noqa: N802
        self.devicesChanged.emit()
