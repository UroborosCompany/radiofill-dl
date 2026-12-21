package com.radiofill.dl.core.audio

import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToLong
import kotlin.math.sin
import kotlin.math.sinh
import kotlin.math.sqrt

/**
 * Эквалайзер — перенос `app/core/eq.py` с ПК: те же полосы, пресеты, АЧХ (биквады как у FFmpeg `equalizer`
 * t=o w=1), авто-предусиление и формат экспорта пресетов. Без Android — проверяется обычными тестами.
 */
object Eq {
    val BANDS = intArrayOf(31, 62, 125, 250, 500, 1000, 2000, 4000, 8000, 16000)
    val BAND_LABELS = listOf("31", "62", "125", "250", "500", "1k", "2k", "4k", "8k", "16k")
    const val GAIN_MIN = -12.0
    const val GAIN_MAX = 12.0
    const val GAIN_STEP = 0.5
    const val PREAMP_MIN = -12.0
    const val PREAMP_MAX = 12.0
    const val OFFSET_MIN = -12.0
    const val OFFSET_MAX = 12.0
    /** 100 % «расширения стерео» = коэффициент боковой составляющей 2,5 (как у extrastereo на ПК). */
    const val WIDTH_SLEV_MAX = 2.5

    val FLAT: List<Double> = List(10) { 0.0 }

    /** id пресета → усиления полос. Порядок — как в списке на ПК. Названия — в [presetLabel]. */
    val BUILTIN: LinkedHashMap<String, List<Double>> = linkedMapOf(
        "Flat" to listOf(0, 0, 0, 0, 0, 0, 0, 0, 0, 0),
        "Bass Boost" to listOf(6, 5, 4, 2, 0, 0, 0, 0, 0, 0),
        "Bass Reduce" to listOf(-6, -5, -4, -2, 0, 0, 0, 0, 0, 0),
        "Treble Boost" to listOf(0, 0, 0, 0, 0, 1, 2, 4, 5, 6),
        "Treble Reduce" to listOf(0, 0, 0, 0, 0, -1, -2, -4, -5, -6),
        "Rock" to listOf(5, 4, 2, -1, -2, -1, 2, 3, 4, 5),
        "Pop" to listOf(-1, 1, 3, 4, 3, 1, 0, -1, -1, -1),
        "Jazz" to listOf(3, 2, 1, 2, -1, -1, 0, 1, 2, 3),
        "Classical" to listOf(4, 3, 2, 1, 0, 0, 0, 1, 2, 3),
        "Electronic" to listOf(6, 5, 2, 0, -2, 1, 0, 2, 4, 5),
        "Hip-Hop" to listOf(6, 5, 2, 3, -1, -1, 1, 0, 2, 3),
        "Acoustic" to listOf(3, 3, 2, 1, 2, 2, 2, 2, 2, 1),
        "Vocal" to listOf(-4, -3, -1, 1, 3, 4, 4, 3, 1, 0),
        "Loudness" to listOf(5, 4, 1, 0, -1, 0, 0, 1, 4, 5),
        "Late Night" to listOf(2, 2, 1, 0, 0, 0, -1, -2, -3, -4),
        "Small Speakers" to listOf(-6, -3, 1, 2, 3, 3, 2, 1, 0, 0),
        "Headphones" to listOf(3, 2, 1, 0, -1, 0, 1, 2, 3, 3),
    ).mapValuesTo(LinkedHashMap()) { (_, v) -> v.map { it.toDouble() } }

    /** Нормализация громкости: off / dynaudnorm (быстрая, «динамическая») / loudnorm (EBU R128, −16 LUFS). */
    val NORMALIZERS = listOf("off", "dynaudnorm", "loudnorm")

    fun snap(value: Double, lo: Double = GAIN_MIN, hi: Double = GAIN_MAX, step: Double = GAIN_STEP): Double {
        if (value.isNaN()) return 0.0
        // round half to even, как round() в Python
        val v = (Math.rint(value / step) * step).coerceIn(lo, hi)
        return if (v == 0.0) 0.0 else v
    }

    fun cleanGains(gains: List<Double>?): List<Double> {
        val g = (gains ?: emptyList()).take(BANDS.size).map { snap(it) }
        return g + List(BANDS.size - g.size) { 0.0 }
    }

    // ------------------------------------------------------------------ АЧХ

    /** Коэффициенты пикового фильтра (RBJ, ширина в октавах) — как у FFmpeg `equalizer` t=o. b0,b1,b2,a1,a2 (a0=1). */
    fun peakingCoeffs(f0: Double, gainDb: Double, widthOct: Double = 1.0, sr: Double = 48000.0): DoubleArray {
        val a = 10.0.pow(gainDb / 40)
        val w0 = 2 * PI * min(f0, sr * 0.499) / sr
        val sinW0 = sin(w0)
        val alpha = sinW0 * sinh(ln(2.0) / 2 * widthOct * w0 / sinW0)
        val b0 = 1 + alpha * a
        val b1 = -2 * cos(w0)
        val b2 = 1 - alpha * a
        val a0 = 1 + alpha / a
        val a1 = -2 * cos(w0)
        val a2 = 1 - alpha / a
        return doubleArrayOf(b0 / a0, b1 / a0, b2 / a0, a1 / a0, a2 / a0)
    }

    /** Суммарная АЧХ (дБ) цепочки полос в точках [freqs]. */
    fun responseDb(gains: List<Double>, freqs: DoubleArray, preamp: Double = 0.0, sr: Double = 48000.0): DoubleArray {
        val coeffs = BANDS.indices.filter { gains[it] != 0.0 }.map { peakingCoeffs(BANDS[it].toDouble(), gains[it], 1.0, sr) }
        return DoubleArray(freqs.size) { k ->
            val w = 2 * PI * freqs[k] / sr
            // z^-1 = e^{-jw}
            val c1 = cos(w); val s1 = -sin(w)
            val c2 = cos(2 * w); val s2 = -sin(2 * w)
            var hr = 1.0; var hi = 0.0
            for (c in coeffs) {
                val nr = c[0] + c[1] * c1 + c[2] * c2
                val ni = c[1] * s1 + c[2] * s2
                val dr = 1 + c[3] * c1 + c[4] * c2
                val di = c[3] * s1 + c[4] * s2
                // (nr + j ni) / (dr + j di)
                val den = dr * dr + di * di
                val qr = (nr * dr + ni * di) / den
                val qi = (ni * dr - nr * di) / den
                val tr = hr * qr - hi * qi
                hi = hr * qi + hi * qr
                hr = tr
            }
            20 * log10(max(sqrt(hr * hr + hi * hi), 1e-9)) + preamp
        }
    }

    fun curveFreqs(points: Int = 96, lo: Double = 20.0, hi: Double = 20000.0): DoubleArray {
        val k = ln(hi / lo) / (points - 1)
        return DoubleArray(points) { lo * exp(k * it) }
    }

    private val PEAK_FREQS = curveFreqs(160)

    /** На сколько опустить общий уровень, чтобы подъём полос не перегружал (по пику реальной АЧХ), шаг 0,5 дБ. */
    fun autoPreamp(gains: List<Double>): Double {
        if (gains.none { it > 0 }) return 0.0
        val peak = responseDb(gains, PEAK_FREQS).max()
        val v = -ceil(max(0.0, peak) * 2) / 2
        return if (v == 0.0) 0.0 else v
    }

    // ------------------------------------------------------------------ экспорт / импорт (формат ПК)

    const val EXPORT_FORMAT = "radiofill-eq-presets"

    data class Preset(val name: String, val gains: List<Double>, val preamp: Double = 0.0)

    fun exportPresets(presets: List<Preset>): String {
        val arr = JSONArray()
        presets.forEach { p ->
            arr.put(JSONObject().put("name", p.name).put("gains", JSONArray(cleanGains(p.gains).map(::num)))
                .put("preamp", num(snap(p.preamp, PREAMP_MIN, PREAMP_MAX))))
        }
        return JSONObject()
            .put("format", EXPORT_FORMAT)
            .put("version", 1)
            .put("bands", JSONArray(BANDS.toList()))
            .put("presets", arr)
            .toString(2)
    }

    /** Целые — без «.0», как в JSON с ПК (там 6 и 6.5). */
    private fun num(v: Double): Any = if (v == v.roundToLong().toDouble() && abs(v) < 1e9) v.roundToLong() else v

    class ImportError(val kind: Kind) : Exception(kind.name) {
        enum class Kind { NOT_PRESETS, NO_VALID }
    }

    /** Разобрать JSON пресетов: наш формат, просто список или один пресет. */
    fun importPresets(text: String): List<Preset> {
        val data = runCatching { org.json.JSONTokener(text.removePrefix("\uFEFF")).nextValue() }.getOrNull()
        val items: List<Any?> = when {
            data is JSONObject && data.has("presets") -> data.optJSONArray("presets")?.let { a -> List(a.length()) { a.opt(it) } } ?: emptyList()
            data is JSONObject && data.has("gains") -> listOf(data)
            data is JSONArray -> List(data.length()) { data.opt(it) }
            else -> throw ImportError(ImportError.Kind.NOT_PRESETS)
        }
        val out = items.mapNotNull { it as? JSONObject }.mapNotNull { o ->
            val name = o.optString("name", "").trim().take(60)
            val g = o.optJSONArray("gains")
            if (name.isEmpty() || g == null || g.length() != BANDS.size) return@mapNotNull null
            val gains = List(g.length()) { g.optDouble(it, 0.0) }
            Preset(name, cleanGains(gains), snap(o.optDouble("preamp", 0.0), PREAMP_MIN, PREAMP_MAX))
        }
        if (out.isEmpty()) throw ImportError(ImportError.Kind.NO_VALID)
        return out
    }
}

/**
 * Что сейчас должно звучать — снимок всех настроек обработки (как FilterState на ПК).
 * Неизменяемый: его целиком подменяют, а аудиопоток читает последнюю версию.
 */
data class FilterState(
    val gains: List<Double> = Eq.FLAT,
    val preamp: Double = 0.0,           // ручной Preamp эквалайзера
    val eqEnabled: Boolean = true,      // общий выключатель EQ
    val bypass: Boolean = false,        // A/B: временно слушать без EQ
    val autoPreamp: Boolean = true,
    val stationOffset: Double = 0.0,    // поправка громкости станции, дБ
    val balance: Double = 0.0,          // −1 (лево) … +1 (право)
    val mono: Boolean = false,
    val width: Double = 0.0,            // расширение стереобазы 0…1
    val normalizer: String = "off",
) {
    val eqActive: Boolean get() = eqEnabled && !bypass

    fun effectiveGains(): List<Double> = if (eqActive) gains else Eq.FLAT

    fun effectivePreampDb(): Double {
        var db = stationOffset
        if (eqActive) {
            db += preamp
            if (autoPreamp) db += Eq.autoPreamp(gains)
        }
        return Math.round(db * 100) / 100.0
    }

    val needsStereoStage: Boolean get() = balance != 0.0 || mono || width != 0.0

    fun slev(): Double = Math.round((1.0 + width.coerceIn(0.0, 1.0) * (Eq.WIDTH_SLEV_MAX - 1.0)) * 1000) / 1000.0
}
