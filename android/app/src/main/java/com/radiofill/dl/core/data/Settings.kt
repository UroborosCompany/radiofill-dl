package com.radiofill.dl.core.data

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener
import java.util.Locale

/**
 * Настройки. Хранятся в таблице `settings` как JSON — как на ПК: пользовательские настройки с префиксом «s.»
 * (s.theme, s.volumeCurve…), служебные — без него (volume, muted, last_station).
 */
class Settings(private val dao: SettingsDao, private val scope: CoroutineScope) {

    private val _values = MutableStateFlow<Map<String, Any?>>(emptyMap())
    val values: StateFlow<Map<String, Any?>> = _values.asStateFlow()

    init {
        // Читаем один раз при запуске (таблица маленькая), дальше всё из памяти.
        val rows = runBlocking { runCatching { dao.all() }.getOrDefault(emptyList()) }
        _values.value = rows.associate { it.key to decode(it.value) }
    }

    fun raw(key: String): Any? = _values.value[key]

    fun string(key: String, def: String): String = (raw(key) as? String) ?: def
    fun bool(key: String, def: Boolean): Boolean = (raw(key) as? Boolean) ?: def
    fun double(key: String, def: Double): Double = (raw(key) as? Number)?.toDouble() ?: def
    fun int(key: String, def: Int): Int = (raw(key) as? Number)?.toInt() ?: def

    fun set(key: String, value: Any?) {
        _values.update { it + (key to value) }
        scope.launch { dao.put(SettingRow(key, encode(value))) }
    }

    // ---------- типизированные настройки (ключи как на ПК) ----------
    val theme get() = string(THEME, "dark")                 // dark | light | system
    val language get() = string(LANGUAGE, "system")         // system | ru | en
    val volumeCurve get() = string(VOLUME_CURVE, "natural") // natural | linear
    val fadeEnabled get() = bool(FADE, true)
    val volumeKeysApp get() = bool(VOLUME_KEYS, false)
    val reconnect get() = bool(RECONNECT, true)
    val startLastStation get() = bool(START_LAST, false)
    val country: String get() = string(COUNTRY, "").ifBlank { systemCountry() }

    // YouTube
    val ytQualityWifi get() = string(YT_QUALITY_WIFI, "high")       // high | normal | low
    val ytQualityMobile get() = string(YT_QUALITY_MOBILE, "normal")
    val ytExtractorFirst get() = string(YT_EXTRACTOR, "newpipe")    // newpipe | ytdlp
    val ytInfiniteMix get() = bool(YT_MIX, true)
    val ytRememberPosition get() = bool(YT_REMEMBER_POS, true)
    val ytCacheMb get() = int(YT_CACHE_MB, 500)
    val ytAutoUpdate get() = bool(YT_AUTO_UPDATE, true)
    val appAutoUpdate get() = bool(APP_AUTO_UPDATE, true)
    val lyricsMode get() = string(LYRICS_MODE, "words")
    val lyricsFont get() = int(LYRICS_FONT, 24).coerceIn(16, 40)
    val lyricsBlur get() = bool(LYRICS_BLUR, true)
    val lyricsRadioDelay get() = double(LYRICS_RADIO_DELAY, 0.0)

    // Радио → YouTube
    val returnToRadio get() = bool(RETURN_TO_RADIO, true)

    // Запись эфира (ключи как на ПК)
    val recordDir get() = string(RECORD_DIR, "")                       // "" — Музыка/RadioFill DL/Записи; иначе content://… (папка SAF)
    val recordMode get() = string(RECORD_MODE, "songs")                // full | songs | starred
    val recordFormat get() = string(RECORD_FORMAT, "original")         // original | mp3 | flac | opus
    val recordSongTemplate get() = string(RECORD_SONG_TEMPLATE, "{artist} - {title}")
    val recordFullTemplate get() = string(RECORD_FULL_TEMPLATE, "{station} {date} {time}")
    val recordMinSong get() = int(RECORD_MIN_SONG, 60)                 // с: короче — реклама/джингл
    val recordOffset get() = double(RECORD_OFFSET, 0.0)                // с: сдвиг точки разреза
    val recordIncomplete get() = string(RECORD_INCOMPLETE, "mark")     // mark | delete | keep
    val recordDuplicates get() = string(RECORD_DUPLICATES, "skip")     // skip | number
    val recordMaxMinutes get() = int(RECORD_MAX_MINUTES, 0)
    val recordMaxMb get() = int(RECORD_MAX_MB, 0)
    val recordMaxSessions get() = int(RECORD_MAX_SESSIONS, 3).coerceIn(1, 5)

    // Уведомления о смене песни (§9.2)
    val notifyEnabled get() = bool(NOTIFY_ENABLED, false)
    val notifyWhen get() = string(NOTIFY_WHEN, "hidden")               // always | hidden (приложение свёрнуто)
    val notifyRadioOnly get() = bool(NOTIFY_RADIO_ONLY, false)
    val notifyFavOnly get() = bool(NOTIFY_FAV_ONLY, false)
    val notifySound get() = bool(NOTIFY_SOUND, false)
    val notifyRecord get() = bool(NOTIFY_RECORD, true)                 // песня сохранена из записи

    // Воспроизведение (§9.1)
    val duckMode get() = string(DUCK_MODE, "duck")                     // duck | pause — короткие звуки других приложений
    val resumeOnHeadphones get() = bool(RESUME_HEADPHONES, false)

    // Будильник
    val alarmSnoozeMin get() = int(ALARM_SNOOZE, 10).coerceIn(1, 60)

    companion object {
        const val THEME = "s.theme"
        const val LANGUAGE = "s.language"
        const val VOLUME_CURVE = "s.volumeCurve"
        const val FADE = "s.fadeEnabled"
        const val VOLUME_KEYS = "s.volumeKeysApp"
        const val RECONNECT = "s.reconnect"
        const val START_LAST = "s.startLastStation"
        const val COUNTRY = "s.country"
        const val SEARCH_HISTORY = "search_history"
        const val VOLUME = "volume"
        const val MUTED = "muted"
        const val LAST_STATION = "last_station"
        const val LAST_TRACK = "last_track"
        const val LAST_KIND = "last_kind"                // radio | yt
        const val YT_QUALITY_WIFI = "yt.qualityWifi"
        const val YT_QUALITY_MOBILE = "yt.qualityMobile"
        const val YT_EXTRACTOR = "yt.extractorFirst"
        const val YT_MIX = "yt.infiniteMix"
        const val YT_REMEMBER_POS = "yt.rememberPosition"
        const val YT_CACHE_MB = "yt.cacheMb"
        const val YT_AUTO_UPDATE = "yt.autoUpdate"
        const val YT_LAST_UPDATE = "yt.lastUpdate"
        const val APP_AUTO_UPDATE = "s.appAutoUpdate"
        const val APP_LAST_CHECK = "app.lastUpdateCheck"
        const val LYRICS_MODE = "lyrics.mode"                // words | lines
        const val LYRICS_FONT = "lyrics.fontSize"            // sp, 16…40
        const val LYRICS_BLUR = "lyrics.blurCover"
        const val LYRICS_RADIO_DELAY = "lyrics.radioDelay"   // с: на сколько звук радио отстаёт от смены названия
        const val LYRICS_STATION_DELAY = "lyrics.delay."     // + uuid станции
        const val RETURN_TO_RADIO = "s.returnToRadio"
        const val RECORD_DIR = "s.recordDir"
        const val RECORD_MODE = "s.recordMode"
        const val RECORD_FORMAT = "s.recordFormat"
        const val RECORD_SONG_TEMPLATE = "s.recordSongTemplate"
        const val RECORD_FULL_TEMPLATE = "s.recordFullTemplate"
        const val RECORD_MIN_SONG = "s.recordMinSong"
        const val RECORD_OFFSET = "s.recordOffset"
        const val RECORD_INCOMPLETE = "s.recordIncomplete"
        const val RECORD_DUPLICATES = "s.recordDuplicates"
        const val RECORD_MAX_MINUTES = "s.recordMaxMinutes"
        const val RECORD_MAX_MB = "s.recordMaxMb"
        const val RECORD_MAX_SESSIONS = "s.recordMaxSessions"
        const val NOTIFY_ENABLED = "s.notifyEnabled"
        const val NOTIFY_WHEN = "s.notifyWhen"
        const val NOTIFY_RADIO_ONLY = "s.notifyRadioOnly"
        const val NOTIFY_FAV_ONLY = "s.notifyFavOnly"
        const val NOTIFY_SOUND = "s.notifySound"
        const val NOTIFY_RECORD = "s.notifyRecord"
        const val DUCK_MODE = "s.duckMode"
        const val RESUME_HEADPHONES = "s.resumeOnHeadphones"
        const val ALARM_SNOOZE = "s.alarmSnoozeMin"

        fun systemCountry(): String = Locale.getDefault().country.uppercase().ifBlank { "US" }

        fun encode(v: Any?): String = when (v) {
            null -> "null"
            is String -> JSONObject.quote(v)
            is Boolean, is Number -> v.toString()
            is List<*> -> JSONArray(v).toString()
            is JSONObject, is JSONArray -> v.toString()
            else -> JSONObject.quote(v.toString())
        }

        fun decode(s: String): Any? = runCatching {
            when (val v = JSONTokener(s).nextValue()) {
                JSONObject.NULL -> null
                is JSONArray -> (0 until v.length()).map { v.opt(it) }
                else -> v
            }
        }.getOrNull()
    }
}
