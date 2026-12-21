"""Громкость: кривые и округление.

Программный микшер mpv уже кубический: усиление = (volume / 100) ** 3.
* «Естественная» кривая — передаём значение как есть: 1–5 % действительно тихо, удобно ночью.
* «Линейная» — пересчитываем так, чтобы усиление было пропорционально проценту.
"""

CURVE_NATURAL = "natural"
CURVE_LINEAR = "linear"

STEP_MIN = 0.5  # минимальная точность громкости, %


def round_volume(value: float, max_volume: float = 100.0) -> float:
    """Ограничить диапазоном 0..max и округлить до 0,5 %."""
    value = max(0.0, min(float(max_volume), float(value)))
    return round(value / STEP_MIN) * STEP_MIN


def ui_to_mpv(ui_volume: float, curve: str = CURVE_NATURAL) -> float:
    """Перевести громкость интерфейса (0..150 %) в значение свойства volume у mpv."""
    ui_volume = max(0.0, float(ui_volume))
    if curve == CURVE_LINEAR:
        return 100.0 * (ui_volume / 100.0) ** (1.0 / 3.0)
    return ui_volume


def gain(ui_volume: float, curve: str = CURVE_NATURAL) -> float:
    """Итоговый коэффициент усиления (для тестов и подсказок)."""
    return (ui_to_mpv(ui_volume, curve) / 100.0) ** 3
