package com.radiofill.dl.feature.radio

import java.nio.charset.Charset

/**
 * Разбор и очистка названий песен из эфира — порт app/radio/metadata.py ПК-версии.
 * Станции присылают что угодно: «Artist - Title», рекламу, название станции, «кракозябры» в cp1251,
 * служебные строки вида text="..." song_spot="M". Здесь всё это чистится.
 *
 * Вместо \w используется [\p{L}\p{N}_] — чтобы кириллица считалась буквами одинаково на телефоне и в тестах.
 */
object Metadata {
    private const val W = "[\\p{L}\\p{N}_]"
    private const val NW = "[^\\p{L}\\p{N}_]"
    /** Граница слова: \\b в Java не считает кириллицу буквами, поэтому явно. */
    private const val B = "(?<![\\p{L}\\p{N}_])"
    private const val E = "(?![\\p{L}\\p{N}_])"

    private val SEPARATORS = listOf(" - ", " – ", " — ", " ~ ", " | ", " / ")

    private val JUNK = Regex(
        listOf(
            "^$NW*$",
            "^\\d+$",
            "https?://|www\\.",
            "${B}advert", "${B}commercial", "${B}jingle", "${B}promo$E",
            "${B}реклам", "${B}джингл", "${B}анонс$E",
            "^unknown$", "^unknown\\s*-\\s*unknown$", "^n/?a$", "^none$", "^null$",
            "^\\s*-\\s*$", "^track\\s*\\d*$", "^untitled$",
            "^(now\\s+)?on\\s+air$", "^live$", "^в\\s+эфире$", "^прямой\\s+эфир$",
            "[\\[(]\\s*(ad|ads|advert$W*|spot|commercial)\\s*[\\])]", "^ad\\s*:", "${B}ad\\s*break$E",
            "$B[\\p{L}\\p{N}_-]{2,}\\.(com|org|net|de|ru|info|biz|co\\.uk|at|ch)$E",
            "^(news|новости|погода|weather|traffic)$", "^station\\s*id$", "^id$",
        ).joinToString("|"),
        RegexOption.IGNORE_CASE,
    )

    private val TAG_RE = Regex(
        "\\s*(?:[\\[(](?:new|hd|hq|explicit|clean|премьера|новинка|хит|hit)[\\])]|\\*new\\*|" +
            "[\\[(]\\d{1,2}:\\d{2}[\\])]|#\\d{2,})",
        RegexOption.IGNORE_CASE,
    )

    private val CP1251: Charset = Charset.forName("windows-1251")

    /** Исправить типичные ошибки кодировки (UTF-8 или cp1251, прочитанные как Latin-1). */
    fun fixMojibake(text: String): String {
        if (text.isEmpty() || text.any { it.code >= 256 }) return text
        if (Regex("[\\u00c2-\\u00f4][\\u0080-\\u00bf]").containsMatchIn(text)) {
            val fixed = String(text.toByteArray(Charsets.ISO_8859_1), Charsets.UTF_8)
            if (fixed != text && '\uFFFD' !in fixed) return fixed
        }
        val high = text.count { it in '\u00c0'..'\u00ff' }
        val letters = text.count { it.isLetter() }
        if (high >= 2 && high >= letters * 0.5) {
            val fixed = String(text.toByteArray(Charsets.ISO_8859_1), CP1251)
            val cyr = fixed.count { it in '\u0400'..'\u04ff' }
            if (cyr >= high * 0.8) return fixed
        }
        return text
    }

    fun cleanTitle(raw: String?): String {
        var s = fixMojibake(raw.orEmpty()).replace("\u0000", "").trim()
        Regex("^StreamTitle='(.*?)';?").find(s)?.let { s = it.groupValues[1] }
        Regex("text=\"([^\"]*)\"").find(s)?.let { m ->
            val artist = if (" - text=" in s) s.substringBefore(" - text=").trim() else ""
            s = if (artist.isNotEmpty()) "$artist - ${m.groupValues[1]}" else m.groupValues[1]
        }
        s = s.replace(Regex("\\s+"), " ").trim(' ', '"', '\'', '`', '«', '»')
        s = s.replace(Regex("\\s*[-–—|]+\\s*$"), "")
        s = s.replace(Regex("^\\s*[-–—|]+\\s*"), "")
        return s.trim()
    }

    private fun simplify(s: String) = s.lowercase().replace(Regex("$NW+"), "")

    fun isJunk(text: String, stationName: String = ""): Boolean {
        if (text.length < 2 || JUNK.containsMatchIn(text)) return true
        if (stationName.isNotEmpty()) {
            val a = simplify(text)
            val b = simplify(stationName)
            if (a.isNotEmpty() && b.isNotEmpty() && (a == b || (b.length >= 4 && a.startsWith(b) && a.length - b.length <= 6))) return true
        }
        return false
    }

    private fun tidy(part: String) = TAG_RE.replace(part, "").replace(Regex("\\s+"), " ").trim(' ', '-', '–', '—', '|')

    private fun same(a: String, b: String): Boolean {
        val x = simplify(a)
        val y = simplify(b)
        return x.isNotEmpty() && x == y
    }

    /** (артист, название) или null, если это не песня. Без разделителя артист пустой. */
    fun parseTitle(raw: String?, stationName: String = ""): Pair<String, String>? {
        val s = cleanTitle(raw)
        if (s.isEmpty() || isJunk(s, stationName)) return null
        for (sep in SEPARATORS) {
            if (sep in s) {
                val artist = tidy(s.substringBefore(sep))
                val title = tidy(s.substringAfter(sep))
                if (stationName.isNotEmpty() && same(artist, stationName)) {
                    // «Радио Икс - Лучшая музыка» — слоган; «Радио Икс - Artist - Title» — песня
                    return if (SEPARATORS.any { it in title }) parseTitle(title) else null
                }
                if (stationName.isNotEmpty() && same(title, stationName)) return null
                if (artist.isNotEmpty() && title.isNotEmpty()) return artist to title
            }
        }
        val t = tidy(s)
        return if (t.length >= 2) "" to t else null
    }

    // ---------- ключ песни для «Услышано на радио» (как song_key на ПК) ----------
    private val PAREN = Regex("\\s*[(\\[][^)\\]]*[)\\]]")
    private val FEAT = Regex("\\s+(feat\\.?|ft\\.?|featuring|при уч\\.?)\\s+.*$", RegexOption.IGNORE_CASE)

    fun norm(s: String): String {
        var t = s.lowercase().replace('ё', 'е')
        t = PAREN.replace(t, "")
        t = FEAT.replace(t, "")
        t = t.replace(Regex("$NW+"), " ")
        return t.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }.joinToString(" ")
    }

    fun cleanTrack(title: String): String {
        var t = PAREN.replace(title, "")
        t = t.replace(Regex("\\s+-\\s+(remaster(ed)?|live|radio edit|mono|stereo)$E.*$", RegexOption.IGNORE_CASE), "")
        t = FEAT.replace(t, "")
        return t.trim(' ', '-', '–', '—').ifEmpty { title.trim() }
    }

    fun songKey(artist: String, title: String): String = norm(artist) + "|" + norm(cleanTrack(title).ifEmpty { title })
}
