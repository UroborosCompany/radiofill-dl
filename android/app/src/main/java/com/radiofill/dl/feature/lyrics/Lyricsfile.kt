package com.radiofill.dl.feature.lyrics

/**
 * Lyricsfile — YAML-формат LRCLIB с временем строк и (не всегда) каждого слова. Разбирается только то
 * подмножество YAML, которое он использует: словари, списки, строки в кавычках и без, числа, блочные скаляры.
 *
 * ```
 * lines:
 * - text: Тёплое место, но улицы ждут
 *   start_ms: 45570
 *   end_ms: 49085
 *   words:
 *   - text: 'Тёплое '
 *     start_ms: 45570
 * ```
 */
object Lyricsfile {
    data class Word(val text: String, val start: Double, val end: Double?)
    data class Line(val text: String, val start: Double, val end: Double?, val words: List<Word>)
    data class Doc(val lines: List<Line>, val plain: String = "", val metadata: Map<String, Any?> = emptyMap())

    private val KEY = Regex("""^([A-Za-z_][\w-]*):(?:\s+(.*))?$""")

    fun scalar(raw: String): Any? {
        var s = raw.trim()
        if (s.isEmpty()) return ""
        if (s[0] == '\'') {
            val end = if (s.endsWith("'") && s.length > 1) s.length - 1 else s.length
            return s.substring(1, end).replace("''", "'")
        }
        if (s[0] == '"') {
            val body = if (s.endsWith("\"") && s.length > 1) s.substring(1, s.length - 1) else s.substring(1)
            return runCatching { org.json.JSONArray("[\"$body\"]").getString(0) }.getOrElse { body.replace("\\\"", "\"") }
        }
        s = s.replace(Regex("""\s+#.*$"""), "")
        val low = s.lowercase()
        // YAML 1.2: yes/no/on/off — обычные строки (в текстах песен это слова!)
        if (low == "true") return true
        if (low == "false") return false
        if (low == "null" || low == "~") return null
        if (Regex("-?\\d+").matches(s)) return s.toLongOrNull() ?: s
        if (Regex("-?\\d+\\.\\d*(e-?\\d+)?").matches(low)) return s.toDoubleOrNull() ?: s
        return s
    }

    private class Parser(text: String) {
        val rows: List<Pair<Int, String>> = text.replace("\r\n", "\n").replace('\r', '\n').split('\n').map { line ->
            if (line.isBlank() || line.trimStart().startsWith("#")) -1 to line
            else (line.length - line.trimStart(' ').length) to line.trim()
        }
        var i = 0

        fun skipBlank() { while (i < rows.size && rows[i].first < 0) i++ }
        fun peek(): Pair<Int, String>? { skipBlank(); return rows.getOrNull(i) }

        fun parseBlock(indent: Int): Any? {
            val row = peek() ?: return null
            if (row.first < indent) return null
            return if (row.second.startsWith("- ") || row.second == "-") parseList(row.first) else parseMap(row.first)
        }

        fun blockScalar(parentIndent: Int, folded: Boolean): String {
            val out = ArrayList<String>()
            var blockIndent: Int? = null
            while (i < rows.size) {
                val (ind, s) = rows[i]
                if (ind in 0..parentIndent) break
                i++
                if (ind < 0) { out += ""; continue }
                if (blockIndent == null) blockIndent = ind
                val full = " ".repeat(ind) + s
                out += if (full.length >= blockIndent) full.substring(blockIndent) else full.trim()
            }
            while (out.isNotEmpty() && out.last() == "") out.removeAt(out.lastIndex)
            return out.joinToString(if (folded) " " else "\n")
        }

        fun value(rest: String?, indent: Int): Any? {
            if (rest.isNullOrEmpty()) {
                val row = peek()
                if (row != null && (row.first > indent || (row.first == indent && row.second.startsWith("-")))) return parseBlock(row.first)
                return ""
            }
            if (rest in setOf("|", "|-", "|+", ">", ">-", ">+")) return blockScalar(indent, rest.startsWith(">"))
            if (rest == "[]") return emptyList<Any?>()
            if (rest == "{}") return emptyMap<String, Any?>()
            return scalar(rest)
        }

        fun parseMap(indent: Int, first: String? = null): Map<String, Any?> {
            val out = LinkedHashMap<String, Any?>()
            if (first != null) KEY.matchEntire(first)?.let { out[it.groupValues[1]] = value(it.groups[2]?.value, indent) }
            while (true) {
                val row = peek() ?: break
                if (row.first != indent || row.second.startsWith("- ")) break
                val m = KEY.matchEntire(row.second)
                i++
                if (m != null) out[m.groupValues[1]] = value(m.groups[2]?.value, indent)
            }
            return out
        }

        fun parseList(indent: Int): List<Any?> {
            val out = ArrayList<Any?>()
            while (true) {
                val row = peek() ?: break
                if (row.first != indent || !(row.second.startsWith("- ") || row.second == "-")) break
                i++
                val item = if (row.second != "-") row.second.substring(2).trim() else ""
                when {
                    item.isEmpty() -> { val nxt = peek(); out += if (nxt != null && nxt.first > indent) parseBlock(nxt.first) else null }
                    KEY.matches(item) -> out += parseMap(indent + 2, first = item)
                    else -> out += scalar(item)
                }
            }
            return out
        }
    }

    fun parseYaml(text: String): Any? {
        val p = Parser(text)
        val row = p.peek() ?: return null
        return p.parseBlock(row.first)
    }

    private fun txt(v: Any?): String = when (v) { null -> ""; is Boolean -> if (v) "true" else "false"; else -> v.toString() }
    private fun num(v: Any?): Double? = (v as? Number)?.toDouble() ?: (v as? String)?.toDoubleOrNull()

    /** → строки со временем в секундах; строки без времени пропускаются. */
    fun parse(text: String): Doc {
        val doc = parseYaml(text) as? Map<*, *> ?: return Doc(emptyList())
        val lines = (doc["lines"] as? List<*>).orEmpty().mapNotNull { ln ->
            val m = ln as? Map<*, *> ?: return@mapNotNull null
            val start = num(m["start_ms"]) ?: return@mapNotNull null
            val words = (m["words"] as? List<*>).orEmpty().mapNotNull { w ->
                val wm = w as? Map<*, *> ?: return@mapNotNull null
                val ws = num(wm["start_ms"]) ?: return@mapNotNull null
                val t = txt(wm["text"])
                if (t.isEmpty()) null else Word(t, ws / 1000, num(wm["end_ms"])?.div(1000))
            }
            Line(txt(m["text"]), start / 1000, num(m["end_ms"])?.div(1000), words)
        }.sortedBy { it.start }
        @Suppress("UNCHECKED_CAST")
        return Doc(lines, doc["plain"] as? String ?: "", (doc["metadata"] as? Map<String, Any?>).orEmpty())
    }
}
