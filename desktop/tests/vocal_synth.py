"""Синтетическая «песня» для проверки «За голосом»: гармонический голос с вибрато в центре,
пэды по сторонам, бочка/малый/хай-хэт и бас в центре. Известно точное время каждого слова.
Не тест (имя без test_), используется в test_vocals_090."""

import numpy as np

from app.lyrics import model as lm
from app.lyrics import vocals as vx

SR = vx.SR

LINES_TXT = [
    "Я иду по дороге домой",
    "и звёзды горят надо мной",
    "Never gonna let you go tonight",
    "Hold me closer in the light",
    "Wir fahren durch die Nacht hinaus",
    "und niemand wartet mehr zu Haus",
]


def _note(f0, dur, amp=0.3, vib=True):
    t = np.arange(int(dur*SR))/SR
    f = f0*(1+ (0.012*np.sin(2*np.pi*5.5*t) if vib else 0))
    ph = 2*np.pi*np.cumsum(f)/SR
    x = sum((1/(h**0.9))*np.sin(h*ph) * (1+0.6*np.exp(-((h*f0-800)/400)**2)) for h in range(1, 14))
    env = np.minimum(1, t/0.025) * np.minimum(1, (dur-t)/0.04)
    return amp*x*env/4

def make_song(lines, total, seed=1):
    rng = np.random.default_rng(seed)
    L = np.zeros(int(total*SR)); R = np.zeros_like(L)
    truth = []
    for (start, words) in lines:
        t = start; wt = []
        for w, syl in words:
            ws = t
            for s in range(syl):
                d = rng.uniform(0.18, 0.42) if s < syl-1 or rng.random() < 0.7 else rng.uniform(0.6, 1.1)
                x = _note(rng.choice([196, 220, 247, 262, 294, 330]), d)
                i = int(t*SR); L[i:i+len(x)] += x; R[i:i+len(x)] += x
                t += d + 0.015
            wt.append((ws, t))
            t += rng.choice([0.02, 0.05, 0.12, 0.25], p=[.4,.3,.2,.1])
        truth.append(wt)
    # instruments: panned pads (sustained), centered drums, centered bass
    tt = np.arange(len(L))/SR
    for k, f in enumerate([130.8, 164.8, 196.0, 261.6]):
        pad = 0.05*sum(np.sin(2*np.pi*h*f*tt)/h for h in range(1,6))
        if k % 2: L += pad*0.9; R += pad*0.2
        else: R += pad*0.9; L += pad*0.2
    beat = 0.5
    for b in np.arange(0, total - 1, beat):
        i = int(b*SR); n = int(0.08*SR)
        kick = 0.5*np.sin(2*np.pi*55*np.arange(n)/SR)*np.exp(-np.arange(n)/SR/0.03)
        L[i:i+n] += kick; R[i:i+n] += kick
        if int(b/beat) % 2:
            sn = 0.25*rng.standard_normal(n)*np.exp(-np.arange(n)/SR/0.04)
            L[i:i+n] += sn; R[i:i+n] += sn
        hh_i = int((b+beat/2)*SR); m = int(0.03*SR)
        hh = 0.08*rng.standard_normal(m)*np.exp(-np.arange(m)/SR/0.01)
        L[hh_i:hh_i+m] += hh*0.7; R[hh_i:hh_i+m] += hh
    bass = 0.15*np.sin(2*np.pi*55*tt)+0.05*np.sin(2*np.pi*110*tt)
    L += bass; R += bass
    return np.stack([L, R]).astype(np.float32), truth


def song(seed=1, lrc_err=0.3, repeat=1):
    """→ (stereo, lrc-строки, истинное время слов [[(t0, t1), …], …], длительность)"""
    rng = np.random.default_rng(seed + 100)
    song_lines = []
    t = 4.0
    for txt in LINES_TXT * repeat:
        ws = lm.split_words(txt)
        lang = lm.guess_lang(txt)
        words = [(w, max(1, lm.syllables(w, lang))) for w in ws]
        song_lines.append((t, words))
        t += sum(syl * 0.42 + 0.25 for _, syl in words) + 1.5
    total = t + 3
    st, truth = make_song(song_lines, total, seed)
    lrc = [{"t": round(wt[0][0] + rng.uniform(-lrc_err, lrc_err), 2), "text": "".join(w for w, _ in words)}
           for (_, words), wt in zip(song_lines, truth)]
    return st, lrc, truth, total


def word_errors(model, truth):
    e = []
    tl = [ln for ln in model["lines"] if not ln["gap"]]
    for ln, wt in zip(tl, truth):
        for w, (ts, _te) in zip(ln["words"], wt):
            e.append(abs(w["t"] - ts))
    return np.array(e)
