package com.radiofill.dl.feature.recorder

/**
 * Аудиокадры MP3 / AAC (ADTS) и разбор MPEG-TS — чтобы резать поток по границе кадра и считать битрейт
 * (порт app/recorder/frames.py ПК-версии).
 */
object Frames {
    /** (длина кадра, частота, сэмплов в кадре). */
    data class Frame(val length: Int, val rate: Int, val samples: Int)

    private val MP3_BITRATES = mapOf(
        (true to 1) to intArrayOf(0, 32, 64, 96, 128, 160, 192, 224, 256, 288, 320, 352, 384, 416, 448),
        (true to 2) to intArrayOf(0, 32, 48, 56, 64, 80, 96, 112, 128, 160, 192, 224, 256, 320, 384),
        (true to 3) to intArrayOf(0, 32, 40, 48, 56, 64, 80, 96, 112, 128, 160, 192, 224, 256, 320),
        (false to 1) to intArrayOf(0, 32, 48, 56, 64, 80, 96, 112, 128, 144, 160, 176, 192, 224, 256),
        (false to 2) to intArrayOf(0, 8, 16, 24, 32, 40, 48, 56, 64, 80, 96, 112, 128, 144, 160),
        (false to 3) to intArrayOf(0, 8, 16, 24, 32, 40, 48, 56, 64, 80, 96, 112, 128, 144, 160),
    )
    private val MP3_RATES = mapOf(3 to intArrayOf(44100, 48000, 32000), 2 to intArrayOf(22050, 24000, 16000), 0 to intArrayOf(11025, 12000, 8000))
    private val AAC_RATES = intArrayOf(96000, 88200, 64000, 48000, 44100, 32000, 24000, 22050, 16000, 12000, 11025, 8000, 7350)

    private fun u(b: ByteArray, i: Int) = b[i].toInt() and 0xFF

    fun mp3Frame(b: ByteArray, i: Int, end: Int = b.size): Frame? {
        if (i < 0 || i + 4 > end || u(b, i) != 0xFF || (u(b, i + 1) and 0xE0) != 0xE0) return null
        val ver = (u(b, i + 1) shr 3) and 3          // 3 = MPEG1, 2 = MPEG2, 0 = MPEG2.5
        val layerBits = (u(b, i + 1) shr 1) and 3   // 3 = Layer I, 2 = II, 1 = III
        if (ver == 1 || layerBits == 0) return null
        val layer = 4 - layerBits
        val brIdx = (u(b, i + 2) shr 4) and 0xF
        val srIdx = (u(b, i + 2) shr 2) and 3
        if (brIdx == 0 || brIdx == 15 || srIdx == 3) return null
        val pad = (u(b, i + 2) shr 1) and 1
        val v1 = ver == 3
        val kbps = MP3_BITRATES.getValue(v1 to layer)[brIdx]
        val sr = MP3_RATES.getValue(ver)[srIdx]
        if (layer == 1) return Frame((12 * kbps * 1000 / sr + pad) * 4, sr, 384)
        val spf = if (layer == 2 || v1) 1152 else 576
        return Frame(spf / 8 * kbps * 1000 / sr + pad, sr, spf)
    }

    fun adtsFrame(b: ByteArray, i: Int, end: Int = b.size): Frame? {
        if (i < 0 || i + 7 > end || u(b, i) != 0xFF || (u(b, i + 1) and 0xF6) != 0xF0) return null
        val srIdx = (u(b, i + 2) shr 2) and 0xF
        if (srIdx >= AAC_RATES.size) return null
        val length = ((u(b, i + 3) and 3) shl 11) or (u(b, i + 4) shl 3) or (u(b, i + 5) shr 5)
        if (length < 7) return null
        val blocks = (u(b, i + 6) and 3) + 1
        return Frame(length, AAC_RATES[srIdx], 1024 * blocks)
    }

    fun frameAt(b: ByteArray, i: Int, fmt: String, end: Int = b.size): Frame? = when (fmt) {
        "mp3" -> mp3Frame(b, i, end)
        "aac" -> adtsFrame(b, i, end)
        else -> null
    }

    /** Начало ближайшего настоящего кадра от [start] (проверяется и следующий кадр); −1 — не найдено. */
    fun findSync(b: ByteArray, start: Int, fmt: String, limit: Int = 8192, size: Int = b.size): Int {
        if (fmt != "mp3" && fmt != "aac") return start
        val end = minOf(size, start + limit)
        var i = maxOf(0, start)
        while (i < end) {
            if (u(b, i) == 0xFF) {
                val f = frameAt(b, i, fmt, size)
                if (f != null) {
                    val nxt = i + f.length
                    if (nxt + 4 > size || frameAt(b, nxt, fmt, size) != null) return i
                }
            }
            i++
        }
        return -1
    }

    /** Байт в секунду по первым кадрам (0 — не удалось). */
    fun estimateBps(b: ByteArray, fmt: String, size: Int = b.size): Int {
        if (fmt != "mp3" && fmt != "aac") return 0
        var i = findSync(b, 0, fmt, limit = size, size = size)
        if (i < 0) return 0
        var totalBytes = 0L
        var totalSamples = 0L
        var sr = 0
        var frames = 0
        while (frames < 400) {
            val f = frameAt(b, i, fmt, size) ?: break
            if (i + f.length > size) break
            totalBytes += f.length
            totalSamples += f.samples
            sr = f.rate
            frames++
            i += f.length
        }
        if (frames < 5 || totalSamples == 0L) return 0
        return (totalBytes * sr / totalSamples).toInt()
    }

    /** Длина ID3v2-заголовков в начале данных (их может быть несколько подряд). */
    fun skipId3(b: ByteArray, size: Int = b.size): Int {
        var i = 0
        while (size >= i + 10 && b[i] == 'I'.code.toByte() && b[i + 1] == 'D'.code.toByte() && b[i + 2] == '3'.code.toByte()) {
            val sz = (u(b, i + 6) shl 21) or (u(b, i + 7) shl 14) or (u(b, i + 8) shl 7) or u(b, i + 9)
            i += 10 + sz + (if (u(b, i + 5) and 0x10 != 0) 10 else 0)
        }
        return i
    }

    /** mp3 / aac / ogg / flac / m4a / ts — по Content-Type и первым байтам. */
    fun sniffFormat(contentType: String?, head: ByteArray): String {
        val ct = contentType.orEmpty().lowercase()
        fun at(i: Int, s: String) = head.size >= i + s.length && s.indices.all { head[i + it] == s[it].code.toByte() }
        if (at(0, "OggS")) return "ogg"
        if (at(0, "fLaC")) return "flac"
        if (at(4, "ftyp") || at(4, "styp") || at(4, "moof")) return "m4a"
        if (head.isNotEmpty() && u(head, 0) == 0x47 && (head.size < 189 || u(head, 188) == 0x47)) return "ts"
        if ("aac" in ct || "mp4a" in ct) return "aac"
        if ("ogg" in ct || "opus" in ct || "vorbis" in ct) return "ogg"
        if ("flac" in ct) return "flac"
        if ("mpeg" in ct || "mp3" in ct) return "mp3"
        val skip = skipId3(head)
        val data = head.copyOfRange(minOf(skip, head.size), head.size)
        val mp3 = findSync(data, 0, "mp3", limit = 4096) >= 0
        val aac = findSync(data, 0, "aac", limit = 4096) >= 0
        return if (aac && !mp3) "aac" else "mp3"
    }

    val EXT = mapOf("mp3" to "mp3", "aac" to "aac", "ogg" to "ogg", "flac" to "flac", "m4a" to "m4a", "ts" to "ts")

    fun mime(fmt: String): String = when (fmt) {
        "mp3" -> "audio/mpeg"
        "aac" -> "audio/aac"
        "ogg" -> "audio/ogg"
        "opus" -> "audio/ogg"
        "flac" -> "audio/flac"
        "m4a" -> "audio/mp4"
        "ts" -> "video/mp2t"
        else -> "application/octet-stream"
    }
}

/** Достаёт аудио (ADTS AAC или MP3) из сегментов MPEG-TS (HLS). Состояние сохраняется между сегментами. */
class TsDemuxer {
    private var pmtPid = -1
    private var audioPid = -1
    var fmt = ""
        private set

    private fun u(b: ByteArray, i: Int) = b[i].toInt() and 0xFF

    fun feed(data: ByteArray): ByteArray {
        val out = java.io.ByteArrayOutputStream(data.size)
        val n = data.size - data.size % 188
        var off = 0
        while (off < n) {
            if (u(data, off) != 0x47) { off += 188; continue }
            val pusi = u(data, off + 1) and 0x40 != 0
            val pid = ((u(data, off + 1) and 0x1F) shl 8) or u(data, off + 2)
            val afc = (u(data, off + 3) shr 4) and 3
            var p = 4
            if (afc == 2 || afc == 3) p += 1 + u(data, off + 4)
            if (afc == 2 || p >= 188) { off += 188; continue }
            val payload = data.copyOfRange(off + p, off + 188)
            when {
                pid == 0 && pusi -> parsePat(payload)
                pid == pmtPid && pusi -> parsePmt(payload)
                pid == audioPid -> {
                    var pl = payload
                    if (pusi && pl.size >= 9 && pl[0] == 0.toByte() && pl[1] == 0.toByte() && pl[2] == 1.toByte()) {
                        val skip = 9 + u(pl, 8)
                        pl = if (skip < pl.size) pl.copyOfRange(skip, pl.size) else ByteArray(0)
                    }
                    out.write(pl)
                }
            }
            off += 188
        }
        return out.toByteArray()
    }

    private fun parsePat(b0: ByteArray) {
        if (b0.isEmpty()) return
        val start = 1 + u(b0, 0)
        if (start >= b0.size) return
        val b = b0.copyOfRange(start, b0.size)
        if (b.size < 8) return
        val length = ((u(b, 1) and 0x0F) shl 8) or u(b, 2)
        val end = minOf(b.size, 3 + length - 4)
        var i = 8
        while (i + 3 < end) {
            val prog = (u(b, i) shl 8) or u(b, i + 1)
            if (prog != 0) { pmtPid = ((u(b, i + 2) and 0x1F) shl 8) or u(b, i + 3); return }
            i += 4
        }
    }

    private fun parsePmt(b0: ByteArray) {
        if (b0.isEmpty()) return
        val start = 1 + u(b0, 0)
        if (start >= b0.size) return
        val b = b0.copyOfRange(start, b0.size)
        if (b.size < 12) return
        val length = ((u(b, 1) and 0x0F) shl 8) or u(b, 2)
        val infoLen = ((u(b, 10) and 0x0F) shl 8) or u(b, 11)
        var i = 12 + infoLen
        val end = minOf(3 + length - 4, b.size)
        while (i + 5 <= end) {
            val st = u(b, i)
            val pid = ((u(b, i + 1) and 0x1F) shl 8) or u(b, i + 2)
            val esLen = ((u(b, i + 3) and 0x0F) shl 8) or u(b, i + 4)
            val type = when (st) { 0x0F -> "aac"; 0x03, 0x04 -> "mp3"; else -> null }
            if (type != null && audioPid < 0) { audioPid = pid; fmt = type }
            i += 5 + esLen
        }
    }
}
