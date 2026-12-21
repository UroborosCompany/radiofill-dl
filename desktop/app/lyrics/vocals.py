"""«За голосом» (этап 7.1): анализ звука трека и подгонка слов текста под момент, когда их реально поют.

Шаги:
1. decode()  — PyAV: любой файл/поток → стерео 16 кГц (float32).
2. analyze() — кадры по 20 мс (окно 64 мс):
   * центральный канал: |M| − |S| по спектру (M = (L+R)/2, S = (L−R)/2) — вокал обычно в центре,
     инструменты разведены по сторонам; у моно-записи S = 0, просто M;
   * полоса 180–3800 Гц (основной тон и форманты голоса);
   * отсев ударных: разделение на «гармоническое / ударное» медианными фильтрами (HPSS) —
     вдоль времени тянутся ноты, вдоль частоты размазаны удары;
   * громкость гармонической части → порог «поёт / не поёт» (метод Оцу) с чисткой коротких выбросов и дыр;
   * начала нот: SuperFlux (спектральный поток относительно максимума соседних частот, без ложных
     срабатываний на вибрато), адаптивный порог, локальные пики.
3. align()   — для каждой строки текста (время строк из LRC): ищем начало пения рядом с началом строки
   и конец пения до следующей; границы слов ставит динамическое программирование: длительность слова
   ≈ доля его слогов, граница выгодна на начале ноты и в паузе, невыгодна посреди протяжной ноты.

Время в результате — в «времени текста» (как в QML: позиция плеера + сдвиг), т. е. звук + offset.
Модуль зависит только от numpy (и PyAV для decode); импорт ленивый — без них программа работает.
"""

from __future__ import annotations

import logging
import math
from dataclasses import dataclass
from typing import Any, Callable, Dict, List, Optional
from ..i18n import tr

log = logging.getLogger(__name__)

SR = 16000
HOP = 320                 # 20 мс
NFFT = 1024               # 64 мс
F_LO, F_HI = 180.0, 3800.0
FRAME = HOP / SR          # 0.02 с
VERSION = 3               # поменять при изменении анализа — старый кэш пересчитается

MIN_WORD = 0.09           # с — короче слово не бывает
LEAD = 0.6                # насколько раньше времени строки может начаться пение
LAG = 1.2                 # и насколько позже
LAST_HOLD = 1.3           # во сколько раз дольше ожидаем последнее слово строки
LAST_LONG = 0.3           # штраф за «длиннее ожидаемого» у последнего слова (у остальных 1,2)
MIN_CONTRAST = 0.3        # меньше — голос не выделился (≈ 3 дБ)


@dataclass
class Analysis:
    act: Any              # np.float32[n] — «громкость голоса» 0…1
    voiced: Any           # np.bool_[n]   — поёт / не поёт
    onset: Any            # np.float32[n] — сила начала ноты в кадре (0 — нет)
    contrast: float = 0.0  # насколько «поёт» громче «не поёт» (log10 энергии; 1,0 = 10 дБ)
    hop: float = FRAME

    @property
    def frames(self) -> int:
        return int(len(self.act))

    @property
    def duration(self) -> float:
        return self.frames * self.hop

    def voiced_share(self) -> float:
        return float(self.voiced.mean()) if self.frames else 0.0

    def reliable(self) -> bool:
        """Голос выделился: поют не всё время и не никогда, и пение заметно громче проигрышей.
        У инструментала / тишины контраст ≈ 0,1, у песни с голосом — от 0,5."""
        s = self.voiced_share()
        return self.frames > 100 and 0.04 < s < 0.92 and self.contrast >= MIN_CONTRAST

    # ---------- кэш ----------
    def save(self, path) -> None:
        import numpy as np

        np.savez_compressed(path, v=np.int32(VERSION), act=(np.clip(self.act, 0, 1) * 255).astype(np.uint8),
                            voiced=np.packbits(self.voiced.astype(np.uint8)), n=np.int32(self.frames),
                            onset=(np.clip(self.onset, 0, 1) * 255).astype(np.uint8),
                            contrast=np.float32(self.contrast))

    @classmethod
    def load(cls, path) -> Optional["Analysis"]:
        import numpy as np

        try:
            with np.load(path) as z:
                if int(z["v"]) != VERSION:
                    return None
                n = int(z["n"])
                return cls(act=z["act"].astype(np.float32) / 255.0,
                           voiced=np.unpackbits(z["voiced"])[:n].astype(bool),
                           onset=z["onset"].astype(np.float32) / 255.0,
                           contrast=float(z["contrast"]))
        except Exception:  # noqa: BLE001
            return None


# ====================================================================== декодирование
def decode(path: str, cancelled: Callable[[], bool] = lambda: False):
    """Файл → np.float32[2, n] (стерео 16 кГц). Моно-источник даёт два одинаковых канала."""
    import av
    import numpy as np

    chunks = []
    with av.open(str(path)) as cont:
        stream = next((s for s in cont.streams if s.type == "audio"), None)
        if stream is None:
            raise ValueError(tr("в файле нет звука"))
        res = av.AudioResampler(format="fltp", layout="stereo", rate=SR)
        for i, frame in enumerate(cont.decode(stream)):
            for f in res.resample(frame):
                chunks.append(f.to_ndarray())
            if i % 200 == 0 and cancelled():
                raise InterruptedError
        for f in res.resample(None):
            chunks.append(f.to_ndarray())
    if not chunks:
        raise ValueError(tr("звук не декодировался"))
    return np.ascontiguousarray(np.concatenate(chunks, axis=1)[:2], dtype=np.float32)


# ====================================================================== анализ
def _frames_spectrum(x, lo_bin: int, hi_bin: int):
    """|STFT| в полосе [lo_bin, hi_bin), кадры по HOP, блоками (чтобы не держать всё в памяти)."""
    import numpy as np

    n = len(x)
    nfr = max(1, 1 + (n - NFFT) // HOP) if n >= NFFT else 1
    if n < NFFT:
        x = np.pad(x, (0, NFFT - n))
    win = np.hanning(NFFT).astype(np.float32)
    out = np.empty((nfr, hi_bin - lo_bin), dtype=np.float32)
    block = 2048
    for b in range(0, nfr, block):
        m = min(block, nfr - b)
        idx = (np.arange(NFFT)[None, :] + HOP * (b + np.arange(m))[:, None])
        spec = np.fft.rfft(x[idx] * win, axis=1)
        out[b:b + m] = np.abs(spec[:, lo_bin:hi_bin])
    return out


def _median_filter(a, width: int, axis: int):
    import numpy as np
    from numpy.lib.stride_tricks import sliding_window_view

    pad = width // 2
    pw = [(0, 0)] * a.ndim
    pw[axis] = (pad, pad)
    ap = np.pad(a, pw, mode="edge")
    win = sliding_window_view(ap, width, axis=axis)
    return np.median(win, axis=-1).astype(np.float32)


def _otsu(values, bins: int = 64) -> float:
    import numpy as np

    hist, edges = np.histogram(values, bins=bins)
    hist = hist.astype(np.float64)
    centers = (edges[:-1] + edges[1:]) / 2
    w0 = np.cumsum(hist)
    w1 = w0[-1] - w0
    s0 = np.cumsum(hist * centers)
    m0 = np.divide(s0, w0, out=np.zeros_like(s0), where=w0 > 0)
    m1 = np.divide(s0[-1] - s0, w1, out=np.zeros_like(s0), where=w1 > 0)
    between = w0 * w1 * (m0 - m1) ** 2
    return float(centers[int(np.argmax(between))])


def _clean_runs(mask, min_on: int, min_off: int):
    """Заполнить дыры короче min_off кадров, убрать вспышки короче min_on."""
    import numpy as np

    m = mask.copy()
    for value, limit in ((False, min_off), (True, min_on)):
        n = len(m)
        i = 0
        while i < n:
            if m[i] == value:
                j = i
                while j < n and m[j] == value:
                    j += 1
                if j - i < limit and i > 0 and j < n:
                    m[i:j] = not value
                i = j
            else:
                i += 1
    return np.asarray(m, dtype=bool)


def analyze(stereo, cancelled: Callable[[], bool] = lambda: False) -> Analysis:
    import numpy as np

    st = np.asarray(stereo, dtype=np.float32)
    if st.ndim == 1:
        st = np.stack([st, st])
    left, right = st[0], st[1] if len(st) > 1 else st[0]
    peak = float(np.max(np.abs(st))) if st.size else 0.0
    if peak < 1e-3:                          # тишина
        n = max(0, (st.shape[-1] - NFFT) // HOP + 1)
        z = np.zeros(n, dtype=np.float32)
        return Analysis(act=z, voiced=z.astype(bool), onset=z.copy(), contrast=0.0)
    mid = (left + right) * (0.5 / peak)
    side = (left - right) * (0.5 / peak)
    lo_bin = int(math.floor(F_LO * NFFT / SR))
    hi_bin = int(math.ceil(F_HI * NFFT / SR)) + 1
    M = _frames_spectrum(mid, lo_bin, hi_bin)
    if cancelled():
        raise InterruptedError
    if float(np.max(np.abs(side))) > 1e-4:
        S = _frames_spectrum(side, lo_bin, hi_bin)
        V = np.maximum(M - S, 0.0)          # центральный канал
        del S
    else:
        V = M
    # пары соседних частот → вдвое меньше работы для медиан (31 Гц на полосу — хватает)
    nb = V.shape[1] // 2 * 2
    V = (V[:, :nb:2] + V[:, 1:nb:2]).astype(np.float32)
    if cancelled():
        raise InterruptedError
    H = _median_filter(V, 17, axis=0)       # тянется во времени — ноты
    P = _median_filter(V, 17, axis=1)       # размазано по частоте — удары
    mask = H * H / (H * H + P * P + 1e-12)
    Vh = V * mask
    if cancelled():
        raise InterruptedError

    # громкость голоса
    e = np.log10(np.sum(Vh * Vh, axis=1) + 1e-9)
    k = np.ones(5, dtype=np.float32) / 5
    e = np.convolve(e, k, mode="same")
    lo, hi = np.percentile(e, 3), np.percentile(e, 99)
    act = np.clip((e - lo) / max(1e-6, hi - lo), 0, 1).astype(np.float32)
    thr = _otsu(act)
    voiced = _clean_runs(act > thr, min_on=4, min_off=5)
    contrast = float(np.median(e[voiced]) - np.median(e[~voiced])) if voiced.any() and (~voiced).any() else 0.0

    # начала нот
    L = np.log1p(40.0 * Vh / (np.percentile(Vh, 99) + 1e-9))
    # SuperFlux: сравниваем с максимумом по соседним частотам кадр-два назад — вибрато (колебание высоты)
    # не даёт «новых нот», а настоящее начало ноты/слога — даёт
    Lm = np.maximum.reduce([np.roll(L, k, axis=1) for k in (-2, -1, 0, 1, 2)])
    flux = np.zeros(len(L), dtype=np.float32)
    lag = 2
    if len(L) > lag:
        flux[lag:] = np.sum(np.maximum(L[lag:] - Lm[:-lag], 0), axis=1)
    flux = np.convolve(flux, np.array([0.25, 0.5, 0.25], dtype=np.float32), mode="same")
    fmax = np.percentile(flux, 99.5) + 1e-9
    flux = np.clip(flux / fmax, 0, 1.5)
    base = _median_filter(flux, 25, axis=0)
    onset = np.zeros_like(flux)
    n = len(flux)
    for i in range(1, n - 1):
        v = flux[i]
        if v < base[i] + 0.08 or v < 0.12:
            continue
        a, b = max(0, i - 3), min(n, i + 4)
        if v >= flux[a:b].max():
            onset[i] = min(1.0, v - base[i] + 0.2)
    return Analysis(act=act, voiced=voiced, onset=onset.astype(np.float32), contrast=contrast)


# ====================================================================== подгонка слов
def _expected_shares(words: List[Dict[str, Any]]) -> List[float]:
    """Доли длительности слов — из оценки «По словам» (слоги + паузы на знаках препинания)."""
    d = [max(0.04, float(w["end"]) - float(w["t"])) for w in words]
    if len(d) > 2:
        d[-1] *= LAST_HOLD        # последнее слово строки обычно тянут
    total = sum(d) or 1.0
    return [x / total for x in d]


def _syllables(words: List[Dict[str, Any]]) -> List[int]:
    from . import model as lm

    text = "".join(w["text"] for w in words)
    lang = lm.guess_lang(text)
    return [max(1, lm.syllables(w["text"], lang)) for w in words]


def _near_max(arr, i: int, r: int) -> float:
    a, b = max(0, i - r), min(len(arr), i + r + 1)
    return float(arr[a:b].max()) if b > a else 0.0


def _first_sung(an: Analysis, a: int, b: int) -> Optional[int]:
    """Первый кадр в [a, b), с которого голос держится ≥ 100 мс (начало этого участка пения),
    подтянутый к началу ноты рядом."""
    v = an.voiced
    n = an.frames
    i = max(0, a)
    while i < min(b, n):
        if v[i] and v[i:min(n, i + 5)].all():
            k = 0
            while i > max(0, a) and v[i - 1] and k < 10:
                i -= 1
                k += 1
            best, bs = i, 0.0
            for j in range(max(0, i - 3), min(n, i + 3)):
                if an.onset[j] > bs:
                    best, bs = j, float(an.onset[j])
            return best
        i += 1
    return None


def _last_sung(an: Analysis, a: int, b: int) -> Optional[int]:
    """Конец последнего участка пения, начавшегося в [a, b)."""
    v = an.voiced
    b = min(b, an.frames)
    j = b - 1
    while j >= a and not v[j]:
        j -= 1
    if j < a:
        return None
    return j + 1


def _align_line(an: Analysis, words: List[Dict[str, Any]], s0: int, e0: int) -> List[tuple]:
    """Границы слов в кадрах: [(start, end)] для каждого слова, s0 ≤ … ≤ e0."""
    import numpy as np

    n = len(words)
    span = e0 - s0
    if n == 1 or span < n * 2:
        step = span / n
        return [(int(round(s0 + k * step)), int(round(s0 + (k + 1) * step))) for k in range(n)]
    shares = _expected_shares(words)
    exp = [max(2.0, s * span) for s in shares]
    syl = _syllables(words)
    min_len = max(2, int(round(MIN_WORD / an.hop)))
    v, act, on = an.voiced, an.act, an.onset

    # кандидаты в границы: начала нот, края участков пения, сетка 100 мс
    cand = set(range(s0 + min_len, e0 - min_len + 1, 5))
    for i in range(s0 + 1, e0):
        if on[i] > 0 or v[i] != v[i - 1]:
            cand.add(i)
    C = np.array([s0] + sorted(c for c in cand if s0 + min_len <= c <= e0 - min_len) + [e0])
    K = len(C)
    # «ноты» — начала нот и участков пения; слово из k слогов обычно поётся на k нотах
    starts = np.zeros(an.frames + 1, dtype=np.int32)
    last = -10
    for f in range(s0, e0):
        if (on[f] >= 0.35 or (v[f] and (f == 0 or not v[f - 1]))) and f - last >= 5:
            starts[f] = 1
            last = f
    cum = np.concatenate([[0], np.cumsum(starts)])
    notes_at = cum[C]                    # нот до кандидата
    # цена границы в кандидате
    bc = np.zeros(K)
    for k in range(1, K - 1):
        c = int(C[k])
        o = _near_max(on, c, 2)
        pause = not v[max(0, c - 2):c + 1].all()            # граница на паузе / сразу после неё
        sustained = v[max(0, c - 3):c + 4].all() and o < 0.15
        bc[k] = -1.6 * o - (0.9 if pause else 0.0) + (1.2 * float(act[c]) if sustained else 0.0)
    INF = 1e18
    cost = np.full((n + 1, K), INF)
    back = np.zeros((n + 1, K), dtype=np.int64)
    cost[0, 0] = 0.0
    Cf = C.astype(np.float64)
    for w in range(1, n + 1):
        e = exp[w - 1]
        last = w == n
        js = [K - 1] if last else range(w, K - 1 - (n - w) + 1)
        for j in js:
            prev = cost[w - 1, :j]
            if not np.isfinite(prev).any() or prev.min() >= INF:
                continue
            d = Cf[j] - Cf[:j]
            ok = d >= min_len
            r = np.log((d + 2.0) / (e + 2.0))
            nn = (notes_at[j] - notes_at[:j]).astype(np.float64)
            k_syl = syl[w - 1]
            dn = np.maximum(0.0, np.abs(nn - k_syl) - 0.5)
            # последнее слово строки могут тянуть сколько угодно — длинное для него почти не штрафуем
            wr = np.where(r > 0, LAST_LONG, 1.2) if last else 1.2
            c = prev + wr * r * r + 0.9 * dn * dn / k_syl
            c[~ok] = INF
            i = int(np.argmin(c))
            if c[i] >= INF:
                continue
            cost[w, j] = c[i] + (0.0 if last else bc[j])
            back[w, j] = i
    if cost[n, K - 1] >= INF:
        step = span / n
        return [(int(round(s0 + k * step)), int(round(s0 + (k + 1) * step))) for k in range(n)]
    idx = [K - 1]
    for w in range(n, 0, -1):
        idx.append(int(back[w, idx[-1]]))
    idx.reverse()
    bounds = [int(C[i]) for i in idx]
    out = []
    for k in range(n):
        a, b = bounds[k], bounds[k + 1]
        # слово заканчивается, когда стих голос (перед паузой), а не на начале следующего
        end = b
        if k < n - 1 and not v[max(a, b - 2):b].all():
            j = b - 1
            while j > a + min_len and not v[j]:
                j -= 1
            end = max(a + min_len, j + 1)
        out.append((a, end))
    return out


def align(lines: List[Dict[str, Any]], an: Analysis, offset: float = 0.0) -> Dict[str, Any]:
    """Строки внутренней модели (model.build) → новые строки с подогнанными словами.

    Возвращает {"lines": [...], "aligned": n, "total": m}. Строки, где голос не нашёлся, остаются с оценкой
    «По словам» (сдвинутой, если нужно, чтобы не налезать на предыдущую). Строки с настоящим временем слов
    (Enhanced LRC / Lyricsfile) не трогаются.
    """
    hop = an.hop
    text_lines = [ln for ln in lines if not ln.get("gap")]
    out: List[Dict[str, Any]] = []
    aligned = 0
    prev_end_f = 0
    to_f = lambda t: int(round((t - offset) / hop))          # noqa: E731 — время текста → кадр звука
    to_t = lambda f: round(f * hop + offset, 3)              # noqa: E731
    for i, ln in enumerate(text_lines):
        words = ln.get("words") or []
        nxt = text_lines[i + 1]["t"] if i + 1 < len(text_lines) else None
        if ln.get("real") or not words:
            out.append(dict(ln))
            prev_end_f = max(prev_end_f, to_f(ln.get("end", ln["t"])))
            continue
        t_f = to_f(ln["t"])
        next_f = to_f(nxt) if nxt is not None else min(an.frames, t_f + int(12 / hop))
        a = max(prev_end_f, t_f - int(LEAD / hop))
        b = min(next_f, t_f + int(LAG / hop))
        s0 = _first_sung(an, a, max(a + 1, b)) if b > a else None
        e0 = None
        if s0 is not None:
            limit = min(an.frames, next_f + int(0.2 / hop))
            if i + 1 < len(text_lines):
                # конец строки — до того, как запели следующую (её начало ищем так же, как своё)
                na = max(s0 + 1, next_f - int(LEAD / hop))
                s_next = _first_sung(an, na, min(an.frames, next_f + int(LAG / hop)))
                if s_next is not None and s_next > s0 + 3:
                    # начало следующей могло притянуться к ноте чуть позже начала её участка пения —
                    # отступаем к началу участка (не дальше 0,2 с), чтобы не прихватить его хвостом этой строки
                    k = 0
                    while s_next > s0 + 3 and an.voiced[s_next - 1] and k < 10:
                        s_next -= 1
                        k += 1
                    limit = min(limit, s_next)
            # дольше, чем по ~0,9 с на слог, строку обычно не тянут — не захватываем проигрыш
            est = float(ln.get("end", ln["t"])) - float(ln["t"])
            limit = min(limit, s0 + int(max(1.5, est * 2.2 + 0.8) / hop))
            e0 = _last_sung(an, s0 + 1, limit)
        if s0 is None or e0 is None or e0 - s0 < 3:
            # голос не нашёлся — оставить оценку, но не раньше конца предыдущей строки
            shift = max(0.0, to_t(prev_end_f) - float(ln["t"])) if prev_end_f else 0.0
            nl = dict(ln, words=[dict(w, t=round(w["t"] + shift, 3), end=round(w["end"] + shift, 3)) for w in words],
                      t=round(ln["t"] + shift, 3), end=round(ln.get("end", ln["t"]) + shift, 3), vocal=False)
            out.append(nl)
            prev_end_f = max(prev_end_f, to_f(nl["end"]))
            continue
        spans = _align_line(an, words, s0, e0)
        nws = [dict(w, t=to_t(sa), end=to_t(max(sb, sa + 1))) for w, (sa, sb) in zip(words, spans)]
        out.append(dict(ln, t=nws[0]["t"], end=nws[-1]["end"], words=nws, vocal=True))
        aligned += 1
        prev_end_f = e0
    return {"lines": out, "aligned": aligned, "total": sum(1 for ln in text_lines if ln.get("words"))}


def rebuild(model: Dict[str, Any], an: Analysis, offset: float = 0.0, duration: float = 0.0) -> Dict[str, Any]:
    """Модель текста → та же модель, но слова подогнаны под голос. Пропуски «• • •» пересчитываются."""
    from . import model as lm

    res = align(model.get("lines") or [], an, offset)
    src = []
    for ln in res["lines"]:
        src.append({"t": ln["t"], "end": ln["end"], "text": ln["text"],
                    "words": [{"text": w["text"], "t": w["t"], "end": w["end"]} for w in ln["words"]]})
    built = lm.build(src, duration=duration, plain=model.get("plain") or "")
    vocal_flags = {round(ln["t"], 3): bool(ln.get("vocal")) for ln in res["lines"]}
    for ln in built["lines"]:
        ln["real"] = False
        ln["vocal"] = vocal_flags.get(round(ln["t"], 3), False)
    built["wordSync"] = bool(model.get("wordSync"))
    built["vocalSync"] = True
    built["aligned"] = res["aligned"]
    built["alignTotal"] = res["total"]
    return built
