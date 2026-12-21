package com.radiofill.dl.feature.recorder

import com.radiofill.dl.core.data.Station
import com.radiofill.dl.feature.radio.Metadata
import okhttp3.Call
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okio.BufferedSource
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.OutputStream

class StreamError(msg: String) : IOException(msg)

/** Плейлисты .pls / .m3u и HLS (.m3u8) — порт stream.py ПК. */
object RecPlaylists {
    private val PLAYLIST_TYPES = setOf(
        "audio/x-scpls", "audio/scpls", "audio/x-mpegurl", "audio/mpegurl", "application/x-mpegurl",
        "application/vnd.apple.mpegurl", "application/pls+xml", "video/x-mpegurl",
    )

    fun resolve(base: String, ref: String): String = base.toHttpUrlOrNull()?.resolve(ref)?.toString() ?: ref

    fun looksLikePlaylist(contentType: String?, url: String, head: ByteArray): Boolean {
        val ct = contentType.orEmpty().substringBefore(';').trim().lowercase()
        if (ct in PLAYLIST_TYPES) return true
        val text = String(head, 0, minOf(16, head.size), Charsets.ISO_8859_1).trimStart().lowercase()
        if (text.startsWith("#extm3u") || text.startsWith("[playlist]")) return true
        val path = (url.toHttpUrlOrNull()?.encodedPath ?: url).lowercase()
        return (path.endsWith(".pls") || path.endsWith(".m3u") || path.endsWith(".m3u8")) && text.take(1) in setOf("#", "[", "h")
    }

    /** Адреса из .pls / .m3u (не HLS). */
    fun parse(text: String, base: String): List<String> {
        val out = ArrayList<String>()
        for (line0 in text.lines()) {
            var line = line0.trim()
            if (line.isEmpty() || line.startsWith("#") || line.startsWith("[")) continue
            val m = Regex("""^File\d+\s*=\s*(.+)$""", RegexOption.IGNORE_CASE).find(line)
            if (m != null) line = m.groupValues[1].trim()
            else if ('=' in line && !line.lowercase().startsWith("http")) continue
            if (Regex("^https?://", RegexOption.IGNORE_CASE).containsMatchIn(line) || !Regex("""^\w+:""").containsMatchIn(line)) out += resolve(base, line)
        }
        return out
    }

    private fun attrs(s: String): Map<String, String> =
        Regex("""([A-Za-z0-9-]+)=("[^"]*"|[^,]*)""").findAll(s).associate { it.groupValues[1].uppercase() to it.groupValues[2].trim('"') }

    /** Для мастер-плейлиста — адрес варианта с лучшим качеством, иначе null. */
    fun master(text: String, base: String): String? {
        var best = -1L to ""
        val lines = text.lines()
        lines.forEachIndexed { i, line ->
            if (line.startsWith("#EXT-X-STREAM-INF")) {
                val bw = attrs(line.substringAfter(':'))["BANDWIDTH"]?.toLongOrNull() ?: 0L
                val nxt = lines.drop(i + 1).map { it.trim() }.firstOrNull { it.isNotEmpty() && !it.startsWith("#") }
                if (nxt != null && bw > best.first) best = bw to resolve(base, nxt)
            }
        }
        return best.second.ifEmpty { null }
    }

    data class Media(val segments: List<Triple<Long, String, Double>>, val target: Double, val init: String, val end: Boolean, val encrypted: Boolean)

    fun media(text: String, base: String): Media {
        var seq = 0L
        var target = 6.0
        val segs = ArrayList<Triple<Long, String, Double>>()
        var init = ""
        var dur = 0.0
        var encrypted = false
        for (line0 in text.lines()) {
            val line = line0.trim()
            when {
                line.startsWith("#EXT-X-MEDIA-SEQUENCE:") -> seq = line.substringAfter(':').trim().toLongOrNull() ?: 0
                line.startsWith("#EXT-X-TARGETDURATION:") -> target = line.substringAfter(':').trim().toDoubleOrNull() ?: 6.0
                line.startsWith("#EXTINF:") -> dur = line.substringAfter(':').substringBefore(',').trim().toDoubleOrNull() ?: target
                line.startsWith("#EXT-X-MAP:") -> init = resolve(base, attrs(line.substringAfter(':'))["URI"].orEmpty())
                line.startsWith("#EXT-X-KEY:") -> encrypted = encrypted || (attrs(line.substringAfter(':'))["METHOD"] ?: "NONE").uppercase() != "NONE"
                line.isNotEmpty() && !line.startsWith("#") -> { segs += Triple(seq, resolve(base, line), dur); seq++ }
            }
        }
        return Media(segs, target, init, "#EXT-X-ENDLIST" in text, encrypted)
    }

    /** Название из блока ICY-метаданных (StreamTitle='...';). null — в блоке нет названия. */
    fun icyTitle(block: ByteArray): String? {
        var n = block.size
        while (n > 0 && block[n - 1] == 0.toByte()) n--
        if (n == 0) return null
        val raw = block.copyOf(n)
        val text = decode(raw)
        val m = Regex("""StreamTitle='(.*?)';(?:\s*\w+=|\s*$)""", RegexOption.DOT_MATCHES_ALL).find(text)
            ?: Regex("""StreamTitle='(.*)'""", RegexOption.DOT_MATCHES_ALL).find(text)
        return m?.groupValues?.get(1)
    }

    private fun decode(raw: ByteArray): String {
        val dec = Charsets.UTF_8.newDecoder()
        return try { dec.decode(java.nio.ByteBuffer.wrap(raw)).toString() } catch (_: Exception) {
            String(raw, charset("windows-1251"))
        }
    }
}

/** Режимы записи (как на ПК). */
object RecMode {
    const val FULL = "full"
    const val SONGS = "songs"
    const val STARRED = "starred"
}

/** Параметры сеанса. */
data class RecOpts(
    val offsetSec: Double = 0.0,
    val maxSec: Long = 0,
    val maxBytes: Long = 0,
    /** Время окончания (мс, расписание / таймер записи); 0 — нет. */
    @Volatile var stopAtMs: Long = 0,
    val maxRetries: Int = 12,
    /** «Весь эфир»: ID3 в начало файла. */
    val header: (String) -> ByteArray = { ByteArray(0) },
)

/** События сеанса. */
sealed interface RecEvent {
    val sid: Int
    data class PartDone(override val sid: Int, val part: Part) : RecEvent
    data class FullDone(override val sid: Int, val part: Part, val timeline: List<TimelineEntry>) : RecEvent
    data class FallbackToFull(override val sid: Int, val reason: String) : RecEvent
    data class Ended(override val sid: Int, val reason: String) : RecEvent
}

/**
 * Сеанс записи одной станции: отдельное подключение (не мешает воспроизведению), свой поток.
 * Порт RecordSession из app/recorder/session.py ПК-версии.
 */
class RecordSession(
    val sid: Int,
    val station: Station,
    mode: String,
    val opts: RecOpts,
    private val tmpDir: File,
    private val http: OkHttpClient,
    private val onEvent: (RecEvent) -> Unit,
    private val clock: () -> Long = System::currentTimeMillis,
) : Thread("rec-$sid"), PartSink {

    @Volatile var mode: String = mode
        private set
    @Volatile var state = "connecting"      // connecting | recording | reconnecting | stopped
        private set
    @Volatile var reason = ""
        private set
    @Volatile var error = ""
        private set
    val started = clock()
    @Volatile var bytes = 0L
        private set
    @Volatile var fmt = ""
        private set
    @Volatile var bps = 0
        private set
    @Volatile var artist = ""
        private set
    @Volatile var title = ""
        private set
    @Volatile var splitter: Splitter? = null
        private set
    @Volatile var fullFile: File? = null
        private set
    @Volatile private var stopped = false
    @Volatile private var call: Call? = null
    private var n = 0
    private val lock = Object()

    init { isDaemon = true }

    val isStopped get() = stopped
    val elapsedSec get() = (clock() - started) / 1000.0

    fun stopRec(why: String = "user") {
        if (stopped) return
        if (reason.isEmpty()) reason = why
        stopped = true
        call?.cancel()
        interrupt()
    }

    // ---- приёмник частей ----
    override fun openPart(meta: Meta?, startComplete: Boolean, streamPos: Long): Part {
        n++
        val ext = Frames.EXT[fmt] ?: "bin"
        val file = if (mode == RecMode.FULL) fullFile!! else File(tmpDir, "rec${sid}_${started}_%04d.$ext".format(n))
        val part = Part(n, file, fmt, bps, streamPos, started + streamPos * 1000 / maxOf(1, bps), startComplete, meta)
        file.parentFile?.mkdirs()
        val out: OutputStream = if (mode == RecMode.FULL && n > 1) FileOutputStream(file, true) else FileOutputStream(file).also {
            if (mode == RecMode.FULL) it.write(opts.header(fmt))
        }
        part.out = out.buffered(64 * 1024)
        return part
    }

    override fun closePart(part: Part) {
        runCatching { part.out?.close() }
        part.out = null
        if (mode != RecMode.FULL) onEvent(RecEvent.PartDone(sid, part))
    }

    // ---- поток ----
    override fun run() {
        var fails = 0
        while (!stopped) {
            val t0 = clock()
            try {
                once()
            } catch (e: StreamError) {
                error = e.message.orEmpty()
            } catch (e: IOException) {
                if (stopped) break
                error = e.message ?: e.javaClass.simpleName
            } catch (_: InterruptedException) {
                if (stopped) break
            } catch (e: Exception) {
                if (stopped) break
                error = e.message ?: e.javaClass.simpleName
            } finally {
                call = null
            }
            if (stopped) break
            fails = if (clock() - t0 > 60_000) 0 else fails + 1
            if (fails > opts.maxRetries) { reason = "error"; break }
            state = "reconnecting"
            splitter?.gap()
            try { sleep(minOf(30, 2 * fails) * 1000L) } catch (_: InterruptedException) { if (stopped) break }
        }
        finish()
    }

    private fun finish() {
        var part: Part? = null
        runCatching { part = splitter?.finish() }
        val p = part
        if (mode == RecMode.FULL && p != null) onEvent(RecEvent.FullDone(sid, p, splitter?.timeline?.toList().orEmpty()))
        state = "stopped"
        onEvent(RecEvent.Ended(sid, reason.ifEmpty { if (error.isNotEmpty()) "error" else "user" }))
    }

    private fun limitsHit(): String {
        val now = clock()
        if (opts.stopAtMs > 0 && now >= opts.stopAtMs) return "schedule"
        if (opts.maxSec > 0 && elapsedSec >= opts.maxSec) return "time"
        if (opts.maxBytes > 0 && bytes >= opts.maxBytes) return "size"
        return ""
    }

    private fun checkLimits(): Boolean {
        val why = limitsHit()
        if (why.isNotEmpty()) { stopRec(why); return true }
        return stopped
    }

    private fun ensureSplitter(f: String, rate: Int, canSplit: Boolean) {
        if (splitter != null) return
        fmt = f; bps = rate
        if (mode != RecMode.FULL && !canSplit) {
            onEvent(RecEvent.FallbackToFull(sid, if (f == "mp3" || f == "aac") "no_titles" else "format:$f"))
            mode = RecMode.FULL
        }
        if (mode == RecMode.FULL && fullFile == null) fullFile = File(tmpDir, "full${sid}_$started.${Frames.EXT[f] ?: "bin"}")
        splitter = Splitter(f, rate, opts.offsetSec, mode != RecMode.FULL, this)
    }

    private fun get(url: String, icy: Boolean): okhttp3.Response {
        val req = Request.Builder().url(url).apply { if (icy) header("Icy-MetaData", "1") }.build()
        val c = http.newCall(req)
        call = c
        if (stopped) throw StreamError("stopped")
        val resp = c.execute()
        if (!resp.isSuccessful) { resp.close(); throw StreamError("HTTP ${resp.code}") }
        return resp
    }

    private fun once() {
        var url = station.url
        repeat(4) {
            get(url, icy = true).use { resp ->
                val src = resp.body.source()
                src.request(4096)
                val head = src.peek().let { pk -> val b = ByteArray(minOf(4096L, src.buffer.size).toInt()); pk.readFully(b); b }
                val ct = resp.header("Content-Type")
                val finalUrl = resp.request.url.toString()
                if (RecPlaylists.looksLikePlaylist(ct, finalUrl, head)) {
                    val text = readText(src, 512 * 1024)
                    if ("#EXT-X-" in text) { readHls(finalUrl, text); return }
                    url = RecPlaylists.parse(text, finalUrl).firstOrNull() ?: throw StreamError("empty playlist")
                    return@use
                }
                readIcy(resp, src, head, ct)
                return
            }
        }
        throw StreamError("playlist loop")
    }

    private fun readText(src: BufferedSource, limit: Long): String {
        src.request(limit)
        return src.buffer.readString(minOf(limit, src.buffer.size), Charsets.UTF_8)
    }

    private fun readUpTo(src: BufferedSource, b: ByteArray, len: Int): Int {
        var got = 0
        while (got < len) {
            val r = src.read(b, got, len - got)
            if (r < 0) break
            got += r
        }
        return got
    }

    private fun readIcy(resp: okhttp3.Response, src: BufferedSource, head: ByteArray, ct: String?) {
        val metaint = resp.header("icy-metaint")?.substringBefore(',')?.trim()?.toIntOrNull() ?: 0
        val f = fmt.ifEmpty { Frames.sniffFormat(ct, head) }
        if (splitter == null) {
            val want = if (metaint > 0) minOf(65536, metaint) else 65536
            src.request(want.toLong())
            val sample = src.peek().let { pk -> val b = ByteArray(minOf(want.toLong(), src.buffer.size).toInt()); pk.readFully(b); b }
            var rate = Frames.estimateBps(sample, f)
            if (rate == 0) {
                val br = resp.header("icy-br")?.substringBefore(',')?.trim()?.toIntOrNull() ?: 0
                rate = if (br > 0) br * 125 else 16000
            }
            ensureSplitter(f, rate, canSplit = metaint > 0 && (f == "mp3" || f == "aac"))
        }
        state = "recording"
        error = ""
        val sp = splitter!!
        var left = metaint
        var lastRaw: String? = null
        val chunk = ByteArray(16384)
        val meta = ByteArray(255 * 16)
        while (!checkLimits()) {
            val want = if (metaint > 0) minOf(chunk.size, left) else chunk.size
            val got = src.read(chunk, 0, want)
            if (got < 0) return
            synchronized(lock) { sp.feed(chunk, got) }
            bytes += got
            if (metaint > 0) {
                left -= got
                if (left == 0) {
                    val ln = src.read().toInt() and 0xFF
                    val blen = ln * 16
                    if (blen > 0 && readUpTo(src, meta, blen) < blen) return
                    left = metaint
                    val raw = if (blen > 0) RecPlaylists.icyTitle(meta.copyOf(blen)) else null
                    if (raw != null && raw != lastRaw) { lastRaw = raw; onTitle(raw) }
                }
            }
        }
    }

    private fun BufferedSource.read(): Byte = readByte()

    private fun onTitle(raw: String) {
        val song = Metadata.parseTitle(raw, station.name)
        artist = song?.first.orEmpty()
        title = song?.second.orEmpty()
        synchronized(lock) { splitter?.title(song?.let { Meta(it.first, it.second, raw) }) }
    }

    private fun fetch(url: String): ByteArray = get(url, icy = false).use { it.body.bytes() }

    private fun readHls(url0: String, text0: String) {
        var url = url0
        var text = text0
        RecPlaylists.master(text, url)?.let { url = it; text = String(fetch(url)) }
        var info = RecPlaylists.media(text, url)
        if (info.encrypted) throw StreamError("encrypted")
        val demux = TsDemuxer()
        var hlsFmt = ""
        fun convert(data: ByteArray): ByteArray {
            if (data.isNotEmpty() && data[0] == 0x47.toByte()) {
                val out = demux.feed(data)
                if (hlsFmt.isEmpty()) hlsFmt = demux.fmt.ifEmpty { "aac" }
                return out
            }
            if (data.size >= 8) {
                val box = String(data, 4, 4, Charsets.ISO_8859_1)
                if (box in setOf("ftyp", "styp", "moof", "sidx")) { if (hlsFmt.isEmpty()) hlsFmt = "m4a"; return data }
            }
            val skip = Frames.skipId3(data)
            val d = if (skip in 1..data.size) data.copyOfRange(skip, data.size) else data
            if (hlsFmt.isEmpty()) hlsFmt = if (d.size > 1 && d[0] == 0xFF.toByte() && (d[1].toInt() and 0xF6) == 0xF0) "aac" else "mp3"
            return d
        }
        var seen = info.segments.getOrNull(maxOf(0, info.segments.size - 3))?.first?.minus(1) ?: -1L   // с «живого края»
        var initDone = false
        while (!checkLimits()) {
            if (info.init.isNotEmpty() && !initDone) { feedHls(convert(fetch(info.init)), hlsFmt); initDone = true }
            val fresh = info.segments.filter { it.first > seen }
            for ((num, segUrl, _) in fresh) {
                if (checkLimits()) return
                val data = convert(fetch(segUrl))
                feedHls(data, hlsFmt)
                seen = num
            }
            if (info.end) return
            val wait = maxOf(1.0, if (fresh.isNotEmpty()) info.target / 2 else info.target / 3)
            val until = clock() + (wait * 1000).toLong()
            while (clock() < until) { if (checkLimits()) return; sleep(200) }
            info = RecPlaylists.media(String(fetch(url)), url)
        }
    }

    private fun feedHls(data: ByteArray, f: String) {
        if (data.isEmpty()) return
        if (splitter == null) ensureSplitter(f.ifEmpty { "aac" }, Frames.estimateBps(data, f).takeIf { it > 0 } ?: 16000, canSplit = false)
        state = "recording"
        error = ""
        synchronized(lock) { splitter!!.feed(data) }
        bytes += data.size
    }

    fun timelineSnapshot(): List<TimelineEntry> = synchronized(lock) { splitter?.timeline?.toList().orEmpty() }

    /** Позиция «Весь эфир» в секундах (для строки в списке, пока запись идёт). */
    fun positionSec(): Double = splitter?.let { it.pos.toDouble() / it.bps } ?: 0.0
}
