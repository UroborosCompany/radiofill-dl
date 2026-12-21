package com.radiofill.dl.feature.lyrics

import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToLong

/**
 * Модель текста песни (как на ПК, app/lyrics/model.py): разбор LRC, строки с пропусками «• • •»,
 * оценка времени слов по слогам. Время — секунды.
 *
 * «По словам» без настоящей разметки: длительность строки делится между словами пропорционально числу
 * гласных (ru/en/de), знаки препинания добавляют паузу. Строка не растягивается на весь промежуток до
 * следующей: если дальше долгий проигрыш, заливка заканчивается раньше, а между строками появляется «• • •».
 */
data class LyricWord(val text: String, val t: Double, val end: Double)

data class LyricLine(
    val t: Double,
    val end: Double,
    val text: String,
    val gap: Boolean = false,
    val words: List<LyricWord> = emptyList(),
    /** Время слов настоящее (Enhanced LRC / Lyricsfile), а не оценка. */
    val real: Boolean = false,
)

data class Lyrics(
    val synced: Boolean = false,
    val wordSync: Boolean = false,
    val plain: String = "",
    val lines: List<LyricLine> = emptyList(),
    val instrumental: Boolean = false,
) {
    val isEmpty get() = plain.isBlank() && lines.isEmpty() && !instrumental

    /** Индекс текущей строки (последняя с началом ≤ t), −1 до первой. */
    fun lineAt(t: Double): Int {
        var lo = 0
        var hi = lines.size - 1
        var idx = -1
        while (lo <= hi) {
            val mid = (lo + hi) ushr 1
            if (lines[mid].t <= t) { idx = mid; lo = mid + 1 } else hi = mid - 1
        }
        return idx
    }

    /** Без настоящей разметки слов — строки без слов (режим «Построчно»). */
    fun lineMode(): Lyrics = if (wordSync) this else copy(lines = lines.map { it.copy(words = emptyList()) })
}

object LyricsModel {
    const val GAP_TEXT = "• • •"
    const val MIN_GAP = 6.0            // секунд тишины, после которых показывается «• • •»
    private const val SEC_PER_SYL_MAX = 0.55
    private const val SEC_PER_SYL_MIN = 0.12
    private const val LINE_TAIL = 0.15

    private const val VOWELS = "aeiouyAEIOUYäöüÄÖÜáéíóúàèìòùâêîôûåæøœаеёиоуыэюяАЕЁИОУЫЭЮЯіїєІЇЄ"
    private val STAMP = Regex("""\[(\d{1,3}):(\d{1,2}(?:[.,:]\d{1,3})?)]""")
    private val WORD_STAMP = Regex("""<(\d{1,3}):(\d{1,2}(?:[.,:]\d{1,3})?)>""")
    private val TAG = Regex("""^\[([a-zA-Z#]+):(.*)]\s*$""")
    private val DE_WORDS = setOf("ich", "und", "die", "der", "das", "nicht", "ist", "du", "mein", "dein", "wir", "ein", "eine", "mich",
        "dich", "sie", "es", "zu", "auf", "mit", "noch", "kein", "nur", "wie", "was", "wenn", "habe", "bin")
    private val EN_WORDS = setOf("the", "you", "and", "i", "my", "me", "to", "it", "is", "your", "we", "are", "in", "of", "on", "that",
        "all", "love", "don't", "i'm", "be", "for", "with", "so", "this", "know", "just", "like", "can")

    private fun ts(m: String, s0: String): Double {
        var s = s0.replace(',', '.')
        if (s.count { it == ':' } == 1) { val (a, b) = s.split(':'); s = "$a.$b" }   // [mm:ss:xx] — старые файлы
        return m.toInt() * 60 + (s.toDoubleOrNull() ?: 0.0)
    }

    private fun r3(x: Double) = (x * 1000).roundToLong() / 1000.0

    /** ru / de / en / "" — нужно только для «немого e» в английском. */
    fun guessLang(text: String): String {
        val low = text.lowercase()
        if (low.any { it in 'а'..'я' || it == 'ё' }) return "ru"
        if (low.any { it in "äöüß" }) return "de"
        val words = Regex("[a-z']+").findAll(low).map { it.value }.toList()
        val de = words.count { it in DE_WORDS }
        val en = words.count { it in EN_WORDS }
        if (de > en) return "de"
        return if (en > 0 || words.isNotEmpty()) "en" else ""
    }

    /** Грубый счёт слогов: группы гласных. */
    fun syllables(word: String, lang: String = "en"): Int {
        var n = 0
        var prev = false
        for (ch in word) {
            val v = ch in VOWELS
            if (v && !prev) n++
            prev = v
        }
        val low = word.lowercase()
        if (lang == "en" && n > 1 && low.trimEnd(*".,!?;:\"')»…-".toCharArray()).endsWith("e") && low.any { it in 'a'..'z' }) n--
        val letters = word.count { it.isLetterOrDigit() }
        if (n == 0) return if (letters > 0) 1 else 0
        return n
    }

    private fun pauseAfter(word: String): Double {
        val w = word.trimEnd()
        if (w.isEmpty()) return 0.0
        return when (w.last()) {
            '.', '!', '?', '…' -> 1.0
            ',', ';', ':', '—', '–', '-' -> 0.6
            else -> 0.0
        }
    }

    /** Слова с хвостовыми пробелами (склейка даёт исходную строку). */
    fun splitWords(text: String): List<String> = Regex("""\S+\s*""").findAll(text.trim()).map { it.value }.toList()

    /** → (слова с t/end, оценочный конец пения строки). */
    fun estimateWords(text: String, t: Double, end: Double): Pair<List<LyricWord>, Double> {
        val words = splitWords(text)
        if (words.isEmpty()) return emptyList<LyricWord>() to t
        val lang = guessLang(text)
        val syl = words.map { max(1, syllables(it, lang)) }
        val pause = words.map { pauseAfter(it) }.toMutableList()
        pause[pause.lastIndex] = 0.0
        val total = syl.sum() + pause.sum()
        val avail = max(0.3, end - t - LINE_TAIL)
        var dur = min(avail, total * SEC_PER_SYL_MAX + 0.3)
        dur = max(dur, min(avail, total * SEC_PER_SYL_MIN))
        val unit = if (total > 0) dur / total else dur
        val out = ArrayList<LyricWord>(words.size)
        var cur = t
        for (i in words.indices) {
            val wd = syl[i] * unit
            out += LyricWord(words[i], r3(cur), r3(cur + wd))
            cur += wd + pause[i] * unit
        }
        return out to t + dur
    }

    /** Строка LRC до сборки модели. */
    data class RawLine(val t: Double, val text: String, val end: Double? = null, val words: List<RawWord>? = null)
    data class RawWord(val text: String, val t: Double, val end: Double?)

    /** LRC → строки и теги. Несколько меток в строке, [offset:±мс], Enhanced LRC, пустые строки (= пропуски). */
    fun parseLrc(text: String): Pair<List<RawLine>, Map<String, String>> {
        val tags = HashMap<String, String>()
        val rows = ArrayList<RawLine>()
        for (raw in text.replace("\r\n", "\n").replace('\r', '\n').split('\n')) {
            val line = raw.trim().trimStart('\uFEFF')
            if (line.isEmpty()) continue
            val stamps = ArrayList<Double>()
            var pos = 0
            while (true) {
                val m = STAMP.matchAt(line, pos) ?: break
                stamps += ts(m.groupValues[1], m.groupValues[2])
                pos = m.range.last + 1
            }
            if (stamps.isEmpty()) {
                TAG.matchEntire(line)?.let { tags[it.groupValues[1].lowercase()] = it.groupValues[2].trim() }
                continue
            }
            var body = line.substring(pos).trim()
            var words: MutableList<RawWord>? = null
            if (WORD_STAMP.containsMatchIn(body)) {
                val ms = WORD_STAMP.findAll(body).toList()
                words = ArrayList()
                val lead = body.substring(0, ms.first().range.first)
                for ((k, m) in ms.withIndex()) {
                    val wt = ts(m.groupValues[1], m.groupValues[2])
                    val stop = if (k + 1 < ms.size) ms[k + 1].range.first else body.length
                    var wtext = body.substring(m.range.last + 1, stop)
                    if (k == 0 && lead.isNotBlank()) wtext = lead + wtext
                    if (wtext.isNotBlank()) words += RawWord(wtext.trimStart().replace(Regex("""\s+"""), " "), wt, null)
                    else if (words.isNotEmpty() && words.last().end == null) words[words.lastIndex] = words.last().copy(end = wt)
                }
                body = words.joinToString("") { it.text }.trim()
                if (words.isEmpty()) words = null
            }
            for (st in stamps) rows += RawLine(st, body, null, words?.toList())
        }
        val off = (tags["offset"]?.toDoubleOrNull() ?: 0.0) / 1000.0
        val shifted = if (off != 0.0) rows.map { r ->
            // положительный offset — текст показывается раньше
            r.copy(t = max(0.0, r.t - off), words = r.words?.map { w -> w.copy(t = max(0.0, w.t - off), end = w.end?.let { max(0.0, it - off) }) })
        } else rows
        return shifted.sortedBy { it.t } to tags
    }

    fun looksLikeLrc(text: String) = STAMP.containsMatchIn(text)

    /** Строки → модель с пропусками и словами. */
    fun build(lines: List<RawLine>, duration: Double = 0.0, plain0: String = ""): Lyrics {
        val src = lines.sortedBy { it.t }
        val out = ArrayList<LyricLine>()
        var anyReal = false
        for ((i, ln) in src.withIndex()) {
            val text = ln.text.replace(Regex("""\s+"""), " ").trim()
            val nxt = if (i + 1 < src.size) src[i + 1].t else if (duration > ln.t) duration else ln.t + 8.0
            val endHint = ln.end
            val limit = if (endHint == null) nxt else min(nxt, max(endHint, ln.t + 0.3))
            if (text.isEmpty()) { out += LyricLine(ln.t, nxt, GAP_TEXT, gap = true); continue }
            val words = ln.words.orEmpty()
            if (words.isNotEmpty()) {
                anyReal = true
                val ws = words.mapIndexed { k, w ->
                    val wend = w.end ?: if (k + 1 < words.size) words[k + 1].t else limit
                    LyricWord(w.text, w.t, max(wend, w.t + 0.05))
                }
                out += LyricLine(ln.t, endHint ?: ws.last().end, text, words = ws, real = true)
            } else {
                var (ws, sungEnd) = estimateWords(text, ln.t, limit)
                if (endHint != null) sungEnd = max(sungEnd, min(endHint, nxt))
                out += LyricLine(ln.t, sungEnd, text, words = ws)
            }
        }
        // пропуски «• • •»: вступление и длинные проигрыши, если их нет в самом тексте
        val res = ArrayList<LyricLine>()
        if (out.isNotEmpty() && out[0].t >= MIN_GAP && !out[0].gap) res += LyricLine(0.0, out[0].t, GAP_TEXT, gap = true)
        for ((i, ln) in out.withIndex()) {
            res += ln
            if (ln.gap) continue
            val next = out.getOrNull(i + 1)
            if (next != null && !next.gap && next.t - ln.end >= MIN_GAP) res += LyricLine(r3(ln.end + 0.4), next.t, GAP_TEXT, gap = true)
        }
        val clean = ArrayList<LyricLine>()
        for (ln in res) {
            if (ln.gap && clean.isNotEmpty() && clean.last().gap) { clean[clean.lastIndex] = clean.last().copy(end = ln.end); continue }
            clean += ln
        }
        val plain = plain0.ifBlank { clean.joinToString("\n") { if (it.gap) "" else it.text } }
        return Lyrics(synced = clean.isNotEmpty(), wordSync = anyReal, plain = plain.trim(), lines = clean)
    }

    fun fromLrc(text: String, duration: Double = 0.0, plain: String = ""): Lyrics = build(parseLrc(text).first, duration, plain)

    fun fromPlain(text: String): Lyrics =
        Lyrics(plain = text.replace("\r\n", "\n").split('\n').joinToString("\n") { it.trimEnd() }.trim())

    fun fromLyricsfile(doc: Lyricsfile.Doc, duration: Double = 0.0): Lyrics =
        build(doc.lines.map { ln -> RawLine(ln.start, ln.text, ln.end, ln.words.map { RawWord(it.text, it.start, it.end) }) }, duration, doc.plain)

    /** Обратно в LRC (сохранить свой файл). */
    fun toLrc(m: Lyrics): String = m.lines.joinToString("\n") { ln ->
        val t = max(0.0, ln.t)
        val mm = (t / 60).toInt()
        val ss = t - mm * 60
        "[%02d:%05.2f]%s".format(java.util.Locale.ROOT, mm, ss, if (ln.gap) "" else ln.text)
    }
}
