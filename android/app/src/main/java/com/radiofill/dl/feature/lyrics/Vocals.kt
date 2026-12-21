package com.radiofill.dl.feature.lyrics

import com.radiofill.dl.core.audio.Fft
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.ln1p
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToLong
import kotlin.math.sqrt

/**
 * «За голосом» (как на ПК, app/lyrics/vocals.py): анализ звука трека и подгонка слов текста под момент,
 * когда их реально поют.
 *
 * 1. [Stft] — кадры по 20 мс (окно 64 мс) из стерео 16 кГц, потоком (весь трек в памяти не держим):
 *    центральный канал |M| − |S| (вокал обычно в центре), полоса 180–3800 Гц.
 * 2. [analyze] — отсев ударных (HPSS медианными фильтрами), громкость голоса → «поёт / не поёт» (метод Оцу),
 *    начала нот (SuperFlux).
 * 3. [align] — для каждой строки ищем начало и конец пения рядом с её временем; границы слов ставит
 *    динамическое программирование (длительность ≈ доля слогов, граница выгодна на начале ноты и в паузе).
 *
 * Время в результате — в «времени текста» (позиция плеера + сдвиг), т. е. звук + offset.
 */
object Vocals {
    const val SR = 16000
    const val HOP = 320                 // 20 мс
    const val NFFT = 1024               // 64 мс
    const val FRAME = HOP.toDouble() / SR
    const val VERSION = 3               // поменять при изменении анализа — старый кэш пересчитается
    private const val F_LO = 180.0
    private const val F_HI = 3800.0
    val LO_BIN = floor(F_LO * NFFT / SR).toInt()                  // 11
    val HI_BIN = ceil(F_HI * NFFT / SR).toInt() + 1               // 245
    val BANDS = (HI_BIN - LO_BIN) / 2                             // 117 (пары соседних полос)

    const val MIN_WORD = 0.09
    const val LEAD = 0.6
    const val LAG = 1.2
    const val LAST_HOLD = 1.3
    const val LAST_LONG = 0.3
    const val MIN_CONTRAST = 0.3

    // ================================================================== результат анализа

    class Analysis(val act: FloatArray, val voiced: BooleanArray, val onset: FloatArray, val contrast: Double, val hop: Double = FRAME) {
        val frames get() = act.size
        val duration get() = frames * hop
        fun voicedShare(): Double = if (frames == 0) 0.0 else voiced.count { it }.toDouble() / frames

        /** Голос выделился: поют не всё время и не никогда, и пение заметно громче проигрышей. */
        fun reliable(): Boolean {
            val s = voicedShare()
            return frames > 100 && s > 0.04 && s < 0.92 && contrast >= MIN_CONTRAST
        }

        /** Как в кэше: громкость и начала нот — по 1 байту (так результат одинаков сразу и из кэша). */
        fun quantized(): Analysis = Analysis(
            FloatArray(frames) { q(act[it]) }, voiced.copyOf(), FloatArray(frames) { q(onset[it]) }, contrast.toFloat().toDouble(), hop,
        )

        private fun q(x: Float): Float = (x.coerceIn(0f, 1f) * 255).toInt() / 255f

        fun save(f: File) {
            f.parentFile?.mkdirs()
            val tmp = File(f.path + ".tmp")
            DataOutputStream(GZIPOutputStream(tmp.outputStream().buffered())).use { o ->
                o.writeInt(MAGIC); o.writeInt(VERSION); o.writeInt(frames); o.writeFloat(contrast.toFloat())
                for (x in act) o.writeByte((x.coerceIn(0f, 1f) * 255).toInt())
                val packed = ByteArray((frames + 7) / 8)
                for (i in 0 until frames) if (voiced[i]) packed[i / 8] = (packed[i / 8].toInt() or (0x80 ushr (i % 8))).toByte()
                o.write(packed)
                for (x in onset) o.writeByte((x.coerceIn(0f, 1f) * 255).toInt())
            }
            tmp.renameTo(f)
        }

        companion object {
            private const val MAGIC = 0x52465631  // RFV1

            fun load(f: File): Analysis? = runCatching {
                DataInputStream(GZIPInputStream(f.inputStream().buffered())).use { i ->
                    if (i.readInt() != MAGIC || i.readInt() != VERSION) return null
                    val n = i.readInt()
                    if (n < 0 || n > 200_000) return null
                    val contrast = i.readFloat().toDouble()
                    val act = FloatArray(n) { (i.readUnsignedByte()) / 255f }
                    val packed = ByteArray((n + 7) / 8).also { i.readFully(it) }
                    val voiced = BooleanArray(n) { k -> (packed[k / 8].toInt() and (0x80 ushr (k % 8))) != 0 }
                    val onset = FloatArray(n) { (i.readUnsignedByte()) / 255f }
                    Analysis(act, voiced, onset, contrast)
                }
            }.getOrNull()
        }
    }

    // ================================================================== спектр потоком

    /**
     * Стерео 16 кГц → |центральный канал| в полосе голоса по кадрам. Середина и бока считаются одним
     * комплексным БПФ (M — действительная часть, S — мнимая).
     */
    class Stft {
        private val fft = Fft(NFFT)
        private val win = Fft.hanning(NFFT)
        private val mid = DoubleArray(NFFT)
        private val side = DoubleArray(NFFT)
        private var pos = 0
        private var count = 0L
        private val re = DoubleArray(NFFT)
        private val im = DoubleArray(NFFT)
        var peak = 0.0
            private set
        var frames = 0
            private set
        val samples get() = count
        private var data = FloatArray(BANDS * 4096)

        fun push(l: Float, r: Float) {
            val al = abs(l); val ar = abs(r)
            if (al > peak) peak = al.toDouble()
            if (ar > peak) peak = ar.toDouble()
            mid[pos] = (l + r).toDouble()
            side[pos] = (l - r).toDouble()
            pos = (pos + 1) % NFFT
            count++
            if (count >= NFFT && (count - NFFT) % HOP == 0L) frame()
        }

        /** Конец: короче окна — один кадр с нулями (как numpy.pad на ПК). */
        fun finish() {
            if (count in 1 until NFFT) {
                val have = count.toInt()
                repeat(NFFT - have) { mid[pos] = 0.0; side[pos] = 0.0; pos = (pos + 1) % NFFT }
                frame()
            }
        }

        private fun frame() {
            for (k in 0 until NFFT) {
                val idx = (pos + k) % NFFT          // от старых к новым
                re[k] = mid[idx] * win[k]
                im[k] = side[idx] * win[k]
            }
            fft.transform(re, im)
            if ((frames + 1) * BANDS > data.size) data = data.copyOf(data.size * 2)
            val base = frames * BANDS
            for (b in 0 until BANDS) {
                var sum = 0.0
                for (h in 0..1) {
                    val k = LO_BIN + 2 * b + h
                    val nk = NFFT - k
                    // X = M + iS → M[k] = (X[k] + conj X[N−k]) / 2, S[k] = (X[k] − conj X[N−k]) / 2i
                    val mr = (re[k] + re[nk]) * 0.5; val mi = (im[k] - im[nk]) * 0.5
                    val sr = (im[k] + im[nk]) * 0.5; val si = (re[nk] - re[k]) * 0.5
                    val v = sqrt(mr * mr + mi * mi) - sqrt(sr * sr + si * si)
                    if (v > 0) sum += v
                }
                data[base + b] = sum.toFloat()
            }
            frames++
        }

        /** Спектр, нормированный, как на ПК: mid = (L + R) · 0,5 / пик. */
        fun spectrum(): FloatArray {
            val out = data.copyOf(frames * BANDS)
            if (peak > 0) {
                val k = (0.5 / peak).toFloat()
                for (i in out.indices) out[i] *= k
            }
            return out
        }
    }

    // ================================================================== анализ

    fun analyze(stft: Stft, cancelled: () -> Boolean = { false }): Analysis {
        val n = stft.frames
        if (stft.peak < 1e-3 || n < 8) {
            return Analysis(FloatArray(n), BooleanArray(n), FloatArray(n), 0.0)
        }
        return analyzeSpectrum(stft.spectrum(), n, cancelled)
    }

    /** [v] — n кадров × [BANDS] полос (центральный канал). */
    fun analyzeSpectrum(v: FloatArray, n: Int, cancelled: () -> Boolean = { false }): Analysis {
        val nb = BANDS
        val vh = harmonic(v, n, nb, cancelled)

        // громкость голоса
        val e0 = DoubleArray(n) { t ->
            var s = 0.0
            for (b in 0 until nb) { val x = vh[t * nb + b].toDouble(); s += x * x }
            log10(s + 1e-9)
        }
        val e = convolveSame(e0, doubleArrayOf(0.2, 0.2, 0.2, 0.2, 0.2))
        val lo = percentile(e, 3.0); val hi = percentile(e, 99.0)
        val act = FloatArray(n) { ((e[it] - lo) / max(1e-6, hi - lo)).coerceIn(0.0, 1.0).toFloat() }
        val thr = otsu(act)
        val voiced = cleanRuns(BooleanArray(n) { act[it] > thr }, minOn = 4, minOff = 5)
        val ev = e.filterIndexed { i, _ -> voiced[i] }; val eu = e.filterIndexed { i, _ -> !voiced[i] }
        val contrast = if (ev.isNotEmpty() && eu.isNotEmpty()) median(ev.toDoubleArray()) - median(eu.toDoubleArray()) else 0.0
        if (cancelled()) throw InterruptedException()

        // начала нот: SuperFlux — сравниваем с максимумом по соседним частотам кадр-два назад
        val p99 = percentile(vh, 99.0) + 1e-9
        // L = log(1 + 40·Vh / p99); строки считаем на лету, чтобы не держать ещё две матрицы
        val cur = FloatArray(nb); val old = FloatArray(nb)
        fun lrow(t: Int, out: FloatArray) { for (b in 0 until nb) out[b] = ln1p(40.0 * vh[t * nb + b] / p99).toFloat() }
        val flux0 = DoubleArray(n)
        val lag = 2
        for (t in lag until n) {
            lrow(t, cur); lrow(t - lag, old)
            var s = 0.0
            for (b in 0 until nb) {
                var m = Float.NEGATIVE_INFINITY
                for (k in -2..2) m = max(m, old[Math.floorMod(b - k, nb)])     // numpy.roll: по кругу
                val d = cur[b] - m
                if (d > 0) s += d
            }
            flux0[t] = s
        }
        val flux1 = convolveSame(flux0, doubleArrayOf(0.25, 0.5, 0.25))
        val fmax = percentile(flux1, 99.5) + 1e-9
        val flux = DoubleArray(n) { (flux1[it] / fmax).coerceIn(0.0, 1.5) }
        val base = median1d(flux, 25)
        val onset = FloatArray(n)
        for (i in 1 until n - 1) {
            val x = flux[i]
            if (x < base[i] + 0.08 || x < 0.12) continue
            val a = max(0, i - 3); val b = min(n, i + 4)
            var m = Double.NEGATIVE_INFINITY
            for (k in a until b) m = max(m, flux[k])
            if (x >= m) onset[i] = min(1.0, x - base[i] + 0.2).toFloat()
        }
        return Analysis(act, voiced, onset, contrast)
    }

    /** Гармоническая часть (HPSS): маска H² / (H² + P²), H — медиана по времени, P — по частоте. */
    private fun harmonic(v: FloatArray, n: Int, nb: Int, cancelled: () -> Boolean): FloatArray {
        val h = medianTime(v, n, nb, 17)            // тянется во времени — ноты
        if (cancelled()) throw InterruptedException()
        val p = medianFreq(v, n, nb, 17)            // размазано по частоте — удары
        if (cancelled()) throw InterruptedException()
        for (i in h.indices) {
            val hh = h[i].toDouble() * h[i]; val pp = p[i].toDouble() * p[i]
            h[i] = (v[i] * (hh / (hh + pp + 1e-12))).toFloat()
        }
        return h
    }

    // ---------- вспомогательное (как numpy) ----------

    private fun sort17(w: FloatArray, k: Int): Float {
        for (i in 1 until k) { val x = w[i]; var j = i - 1; while (j >= 0 && w[j] > x) { w[j + 1] = w[j]; j-- }; w[j + 1] = x }
        return if (k % 2 == 1) w[k / 2] else (w[k / 2 - 1] + w[k / 2]) / 2
    }

    /** Медиана по времени (ось 0), края — повтор крайних значений. */
    private fun medianTime(a: FloatArray, n: Int, nb: Int, width: Int): FloatArray {
        val out = FloatArray(n * nb)
        val w = FloatArray(width)
        val pad = width / 2
        for (b in 0 until nb) for (t in 0 until n) {
            for (k in 0 until width) w[k] = a[(t + k - pad).coerceIn(0, n - 1) * nb + b]
            out[t * nb + b] = sort17(w, width)
        }
        return out
    }

    private fun medianFreq(a: FloatArray, n: Int, nb: Int, width: Int): FloatArray {
        val out = FloatArray(n * nb)
        val w = FloatArray(width)
        val pad = width / 2
        for (t in 0 until n) for (b in 0 until nb) {
            for (k in 0 until width) w[k] = a[t * nb + (b + k - pad).coerceIn(0, nb - 1)]
            out[t * nb + b] = sort17(w, width)
        }
        return out
    }

    private fun median1d(a: DoubleArray, width: Int): DoubleArray {
        val n = a.size
        val pad = width / 2
        val w = DoubleArray(width)
        return DoubleArray(n) { t ->
            for (k in 0 until width) w[k] = a[(t + k - pad).coerceIn(0, n - 1)]
            w.sort(); w[width / 2]
        }
    }

    /** numpy.convolve(x, k, mode="same") для нечётного симметричного k (нули за краями). */
    fun convolveSame(x: DoubleArray, k: DoubleArray): DoubleArray {
        val r = k.size / 2
        return DoubleArray(x.size) { i ->
            var s = 0.0
            for (j in k.indices) { val idx = i + r - j; if (idx in x.indices) s += x[idx] * k[j] }
            s
        }
    }

    /** numpy.percentile (линейная интерполяция). */
    fun percentile(x: DoubleArray, q: Double): Double {
        if (x.isEmpty()) return 0.0
        val s = x.copyOf().also { it.sort() }
        val pos = q / 100.0 * (s.size - 1)
        val lo = floor(pos).toInt(); val hi = min(s.size - 1, lo + 1)
        return s[lo] + (s[hi] - s[lo]) * (pos - lo)
    }

    fun percentile(x: FloatArray, q: Double): Double {
        if (x.isEmpty()) return 0.0
        val s = x.copyOf().also { it.sort() }
        val pos = q / 100.0 * (s.size - 1)
        val lo = floor(pos).toInt(); val hi = min(s.size - 1, lo + 1)
        return s[lo] + (s[hi] - s[lo]) * (pos - lo)
    }

    fun median(x: DoubleArray): Double {
        val s = x.copyOf().also { it.sort() }
        val m = s.size / 2
        return if (s.size % 2 == 1) s[m] else (s[m - 1] + s[m]) / 2
    }

    /** Порог Оцу по гистограмме из 64 столбцов. */
    fun otsu(values: FloatArray, bins: Int = 64): Double {
        var mn = values.min().toDouble(); var mx = values.max().toDouble()
        if (mn == mx) { mn -= 0.5; mx += 0.5 }
        val hist = DoubleArray(bins)
        val width = (mx - mn) / bins
        for (v in values) {
            var i = ((v - mn) / width).toInt()
            if (i >= bins) i = bins - 1
            if (i < 0) i = 0
            hist[i]++
        }
        var best = 0; var bestV = Double.NEGATIVE_INFINITY
        val total = hist.sum()
        var w0 = 0.0; var s0 = 0.0
        val centers = DoubleArray(bins) { mn + width * (it + 0.5) }
        val sAll = (0 until bins).sumOf { hist[it] * centers[it] }
        for (i in 0 until bins) {
            w0 += hist[i]; s0 += hist[i] * centers[i]
            val w1 = total - w0
            val m0 = if (w0 > 0) s0 / w0 else 0.0
            val m1 = if (w1 > 0) (sAll - s0) / w1 else 0.0
            val between = w0 * w1 * (m0 - m1) * (m0 - m1)
            if (between > bestV) { bestV = between; best = i }
        }
        return centers[best]
    }

    /** Заполнить дыры короче minOff кадров, убрать вспышки короче minOn. */
    fun cleanRuns(mask: BooleanArray, minOn: Int, minOff: Int): BooleanArray {
        val m = mask.copyOf()
        for ((value, limit) in listOf(false to minOff, true to minOn)) {
            val n = m.size
            var i = 0
            while (i < n) {
                if (m[i] == value) {
                    var j = i
                    while (j < n && m[j] == value) j++
                    if (j - i < limit && i > 0 && j < n) for (k in i until j) m[k] = !value
                    i = j
                } else i++
            }
        }
        return m
    }

    // ================================================================== подгонка слов

    private fun rint(x: Double): Int = Math.rint(x).toInt()                 // как round() в Python
    private fun r3(x: Double): Double = (x * 1000).roundToLong() / 1000.0

    private fun expectedShares(words: List<LyricWord>): DoubleArray {
        val d = DoubleArray(words.size) { max(0.04, words[it].end - words[it].t) }
        if (d.size > 2) d[d.lastIndex] *= LAST_HOLD
        val total = d.sum().takeIf { it > 0 } ?: 1.0
        return DoubleArray(d.size) { d[it] / total }
    }

    private fun syllables(words: List<LyricWord>): IntArray {
        val lang = LyricsModel.guessLang(words.joinToString("") { it.text })
        return IntArray(words.size) { max(1, LyricsModel.syllables(words[it].text, lang)) }
    }

    private fun nearMax(arr: FloatArray, i: Int, r: Int): Double {
        val a = max(0, i - r); val b = min(arr.size, i + r + 1)
        if (b <= a) return 0.0
        var m = Float.NEGATIVE_INFINITY
        for (k in a until b) m = max(m, arr[k])
        return m.toDouble()
    }

    private fun allTrue(v: BooleanArray, a: Int, b: Int): Boolean {
        for (k in max(0, a) until min(v.size, b)) if (!v[k]) return false
        return true
    }

    /** Первый кадр в [a, b), с которого голос держится ≥ 100 мс, подтянутый к началу ноты рядом. */
    private fun firstSung(an: Analysis, a: Int, b: Int): Int? {
        val v = an.voiced
        val n = an.frames
        var i = max(0, a)
        while (i < min(b, n)) {
            if (v[i] && allTrue(v, i, min(n, i + 5))) {
                var k = 0
                while (i > max(0, a) && v[i - 1] && k < 10) { i--; k++ }
                var best = i; var bs = 0.0
                for (j in max(0, i - 3) until min(n, i + 3)) if (an.onset[j] > bs) { best = j; bs = an.onset[j].toDouble() }
                return best
            }
            i++
        }
        return null
    }

    /** Конец последнего участка пения, начавшегося в [a, b). */
    private fun lastSung(an: Analysis, a: Int, b0: Int): Int? {
        val v = an.voiced
        val b = min(b0, an.frames)
        var j = b - 1
        while (j >= a && !v[j]) j--
        if (j < a) return null
        return j + 1
    }

    private fun evenSplit(s0: Int, e0: Int, n: Int): List<Pair<Int, Int>> {
        val step = (e0 - s0).toDouble() / n
        return (0 until n).map { k -> rint(s0 + k * step) to rint(s0 + (k + 1) * step) }
    }

    /** Границы слов в кадрах: (начало, конец) каждого слова, s0 ≤ … ≤ e0. */
    private fun alignLine(an: Analysis, words: List<LyricWord>, s0: Int, e0: Int): List<Pair<Int, Int>> {
        val n = words.size
        val span = e0 - s0
        if (n == 1 || span < n * 2) return evenSplit(s0, e0, n)
        val shares = expectedShares(words)
        val exp = DoubleArray(n) { max(2.0, shares[it] * span) }
        val syl = syllables(words)
        val minLen = max(2, rint(MIN_WORD / an.hop))
        val v = an.voiced; val act = an.act; val on = an.onset

        // кандидаты в границы: начала нот, края участков пения, сетка 100 мс
        val cand = java.util.TreeSet<Int>()
        run { var c = s0 + minLen; while (c <= e0 - minLen) { cand += c; c += 5 } }
        for (i in s0 + 1 until e0) if (i < an.frames && (on[i] > 0 || v[i] != v[i - 1])) cand += i
        val cl = ArrayList<Int>().apply { add(s0); for (c in cand) if (c >= s0 + minLen && c <= e0 - minLen) add(c); add(e0) }
        val c = cl.toIntArray()
        val k = c.size
        // «ноты» — начала нот и участков пения; слово из k слогов обычно поётся на k нотах
        val starts = IntArray(an.frames + 1)
        var last = -10
        for (f in s0 until min(e0, an.frames)) {
            if ((on[f] >= 0.35 || (v[f] && (f == 0 || !v[f - 1]))) && f - last >= 5) { starts[f] = 1; last = f }
        }
        val cum = IntArray(starts.size + 1)
        for (i in starts.indices) cum[i + 1] = cum[i] + starts[i]
        val notesAt = IntArray(k) { cum[c[it].coerceIn(0, cum.size - 1)] }
        // цена границы в кандидате
        val bc = DoubleArray(k)
        for (q in 1 until k - 1) {
            val cc = c[q]
            val o = nearMax(on, cc, 2)
            val pause = !allTrue(v, max(0, cc - 2), cc + 1)
            val sustained = allTrue(v, max(0, cc - 3), cc + 4) && o < 0.15
            bc[q] = -1.6 * o - (if (pause) 0.9 else 0.0) + (if (sustained) 1.2 * act[min(cc, an.frames - 1)] else 0.0)
        }
        val inf = 1e18
        val cost = Array(n + 1) { DoubleArray(k) { inf } }
        val back = Array(n + 1) { IntArray(k) }
        cost[0][0] = 0.0
        for (w in 1..n) {
            val e = exp[w - 1]
            val isLast = w == n
            val ks = syl[w - 1].toDouble()
            val js = if (isLast) (k - 1)..(k - 1) else w..(k - 1 - (n - w))
            for (j in js) {
                val prev = cost[w - 1]
                var best = -1; var bestC = inf
                for (i in 0 until j) {
                    if (prev[i] >= inf) continue
                    val d = (c[j] - c[i]).toDouble()
                    if (d < minLen) continue
                    val r = ln((d + 2.0) / (e + 2.0))
                    val nn = (notesAt[j] - notesAt[i]).toDouble()
                    val dn = max(0.0, abs(nn - ks) - 0.5)
                    val wr = if (isLast && r > 0) LAST_LONG else 1.2
                    val cc = prev[i] + wr * r * r + 0.9 * dn * dn / ks
                    if (cc < bestC) { bestC = cc; best = i }
                }
                if (best < 0 || bestC >= inf) continue
                cost[w][j] = bestC + if (isLast) 0.0 else bc[j]
                back[w][j] = best
            }
        }
        if (cost[n][k - 1] >= inf) return evenSplit(s0, e0, n)
        val idx = IntArray(n + 1)
        idx[n] = k - 1
        for (w in n downTo 1) idx[w - 1] = back[w][idx[w]]
        val bounds = IntArray(n + 1) { c[idx[it]] }
        val out = ArrayList<Pair<Int, Int>>(n)
        for (q in 0 until n) {
            val a = bounds[q]; val b = bounds[q + 1]
            // слово заканчивается, когда стих голос (перед паузой), а не на начале следующего
            var end = b
            if (q < n - 1 && !allTrue(v, max(a, b - 2), b)) {
                var j = b - 1
                while (j > a + minLen && j < an.frames && !v[j]) j--
                end = max(a + minLen, j + 1)
            }
            out += a to end
        }
        return out
    }

    data class Aligned(val lines: List<LyricLine>, val vocal: List<Boolean>, val aligned: Int, val total: Int)

    /** Строки модели → строки с подогнанными словами (без пропусков «• • •»). */
    fun align(lines: List<LyricLine>, an: Analysis, offset: Double = 0.0): Aligned {
        val hop = an.hop
        val text = lines.filter { !it.gap }
        val out = ArrayList<LyricLine>(); val vocal = ArrayList<Boolean>()
        var aligned = 0
        var prevEnd = 0
        fun toF(t: Double) = rint((t - offset) / hop)
        fun toT(f: Int) = r3(f * hop + offset)
        val lead = (LEAD / hop).toInt(); val lagF = (LAG / hop).toInt()
        for ((i, ln) in text.withIndex()) {
            val words = ln.words
            val nxt = text.getOrNull(i + 1)?.t
            if (ln.real || words.isEmpty()) {
                out += ln; vocal += false
                prevEnd = max(prevEnd, toF(ln.end))
                continue
            }
            val tf = toF(ln.t)
            val nextF = if (nxt != null) toF(nxt) else min(an.frames, tf + (12 / hop).toInt())
            val a = max(prevEnd, tf - lead)
            val b = min(nextF, tf + lagF)
            val s0 = if (b > a) firstSung(an, a, max(a + 1, b)) else null
            var e0: Int? = null
            if (s0 != null) {
                var limit = min(an.frames, nextF + (0.2 / hop).toInt())
                if (i + 1 < text.size) {
                    // конец строки — до того, как запели следующую
                    val na = max(s0 + 1, nextF - lead)
                    var sNext = firstSung(an, na, min(an.frames, nextF + lagF))
                    if (sNext != null && sNext > s0 + 3) {
                        var k = 0
                        while (sNext!! > s0 + 3 && an.voiced[sNext - 1] && k < 10) { sNext--; k++ }
                        limit = min(limit, sNext)
                    }
                }
                // дольше, чем по ~0,9 с на слог, строку обычно не тянут — не захватываем проигрыш
                val est = ln.end - ln.t
                limit = min(limit, s0 + (max(1.5, est * 2.2 + 0.8) / hop).toInt())
                e0 = lastSung(an, s0 + 1, limit)
            }
            if (s0 == null || e0 == null || e0 - s0 < 3) {
                // голос не нашёлся — оставить оценку, но не раньше конца предыдущей строки
                val shift = if (prevEnd != 0) max(0.0, toT(prevEnd) - ln.t) else 0.0
                val nl = ln.copy(
                    t = r3(ln.t + shift), end = r3(ln.end + shift),
                    words = words.map { it.copy(t = r3(it.t + shift), end = r3(it.end + shift)) },
                )
                out += nl; vocal += false
                prevEnd = max(prevEnd, toF(nl.end))
                continue
            }
            val spans = alignLine(an, words, s0, e0)
            val nws = words.mapIndexed { k, w -> val (sa, sb) = spans[k]; w.copy(t = toT(sa), end = toT(max(sb, sa + 1))) }
            out += ln.copy(t = nws.first().t, end = nws.last().end, words = nws); vocal += true
            aligned++
            prevEnd = e0
        }
        return Aligned(out, vocal, aligned, text.count { it.words.isNotEmpty() })
    }

    data class Rebuilt(val lyrics: Lyrics, val aligned: Int, val total: Int)

    /** Модель текста → та же модель, но слова подогнаны под голос. Пропуски «• • •» пересчитываются. */
    fun rebuild(model: Lyrics, an: Analysis, offset: Double = 0.0, duration: Double = 0.0): Rebuilt {
        val res = align(model.lines, an, offset)
        val src = res.lines.map { ln ->
            LyricsModel.RawLine(ln.t, ln.text, ln.end, ln.words.map { LyricsModel.RawWord(it.text, it.t, it.end) }.ifEmpty { null })
        }
        val built = LyricsModel.build(src, duration, model.plain)
        val lines = built.lines.map { it.copy(real = false) }
        return Rebuilt(built.copy(lines = lines, wordSync = model.wordSync), res.aligned, res.total)
    }

    // ================================================================== кэш

    const val CACHE_FILES = 500
    const val MAX_TRACK_SEC = 15 * 60

    fun cacheDir(root: File) = File(root, "vocals")
    fun cacheFile(root: File, id: String) = File(cacheDir(root), id.filter { it.isLetterOrDigit() || it == '-' || it == '_' } + ".bin")

    fun loadCached(root: File, id: String): Analysis? {
        val f = cacheFile(root, id)
        if (!f.exists()) return null
        return Analysis.load(f)?.also { f.setLastModified(System.currentTimeMillis()) }
    }

    fun store(root: File, id: String, an: Analysis) {
        runCatching {
            an.save(cacheFile(root, id))
            val files = cacheDir(root).listFiles { f -> f.name.endsWith(".bin") }?.sortedBy { it.lastModified() }.orEmpty()
            files.take(max(0, files.size - CACHE_FILES)).forEach { it.delete() }
        }
    }
}
