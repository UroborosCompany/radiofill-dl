package com.radiofill.dl.feature.youtube

import com.radiofill.dl.feature.youtube.YtParser.arr
import com.radiofill.dl.feature.youtube.YtParser.at
import com.radiofill.dl.feature.youtube.YtParser.obj
import com.radiofill.dl.feature.youtube.YtParser.objects
import com.radiofill.dl.feature.youtube.YtParser.str
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.util.Locale

/**
 * Каталог YouTube Music без входа в аккаунт: внутренний API InnerTube (клиент WEB_REMIX).
 * Поиск, альбомы, исполнители, плейлисты, главная, настроения и жанры, чарты, бесконечный микс.
 */
class YtClient(
    private val http: OkHttpClient,
    private val lang: () -> String = { Locale.getDefault().language },
    private val country: () -> String = { Locale.getDefault().country.ifBlank { "US" } },
) {
    @Volatile private var visitorData = ""

    enum class Filter(val params: String) {
        SONGS("EgWKAQIIAWoMEA4QChADEAQQCRAF"),
        VIDEOS("EgWKAQIQAWoMEA4QChADEAQQCRAF"),
        ALBUMS("EgWKAQIYAWoMEA4QChADEAQQCRAF"),
        ARTISTS("EgWKAQIgAWoMEA4QChADEAQQCRAF"),
        PLAYLISTS("Eg-KAQwIABAAGAAgACgBMABqChAEEAMQCRAFEAo%3D"),
    }

    data class Paged<T>(val items: List<T>, val next: String = "")

    // ------------------------------------------------------------------ транспорт

    private fun context(): JSONObject {
        val hl = lang().lowercase().take(2).ifBlank { "en" }
        val client = JSONObject().put("clientName", CLIENT_NAME).put("clientVersion", CLIENT_VERSION)
            .put("hl", hl).put("gl", country().uppercase().take(2).ifBlank { "US" })
        if (visitorData.isNotEmpty()) client.put("visitorData", visitorData)
        return JSONObject().put("client", client)
    }

    suspend fun call(endpoint: String, body: JSONObject): JSONObject = withContext(Dispatchers.IO) {
        // продолжения (вторая страница главной и т. п.) работают только с visitorData — берём его заранее
        if (visitorData.isEmpty() && body.has("continuation")) runCatching { post("browse", JSONObject().put("browseId", "FEmusic_home")) }
        post(endpoint, body)
    }

    private fun post(endpoint: String, body: JSONObject): JSONObject {
        body.put("context", context())
        val req = Request.Builder()
            .url("$BASE/youtubei/v1/$endpoint?prettyPrint=false")
            .header("User-Agent", BROWSER_UA)
            .header("Origin", BASE)
            .header("Referer", "$BASE/")
            .header("X-YouTube-Client-Name", "67")
            .header("X-YouTube-Client-Version", CLIENT_VERSION)
            .apply { if (visitorData.isNotEmpty()) header("X-Goog-Visitor-Id", visitorData) }
            .post(body.toString().toRequestBody(JSON))
            .build()
        val text = try {
            http.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) throw YtException("HTTP ${resp.code}", if (resp.code in 400..499) YtException.Kind.UNAVAILABLE else YtException.Kind.NETWORK)
                resp.body.string()
            }
        } catch (e: YtException) {
            throw e
        } catch (e: IOException) {
            throw YtException(e.message ?: "network", YtException.Kind.NETWORK, e)
        }
        val json = try { JSONObject(text) } catch (e: Exception) { throw YtException("bad json", YtException.Kind.PARSE, e) }
        json.str("responseContext", "visitorData").takeIf { it.isNotEmpty() }?.let { visitorData = it }
        return json
    }

    private fun parsing(what: String, block: () -> Unit) = try { block() } catch (e: YtException) { throw e } catch (e: Exception) {
        throw YtException("parse $what: ${e.message}", YtException.Kind.PARSE, e)
    }

    // ------------------------------------------------------------------ поиск

    suspend fun searchAll(query: String): SearchAll {
        val j = call("search", JSONObject().put("query", query))
        val contents = j.arr("contents", "tabbedSearchResultsRenderer", "tabs", 0, "tabRenderer", "content", "sectionListRenderer", "contents")
        val shelves = YtParser.shelves(contents)
        val top = shelves.firstOrNull { it.title == YtParser.TOP }?.items?.firstOrNull()
        val all = shelves.filter { it.title != YtParser.TOP }.flatMap { it.items }
        return SearchAll(
            top = top,
            tracks = all.filterIsInstance<YtItem.TrackItem>().map { it.track }.filter { it.videoId != (top as? YtItem.TrackItem)?.track?.videoId }.distinctBy { it.videoId },
            albums = all.filterIsInstance<YtItem.Album>().filter { it.key != top?.key }.distinctBy { it.key },
            artists = all.filterIsInstance<YtItem.Artist>().filter { it.key != top?.key }.distinctBy { it.key },
            playlists = all.filterIsInstance<YtItem.Playlist>().filter { it.key != top?.key }.distinctBy { it.key },
        )
    }

    suspend fun search(query: String, filter: Filter, continuation: String = ""): Paged<YtItem> {
        val body = if (continuation.isEmpty()) JSONObject().put("query", query).put("params", java.net.URLDecoder.decode(filter.params, "UTF-8"))
        else JSONObject().put("continuation", continuation)
        val j = call("search", body)
        if (continuation.isNotEmpty()) return continuationItems(j)
        val contents = j.arr("contents", "tabbedSearchResultsRenderer", "tabs", 0, "tabRenderer", "content", "sectionListRenderer", "contents")
        val shelf = contents.objects().firstNotNullOfOrNull { it.optJSONObject("musicShelfRenderer") }
        val items = shelf?.optJSONArray("contents").objects().mapNotNull { YtParser.anyItem(it) }
            .ifEmpty { YtParser.shelves(contents).filter { it.title != YtParser.TOP }.flatMap { it.items } }
        return Paged(items.distinctBy { it.key }, YtParser.continuation(shelf))
    }

    /** Элементы и токен из ответа на запрос продолжения (любой из форматов YouTube). */
    private fun continuationItems(j: JSONObject, ctx: YtPage? = null): Paged<YtItem> {
        val cc = j.optJSONObject("continuationContents")
        val inner = cc?.keys()?.asSequence()?.firstOrNull()?.let { cc.optJSONObject(it) }
        val raw: JSONArray? = inner?.optJSONArray("contents")
            ?: j.arr("onResponseReceivedActions", 0, "appendContinuationItemsAction", "continuationItems")
            ?: j.arr("onResponseReceivedCommands", 0, "appendContinuationItemsAction", "continuationItems")
        val items = raw.objects().mapNotNull { YtParser.anyItem(it, ctx) }
        val next = if (inner != null) YtParser.continuation(inner) else YtParser.continuation(JSONObject().put("contents", raw ?: JSONArray()))
        return Paged(items, next)
    }

    // ------------------------------------------------------------------ страницы

    suspend fun album(browseId: String): YtPage {
        val j = call("browse", JSONObject().put("browseId", browseId))
        var page = YtPage(YtPage.Kind.ALBUM, browseId, "")
        parsing("album") {
            val tcb = j.obj("contents", "twoColumnBrowseResultsRenderer") ?: throw YtException("no album", YtException.Kind.UNAVAILABLE)
            page = header(tcb, YtPage.Kind.ALBUM, browseId)
            val shelf = tcb.obj("secondaryContents", "sectionListRenderer", "contents", 0, "musicShelfRenderer")
            val tracks = shelf?.optJSONArray("contents").objects().mapNotNull { (YtParser.anyItem(it, page) as? YtItem.TrackItem)?.track }
            val pl = shelf?.optJSONArray("contents").objects().firstNotNullOfOrNull {
                it.str("musicResponsiveListItemRenderer", "flexColumns", 0, "musicResponsiveListItemFlexColumnRenderer", "text", "runs", 0,
                    "navigationEndpoint", "watchEndpoint", "playlistId").takeIf { s -> s.isNotEmpty() }
            }.orEmpty()
            val others = YtParser.shelves(tcb.arr("secondaryContents", "sectionListRenderer", "contents")).drop(1)
            page = page.copy(tracks = tracks, playlistId = pl, sections = others)
        }
        return page
    }

    /** [id] — с префиксом VL или без. Подгружает все страницы (до [limit] треков). */
    suspend fun playlist(id: String, limit: Int = 1000): YtPage {
        val plain = id.removePrefix("VL")
        // плейлисты-миксы (RD…) не открываются как страница — собираем из очереди «Далее»
        if (plain.startsWith("RD")) {
            val r = radio("", plain)
            return YtPage(YtPage.Kind.PLAYLIST, plain, r.title, tracks = r.tracks, playlistId = plain,
                thumb = r.tracks.firstOrNull()?.thumb.orEmpty(), cover = r.tracks.firstOrNull()?.cover.orEmpty())
        }
        val j = call("browse", JSONObject().put("browseId", "VL$plain"))
        var page = YtPage(YtPage.Kind.PLAYLIST, plain, "")
        var next = ""
        parsing("playlist") {
            val tcb = j.obj("contents", "twoColumnBrowseResultsRenderer") ?: throw YtException("no playlist", YtException.Kind.UNAVAILABLE)
            page = header(tcb, YtPage.Kind.PLAYLIST, plain)
            val sl = tcb.obj("secondaryContents", "sectionListRenderer")
            val shelf = sl.obj("contents", 0, "musicPlaylistShelfRenderer") ?: sl.obj("contents", 0, "musicShelfRenderer")
            val tracks = shelf?.optJSONArray("contents").objects().mapNotNull { (YtParser.anyItem(it) as? YtItem.TrackItem)?.track }
            next = YtParser.continuation(shelf).ifEmpty { YtParser.continuation(sl) }
            page = page.copy(tracks = tracks, playlistId = plain)
        }
        val all = page.tracks.toMutableList()
        var guard = 0
        while (next.isNotEmpty() && all.size < limit && guard++ < 50) {
            val more = continuationItems(call("browse", JSONObject().put("continuation", next)))
            all += more.items.filterIsInstance<YtItem.TrackItem>().map { it.track }
            if (more.items.isEmpty()) break
            next = more.next
        }
        return page.copy(tracks = all.distinctBy { it.videoId }.take(limit))
    }

    private fun header(tcb: JSONObject, kind: YtPage.Kind, id: String): YtPage {
        val h = tcb.obj("tabs", 0, "tabRenderer", "content", "sectionListRenderer", "contents", 0, "musicResponsiveHeaderRenderer")
            ?: tcb.obj("tabs", 0, "tabRenderer", "content", "sectionListRenderer", "contents", 0, "musicEditablePlaylistDetailHeaderRenderer", "header", "musicResponsiveHeaderRenderer")
        val strap = YtParser.meta(YtParser.runs(h?.optJSONObject("straplineTextOne")))
        val (small, big) = YtParser.thumbs(h?.optJSONObject("thumbnail"))
        val desc = YtParser.text(h.obj("description", "musicDescriptionShelfRenderer", "description"))
        val subtitle = YtParser.text(h?.optJSONObject("subtitle"))
        return YtPage(
            kind = kind, id = id, title = YtParser.text(h?.optJSONObject("title")),
            subtitle = listOf(YtParser.text(h?.optJSONObject("straplineTextOne")), subtitle).filter { it.isNotBlank() }.joinToString(" · "),
            label = YtParser.text(h?.optJSONObject("secondSubtitle")),
            thumb = small, cover = big, description = desc,
            artist = strap.artist.ifBlank { YtParser.text(h?.optJSONObject("straplineTextOne")) }, artistId = strap.artistId,
        )
    }

    suspend fun artist(browseId: String): YtPage {
        val j = call("browse", JSONObject().put("browseId", browseId))
        var page = YtPage(YtPage.Kind.ARTIST, browseId, "")
        parsing("artist") {
            val h = j.obj("header", "musicImmersiveHeaderRenderer") ?: j.obj("header", "musicVisualHeaderRenderer")
            val (small, big) = YtParser.thumbs(h?.optJSONObject("thumbnail") ?: h?.optJSONObject("foregroundThumbnail"))
            val radio = h.obj("startRadioButton", "buttonRenderer", "navigationEndpoint", "watchEndpoint")
                ?: h.obj("startRadioButton", "buttonRenderer", "navigationEndpoint", "watchPlaylistEndpoint")
            val title = YtParser.text(h?.optJSONObject("title"))
            page = page.copy(
                title = title, artist = title, artistId = browseId,
                subtitle = YtParser.text(h.obj("monthlyListenerCount")).ifBlank { YtParser.text(h.obj("subscriptionButton", "subscribeButtonRenderer", "subscriberCountText")) },
                thumb = small, cover = big,
                description = YtParser.text(h.obj("description")),
                radioVideoId = radio.str("videoId"), radioPlaylistId = radio.str("playlistId"),
            )
            val contents = j.arr("contents", "singleColumnBrowseResultsRenderer", "tabs", 0, "tabRenderer", "content", "sectionListRenderer", "contents")
            val shelves = YtParser.shelves(contents, page)
            val top = shelves.firstOrNull { s -> s.items.any { it is YtItem.TrackItem } && s.items.all { it is YtItem.TrackItem } }
            page = page.copy(
                tracks = top?.items?.map { (it as YtItem.TrackItem).track }.orEmpty(),
                playlistId = top?.moreBrowseId?.removePrefix("VL").orEmpty(),
                sections = shelves.filter { it !== top },
            )
        }
        return page
    }

    /** Подборка «настроения и жанры» или любая browse-страница из полок. */
    suspend fun browseShelves(browseId: String, params: String = ""): YtPage {
        val body = JSONObject().put("browseId", browseId)
        if (params.isNotEmpty()) body.put("params", params)
        val j = call("browse", body)
        val contents = j.arr("contents", "singleColumnBrowseResultsRenderer", "tabs", 0, "tabRenderer", "content", "sectionListRenderer", "contents")
        val title = YtParser.text(j.obj("header", "musicHeaderRenderer", "title"))
        return YtPage(YtPage.Kind.MOOD, "$browseId|$params", title, sections = YtParser.shelves(contents))
    }

    // ------------------------------------------------------------------ главная

    /** Главная YouTube Music (+ одна подгрузка). */
    suspend fun home(pages: Int = 2): List<Shelf> {
        val j = call("browse", JSONObject().put("browseId", "FEmusic_home"))
        val sl = j.obj("contents", "singleColumnBrowseResultsRenderer", "tabs", 0, "tabRenderer", "content", "sectionListRenderer")
        val out = YtParser.shelves(sl?.optJSONArray("contents")).toMutableList()
        var next = YtParser.continuation(sl)
        var n = 1
        while (next.isNotEmpty() && n++ < pages) {
            val c = runCatching { call("browse", JSONObject().put("continuation", next)) }.getOrNull() ?: break
            val sc = c.obj("continuationContents", "sectionListContinuation") ?: break
            out += YtParser.shelves(sc.optJSONArray("contents"))
            next = YtParser.continuation(sc)
        }
        return out
    }

    suspend fun moods(): List<Shelf> = browseShelves("FEmusic_moods_and_genres").sections

    suspend fun charts(country: String = "ZZ"): List<Shelf> {
        val body = JSONObject().put("browseId", "FEmusic_charts")
            .put("formData", JSONObject().put("selectedValues", JSONArray().put(country)))
        val j = call("browse", body)
        val contents = j.arr("contents", "singleColumnBrowseResultsRenderer", "tabs", 0, "tabRenderer", "content", "sectionListRenderer", "contents")
        return YtParser.shelves(contents)
    }

    // ------------------------------------------------------------------ очередь «Далее» / микс

    data class Radio(val title: String, val tracks: List<Track>, val playlistId: String, val continuation: String, val lyricsBrowseId: String = "", val relatedBrowseId: String = "")

    /**
     * Очередь «Далее»: микс по треку (videoId + RDAMVM…), микс исполнителя (RDEM…) или плейлист.
     * [continuation] — следующая порция того же микса (бесконечный микс).
     */
    suspend fun radio(videoId: String, playlistId: String = "", params: String = "", continuation: String = ""): Radio {
        val pl = playlistId.ifEmpty { "RDAMVM$videoId" }
        val body = JSONObject().put("isAudioOnly", true).put("enablePersistentPlaylistPanel", true).put("tunerSettingValue", "AUTOMIX_SETTING_NORMAL")
            .put("playlistId", pl)
        if (videoId.isNotEmpty()) body.put("videoId", videoId)
        if (params.isNotEmpty()) body.put("params", params)
        if (continuation.isNotEmpty()) body.put("continuation", continuation)
        val j = call("next", body)
        if (continuation.isNotEmpty()) {
            val pc = j.obj("continuationContents", "playlistPanelContinuation")
            val tracks = pc?.optJSONArray("contents").objects().mapNotNull { YtParser.panelVideo(it) }
            return Radio("", tracks, pl, YtParser.continuation(pc))
        }
        val tabs = j.arr("contents", "singleColumnMusicWatchNextResultsRenderer", "tabbedRenderer", "watchNextTabbedResultsRenderer", "tabs")
        val panel = tabs.obj(0, "tabRenderer", "content", "musicQueueRenderer", "content", "playlistPanelRenderer")
        val tracks = panel?.optJSONArray("contents").objects().mapNotNull { YtParser.panelVideo(it) }
        val lyrics = tabs.objects().map { it.str("tabRenderer", "endpoint", "browseEndpoint", "browseId") }.firstOrNull { it.startsWith("MPLY") }.orEmpty()
        val related = tabs.objects().map { it.str("tabRenderer", "endpoint", "browseEndpoint", "browseId") }.firstOrNull { it.startsWith("MPTR") }.orEmpty()
        return Radio(YtParser.text(panel?.optJSONObject("title")) , tracks, panel?.optString("playlistId").orEmpty().ifEmpty { pl },
            YtParser.continuation(panel), lyrics, related)
    }

    /** Один трек по videoId (для ссылок «Поделиться»). */
    suspend fun track(videoId: String): Track? =
        runCatching { radio(videoId).tracks.firstOrNull { it.videoId == videoId } }.getOrNull()

    /** Текст с YouTube Music: [text] и источник («Musixmatch», «LyricFind»). Без входа — только обычный текст, без времени строк. */
    data class Lyrics(val text: String, val source: String)

    suspend fun lyrics(videoId: String): Lyrics? {
        val id = radio(videoId).lyricsBrowseId.ifEmpty { return null }
        val j = call("browse", JSONObject().put("browseId", id))
        val s = j.obj("contents", "sectionListRenderer", "contents", 0, "musicDescriptionShelfRenderer") ?: return null
        val text = YtParser.text(s.optJSONObject("description")).trim()
        if (text.isEmpty()) return null
        val source = YtParser.text(s.optJSONObject("footer")).substringAfter(':', "").trim()
            .ifEmpty { YtParser.text(s.optJSONObject("footer")).trim() }
        return Lyrics(text, source)
    }

    companion object {
        const val BASE = "https://music.youtube.com"
        const val CLIENT_NAME = "WEB_REMIX"
        const val CLIENT_VERSION = "1.20261124.01.00"
        const val BROWSER_UA = "Mozilla/5.0 (Windows NT 10.0; Win64; x64; rv:140.0) Gecko/20100101 Firefox/140.0"
        private val JSON = "application/json".toMediaType()
    }
}
