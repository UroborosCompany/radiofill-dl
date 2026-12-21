package com.radiofill.dl.feature.recorder

import java.io.ByteArrayOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * ID3v2.3 — теги записей (артист, название, станция, дата, обложка) без сторонних библиотек (порт tags.py ПК).
 * ID3v2 в начале файла читают проигрыватели и для MP3, и для «сырого» AAC (ADTS).
 */
object Id3 {
    val TAGGABLE = setOf("mp3", "aac")

    private fun syncsafe(n: Int) = byteArrayOf(((n shr 21) and 0x7F).toByte(), ((n shr 14) and 0x7F).toByte(), ((n shr 7) and 0x7F).toByte(), (n and 0x7F).toByte())
    private fun be32(n: Int) = byteArrayOf((n ushr 24).toByte(), (n ushr 16).toByte(), (n ushr 8).toByte(), n.toByte())
    private val BOM = byteArrayOf(0xFF.toByte(), 0xFE.toByte())
    private fun u16(s: String) = s.toByteArray(Charsets.UTF_16LE)
    private val Z2 = byteArrayOf(0, 0)

    private fun frame(id: String, body: ByteArray): ByteArray =
        id.toByteArray(Charsets.US_ASCII) + be32(body.size) + byteArrayOf(0, 0) + body

    private fun text(id: String, v: String) = frame(id, byteArrayOf(1) + BOM + u16(v) + Z2)
    private fun comment(v: String) = frame("COMM", byteArrayOf(1) + "rus".toByteArray() + BOM + Z2 + BOM + u16(v) + Z2)
    private fun txxx(desc: String, v: String) = frame("TXXX", byteArrayOf(1) + BOM + u16(desc) + Z2 + BOM + u16(v) + Z2)
    private fun picture(data: ByteArray): ByteArray {
        val png = data.size > 8 && data[0] == 0x89.toByte() && data[1] == 'P'.code.toByte()
        val mime = (if (png) "image/png" else "image/jpeg").toByteArray()
        return frame("APIC", byteArrayOf(0) + mime + byteArrayOf(0, 3, 0) + data)    // 3 = обложка (front cover)
    }

    /** tags: artist, title, album, year, date (ДДММ), genre, comment, station, url. */
    fun build(tags: Map<String, String>, cover: ByteArray? = null, padding: Int = 512): ByteArray {
        val out = ByteArrayOutputStream()
        for ((key, id) in listOf("title" to "TIT2", "artist" to "TPE1", "album" to "TALB", "year" to "TYER", "date" to "TDAT", "genre" to "TCON", "track" to "TRCK")) {
            val v = tags[key]?.trim().orEmpty()
            if (v.isNotEmpty()) out.write(text(id, v))
        }
        tags["station"]?.takeIf { it.isNotBlank() }?.let { out.write(text("TRSN", it)) }
        tags["comment"]?.takeIf { it.isNotBlank() }?.let { out.write(comment(it)) }
        tags["url"]?.takeIf { it.isNotBlank() }?.let { out.write(txxx("Stream URL", it)) }
        if (cover != null && cover.isNotEmpty()) out.write(picture(cover))
        out.write(ByteArray(padding))
        val body = out.toByteArray()
        return "ID3".toByteArray() + byteArrayOf(3, 0, 0) + syncsafe(body.size) + body
    }

    /** Текстовые кадры ID3v2.3 (для тестов). */
    fun readText(data: ByteArray): Map<String, String> {
        val out = HashMap<String, String>()
        if (data.size < 10 || data[0] != 'I'.code.toByte() || data[1] != 'D'.code.toByte() || data[2] != '3'.code.toByte()) return out
        fun u(i: Int) = data[i].toInt() and 0xFF
        val size = (u(6) shl 21) or (u(7) shl 14) or (u(8) shl 7) or u(9)
        var i = 10
        val end = minOf(data.size, 10 + size)
        while (i + 10 <= end) {
            if (data[i] == 0.toByte()) break
            val id = String(data, i, 4, Charsets.US_ASCII)
            val len = (u(i + 4) shl 24) or (u(i + 5) shl 16) or (u(i + 6) shl 8) or u(i + 7)
            val body = data.copyOfRange(i + 10, minOf(end, i + 10 + len))
            if (id.startsWith("T") && id != "TXXX" && body.isNotEmpty()) {
                out[id] = if (body[0] == 1.toByte()) String(body, 1, body.size - 1, Charsets.UTF_16).trimEnd('\u0000') else String(body, 1, body.size - 1, Charsets.ISO_8859_1).trimEnd('\u0000')
            } else if (id == "APIC") {
                out["APIC"] = len.toString()
            }
            i += 10 + len
        }
        return out
    }

    fun songTags(artist: String, title: String, station: String, whenMs: Long, url: String, incomplete: Boolean, commentFmt: String, incompleteSuffix: String): Map<String, String> {
        val d = Date(whenMs)
        var c = commentFmt.format(station, SimpleDateFormat("dd.MM.yyyy HH:mm", Locale.US).format(d))
        if (incomplete) c += incompleteSuffix
        return mapOf(
            "artist" to artist, "title" to title, "album" to station, "station" to station,
            "year" to SimpleDateFormat("yyyy", Locale.US).format(d), "date" to SimpleDateFormat("ddMM", Locale.US).format(d),
            "comment" to c, "url" to url, "genre" to "Radio",
        )
    }

    fun fullTags(station: String, whenMs: Long, url: String, album: String, comment: String): Map<String, String> {
        val d = Date(whenMs)
        return mapOf(
            "artist" to station, "title" to "$station — " + SimpleDateFormat("dd.MM.yyyy HH:mm", Locale.US).format(d),
            "album" to album, "station" to station, "year" to SimpleDateFormat("yyyy", Locale.US).format(d),
            "date" to SimpleDateFormat("ddMM", Locale.US).format(d), "url" to url, "comment" to comment, "genre" to "Radio",
        )
    }
}

/** Имена файлов и папок записей (порт files.py ПК). */
object RecNames {
    const val DEFAULT_SONG_TEMPLATE = "{artist} - {title}"
    const val DEFAULT_FULL_TEMPLATE = "{station} {date} {time}"
    private val RESERVED = setOf("CON", "PRN", "AUX", "NUL") + (1..9).map { "COM$it" } + (1..9).map { "LPT$it" }

    /** Имя файла, допустимое и в Android, и в Windows (записи копируют на компьютер). */
    fun sanitize(name: String?, untitled: String, maxLen: Int = 120): String {
        var s = name.orEmpty().replace(Regex("""[<>:"/\\|?*\x00-\x1f]"""), " ")
        s = s.replace(Regex("\\s+"), " ").trim().trimEnd('.', ' ')
        if (s.isEmpty()) s = untitled
        if (s.substringBefore('.').uppercase() in RESERVED) s = "_$s"
        if (s.length > maxLen) s = s.take(maxLen).trimEnd('.', ' ')
        return s
    }

    fun render(template: String, values: Map<String, String>): String {
        var out = Regex("""\{(\w+)\}""").replace(template) { m -> values[m.groupValues[1]] ?: m.value }
        out = out.trim().replace(Regex("""^\s*-\s*"""), "").replace(Regex("""\s*-\s*$"""), "")
        return out
    }

    fun values(station: String, whenMs: Long, artist: String = "", title: String = "", unknownArtist: String = "", untitled: String = ""): Map<String, String> {
        val d = Date(whenMs)
        return mapOf(
            "artist" to artist.ifBlank { unknownArtist }, "title" to title.ifBlank { untitled }, "station" to station,
            "date" to SimpleDateFormat("yyyy-MM-dd", Locale.US).format(d), "time" to SimpleDateFormat("HH-mm", Locale.US).format(d),
            "year" to SimpleDateFormat("yyyy", Locale.US).format(d),
        )
    }

    fun day(whenMs: Long): String = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date(whenMs))
}
