package com.radiofill.dl.core.audio

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.sin

/**
 * БПФ по основанию 2 (на месте, комплексный) — для «Что это за песня?» (2048 точек) и «За голосом» (1024 точки).
 * Своя реализация, без библиотек: так же, как numpy.fft на ПК (без нормировки прямого преобразования).
 */
class Fft(val n: Int) {
    private val levels = Integer.numberOfTrailingZeros(n)
    private val cosT = DoubleArray(n / 2)
    private val sinT = DoubleArray(n / 2)
    private val rev = IntArray(n)

    init {
        require(n >= 2 && n and (n - 1) == 0) { "n must be a power of 2" }
        for (i in 0 until n / 2) {
            cosT[i] = cos(2 * PI * i / n)
            sinT[i] = sin(2 * PI * i / n)
        }
        for (i in 0 until n) rev[i] = Integer.reverse(i) ushr (32 - levels)
    }

    /** Прямое преобразование: X[k] = Σ x[j]·e^(−2πi·jk/n). */
    fun transform(re: DoubleArray, im: DoubleArray) {
        for (i in 0 until n) {
            val j = rev[i]
            if (j > i) {
                var t = re[i]; re[i] = re[j]; re[j] = t
                t = im[i]; im[i] = im[j]; im[j] = t
            }
        }
        var size = 2
        while (size <= n) {
            val half = size / 2
            val step = n / size
            var i = 0
            while (i < n) {
                var k = 0
                for (j in i until i + half) {
                    val l = j + half
                    val c = cosT[k]; val s = sinT[k]
                    val tre = re[l] * c + im[l] * s
                    val tim = -re[l] * s + im[l] * c
                    re[l] = re[j] - tre; im[l] = im[j] - tim
                    re[j] += tre; im[j] += tim
                    k += step
                }
                i += size
            }
            size *= 2
        }
    }

    companion object {
        /** numpy.hanning(m): 0.5 − 0.5·cos(2πk/(m−1)). */
        fun hanning(m: Int): DoubleArray = DoubleArray(m) { k -> if (m == 1) 1.0 else 0.5 - 0.5 * cos(2 * PI * k / (m - 1)) }
    }
}

/**
 * Передискретизация в 16 кГц (или другую частоту) окном-синком: фильтр против наложения + дробная задержка.
 * Потоковая: [push] принимает куски входа (по каналам), выход отдаётся в [sink] кадрами (все каналы сразу).
 */
class Resampler(private val from: Int, private val to: Int, private val channels: Int) {
    private val ratio = from.toDouble() / to
    private val cutoff = 0.45 * minOf(from, to)                 // Гц: чуть ниже половины меньшей частоты
    private val fc = 2.0 * cutoff / from                        // в долях входной частоты
    private val half = ceil(8.0 / fc).toInt().coerceIn(4, 64)   // полуширина ядра во входных отсчётах
    private val phases = 256
    private val table = FloatArray((2 * half + 1) * phases + 1)
    private val passthrough = from == to

    // вход, который ещё нужен: buf[c][0 until len], первый отсчёт buf — входной индекс base
    private val buf = Array(channels) { FloatArray(8192) }
    private var len = 0
    private var base = 0L
    private var outIndex = 0L                                   // номер следующего выходного кадра
    private val frame = FloatArray(channels)

    init {
        // h(d) = fc·sinc(fc·d)·окно Блэкмана(d/half), d ∈ [−half, half], шаг 1/phases
        for (i in table.indices) {
            val d = i.toDouble() / phases - half
            val x = PI * fc * d
            val sinc = if (abs(x) < 1e-9) 1.0 else sin(x) / x
            val w = d / half
            val win = if (abs(w) >= 1.0) 0.0 else 0.42 + 0.5 * cos(PI * w) + 0.08 * cos(2 * PI * w)
            table[i] = (fc * sinc * win).toFloat()
        }
    }

    private fun kernel(d: Double): Float {
        val p = (d + half) * phases
        if (p < 0 || p >= table.size - 1) return 0f
        val i = p.toInt()
        val f = (p - i).toFloat()
        return table[i] + (table[i + 1] - table[i]) * f
    }

    /** [input] — [channels] массивов по [n] отсчётов. */
    fun push(input: Array<FloatArray>, n: Int, sink: (FloatArray) -> Unit) {
        if (passthrough) {
            for (k in 0 until n) { for (c in 0 until channels) frame[c] = input[c][k]; sink(frame) }
            return
        }
        ensure(len + n)
        for (c in 0 until channels) System.arraycopy(input[c], 0, buf[c], len, n)
        len += n
        drain(sink, final = false)
    }

    /** Конец потока: досчитать хвост (нули справа). */
    fun finish(sink: (FloatArray) -> Unit) {
        if (passthrough) return
        val pad = half + 2
        ensure(len + pad)
        for (c in 0 until channels) java.util.Arrays.fill(buf[c], len, len + pad, 0f)
        len += pad
        drain(sink, final = true)
    }

    private fun ensure(cap: Int) {
        if (cap <= buf[0].size) return
        var size = buf[0].size
        while (size < cap) size *= 2
        for (c in 0 until channels) buf[c] = buf[c].copyOf(size)
    }

    private fun drain(sink: (FloatArray) -> Unit, final: Boolean) {
        val end = base + len                                    // доступный вход: [base, end)
        val realEnd = if (final) end - half - 2 else end        // после finish() справа дописаны нули
        while (true) {
            val t = outIndex * ratio                            // позиция во входе
            val centre = floor(t).toLong()
            if (final) { if (centre >= realEnd) break } else if (centre + half >= end) break
            for (c in 0 until channels) frame[c] = 0f
            for (j in centre - half + 1..centre + half) {
                if (j < base) continue                          // самое начало потока: слева нули
                val h = kernel(t - j)
                val idx = (j - base).toInt()
                for (c in 0 until channels) frame[c] += buf[c][idx] * h
            }
            sink(frame)
            outIndex++
        }
        // выбросить вход, который больше не нужен
        val need = floor(outIndex * ratio).toLong() - half - 1
        val drop = (need - base).coerceIn(0L, len.toLong()).toInt()
        if (drop > 0) {
            for (c in 0 until channels) System.arraycopy(buf[c], drop, buf[c], 0, len - drop)
            len -= drop
            base += drop
        }
    }

    companion object {
        /** Целиком: моно-массив → другая частота. */
        fun mono(x: FloatArray, n: Int, from: Int, to: Int): FloatArray {
            if (from == to) return x.copyOf(n)
            val r = Resampler(from, to, 1)
            val out = FloatArray((n.toLong() * to / from + 8).toInt())
            var k = 0
            val sink: (FloatArray) -> Unit = { f -> if (k < out.size) out[k++] = f[0] }
            r.push(arrayOf(x), n, sink)
            r.finish(sink)
            return out.copyOf(minOf(k, (n.toLong() * to / from).toInt()))
        }
    }
}

/**
 * Последние ~14 с того, что играет (моно, до обработки звука) — для «Что это за песня?».
 * Пишет поток воспроизведения ([SoundProcessor]), читает распознавание. Микрофон не используется.
 */
object AudioTap {
    const val SECONDS = 14

    private val lock = Any()
    private var rate = 44100
    private var ring = FloatArray(0)
    private var pos = 0
    private var filled = 0
    /** Сколько отсчётов пришло с последнего сброса (новая станция, перемотка). */
    @Volatile var samplesSinceReset = 0L
        private set
    /** Когда пришёл последний кусок звука (мс, System.currentTimeMillis). */
    @Volatile var lastWriteAt = 0L
        private set
    @Volatile var enabled = true

    fun reset(sampleRate: Int) = synchronized(lock) {
        rate = sampleRate.coerceAtLeast(8000)
        val size = rate * SECONDS
        if (ring.size != size) ring = FloatArray(size)
        pos = 0; filled = 0; samplesSinceReset = 0
    }

    /** Моно-отсчёты [x] (0 until n) при частоте [sampleRate]. */
    fun write(x: FloatArray, n: Int, sampleRate: Int) {
        if (!enabled || n <= 0) return
        synchronized(lock) {
            if (sampleRate != rate || ring.isEmpty()) reset(sampleRate)
            var i = 0
            while (i < n) {
                val k = minOf(n - i, ring.size - pos)
                System.arraycopy(x, i, ring, pos, k)
                pos = (pos + k) % ring.size
                i += k
            }
            filled = minOf(ring.size, filled + n)
            samplesSinceReset += n
            lastWriteAt = System.currentTimeMillis()
        }
    }

    /** Сколько секунд звука накоплено (не больше [SECONDS]). */
    fun seconds(): Double = synchronized(lock) { if (rate > 0) filled.toDouble() / rate else 0.0 }

    /** Последние [seconds] с → моно [toRate] Гц (float −1…1). Пусто — null. */
    fun snapshot(seconds: Double, toRate: Int = 16000): FloatArray? {
        val (x, r) = synchronized(lock) {
            val n = minOf(filled, (seconds * rate).toInt())
            if (n <= 0) return null
            val out = FloatArray(n)
            val start = ((pos - n) % ring.size + ring.size) % ring.size
            val first = minOf(n, ring.size - start)
            System.arraycopy(ring, start, out, 0, first)
            if (first < n) System.arraycopy(ring, 0, out, first, n - first)
            out to rate
        }
        return Resampler.mono(x, x.size, r, toRate)
    }
}
