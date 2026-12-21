package com.radiofill.dl.feature.lyrics

import com.radiofill.dl.core.data.LyricsCacheRow
import com.radiofill.dl.core.data.LyricsDao
import com.radiofill.dl.core.data.nowSec
import com.radiofill.dl.feature.youtube.YtClient
import org.json.JSONObject
import kotlin.math.abs

/** Что искать: трек YouTube (videoId) или песня из эфира (исполнитель + название). */
data class LyricsRequest(
    val title: String,
    val artist: String = "",
    val videoId: String = "",
    val album: String = "",
    val duration: Double = 0.0,
    val isVideo: Boolean = false,
    val station: String = "",
) {
    val key: String get() = if (videoId.isNotEmpty()) "yt:$videoId" else "s:" + Lrclib.norm(artist) + "|" + Lrclib.norm(title)
}

/** Вариант для ручного выбора. */
data class LyricsCandidate(
    val id: Long, val title: String, val artist: String, val album: String, val duration: Double,
    val synced: Boolean, val wordSync: Boolean, val instrumental: Boolean, val preview: String, val durationMatch: Boolean,
)

/**
 * Поиск текста песни: кэш → LRCLIB (точный запрос, затем поиск) → YouTube Music.
 * Исходник хранится в кэше «как есть» (LRC / Lyricsfile / простой текст), модель строится при загрузке —
 * так улучшения оценки слов сразу действуют и на старые записи. Как на ПК (app/lyrics/service.py).
 */
class LyricsService(
    private val dao: LyricsDao,
    private val lrclib: Lrclib,
    private val yt: YtClient?,
) {
    sealed interface Result {
        data class Ready(val raw: JSONObject, val source: String) : Result
        data object NotFound : Result
        data class Error(val message: String) : Result
    }

    suspend fun cached(key: String): LyricsCacheRow? = runCatching { dao.get(key) }.getOrNull()

    suspend fun offset(key: String): Double = cached(key)?.offset ?: 0.0

    suspend fun setOffset(key: String, value: Double) {
        if (dao.setOffset(key, value) == 0) dao.put(LyricsCacheRow(key, null, null, value))
    }

    /** Сохранить исходник, не потеряв сдвиг, заданный пользователем. */
    suspend fun store(key: String, source: String, raw: JSONObject?) {
        val old = cached(key)
        dao.put(LyricsCacheRow(key, source, raw?.toString(), old?.offset ?: 0.0, old?.vocals, nowSec()))
        runCatching { dao.trim() }
    }

    suspend fun forget(key: String) {
        val old = cached(key) ?: return
        dao.put(old.copy(source = null, data = null, updatedAt = 0.0))
    }

    suspend fun clearCache() { dao.clearPlain(); dao.clearData() }

    suspend fun lookup(req: LyricsRequest, force: Boolean = false): Result {
        val key = req.key
        if (!force) {
            val row = cached(key)
            if (row?.data != null) parseRaw(row.data)?.let { return Result.Ready(it, row.source.orEmpty()) }
            if (row?.source == "none" && nowSec() - row.updatedAt < NOT_FOUND_TTL) return Result.NotFound
        }
        var error = ""
        val rec = try {
            lrclibFind(req)
        } catch (e: LrclibException) {
            error = e.message ?: "LRCLIB"
            null
        }
        var raw = rec?.let { rawFromRecord(it) }
        var source = "lrclib"
        // YouTube Music — если в LRCLIB нет или там только простой текст (без входа YouTube отдаёт только простой)
        if (raw == null && req.videoId.isNotEmpty() && yt != null) {
            val y = runCatching { yt?.lyrics(req.videoId) }.getOrNull()
            if (y != null) {
                raw = JSONObject().put("kind", "plain").put("text", y.text).put("provider", y.source)
                source = "ytmusic"
            }
        }
        if (raw == null) {
            if (error.isEmpty()) {
                store(key, "none", null)
                return Result.NotFound
            }
            return Result.Error(error)
        }
        store(key, source, raw)
        return Result.Ready(raw, source)
    }

    private suspend fun lrclibFind(req: LyricsRequest): Lrclib.Record? {
        val variants = queries(req)
        if (variants.isEmpty()) return null
        val album = if (req.isVideo) "" else req.album
        val duration = req.duration
        var plainRec: Lrclib.Record? = null
        // точный запрос
        for ((title, artist) in variants.take(2)) {
            if (artist.isBlank()) continue
            val rec = lrclib.get(title, artist, album, duration)
            if (rec != null && (rec.syncedLyrics.isNotBlank() || rec.instrumental)) return rec
            if (rec != null && rec.plainLyrics.isNotBlank()) { plainRec = rec; break }
        }
        // поиск с подбором по длительности
        var best: Lrclib.Record? = null
        for ((title, artist) in variants.take(2)) {
            val cands = if (artist.isNotBlank()) lrclib.search(track = title, artist = artist) else lrclib.search(q = title)
            best = Lrclib.best(cands, title, artist, duration)
            if (best != null && best.syncedLyrics.isNotBlank()) return best
        }
        if (best == null) {
            val (title, artist) = variants[0]
            if (artist.isNotBlank()) best = Lrclib.best(lrclib.search(q = "$artist $title"), title, artist, duration)
        }
        return best ?: plainRec
    }

    /** Ручной поиск: варианты для выбора пользователем (синхронизированные и близкие по длительности — выше). */
    suspend fun search(query: String, duration: Double = 0.0): List<LyricsCandidate> {
        val q = query.trim()
        if (q.isEmpty()) return emptyList()
        return lrclib.search(q = q).mapNotNull { r ->
            if (rawFromRecord(r) == null) return@mapNotNull null
            LyricsCandidate(
                r.id, r.trackName, r.artistName, r.albumName, r.duration, r.syncedLyrics.isNotBlank(), r.hasWordSync, r.instrumental,
                r.plainLyrics.lineSequence().map { it.trim() }.firstOrNull { it.isNotEmpty() }.orEmpty().take(90),
                duration > 0 && r.duration > 0 && abs(r.duration - duration) <= 3,
            )
        }.sortedWith(compareBy({ !it.durationMatch }, { !it.synced }, { !it.wordSync }))
    }

    suspend fun choose(key: String, id: Long): JSONObject? {
        val raw = lrclib.getById(id)?.let { rawFromRecord(it) } ?: return null
        store(key, "manual", raw)
        return raw
    }

    suspend fun loadText(key: String, text: String, fileName: String): JSONObject {
        require(text.isNotBlank()) { "empty" }
        val raw = JSONObject().put("kind", if (LyricsModel.looksLikeLrc(text)) "lrc" else "plain").put("text", text).put("file", fileName)
        store(key, "file", raw)
        return raw
    }

    companion object {
        const val NOT_FOUND_TTL = 3 * 24 * 3600.0     // «не найдено» перепроверяем через 3 дня
        private val ARTIST_JUNK = Regex("""\s*(-\s*topic|vevo|official( channel)?|offizieller kanal|официальный( канал)?)\s*$""", RegexOption.IGNORE_CASE)

        fun parseRaw(s: String): JSONObject? = runCatching { JSONObject(s) }.getOrNull()

        /**
         * Варианты (название, исполнитель). У видео YouTube название часто «Исполнитель - Песня (Official Video)»,
         * а «исполнитель» — это канал.
         */
        fun queries(req: LyricsRequest): List<Pair<String, String>> {
            val title = req.title.trim()
            val artist = ARTIST_JUNK.replace(req.artist, "").trim()
            val out = ArrayList<Pair<String, String>>()
            for (sep in listOf(" - ", " – ", " — ", " | ")) {
                if (sep in title) {
                    val left = title.substringBefore(sep).trim()
                    val right = title.substringAfter(sep).trim()
                    if (left.isNotEmpty() && right.isNotEmpty()) { out += Lrclib.cleanTrack(right) to left; break }
                }
            }
            val clean = Lrclib.cleanTrack(title)
            if (clean.isNotEmpty()) out.add(if (!req.isVideo) 0 else out.size, clean to artist)
            val seen = HashSet<Pair<String, String>>()
            return out.filter { (t, a) -> t.isNotEmpty() && seen.add(t.lowercase() to a.lowercase()) }
        }

        fun rawFromRecord(r: Lrclib.Record): JSONObject? {
            val base = JSONObject().put("id", r.id).put("duration", r.duration).put("trackName", r.trackName).put("artistName", r.artistName)
            return when {
                r.instrumental -> base.put("kind", "instrumental").put("text", "")
                r.hasWordSync && r.lyricsfile.isNotBlank() -> base.put("kind", "lyricsfile").put("text", r.lyricsfile).put("plain", r.plainLyrics)
                r.syncedLyrics.isNotBlank() -> base.put("kind", "lrc").put("text", r.syncedLyrics).put("plain", r.plainLyrics)
                r.plainLyrics.isNotBlank() -> base.put("kind", "plain").put("text", r.plainLyrics)
                else -> null
            }
        }

        fun buildModel(raw: JSONObject, duration0: Double = 0.0): Lyrics {
            val kind = raw.optString("kind")
            val text = raw.optString("text")
            val plain = raw.optString("plain")
            val duration = if (duration0 > 0) duration0 else raw.optDouble("duration", 0.0).takeIf { !it.isNaN() } ?: 0.0
            return when {
                kind == "instrumental" -> Lyrics(instrumental = true)
                kind == "lyricsfile" -> {
                    val doc = Lyricsfile.parse(text)
                    if (doc.lines.isNotEmpty()) {
                        val m = LyricsModel.fromLyricsfile(doc, duration)
                        if (m.plain.isBlank() && plain.isNotBlank()) m.copy(plain = plain) else m
                    } else LyricsModel.fromPlain(doc.plain.ifBlank { plain })
                }
                kind == "lrc" || (kind in setOf("file", "manual") && LyricsModel.looksLikeLrc(text)) -> {
                    val m = LyricsModel.fromLrc(text, duration, plain)
                    if (m.lines.isNotEmpty()) m else LyricsModel.fromPlain(plain.ifBlank { text })
                }
                else -> LyricsModel.fromPlain(text)
            }
        }

        /** Текстовый файл: UTF-8 (с BOM или без), UTF-16 с BOM, иначе — Windows-1251. */
        fun decodeText(data: ByteArray): String {
            if (data.size >= 2 && ((data[0] == 0xFF.toByte() && data[1] == 0xFE.toByte()) || (data[0] == 0xFE.toByte() && data[1] == 0xFF.toByte())))
                return String(data, Charsets.UTF_16)
            val dec = Charsets.UTF_8.newDecoder()
            return try {
                dec.decode(java.nio.ByteBuffer.wrap(data)).toString().removePrefix("\uFEFF")
            } catch (e: java.nio.charset.CharacterCodingException) {
                String(data, charset("windows-1251"))
            }
        }
    }
}
