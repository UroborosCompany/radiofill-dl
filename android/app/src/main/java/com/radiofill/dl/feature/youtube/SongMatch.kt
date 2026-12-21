package com.radiofill.dl.feature.youtube

import com.radiofill.dl.feature.radio.Metadata

/**
 * Песня из эфира → лучший трек YouTube Music (ТЗ §8, порт app/youtube/match.py ПК-версии).
 *
 * Берётся поиск с фильтром «песни» (а не клипы); кандидаты оцениваются по сходству названия и исполнителя;
 * каверы, караоке, ремиксы, live и «sped up» штрафуются, если их нет в самом названии из эфира.
 */
object SongMatch {
    private val VARIANT_WORDS = listOf(
        "cover", "karaoke", "караоке", "instrumental", "минус", "remix", "ремикс", "live", "концерт",
        "sped up", "slowed", "nightcore", "8d", "reverb", "acoustic", "piano version", "tribute",
        "кавер", "rehearsal", "demo",
    )
    private val ARTIST_SPLIT = Regex("""\s*(?:,|&|(?<![\p{L}\p{N}])(?:feat\.?|ft\.?|x|and|и)(?![\p{L}\p{N}])|/|;)\s*""", RegexOption.IGNORE_CASE)

    fun similarity(a0: String, b0: String): Double {
        val a = Metadata.norm(a0)
        val b = Metadata.norm(b0)
        if (a.isEmpty() || b.isEmpty()) return 0.0
        if (a == b) return 1.0
        if (a in b || b in a) {
            val (short, long) = if (a.length <= b.length) a to b else b to a
            return 0.75 + 0.2 * short.length / maxOf(1, long.length)
        }
        val ta = a.split(' ').toSet()
        val tb = b.split(' ').toSet()
        return (ta intersect tb).size.toDouble() / maxOf(1, (ta union tb).size)
    }

    private fun artists(s: String): List<String> = s.split(ARTIST_SPLIT).map { it.trim() }.filter { it.isNotEmpty() }

    fun score(t: Track, artist: String, title: String): Double {
        var s = 4.0 * maxOf(similarity(Metadata.cleanTrack(title), Metadata.cleanTrack(t.title)), similarity(title, t.title))
        if (artist.isNotBlank()) {
            var best = 0.0
            for (a in artists(artist).ifEmpty { listOf(artist) }) {
                for (b in artists(t.artist).ifEmpty { listOf(t.artist) }) best = maxOf(best, similarity(a, b))
            }
            best = maxOf(best, similarity(artist, t.artist))
            s += 3.0 * best
        } else {
            s += 1.0
        }
        val wanted = "$artist $title".lowercase()
        val have = "${t.title} ${t.album}".lowercase()
        for (w in VARIANT_WORDS) {
            if (w in have && w !in wanted) s -= 1.5
            else if (w in wanted && w !in have) s -= 1.0      // в эфире ремикс / live — оригинал подходит хуже
        }
        if (!t.isVideo) s += 0.6                               // трек-песня, а не клип
        return s
    }

    fun pick(cands: List<Track>, artist: String, title: String, minScore: Double = 4.6): Track? {
        var best: Track? = null
        var bestS = -1e9
        cands.forEachIndexed { i, t ->
            if (t.videoId.isBlank()) return@forEachIndexed
            val sc = score(t, artist, title) - 0.05 * i       // при равенстве — то, что выше в выдаче
            if (sc > bestS) { best = t; bestS = sc }
        }
        return if (best != null && bestS >= minScore) best else null
    }

    /** Лучший трек YouTube Music для песни из эфира или null. [search] — поиск «песен» по строке. */
    suspend fun find(artist: String, title: String, search: suspend (String) -> List<Track>): Track? {
        val clean = Metadata.cleanTrack(title).ifEmpty { title }
        val variant = VARIANT_WORDS.any { it in title.lowercase() }
        // в эфире ремикс / live — ищем с полным названием, иначе поиск вернёт только оригинал
        val queries = if (variant) listOf(title, clean) else listOf(clean, title)
        val seen = HashSet<String>()
        for (q in queries) {
            val query = listOf(artist, q).filter { it.isNotBlank() }.joinToString(" ").trim()
            if (query.isEmpty() || !seen.add(query.lowercase())) continue
            pick(search(query).take(10), artist, title)?.let { return it }
        }
        return null
    }
}
