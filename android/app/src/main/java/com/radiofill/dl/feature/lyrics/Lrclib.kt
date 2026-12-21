package com.radiofill.dl.feature.lyrics

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import kotlin.random.Random

class LrclibException(message: String) : IOException(message)

/**
 * Клиент LRCLIB (https://lrclib.net) — открытая база синхронизированных текстов.
 * Правила (lrclib.net/docs): User-Agent с названием и версией; ~45 запросов/мин, на 429 — ждать Retry-After;
 * 404 — текста нет; /api/get — точное совпадение (длительность ±2 с), /api/search — до 20 вариантов.
 */
class Lrclib(private val http: OkHttpClient, private val userAgent: String) {
    private val lock = Mutex()
    @Volatile private var last = 0L
    @Volatile private var blockedUntil = 0L

    /** Запись LRCLIB (нужные поля). */
    data class Record(
        val id: Long,
        val trackName: String,
        val artistName: String,
        val albumName: String,
        val duration: Double,
        val instrumental: Boolean,
        val plainLyrics: String,
        val syncedLyrics: String,
        val hasWordSync: Boolean,
        val lyricsfile: String,
    ) {
        companion object {
            fun of(o: JSONObject) = Record(
                o.optLong("id"), o.optString("trackName").ifEmpty { o.optString("name") }, o.optString("artistName"),
                o.optString("albumName"), o.optDouble("duration", 0.0).takeIf { !it.isNaN() } ?: 0.0, o.optBoolean("instrumental"),
                o.strOrEmpty("plainLyrics"), o.strOrEmpty("syncedLyrics"), o.optBoolean("hasWordSync"), o.strOrEmpty("lyricsfile"),
            )

            private fun JSONObject.strOrEmpty(k: String) = if (isNull(k)) "" else optString(k)
        }
    }

    private suspend fun request(url: HttpUrl, retries: Int = 2): Any? = withContext(Dispatchers.IO) {
        var attempt = 0
        while (true) {
            lock.withLock {
                val now = System.currentTimeMillis()
                val wait = maxOf(blockedUntil - now, last + MIN_INTERVAL_MS - now)
                if (wait > 30_000) throw LrclibException("LRCLIB: rate limit")
                if (wait > 0) delay(wait)
                last = System.currentTimeMillis()
            }
            val req = Request.Builder().url(url).header("User-Agent", userAgent).header("Accept", "application/json").build()
            val resp = try {
                http.newCall(req).execute()
            } catch (e: IOException) {
                if (attempt < retries) { attempt++; delay(800L * attempt); continue }
                throw LrclibException("LRCLIB: ${e.javaClass.simpleName}")
            }
            resp.use { r ->
                if (r.code == 404) return@withContext null
                if (r.code == 429 || r.code == 503) {
                    val ra = r.header("Retry-After")?.toDoubleOrNull() ?: (2.0 * (attempt + 1))
                    val d = (minOf(ra, 60.0) * 1000).toLong() + Random.nextLong(100, 700)
                    blockedUntil = System.currentTimeMillis() + d
                    if (attempt < retries && d <= 15_000) { attempt++; return@use }
                    throw LrclibException("LRCLIB busy")
                }
                val body = r.body.string()
                if (r.code >= 400) throw LrclibException("LRCLIB ${r.code}: ${body.take(200)}")
                val type = r.header("Content-Type").orEmpty()
                if ("json" !in type) throw LrclibException("LRCLIB: not JSON ($type)")
                return@withContext try {
                    if (body.trimStart().startsWith("[")) JSONArray(body) else JSONObject(body)
                } catch (e: Exception) {
                    throw LrclibException("LRCLIB: bad JSON")
                }
            }
        }
        @Suppress("UNREACHABLE_CODE") null
    }

    suspend fun get(track: String, artist: String, album: String = "", duration: Double = 0.0): Record? {
        val u = "$BASE/api/get".toHttpUrl().newBuilder().addQueryParameter("track_name", track).addQueryParameter("artist_name", artist)
        if (album.isNotBlank()) u.addQueryParameter("album_name", album)
        if (duration in 1.0..3600.0) u.addQueryParameter("duration", Math.round(duration).toString())
        return (request(u.build()) as? JSONObject)?.let { Record.of(it) }
    }

    suspend fun getById(id: Long): Record? = (request("$BASE/api/get/$id".toHttpUrl()) as? JSONObject)?.let { Record.of(it) }

    suspend fun search(track: String = "", artist: String = "", q: String = ""): List<Record> {
        val u = "$BASE/api/search".toHttpUrl().newBuilder()
        if (q.isNotBlank()) u.addQueryParameter("q", q)
        else {
            if (track.isBlank()) return emptyList()
            u.addQueryParameter("track_name", track)
            if (artist.isNotBlank()) u.addQueryParameter("artist_name", artist)
        }
        val arr = request(u.build()) as? JSONArray ?: return emptyList()
        return (0 until arr.length()).mapNotNull { arr.optJSONObject(it)?.let { o -> Record.of(o) } }
    }

    companion object {
        const val BASE = "https://lrclib.net"
        private const val MIN_INTERVAL_MS = 350L

        private val PAREN = Regex("""\s*[(\[][^)\]]*[)\]]""")
        private val FEAT = Regex("""\s+(feat\.?|ft\.?|featuring|при уч\.?)\s+.*$""", RegexOption.IGNORE_CASE)
        private val REMASTER = Regex("""\s+-\s+(remaster(ed)?|live|radio edit|mono|stereo)(\s.*)?$""", RegexOption.IGNORE_CASE)

        fun norm(s: String): String {
            var x = s.lowercase().replace('ё', 'е')
            x = PAREN.replace(x, "")
            x = FEAT.replace(x, "")
            x = x.replace(Regex("""[^\p{L}\p{N}_]+"""), " ")
            return x.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }.joinToString(" ")
        }

        /** «Song (Official Video) [4K]» → «Song»; «- Remastered 2011» убирается. */
        fun cleanTrack(title: String): String {
            var t = PAREN.replace(title, "")
            t = REMASTER.replace(t, "")
            t = FEAT.replace(t, "")
            return t.trim(' ', '-', '–', '—').ifEmpty { title.trim() }
        }

        private fun sim(a: String, b: String): Double {
            if (a.isEmpty() || b.isEmpty()) return 0.0
            if (a == b) return 1.0
            if (a in b || b in a) return 0.8
            val sa = a.split(' ').toSet()
            val sb = b.split(' ').toSet()
            return (sa intersect sb).size.toDouble() / maxOf(1, (sa union sb).size)
        }

        /** Оценка кандидата: название, исполнитель, длительность, наличие синхронизации. */
        fun score(r: Record, track: String, artist: String, duration: Double = 0.0): Double {
            var s = 3.0 * sim(norm(track), norm(r.trackName))
            if (artist.isNotBlank()) s += 2.0 * sim(norm(artist), norm(r.artistName))
            if (duration > 0 && r.duration > 0) {
                val diff = kotlin.math.abs(r.duration - duration)
                s += if (diff <= 2) 2.0 else if (diff <= 5) 1.2 else if (diff <= 12) 0.4 else -1.5
            }
            if (r.syncedLyrics.isNotBlank()) s += 1.0
            if (r.hasWordSync) s += 0.4
            if (r.syncedLyrics.isBlank() && r.plainLyrics.isBlank()) s -= 3.0
            return s - if (r.instrumental) 0.2 else 0.0
        }

        fun best(cands: List<Record>, track: String, artist: String, duration: Double = 0.0, minScore: Double = 3.5): Record? {
            val top = cands.maxByOrNull { score(it, track, artist, duration) } ?: return null
            return top.takeIf { score(it, track, artist, duration) >= minScore }
        }
    }
}
