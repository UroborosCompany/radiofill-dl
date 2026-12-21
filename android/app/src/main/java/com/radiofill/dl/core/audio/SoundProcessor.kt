package com.radiofill.dl.core.audio

import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.BaseAudioProcessor
import androidx.media3.common.util.UnstableApi
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sqrt

/** Текущие настройки обработки для аудиопотока. Пишет интерфейс, читает поток воспроизведения. */
object AudioFx {
    @Volatile var state: FilterState = FilterState()
}

/**
 * Вся обработка звука внутри ExoPlayer (а не системный эквалайзер — тот на разных телефонах разный):
 * нормализация → 10 полос EQ → предусиление (+ поправка станции) → баланс / моно / стереобаза → защита от перегрузки.
 *
 * Изменения применяются на лету без щелчков: старая и новая цепочки фильтров работают параллельно
 * ~40 мс с плавным перекрёстным переходом, а усиления меняются по сэмплам.
 */
@OptIn(UnstableApi::class)
class SoundProcessor(
    private val source: () -> FilterState = { AudioFx.state },
    /** Копировать звук до обработки в [AudioTap] («Что это за песня?»). */
    private val tap: Boolean = false,
) : BaseAudioProcessor() {

    private var channels = 2
    private var sampleRate = 44100
    private var float = false

    // --- фильтры ---
    private class Bank(val coeffs: Array<DoubleArray>, channels: Int) {
        val state = Array(channels) { Array(coeffs.size) { DoubleArray(2) } }
        fun copyStateFrom(o: Bank) {
            for (c in state.indices) for (b in coeffs.indices) {
                if (c < o.state.size && b < o.state[c].size) { state[c][b][0] = o.state[c][b][0]; state[c][b][1] = o.state[c][b][1] }
            }
        }
        fun process(c: Int, x0: Double): Double {
            var x = x0
            val st = state[c]
            for (b in coeffs.indices) {
                val k = coeffs[b]; val z = st[b]
                val y = k[0] * x + z[0]
                z[0] = k[1] * x - k[3] * y + z[1]
                z[1] = k[2] * x - k[4] * y
                x = y
            }
            return x
        }
        fun clear() { state.forEach { s -> s.forEach { it.fill(0.0) } } }
    }

    private var applied: FilterState? = null
    private var bank: Bank? = null
    private var nextBank: Bank? = null
    private var xfadeLeft = 0
    private var xfadeLen = 1

    // усиления: текущее значение и цель (меняются плавно)
    private var pre = 1.0; private var preTarget = 1.0; private var preStep = 1e-3
    private val mat = doubleArrayOf(1.0, 0.0, 0.0, 1.0)       // L' = m0 L + m1 R ; R' = m2 L + m3 R
    private val matTarget = doubleArrayOf(1.0, 0.0, 0.0, 1.0)
    private var rampStep = 0.0

    private val norm = Normalizer()
    private val limiter = Limiter()

    override fun onConfigure(inputAudioFormat: AudioProcessor.AudioFormat): AudioProcessor.AudioFormat {
        if (inputAudioFormat.encoding != C.ENCODING_PCM_16BIT && inputAudioFormat.encoding != C.ENCODING_PCM_FLOAT) {
            throw AudioProcessor.UnhandledAudioFormatException(inputAudioFormat)
        }
        return inputAudioFormat
    }

    override fun onFlush() {
        channels = inputAudioFormat.channelCount.coerceAtLeast(1)
        sampleRate = inputAudioFormat.sampleRate.coerceAtLeast(8000)
        float = inputAudioFormat.encoding == C.ENCODING_PCM_FLOAT
        xfadeLen = (sampleRate * 0.04).toInt().coerceAtLeast(64)
        rampStep = 1.0 / xfadeLen
        // новая сессия — без переходов, сразу нужные значения
        val s = source()
        applied = s
        bank = buildBank(s)
        nextBank = null
        xfadeLeft = 0
        pre = preGain(s); preTarget = pre
        matrix(s, matTarget); matTarget.copyInto(mat)
        norm.configure(sampleRate, channels, s.normalizer)
        limiter.configure(sampleRate)
        if (tap) AudioTap.reset(sampleRate)            // новая станция / перемотка — старый звук не нужен
    }

    override fun onReset() {
        applied = null; bank = null; nextBank = null
        norm.configure(44100, 2, "off")
    }

    private fun buildBank(s: FilterState): Bank {
        val g = s.effectiveGains()
        val coeffs = Eq.BANDS.indices.filter { g[it] != 0.0 }
            .map { Eq.peakingCoeffs(Eq.BANDS[it].toDouble(), g[it], 1.0, sampleRate.toDouble()) }
            .toTypedArray()
        return Bank(coeffs, channels)
    }

    private fun preGain(s: FilterState) = 10.0.pow(s.effectivePreampDb() / 20.0)

    private fun matrix(s: FilterState, out: DoubleArray) {
        if (channels != 2) { out[0] = 1.0; out[1] = 0.0; out[2] = 0.0; out[3] = 1.0; return }
        val sl = if (s.mono) 0.0 else s.slev()
        // M/S: L = M + S·slev, R = M − S·slev (как stereotools на ПК)
        val a = (1 + sl) / 2; val b = (1 - sl) / 2
        val bl = min(1.0, 1.0 - s.balance); val br = min(1.0, 1.0 + s.balance)
        out[0] = a * bl; out[1] = b * bl
        out[2] = b * br; out[3] = a * br
    }

    /** Новые настройки: запускаем плавный переход (если предыдущий уже закончился). */
    private fun pollState() {
        if (xfadeLeft > 0) return
        val s = source()
        val old = applied
        if (s === old) return
        applied = s
        if (old == null || old.effectiveGains() != s.effectiveGains()) {
            val nb = buildBank(s)
            bank?.let { nb.copyStateFrom(it) }
            nextBank = nb
            xfadeLeft = xfadeLen
        }
        preTarget = preGain(s)
        preStep = max(abs(preTarget - pre) / xfadeLen, 1e-6)   // переход за ~40 мс
        matrix(s, matTarget)
        if (old == null || old.normalizer != s.normalizer) norm.configure(sampleRate, channels, s.normalizer)
    }

    private val frame = DoubleArray(8)
    private var tapBuf = FloatArray(4096)

    override fun queueInput(inputBuffer: ByteBuffer) {
        val bytes = inputBuffer.remaining()
        if (bytes == 0) return
        if (applied == null) onFlush()
        pollState()
        val out = replaceOutputBuffer(bytes)
        val inBuf = inputBuffer.order(ByteOrder.nativeOrder())
        val bps = if (float) 4 else 2
        val frames = bytes / (bps * channels)
        val ch = channels
        val f = if (ch <= frame.size) frame else DoubleArray(ch)
        val b0 = bank
        if (tap && tapBuf.size < frames) tapBuf = FloatArray(frames)
        for (i in 0 until frames) {
            // чтение
            var mono = 0.0
            for (c in 0 until ch) {
                f[c] = if (float) inBuf.getFloat().toDouble() else inBuf.getShort() / 32768.0
                mono += f[c]
            }
            if (tap) tapBuf[i] = (mono / ch).toFloat()
            // нормализация
            norm.process(f, ch)
            // EQ (+ плавный переход между старой и новой цепочкой)
            val nb = nextBank
            if (nb != null && xfadeLeft > 0) {
                val t = 1.0 - xfadeLeft.toDouble() / xfadeLen
                for (c in 0 until ch) {
                    val x = f[c]
                    val yo = b0?.process(c, x) ?: x
                    val yn = nb.process(c, x)
                    f[c] = yo + (yn - yo) * t
                }
                xfadeLeft--
                if (xfadeLeft == 0) { bank = nb; nextBank = null }
            } else if (b0 != null && b0.coeffs.isNotEmpty()) {
                for (c in 0 until ch) f[c] = b0.process(c, f[c])
            }
            // усиления — к цели по сэмплам
            if (pre != preTarget) pre = approach(pre, preTarget, preStep)
            for (c in 0 until ch) f[c] *= pre
            if (ch == 2) {
                for (k in 0..3) if (mat[k] != matTarget[k]) mat[k] = approach(mat[k], matTarget[k], rampStep)
                val l = f[0]; val r = f[1]
                f[0] = mat[0] * l + mat[1] * r
                f[1] = mat[2] * l + mat[3] * r
            }
            // защита от перегрузки и запись
            limiter.process(f, ch)
            for (c in 0 until ch) {
                val v = f[c].coerceIn(-1.0, 1.0)
                if (float) out.putFloat(v.toFloat())
                else out.putShort(Math.round(v * 32768.0).coerceIn(-32768L, 32767L).toInt().toShort())
            }
        }
        if (tap) AudioTap.write(tapBuf, frames, sampleRate)
        // хвост, не кратный кадру (не бывает, но на всякий случай)
        while (inBuf.hasRemaining()) out.put(inBuf.get())
        out.flip()
    }

    private fun approach(v: Double, target: Double, step: Double): Double =
        if (v < target) min(target, v + step) else max(target, v - step)

    // ------------------------------------------------------------------ нормализация

    /**
     * Выравнивание громкости без задержки звука.
     * «dynaudnorm» — быстрое (как dynaudnorm на ПК: пик → 0,9, до +18 дБ, окно ~1,5 с);
     * «loudnorm» — медленное по громкости K-взвешенного сигнала к −16 LUFS (окно ~3 с, до ±12 дБ).
     */
    private class Normalizer {
        private var mode = "off"
        private var sr = 44100
        private var ch = 2
        private var gain = 1.0
        // измерение по кадрам
        private var frameLen = 2205
        private var pos = 0
        private var peak = 0.0
        private var energy = 0.0
        private var avgPow = -1.0
        private var target = 1.0
        private var attack = 0.0
        private var release = 0.0
        // K-фильтр (два биквада) для loudnorm, на каждый канал
        private var kf: Array<Array<DoubleArray>> = emptyArray()
        private var kc: Array<DoubleArray> = emptyArray()

        fun configure(sampleRate: Int, channels: Int, m: String) {
            mode = if (m in Eq.NORMALIZERS) m else "off"
            sr = sampleRate; ch = channels
            gain = 1.0; target = 1.0; pos = 0; peak = 0.0; energy = 0.0; avgPow = -1.0
            frameLen = (sr * 0.05).toInt().coerceAtLeast(64)          // кадр 50 мс
            // постоянные времени на один сэмпл
            val (att, rel) = if (mode == "loudnorm") 0.8 to 3.0 else 0.15 to 1.5
            attack = 1 - exp(-1.0 / (att * sr))
            release = 1 - exp(-1.0 / (rel * sr))
            if (mode == "loudnorm") {
                kc = kWeighting(sr.toDouble())
                kf = Array(ch) { Array(2) { DoubleArray(2) } }
            }
        }

        fun process(f: DoubleArray, n: Int) {
            if (mode == "off") return
            // измерение
            var p = 0.0
            for (c in 0 until n) {
                val x = f[c]
                if (abs(x) > peak) peak = abs(x)
                if (mode == "loudnorm") {
                    var y = x
                    for (b in 0..1) {
                        val k = kc[b]; val z = kf[c][b]
                        val o = k[0] * y + z[0]
                        z[0] = k[1] * y - k[3] * o + z[1]
                        z[1] = k[2] * y - k[4] * o
                        y = o
                    }
                    p += y * y
                }
            }
            energy += p
            if (++pos >= frameLen) {
                target = if (mode == "loudnorm") {
                    val pw = energy / frameLen
                    // окно ~3 с: экспоненциальное среднее по кадрам 50 мс
                    avgPow = if (avgPow < 0) pw else avgPow + (pw - avgPow) * (1.0 / 60)
                    val lufs = -0.691 + 10 * log10(max(avgPow, 1e-10))
                    if (lufs < -70) target else 10.0.pow(((-16.0 - lufs).coerceIn(-12.0, 12.0)) / 20)
                } else {
                    if (peak < 1e-4) target else min(0.9 / peak, 8.0)     // тишина — усиление не трогаем
                }
                pos = 0; peak = 0.0; energy = 0.0
            }
            // сглаживание: вниз быстро, вверх медленно
            gain += (target - gain) * (if (target < gain) attack else release)
            for (c in 0 until n) f[c] *= gain
        }

        /** K-взвешивание ITU-R BS.1770 (полка +4 дБ на ВЧ + срез НЧ ~38 Гц), пересчёт под частоту дискретизации. */
        private fun kWeighting(fs: Double): Array<DoubleArray> {
            // 1) high-shelf
            var f0 = 1681.974450955533; var g = 3.999843853973347; var q = 0.7071752369554196
            var k = kotlin.math.tan(Math.PI * f0 / fs)
            val vh = 10.0.pow(g / 20); val vb = vh.pow(0.4996667741545416)
            var a0 = 1 + k / q + k * k
            val s1 = doubleArrayOf((vh + vb * k / q + k * k) / a0, 2 * (k * k - vh) / a0, (vh - vb * k / q + k * k) / a0,
                2 * (k * k - 1) / a0, (1 - k / q + k * k) / a0)
            // 2) high-pass
            f0 = 38.13547087602444; q = 0.5003270373238773
            k = kotlin.math.tan(Math.PI * f0 / fs)
            a0 = 1 + k / q + k * k
            val s2 = doubleArrayOf(1 / a0, -2 / a0, 1 / a0, 2 * (k * k - 1) / a0, (1 - k / q + k * k) / a0)
            return arrayOf(s1, s2)
        }
    }

    /** Мягкий ограничитель: включается только если сигнал выходит за −0,3 дБFS (EQ с подъёмом, усиление >100 %). */
    private class Limiter {
        private var env = 1.0
        private var release = 0.0
        private val ceiling = 0.966  // −0,3 дБ
        fun configure(sr: Int) { env = 1.0; release = 1 - exp(-1.0 / (0.15 * sr)) }
        fun process(f: DoubleArray, n: Int) {
            var pk = 0.0
            for (c in 0 until n) pk = max(pk, abs(f[c]))
            val need = if (pk * env > ceiling) ceiling / pk else 1.0
            env = if (need < env) need else env + (1.0 - env) * release
            if (env < 1.0) for (c in 0 until n) f[c] *= env
        }
    }

    companion object {
        /** RMS (дБFS) — для тестов. */
        fun rmsDb(x: DoubleArray): Double = 20 * log10(max(sqrt(x.sumOf { it * it } / x.size), 1e-9))
    }
}
