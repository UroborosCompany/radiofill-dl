package com.radiofill.dl.core.data

import org.json.JSONArray
import org.json.JSONObject

/**
 * Станция — те же поля и JSON-ключи, что у ПК-версии (app/radio/api.py → normalize_station),
 * чтобы базу и резервную копию можно было переносить между телефоном и компьютером.
 */
data class Station(
    val uuid: String,
    val name: String,
    val url: String,
    val homepage: String = "",
    val favicon: String = "",
    val tags: List<String> = emptyList(),
    val country: String = "",
    val countrycode: String = "",
    val language: String = "",
    val codec: String = "",
    val bitrate: Int = 0,
    val votes: Int = 0,
    val clicks: Int = 0,
    val hls: Boolean = false,
) {
    val isCustom: Boolean get() = uuid.startsWith(CUSTOM_PREFIX)

    /** «MP3 128» / «AAC» / «HLS» — плашка формата как на ПК. */
    val formatBadge: String
        get() {
            val c = if (hls && codec.isBlank()) "HLS" else codec.uppercase()
            return listOf(c, if (bitrate > 0) bitrate.toString() else "").filter { it.isNotBlank() }.joinToString(" ")
        }

    fun toJson(): JSONObject = JSONObject().apply {
        put("uuid", uuid); put("name", name); put("url", url); put("homepage", homepage)
        put("favicon", favicon); put("tags", JSONArray(tags)); put("country", country)
        put("countrycode", countrycode); put("language", language); put("codec", codec)
        put("bitrate", bitrate); put("votes", votes); put("clicks", clicks); put("hls", hls)
    }

    companion object {
        const val CUSTOM_PREFIX = "custom-"

        fun fromJson(o: JSONObject): Station {
            val tagsAny = o.opt("tags")
            val tags = when (tagsAny) {
                is JSONArray -> (0 until tagsAny.length()).map { tagsAny.optString(it) }.filter { it.isNotBlank() }
                is String -> tagsAny.split(",").map { it.trim() }.filter { it.isNotEmpty() }
                else -> emptyList()
            }
            return Station(
                uuid = o.optString("uuid"),
                name = o.optString("name"),
                url = o.optString("url"),
                homepage = o.optString("homepage"),
                favicon = o.optString("favicon"),
                tags = tags,
                country = o.optString("country"),
                countrycode = o.optString("countrycode"),
                language = o.optString("language"),
                codec = o.optString("codec"),
                bitrate = o.optInt("bitrate"),
                votes = o.optInt("votes"),
                clicks = o.optInt("clicks"),
                hls = o.optBoolean("hls"),
            )
        }

        fun fromJsonString(s: String?): Station? =
            if (s.isNullOrBlank()) null else runCatching { fromJson(JSONObject(s)) }.getOrNull()

        /** Ответ radio-browser.info → Station (как normalize_station на ПК). */
        fun fromApi(raw: JSONObject, untitled: String): Station {
            val tags = raw.optString("tags").split(",").map { it.trim() }.filter { it.isNotEmpty() }.take(8)
            var codec = raw.optString("codec").trim()
            if (codec.equals("UNKNOWN", ignoreCase = true)) codec = ""
            val resolved = raw.optString("url_resolved").trim()
            return Station(
                uuid = raw.optString("stationuuid"),
                name = raw.optString("name").trim().ifEmpty { untitled },
                url = resolved.ifEmpty { raw.optString("url").trim() },
                homepage = raw.optString("homepage").trim(),
                favicon = raw.optString("favicon").trim(),
                tags = tags,
                country = raw.optString("country").trim(),
                countrycode = raw.optString("countrycode").trim().uppercase(),
                language = raw.optString("language").trim(),
                codec = codec,
                bitrate = raw.optString("bitrate").toIntOrNull() ?: raw.optInt("bitrate"),
                votes = raw.optInt("votes"),
                clicks = raw.optInt("clickcount"),
                hls = raw.optInt("hls") == 1 || raw.optBoolean("hls"),
            )
        }
    }
}
