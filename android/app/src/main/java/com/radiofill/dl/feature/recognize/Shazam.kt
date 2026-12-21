package com.radiofill.dl.feature.recognize

import android.util.Base64
import com.radiofill.dl.core.audio.Fft
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.UUID
import java.util.zip.CRC32
import kotlin.math.ln
import kotlin.math.max

/**
 * «Что это за песня?» — отпечаток звука в формате Shazam и запрос к его неофициальному API (как на ПК, app/recognize/shazam.py).
 *
 * Алгоритм отпечатка — перенос открытого SongRec (github.com/marin-m/SongRec, GPL-3): звук 16 кГц моно,
 * БПФ 2048 с шагом 128 отсчётов, «растекание» максимумов по частоте и времени, поиск пиков спектра
 * в трёх полосах, упаковка пиков в двоичное сообщение с CRC32 → data-URI. Сервер отвечает песней
 * и смещением (`offset`) — с какой секунды песни начинался наш фрагмент.
 */
object Shazam {
    const val SR = 16000
    const val MAX_SECONDS = 12.0
    private const val DATA_URI_PREFIX = "data:audio/vnd.shazam.sig;base64,"
    private const val ENDPOINT = "https://amp.shazam.com/discovery/v5/%s/%s/%s/-/tag/%s/%s" +
        "?sync=true&webv3=true&sampling=true&connected=&shazamapiversion=v3&sharehub=true&hubv5minorversion=v5.1&hidelb=true&video=v3"
    private val USER_AGENTS = listOf(
        "Dalvik/2.1.0 (Linux; U; Android 13; SM-S908B Build/TP1A.220624.014)",
        "Dalvik/2.1.0 (Linux; U; Android 14; Pixel 7 Build/UQ1A.240205.002)",
        "Dalvik/2.1.0 (Linux; U; Android 12; M2101K6G Build/SKQ1.210908.001)",
    )

    /** Полосы частот: (от, до, номер полосы в сообщении). */
    private val BANDS = listOf(Triple(250.0, 520.0, 0), Triple(520.0, 1450.0, 1), Triple(1450.0, 3500.0, 2))
    private val SAMPLE_RATE_ID = mapOf(8000 to 1, 11025 to 2, 16000 to 3, 32000 to 4, 44100 to 5, 48000 to 6)

    class RecognizeException(message: String, val kind: Kind) : Exception(message) {
        enum class Kind { NETWORK, BUSY, HTTP, BAD_RESPONSE }
    }

    /** Пик спектра: номер шага БПФ, «громкость», частота (в 1/64 полосы). */
    data class Peak(val pass: Int, val magnitude: Int, val bin: Int)

    class Signature(val numberSamples: Int, val sampleRate: Int = SR) {
        val peaks = sortedMapOf<Int, MutableList<Peak>>()
        val seconds get() = numberSamples.toDouble() / sampleRate
        fun peakCount() = peaks.values.sumOf { it.size }

        fun encode(): ByteArray {
            val contents = ByteArrayOutputStream()
            for ((band, list) in peaks) {
                val buf = ByteArrayOutputStream()
                var last = 0
                for (p in list) {
                    if (p.pass - last >= 255) {
                        buf.write(0xFF)
                        buf.write(le(4).putInt(p.pass).array())
                        last = p.pass
                    }
                    buf.write(p.pass - last)
                    buf.write(le(4).putShort((p.magnitude and 0xFFFF).toShort()).putShort((p.bin and 0xFFFF).toShort()).array())
                    last = p.pass
                }
                val data = buf.toByteArray()
                contents.write(le(8).putInt(0x60030040 + band).putInt(data.size).array())
                contents.write(data)
                repeat((4 - data.size % 4) % 4) { contents.write(0) }
            }
            val body = contents.toByteArray()
            val size = body.size + 8
            fun header(crc: Int): ByteArray = le(48)
                .putInt(0xCAFE2580.toInt()).putInt(crc).putInt(size).putInt(0x94119C00.toInt())
                .putInt(0).putInt(0).putInt(0)
                .putInt(SAMPLE_RATE_ID.getValue(sampleRate) shl 27)
                .putInt(0).putInt(0)
                .putInt((numberSamples + sampleRate * 0.24).toInt())
                .putInt((15 shl 19) + 0x40000)
                .array()
            val tail = le(8).putInt(0x40000000).putInt(size).array() + body
            val crc = CRC32().apply { update(header(0).copyOfRange(8, 48)); update(tail) }.value
            return header(crc.toInt()) + tail
        }

        fun uri(): String = DATA_URI_PREFIX + Base64.encodeToString(encode(), Base64.NO_WRAP)

        private fun le(n: Int) = ByteBuffer.allocate(n).order(ByteOrder.LITTLE_ENDIAN)
    }

    /** Моно 16 кГц (float −1…1) → отпечаток. Берёт не больше [MAX_SECONDS]. */
    fun signature(samples: FloatArray, cancelled: () -> Boolean = { false }): Signature {
        val total = minOf(samples.size, (MAX_SECONDS * SR).toInt())
        return signatureScaled(DoubleArray(total) { samples[it].coerceIn(-1f, 1f) * 32767.0 }, cancelled)
    }

    /** Отсчёты уже в масштабе int16 (как на ПК, когда приходит int16). */
    fun signatureScaled(x: DoubleArray, cancelled: () -> Boolean = { false }): Signature {
        val total = minOf(x.size, (MAX_SECONDS * SR).toInt())
        val nChunks = total / 128
        val sig = Signature(nChunks * 128)
        if (nChunks == 0) return sig

        val window = Fft.hanning(2050).copyOfRange(1, 2049)
        val fft = Fft(2048)
        val re = DoubleArray(2048)
        val im = DoubleArray(2048)
        val ring = DoubleArray(2048)
        var ringPos = 0
        val fftOut = Array(256) { DoubleArray(1025) }
        val spread = Array(256) { DoubleArray(1025) }
        var written = 0
        val nbOff = intArrayOf(-10, -7, -3, 1, 2, 5, 8)
        val otherOff = intArrayOf(-53, -45, 165, 172, 179, 186, 193, 200, 214, 221, 228, 235, 242, 249)
        val s = DoubleArray(1025)

        for (c in 0 until nChunks) {
            if (c % 200 == 0 && cancelled()) throw InterruptedException()
            for (k in 0 until 128) ring[ringPos + k] = x[c * 128 + k]
            ringPos = (ringPos + 128) % 2048
            for (k in 0 until 2048) {
                re[k] = window[k] * ring[(ringPos + k) % 2048]
                im[k] = 0.0
            }
            fft.transform(re, im)
            val pos = written % 256
            val mag = fftOut[pos]
            for (k in 0..1024) mag[k] = max((re[k] * re[k] + im[k] * im[k]) / (1 shl 17), 1e-10)

            // растекание по частоте: максимум из трёх соседних полос
            for (k in 0..1024) s[k] = if (k < 1023) max(max(mag[k], mag[k + 1]), mag[k + 2]) else mag[k]
            // растекание по времени: в прошлые спектры (−1, −3, −6) цепочкой
            var mv = s
            for (back in intArrayOf(1, 3, 6)) {
                val row = spread[Math.floorMod(pos - back, 256)]
                for (k in 0..1024) if (mv[k] > row[k]) row[k] = mv[k]
                mv = row
            }
            s.copyInto(spread[pos])
            written++

            if (written < 46) continue
            // поиск пиков в спектре 46 шагов назад
            val f46 = fftOut[Math.floorMod(written - 46, 256)]
            val s49 = spread[Math.floorMod(written - 49, 256)]
            val fftPass = written - 46
            for (b in 10 until 1015) {
                val v = f46[b]
                if (v < 1.0 / 64 || v < s49[b - 1]) continue
                var nmax = Double.NEGATIVE_INFINITY
                for (o in nbOff) nmax = max(nmax, s49[b + o])
                if (v <= nmax) continue
                var omax = nmax
                for (o in otherOff) omax = max(omax, spread[Math.floorMod(written + o, 256)][b - 1])
                if (v <= omax) continue
                val m = ln(max(1.0 / 64, f46[b])) * 1477.3 + 6144
                val mb = ln(max(1.0 / 64, f46[b - 1])) * 1477.3 + 6144
                val ma = ln(max(1.0 / 64, f46[b + 1])) * 1477.3 + 6144
                val var1 = m * 2 - mb - ma
                if (var1 <= 0) continue
                val var2 = (ma - mb) * 32 / var1
                val corrected = b * 64 + var2
                val hz = corrected * (SR / 2.0 / 1024 / 64)
                for ((lo, hi, band) in BANDS) {
                    if (lo < hz && hz < hi) {
                        sig.peaks.getOrPut(band) { ArrayList() } += Peak(fftPass, m.toInt(), corrected.toInt())
                        break
                    }
                }
            }
        }
        return sig
    }

    // ------------------------------------------------------------------ запрос

    data class Match(
        val title: String,
        val artist: String,
        val album: String = "",
        val year: String = "",
        val label: String = "",
        val cover: String = "",
        val url: String = "",
        val isrc: String = "",
        /** С какой секунды песни начинался фрагмент. */
        val offset: Double = 0.0,
        val key: String = "",
    )

    fun parseResponse(data: JSONObject): Match? {
        val matches = data.optJSONArray("matches")
        val track = data.optJSONObject("track")
        if (matches == null || matches.length() == 0 || track == null || track.length() == 0) return null
        val meta = HashMap<String, String>()
        val sections = track.optJSONArray("sections")
        if (sections != null) for (i in 0 until sections.length()) {
            val sec = sections.optJSONObject(i) ?: continue
            if (sec.optString("type") != "SONG") continue
            val md = sec.optJSONArray("metadata") ?: continue
            for (j in 0 until md.length()) {
                val m = md.optJSONObject(j) ?: continue
                meta[m.optString("title").lowercase()] = m.optString("text")
            }
        }
        val images = track.optJSONObject("images")
        return Match(
            title = track.optString("title"),
            artist = track.optString("subtitle"),
            album = meta["album"].orEmpty(),
            year = meta["released"].orEmpty(),
            label = meta["label"].orEmpty(),
            cover = images?.optString("coverarthq")?.takeIf { it.isNotBlank() } ?: images?.optString("coverart").orEmpty(),
            url = track.optString("url").ifBlank { track.optJSONObject("share")?.optString("href").orEmpty() },
            isrc = track.optString("isrc"),
            offset = matches.optJSONObject(0)?.optDouble("offset", 0.0)?.takeIf { !it.isNaN() } ?: 0.0,
            key = track.optString("key"),
        )
    }

    /** Моно 16 кГц → песня или null (не узнали). Сетевые ошибки — [RecognizeException]. */
    fun recognize(
        http: OkHttpClient, samples: FloatArray, lang: String = "en-US", country: String = "US",
        tz: String = java.util.TimeZone.getDefault().id, cancelled: () -> Boolean = { false },
    ): Match? {
        val sig = signature(samples, cancelled)
        if (sig.peakCount() < 20) return null
        val url = ENDPOINT.format(
            lang, country, listOf("android", "iphone").random(),
            UUID.randomUUID().toString().uppercase(), UUID.randomUUID().toString().uppercase(),
        )
        val body = JSONObject()
            .put("timezone", tz)
            .put("signature", JSONObject().put("uri", sig.uri()).put("samplems", (sig.seconds * 1000).toLong()))
            .put("timestamp", System.currentTimeMillis())
            .put("context", JSONObject())
            .put("geolocation", JSONObject())
        val req = Request.Builder().url(url)
            .header("X-Shazam-Platform", "IPHONE").header("X-Shazam-AppVersion", "14.1.0")
            .header("Accept", "*/*").header("Accept-Language", lang.substringBefore('-'))
            .header("User-Agent", USER_AGENTS.random())
            .post(body.toString().toRequestBody("application/json".toMediaType()))
            .build()
        val resp = try {
            http.newCall(req).execute()
        } catch (e: java.io.IOException) {
            throw RecognizeException(e.message ?: e.javaClass.simpleName, RecognizeException.Kind.NETWORK)
        }
        resp.use { r ->
            if (r.code == 429) throw RecognizeException("429", RecognizeException.Kind.BUSY)
            if (r.code >= 400) throw RecognizeException(r.code.toString(), RecognizeException.Kind.HTTP)
            val text = r.body.string()
            val json = runCatching { JSONObject(text) }.getOrElse { throw RecognizeException("json", RecognizeException.Kind.BAD_RESPONSE) }
            return parseResponse(json)
        }
    }
}
