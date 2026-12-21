package com.radiofill.dl.feature.radio

import android.util.Log
import com.radiofill.dl.core.data.Station
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.TimeUnit

class RadioBrowserException(message: String, cause: Throwable? = null) : IOException(message, cause)

/** Пункт справочника для фильтров: значение, подпись, число станций. */
data class FilterOption(val value: String, val label: String, val count: Int)

/** Подборки → сортировка API (как KIND_ORDER на ПК). */
enum class Collection(val order: String, val reverse: Boolean) {
    TOP("votes", true),
    TRENDING("clicktrend", true),
    MY_COUNTRY("votes", true),
    NEW("changetimestamp", true),
    LISTENING("clicktimestamp", true),
    RANDOM("random", false),
}

data class StationFilter(
    val name: String = "",
    val tag: String = "",
    val countrycode: String = "",
    val language: String = "",
    val codec: String = "",
    val bitrateMin: Int = 0,
) {
    val isEmpty get() = name.isBlank() && tag.isBlank() && countrycode.isBlank() && language.isBlank() &&
        codec.isBlank() && bitrateMin == 0
}

/**
 * Клиент radio-browser.info (порт app/radio/api.py).
 * Зеркала берутся из all.api.radio-browser.info, при сбое — запасной список; запрос пробует до 4 зеркал.
 */
class RadioBrowser(baseClient: OkHttpClient, private val untitled: String) {

    private val http = baseClient.newBuilder()
        .callTimeout(15, TimeUnit.SECONDS)
        .build()

    @Volatile private var servers: List<String>? = null
    @Volatile private var current: String? = null

    private fun discover(): List<String> {
        val found = mutableListOf<String>()
        try {
            http.newCall(Request.Builder().url("https://all.api.radio-browser.info/json/servers").build()).execute().use { r ->
                if (r.isSuccessful) {
                    val arr = JSONArray(r.body.string())
                    for (i in 0 until arr.length()) arr.optJSONObject(i)?.optString("name")?.takeIf { it.isNotBlank() }?.let(found::add)
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "Не удалось получить список зеркал: $e")
        }
        val list = found.distinct().shuffled().toMutableList()
        FALLBACK.forEach { if (it !in list) list += it }
        return list
    }

    private fun ordered(): List<String> {
        val list = servers ?: discover().also { servers = it }
        val cur = current ?: return list
        return listOf(cur) + list.filter { it != cur }
    }

    private suspend fun get(path: String, params: Map<String, String> = emptyMap()): Any = withContext(Dispatchers.IO) {
        var last: Exception? = null
        for (host in ordered().take(4)) {
            try {
                val url: HttpUrl = "https://$host$path".toHttpUrl().newBuilder().apply {
                    params.forEach { (k, v) -> addQueryParameter(k, v) }
                }.build()
                http.newCall(Request.Builder().url(url).header("Accept", "application/json").build()).execute().use { r ->
                    if (!r.isSuccessful) throw IOException("HTTP ${r.code}")
                    val body = r.body.string().trim()
                    current = host
                    return@withContext if (body.startsWith("[")) JSONArray(body) else JSONObject(body)
                }
            } catch (e: Exception) {
                Log.i(TAG, "Зеркало $host недоступно: $e")
                last = e
            }
        }
        throw RadioBrowserException(last?.message ?: "radio-browser", last)
    }

    private fun stations(any: Any): List<Station> {
        val arr = any as? JSONArray ?: return emptyList()
        return (0 until arr.length()).mapNotNull { arr.optJSONObject(it) }
            .filter { it.optString("stationuuid").isNotBlank() }
            .map { Station.fromApi(it, untitled) }
            .filter { it.url.isNotBlank() }
    }

    suspend fun search(
        filter: StationFilter,
        order: String = "votes",
        reverse: Boolean = true,
        offset: Int = 0,
        limit: Int = PAGE,
    ): List<Station> {
        val p = linkedMapOf(
            "hidebroken" to "true",
            "order" to order,
            "reverse" to reverse.toString(),
            "offset" to offset.toString(),
            "limit" to limit.toString(),
        )
        if (filter.name.isNotBlank()) p["name"] = filter.name.trim()
        if (filter.tag.isNotBlank()) p["tag"] = filter.tag
        if (filter.countrycode.isNotBlank()) p["countrycode"] = filter.countrycode
        if (filter.language.isNotBlank()) { p["language"] = filter.language; p["languageExact"] = "true" }
        if (filter.codec.isNotBlank()) p["codec"] = filter.codec
        if (filter.bitrateMin > 0) p["bitrateMin"] = filter.bitrateMin.toString()
        return stations(get("/json/stations/search", p))
    }

    suspend fun browse(kind: Collection, filter: StationFilter, myCountry: String, offset: Int = 0, limit: Int = PAGE): List<Station> {
        val f = if (kind == Collection.MY_COUNTRY && filter.countrycode.isBlank()) filter.copy(countrycode = myCountry) else filter
        return search(f, kind.order, kind.reverse, offset, limit)
    }

    suspend fun byUuid(uuids: List<String>): List<Station> =
        if (uuids.isEmpty()) emptyList() else stations(get("/json/stations/byuuid", mapOf("uuids" to uuids.joinToString(","))))

    suspend fun countries(): List<FilterOption> {
        val arr = get("/json/countries", mapOf("order" to "stationcount", "reverse" to "true", "hidebroken" to "true")) as JSONArray
        return (0 until arr.length()).mapNotNull { arr.optJSONObject(it) }.map {
            FilterOption(it.optString("iso_3166_1").uppercase(), it.optString("name"), it.optInt("stationcount"))
        }.filter { it.value.isNotBlank() && it.label.isNotBlank() && it.count > 0 }
    }

    suspend fun tags(limit: Int = 300): List<FilterOption> = simpleList("/json/tags", limit, minCount = 10) { it.length <= 30 }
    suspend fun languages(limit: Int = 120): List<FilterOption> = simpleList("/json/languages", limit, minCount = 5)
    suspend fun codecs(): List<FilterOption> = simpleList("/json/codecs", 50, minCount = 20) { !it.equals("UNKNOWN", true) }

    private suspend fun simpleList(path: String, limit: Int, minCount: Int, ok: (String) -> Boolean = { true }): List<FilterOption> {
        val arr = get(path, mapOf("order" to "stationcount", "reverse" to "true", "hidebroken" to "true", "limit" to limit.toString())) as JSONArray
        return (0 until arr.length()).mapNotNull { arr.optJSONObject(it) }
            .map { FilterOption(it.optString("name"), it.optString("name"), it.optInt("stationcount")) }
            .filter { it.value.isNotBlank() && it.count >= minCount && ok(it.value) }
    }

    /** Сообщить проекту о запуске станции (просят делать для статистики популярности). */
    suspend fun click(uuid: String) {
        runCatching { get("/json/url/$uuid") }
    }

    companion object {
        private const val TAG = "RadioBrowser"
        const val PAGE = 60
        val FALLBACK = listOf(
            "de1.api.radio-browser.info", "de2.api.radio-browser.info", "fi1.api.radio-browser.info",
            "nl1.api.radio-browser.info", "at1.api.radio-browser.info",
        )
    }
}
