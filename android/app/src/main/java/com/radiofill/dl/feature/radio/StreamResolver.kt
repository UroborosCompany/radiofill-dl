package com.radiofill.dl.feature.radio

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException
import java.util.concurrent.TimeUnit

/** Результат проверки ссылки «своей станции». */
data class ResolvedStream(val url: String, val codec: String, val hls: Boolean, val name: String)

/**
 * Своя станция по ссылке: разворачивает плейлисты M3U / PLS / ASX в прямую ссылку на поток,
 * распознаёт HLS (#EXT-X-…), берёт название из icy-name.
 */
class StreamResolver(base: OkHttpClient) {
    private val http = base.newBuilder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(10, TimeUnit.SECONDS)
        .build()

    suspend fun resolve(input: String, depth: Int = 0): ResolvedStream = withContext(Dispatchers.IO) {
        val url = normalizeUrl(input) ?: throw IOException("bad url")
        val req = Request.Builder().url(url).header("Icy-MetaData", "0").build()
        http.newCall(req).execute().use { r ->
            if (!r.isSuccessful) throw IOException("HTTP ${r.code}")
            val type = (r.header("Content-Type") ?: "").lowercase()
            val icyName = r.header("icy-name").orEmpty().trim()
            val lower = url.lowercase().substringBefore('?')
            val looksPlaylist = type.contains("mpegurl") || type.contains("scpls") || type.contains("x-ms-asf") ||
                type.contains("text/") || lower.endsWith(".m3u") || lower.endsWith(".m3u8") ||
                lower.endsWith(".pls") || lower.endsWith(".asx") || lower.endsWith(".xspf")
            if (!looksPlaylist || type.startsWith("audio/mpeg") || type.startsWith("audio/aac") || type.startsWith("audio/ogg")) {
                return@withContext ResolvedStream(url, codecFromType(type), hls = false, name = icyName)
            }
            val text = r.body.source().let { src ->
                src.request(65536)
                src.buffer.clone().readUtf8(minOf(src.buffer.size, 65536))
            }
            if (text.contains("#EXT-X-")) return@withContext ResolvedStream(url, "", hls = true, name = icyName)
            val next = PlaylistParser.firstStream(text) ?: throw IOException("empty playlist")
            if (depth < 3) resolve(next, depth + 1) else ResolvedStream(next, "", false, icyName)
        }
    }

    private fun codecFromType(t: String) = when {
        "mpeg" in t -> "MP3"
        "aac" in t || "mp4" in t -> "AAC"
        "ogg" in t -> "OGG"
        "flac" in t -> "FLAC"
        else -> ""
    }

    companion object {
        fun normalizeUrl(s: String): String? {
            val t = s.trim()
            if (t.isEmpty() || t.contains(' ')) return null
            val u = if (t.startsWith("http://", true) || t.startsWith("https://", true)) t else "http://$t"
            return u.takeIf { it.toHttpUrlOrNull() != null }
        }
    }
}

object PlaylistParser {
    /** Первая ссылка на поток из M3U / PLS / ASX / XSPF. */
    fun firstStream(text: String): String? {
        for (line in text.lineSequence().map { it.trim() }) {
            if (line.isEmpty() || line.startsWith("#") || line.startsWith("[")) continue
            val m = Regex("^File\\d+\\s*=\\s*(\\S+)", RegexOption.IGNORE_CASE).find(line)
            if (m != null) return m.groupValues[1]
            if (line.startsWith("http://", true) || line.startsWith("https://", true)) return line
        }
        Regex("(?:href|<location>)\\s*=?\\s*\"?(https?://[^\"<\\s]+)", RegexOption.IGNORE_CASE).find(text)?.let { return it.groupValues[1] }
        return null
    }
}
