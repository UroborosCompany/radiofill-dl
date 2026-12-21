"""Эквалайзер и звуковые фильтры: пресеты, АЧХ, цепочка FFmpeg-фильтров для mpv.

Модуль без Qt — его удобно тестировать. Вся «живость» (изменения без пауз) держится на том,
что цепочка фильтров строится один раз (при запуске потока), а дальше параметры меняются
командами `af-command <метка> <параметр> <значение> <фильтр@имя>`.
"""

from __future__ import annotations

import cmath
import json
import math
from dataclasses import dataclass, replace
from typing import Dict, List, Optional, Sequence, Tuple
from ..i18n import tr

BANDS: Tuple[int, ...] = (31, 62, 125, 250, 500, 1000, 2000, 4000, 8000, 16000)
BAND_LABELS: Tuple[str, ...] = ("31", "62", "125", "250", "500", "1k", "2k", "4k", "8k", "16k")
GAIN_MIN, GAIN_MAX, GAIN_STEP = -12.0, 12.0, 0.5
PREAMP_MIN, PREAMP_MAX = -12.0, 12.0
OFFSET_MIN, OFFSET_MAX = -12.0, 12.0
WIDTH_SLEV_MAX = 2.5  # 100 % «расширения стерео» = коэффициент боковой составляющей 2,5 (как у extrastereo)

EQ_LABEL = "rfeq"       # метка основной цепочки в списке af у mpv
NORM_LABEL = "rfnorm"   # метка фильтра нормализации громкости

FLAT = [0.0] * len(BANDS)

# id пресета -> (название в интерфейсе, усиления полос)
BUILTIN_PRESETS: Dict[str, Tuple[str, List[float]]] = {
    "Flat": (tr("Flat (без обработки)"), [0, 0, 0, 0, 0, 0, 0, 0, 0, 0]),
    "Bass Boost": ("Bass Boost", [6, 5, 4, 2, 0, 0, 0, 0, 0, 0]),
    "Bass Reduce": ("Bass Reduce", [-6, -5, -4, -2, 0, 0, 0, 0, 0, 0]),
    "Treble Boost": ("Treble Boost", [0, 0, 0, 0, 0, 1, 2, 4, 5, 6]),
    "Treble Reduce": ("Treble Reduce", [0, 0, 0, 0, 0, -1, -2, -4, -5, -6]),
    "Rock": ("Rock", [5, 4, 2, -1, -2, -1, 2, 3, 4, 5]),
    "Pop": ("Pop", [-1, 1, 3, 4, 3, 1, 0, -1, -1, -1]),
    "Jazz": ("Jazz", [3, 2, 1, 2, -1, -1, 0, 1, 2, 3]),
    "Classical": ("Classical", [4, 3, 2, 1, 0, 0, 0, 1, 2, 3]),
    "Electronic": ("Electronic / Dance", [6, 5, 2, 0, -2, 1, 0, 2, 4, 5]),
    "Hip-Hop": ("Hip-Hop", [6, 5, 2, 3, -1, -1, 1, 0, 2, 3]),
    "Acoustic": ("Acoustic", [3, 3, 2, 1, 2, 2, 2, 2, 2, 1]),
    "Vocal": (tr("Vocal / Разговорное радио"), [-4, -3, -1, 1, 3, 4, 4, 3, 1, 0]),
    "Loudness": (tr("Loudness (тихое прослушивание)"), [5, 4, 1, 0, -1, 0, 0, 1, 4, 5]),
    "Late Night": (tr("Late Night (ночной)"), [2, 2, 1, 0, 0, 0, -1, -2, -3, -4]),
    "Small Speakers": (tr("Small Speakers (ноутбук)"), [-6, -3, 1, 2, 3, 3, 2, 1, 0, 0]),
    "Headphones": (tr("Headphones (наушники)"), [3, 2, 1, 0, -1, 0, 1, 2, 3, 3]),
}

NORMALIZERS = {
    "off": "",
    # Небольшое окно: задержка старта ≈ 0,8 с, громкость выравнивается за несколько секунд.
    "dynaudnorm": "dynaudnorm=f=150:g=11:p=0.9:m=8",
    # EBU R128, −16 LUFS. Буферизует ~3 с; на выходе 192 кГц, поэтому сразу передискретизируем.
    "loudnorm": "loudnorm=I=-16:LRA=11:TP=-1.5,aresample=48000",
}


def snap(value: float, lo: float = GAIN_MIN, hi: float = GAIN_MAX, step: float = GAIN_STEP) -> float:
    """Ограничить и округлить до шага (по умолчанию ±12 дБ, шаг 0,5)."""
    try:
        v = float(value)
    except (TypeError, ValueError):
        return 0.0
    if math.isnan(v):
        return 0.0
    v = round(v / step) * step
    v = min(hi, max(lo, v))
    return 0.0 if v == 0 else v  # без «-0.0»


def clean_gains(gains: Sequence[float]) -> List[float]:
    g = [snap(x) for x in list(gains or [])[: len(BANDS)]]
    return g + [0.0] * (len(BANDS) - len(g))


# ---------------------------------------------------------------------------
# АЧХ: те же биквадратные фильтры, что у FFmpeg `equalizer` (t=o, w=1 октава)
# ---------------------------------------------------------------------------

def _peaking_coeffs(f0: float, gain_db: float, width_oct: float = 1.0, sr: float = 48000.0):
    a = 10 ** (gain_db / 40)
    w0 = 2 * math.pi * min(f0, sr * 0.499) / sr
    sin_w0 = math.sin(w0)
    alpha = sin_w0 * math.sinh(math.log(2) / 2 * width_oct * w0 / sin_w0)
    b0, b1, b2 = 1 + alpha * a, -2 * math.cos(w0), 1 - alpha * a
    a0, a1, a2 = 1 + alpha / a, -2 * math.cos(w0), 1 - alpha / a
    return b0 / a0, b1 / a0, b2 / a0, a1 / a0, a2 / a0


def response_db(gains: Sequence[float], freqs: Sequence[float], preamp: float = 0.0,
                sr: float = 48000.0) -> List[float]:
    """Суммарная АЧХ (дБ) цепочки полос в точках freqs."""
    coeffs = [_peaking_coeffs(f, g, 1.0, sr) for f, g in zip(BANDS, gains) if g]
    out = []
    for f in freqs:
        z1 = cmath.exp(-1j * 2 * math.pi * f / sr)
        z2 = z1 * z1
        h = 1.0 + 0j
        for b0, b1, b2, a1, a2 in coeffs:
            h *= (b0 + b1 * z1 + b2 * z2) / (1 + a1 * z1 + a2 * z2)
        out.append(20 * math.log10(max(abs(h), 1e-9)) + preamp)
    return out


def curve_freqs(points: int = 96, lo: float = 20.0, hi: float = 20000.0) -> List[float]:
    k = math.log(hi / lo) / (points - 1)
    return [lo * math.exp(k * i) for i in range(points)]


_PEAK_FREQS = curve_freqs(160)


def auto_preamp(gains: Sequence[float]) -> float:
    """Сколько опустить общий уровень, чтобы подъём полос не перегружал (по пику реальной АЧХ)."""
    if not any(g > 0 for g in gains):
        return 0.0
    peak = max(response_db(gains, _PEAK_FREQS))
    return -math.ceil(max(0.0, peak) * 2) / 2  # до 0,5 дБ вверх


# ---------------------------------------------------------------------------
# Состояние фильтров и цепочка для mpv
# ---------------------------------------------------------------------------

@dataclass(frozen=True)
class FilterState:
    gains: Tuple[float, ...] = tuple(FLAT)
    preamp: float = 0.0           # ручной Preamp эквалайзера
    eq_enabled: bool = True       # общий выключатель EQ
    bypass: bool = False          # A/B: временно слушать без EQ
    auto_preamp: bool = True
    station_offset: float = 0.0   # поправка громкости станции, дБ
    balance: float = 0.0          # −1 (лево) … +1 (право)
    mono: bool = False
    width: float = 0.0            # расширение стереобазы 0…1
    normalizer: str = "off"

    # --- вычисляемые значения, которые реально уходят в фильтры ---
    def eq_active(self) -> bool:
        return self.eq_enabled and not self.bypass

    def effective_gains(self) -> List[float]:
        return list(self.gains) if self.eq_active() else list(FLAT)

    def effective_preamp_db(self) -> float:
        db = self.station_offset
        if self.eq_active():
            db += self.preamp
            if self.auto_preamp:
                db += auto_preamp(self.gains)
        return round(db, 2)

    def needs_stereo_stage(self) -> bool:
        return bool(self.balance or self.mono or self.width)

    def slev(self) -> float:
        return round(1.0 + max(0.0, min(1.0, self.width)) * (WIDTH_SLEV_MAX - 1.0), 3)

    def stereo_mode(self) -> str:
        return "lr>l+r" if self.mono else "lr>lr"


def _num(v: float) -> str:
    s = f"{v:.3f}".rstrip("0").rstrip(".")
    return "0" if s in ("-0", "") else s


def eq_graph(state: FilterState, with_stereo: Optional[bool] = None) -> str:
    """lavfi-граф основной цепочки: 10 полос → Preamp (+ поправка станции) → [stereotools]."""
    gains = state.effective_gains()
    parts = [f"equalizer@b{i}=f={f}:t=o:w=1:g={_num(g)}" for i, (f, g) in enumerate(zip(BANDS, gains))]
    parts.append(f"volume@pre=volume={_num(state.effective_preamp_db())}dB:precision=float")
    if with_stereo if with_stereo is not None else state.needs_stereo_stage():
        parts.append(f"stereotools@st=mode={state.stereo_mode()}:balance_out={_num(state.balance)}"
                     f":slev={_num(state.slev())}")
    return ",".join(parts)


def af_string(state: FilterState, with_stereo: Optional[bool] = None) -> str:
    """Значение свойства mpv `af` целиком."""
    chain = []
    norm = NORMALIZERS.get(state.normalizer, "")
    if norm:
        chain.append(f"@{NORM_LABEL}:lavfi=[{norm}]")
    chain.append(f"@{EQ_LABEL}:lavfi=[{eq_graph(state, with_stereo)}]")
    return ",".join(chain)


Command = Tuple[str, str, str, str]


def live_commands(old: Optional[FilterState], new: FilterState, has_stereo: bool) -> Optional[List[Command]]:
    """Команды af-command для перехода old → new без перестройки цепочки.

    None — если на лету не получится (сменилась нормализация или нужен stereotools, которого нет).
    """
    if old is not None and old.normalizer != new.normalizer:
        return None
    if new.needs_stereo_stage() and not has_stereo:
        return None
    cmds: List[Command] = []
    og = old.effective_gains() if old else None
    for i, g in enumerate(new.effective_gains()):
        if og is None or og[i] != g:
            cmds.append((EQ_LABEL, "g", _num(g), f"equalizer@b{i}"))
    pre = new.effective_preamp_db()
    if old is None or old.effective_preamp_db() != pre:
        cmds.append((EQ_LABEL, "volume", f"{_num(pre)}dB", "volume@pre"))
    if has_stereo:
        if old is None or old.balance != new.balance:
            cmds.append((EQ_LABEL, "balance_out", _num(new.balance), "stereotools@st"))
        if old is None or old.mono != new.mono:
            cmds.append((EQ_LABEL, "mode", new.stereo_mode(), "stereotools@st"))
        if old is None or old.slev() != new.slev():
            cmds.append((EQ_LABEL, "slev", _num(new.slev()), "stereotools@st"))
    return cmds


def with_gain(state: FilterState, band: int, value: float) -> FilterState:
    g = list(state.gains)
    g[band] = snap(value)
    return replace(state, gains=tuple(g))


# ---------------------------------------------------------------------------
# Экспорт / импорт пресетов
# ---------------------------------------------------------------------------

EXPORT_FORMAT = "radiofill-eq-presets"


def export_presets(presets: Sequence[Dict]) -> str:
    data = {
        "format": EXPORT_FORMAT,
        "version": 1,
        "bands": list(BANDS),
        "presets": [{"name": p["name"], "gains": clean_gains(p["gains"]),
                     "preamp": snap(p.get("preamp", 0), PREAMP_MIN, PREAMP_MAX)} for p in presets],
    }
    return json.dumps(data, ensure_ascii=False, indent=2)


def import_presets(text: str) -> List[Dict]:
    """Разобрать JSON пресетов. Понимает наш формат, а также просто список / один пресет."""
    data = json.loads(text)
    if isinstance(data, dict) and "presets" in data:
        items = data["presets"]
    elif isinstance(data, dict) and "gains" in data:
        items = [data]
    elif isinstance(data, list):
        items = data
    else:
        raise ValueError(tr("Не похоже на файл пресетов эквалайзера"))
    out = []
    for it in items:
        if not isinstance(it, dict):
            continue
        name = str(it.get("name") or "").strip()[:60]
        gains = it.get("gains")
        if not name or not isinstance(gains, list) or len(gains) != len(BANDS):
            continue
        out.append({"name": name, "gains": clean_gains(gains),
                    "preamp": snap(it.get("preamp", 0), PREAMP_MIN, PREAMP_MAX)})
    if not out:
        raise ValueError(tr("В файле нет ни одного подходящего пресета (нужно 10 полос)"))
    return out
