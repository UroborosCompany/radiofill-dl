package com.radiofill.dl.feature.youtube

import org.json.JSONArray
import org.json.JSONObject

/**
 * Разбор ответов InnerTube (YouTube Music, клиент WEB_REMIX).
 *
 * Разбираем по ссылкам внутри элемента (watchEndpoint / browseEndpoint + pageType), а не по номерам колонок:
 * YouTube регулярно добавляет и переставляет колонки (так в ноябре 2026 сломался поиск в ytmusicapi 1.12.4).
 */
object YtParser {

    // ------------------------------------------------------------------ навигация по JSON

    /** `obj.at("a", "b", 0, "c")` — безопасный путь по JSON; null, если чего-то нет. */
    fun Any?.at(vararg path: Any): Any? {
        var cur: Any? = this
        for (p in path) {
            cur = when {
                cur is JSONObject && p is String -> cur.opt(p)
                cur is JSONArray && p is Int -> if (p >= 0 && p < cur.length()) cur.opt(p) else if (p < 0 && cur.length() + p >= 0) cur.opt(cur.length() + p) else null
                else -> null
            }
            if (cur == null || cur == JSONObject.NULL) return null
        }
        return cur
    }

    fun Any?.obj(vararg path: Any): JSONObject? = at(*path) as? JSONObject
    fun Any?.arr(vararg path: Any): JSONArray? = at(*path) as? JSONArray
    fun Any?.str(vararg path: Any): String = (at(*path) as? String).orEmpty()

    fun JSONArray?.objects(): List<JSONObject> = if (this == null) emptyList() else (0 until length()).mapNotNull { optJSONObject(it) }

    /** Текст из `{runs:[{text}]}` или `{simpleText}`. */
    fun text(o: JSONObject?): String {
        if (o == null) return ""
        o.optString("simpleText").takeIf { it.isNotEmpty() }?.let { return it }
        return o.optJSONArray("runs").objects().joinToString("") { it.optString("text") }
    }

    fun runs(o: JSONObject?): List<JSONObject> = o?.optJSONArray("runs").objects()

    fun pageType(nav: JSONObject?): String =
        nav.str("browseEndpoint", "browseEndpointContextSupportedConfigs", "browseEndpointContextMusicConfig", "pageType")

    fun browseId(nav: JSONObject?): String = nav.str("browseEndpoint", "browseId")

    fun videoType(watch: JSONObject?): String =
        watch.str("watchEndpointMusicSupportedConfigs", "watchEndpointMusicConfig", "musicVideoType")

    // ------------------------------------------------------------------ обложки

    private val GOOGLE_SIZE = Regex("""=w\d+-h\d+[^/]*$""")

    fun resize(url: String, size: Int): String =
        if (url.contains("googleusercontent.com") && GOOGLE_SIZE.containsMatchIn(url)) url.replace(GOOGLE_SIZE, "=w$size-h$size-l90-rj")
        else if (url.startsWith("//")) "https:$url" else url

    /** (маленькая ~226px, большая ~544px) из любого места, где есть thumbnails. */
    fun thumbs(o: JSONObject?): Pair<String, String> {
        val list = findThumbs(o)
        if (list.isEmpty()) return "" to ""
        val sorted = list.sortedBy { it.optInt("width") }
        val small = (sorted.firstOrNull { it.optInt("width") >= 110 } ?: sorted.last()).optString("url")
        val big = sorted.last().optString("url")
        return resize(small, 226) to resize(big, 544)
    }

    private fun findThumbs(o: JSONObject?): List<JSONObject> {
        if (o == null) return emptyList()
        o.optJSONArray("thumbnails")?.let { return it.objects().filter { t -> t.optString("url").isNotBlank() } }
        for (k in listOf("thumbnail", "thumbnailRenderer", "musicThumbnailRenderer", "croppedSquareThumbnailRenderer", "foregroundThumbnail")) {
            o.optJSONObject(k)?.let { inner -> findThumbs(inner).takeIf { it.isNotEmpty() }?.let { return it } }
        }
        return emptyList()
    }

    // ------------------------------------------------------------------ разбор подписи

    private val TYPE_WORDS = setOf(
        "song", "video", "episode", "track", "single", "ep", "album", "artist", "playlist", "podcast", "profile", "composition",
        "песня", "видео", "эпизод", "трек", "сингл", "альбом", "исполнитель", "плейлист", "подкаст", "профиль", "композиция", "выпуск",
    )
    // без \b: в Java он не видит границ кириллических слов
    private val COUNT = Regex("""\d.*?(views?|plays?|просмотр|прослушиван|подписчик|subscribers?|слушател|listeners?|monthly)""", setOf(RegexOption.IGNORE_CASE))
    private val YEAR = Regex("""^(19|20)\d{2}$""")

    private fun isSep(s: String) = s.trim().let { it.isEmpty() || it == "•" || it == "·" || it == "," || it == "&" || it == "и" }

    data class Meta(
        val artists: List<Pair<String, String>>,   // (имя, browseId)
        val album: String, val albumId: String,
        val durationSec: Int, val year: String, val plain: List<String>, val first: String,
    ) {
        val artist get() = artists.joinToString(", ") { it.first }
        val artistId get() = artists.firstOrNull { it.second.isNotEmpty() }?.second.orEmpty()
    }

    /** Разбор строки вида «Песня • Кино • Группа крови • 4:45» на части по ссылкам. */
    fun meta(runList: List<JSONObject>): Meta {
        val artists = mutableListOf<Pair<String, String>>()
        var album = ""; var albumId = ""; var dur = 0; var year = ""
        val plain = mutableListOf<String>()
        for (r in runList) {
            val t = r.optString("text")
            val nav = r.optJSONObject("navigationEndpoint")
            val pt = pageType(nav)
            when {
                pt == "MUSIC_PAGE_TYPE_ARTIST" || pt == "MUSIC_PAGE_TYPE_USER_CHANNEL" -> artists += t to browseId(nav)
                pt == "MUSIC_PAGE_TYPE_ALBUM" -> { album = t; albumId = browseId(nav) }
                isSep(t) -> Unit
                Track.isDuration(t) -> dur = Track.parseDuration(t)
                YEAR.matches(t.trim()) -> year = t.trim()
                COUNT.containsMatchIn(t) -> Unit
                else -> plain += t.trim()
            }
        }
        val first = plain.firstOrNull().orEmpty()
        // без ссылок на исполнителя (видео с канала без страницы): берём первый «простой» текст, пропуская тип
        if (artists.isEmpty()) {
            plain.firstOrNull { it.lowercase() !in TYPE_WORDS }?.let { artists += it to "" }
        }
        return Meta(artists, album, albumId, dur, year, plain, first)
    }

    // ------------------------------------------------------------------ элементы

    /** Строка списка (поиск, треклист альбома/плейлиста, топ исполнителя, чарты). */
    fun listItem(r: JSONObject, ctx: YtPage? = null): YtItem? {
        if (r.optString("musicItemRendererDisplayPolicy") == "MUSIC_ITEM_RENDERER_DISPLAY_POLICY_GREY_OUT") return null
        val cols = r.optJSONArray("flexColumns").objects().map { it.optJSONObject("musicResponsiveListItemFlexColumnRenderer").obj("text") }
        val titleRuns = runs(cols.getOrNull(0))
        val title = titleRuns.joinToString("") { it.optString("text") }.trim()
        val rest = cols.drop(1).flatMap { c -> runs(c) + listOf(JSONObject().put("text", " • ")) }
        val m = meta(rest)
        val (small, big) = thumbs(r.optJSONObject("thumbnail"))
        val fixed = r.optJSONArray("fixedColumns").objects()
            .map { text(it.obj("musicResponsiveListItemFixedColumnRenderer", "text")) }
        val dur = m.durationSec.takeIf { it > 0 } ?: fixed.firstNotNullOfOrNull { Track.parseDuration(it).takeIf { s -> s > 0 } } ?: 0

        val nav = r.optJSONObject("navigationEndpoint")
        val watch = titleRuns.firstOrNull()?.obj("navigationEndpoint", "watchEndpoint")
            ?: r.obj("overlay", "musicItemThumbnailOverlayRenderer", "content", "musicPlayButtonRenderer", "playNavigationEndpoint", "watchEndpoint")
        val videoId = watch.str("videoId").ifEmpty { r.str("playlistItemData", "videoId") }

        if (nav != null && browseId(nav).isNotEmpty()) {
            val bid = browseId(nav)
            return when (pageType(nav)) {
                "MUSIC_PAGE_TYPE_ALBUM" -> YtItem.Album(
                    bid, title, m.artist, m.artistId, m.year, m.plain.firstOrNull { it.lowercase() in TYPE_WORDS }.orEmpty(), small, big,
                )
                "MUSIC_PAGE_TYPE_ARTIST" ->
                    YtItem.Artist(bid, title, rest.map { it.optString("text") }.filter { COUNT.containsMatchIn(it) }.joinToString(" · "), small, big)
                "MUSIC_PAGE_TYPE_PLAYLIST" -> YtItem.Playlist(
                    bid.removePrefix("VL"), title, m.plain.filter { it.lowercase() !in TYPE_WORDS }.joinToString(" · ")
                        .ifBlank { m.artist }, small, big,
                )
                else -> null
            }
        }
        if (videoId.isEmpty() || title.isEmpty()) return null
        val vt = videoType(watch)
        if (vt.contains("PODCAST")) return null          // выпуски подкастов — не музыка
        val artist = m.artist.ifBlank { ctx?.artist.orEmpty() }
        val artistId = m.artistId.ifBlank { ctx?.artistId.orEmpty() }
        return YtItem.TrackItem(
            Track(
                videoId = videoId, title = title, artist = artist, artistId = artistId,
                album = m.album.ifBlank { if (ctx?.kind == YtPage.Kind.ALBUM) ctx.title else "" },
                albumId = m.albumId.ifBlank { if (ctx?.kind == YtPage.Kind.ALBUM) ctx.id else "" },
                durationSec = dur,
                thumb = small.ifBlank { if (ctx?.kind == YtPage.Kind.ALBUM) ctx.thumb else "" },
                cover = big.ifBlank { if (ctx?.kind == YtPage.Kind.ALBUM) ctx.cover else "" },
                isVideo = vt.isNotEmpty() && vt != "MUSIC_VIDEO_TYPE_ATV",
                explicit = r.toString().contains("MUSIC_EXPLICIT_BADGE"),
            ),
        )
    }

    /** Карточка (главная, карусели исполнителя, чарты). */
    fun twoRow(r: JSONObject): YtItem? {
        val title = text(r.optJSONObject("title")).trim()
        if (title.isEmpty()) return null
        val subRuns = runs(r.optJSONObject("subtitle"))
        val subtitle = text(r.optJSONObject("subtitle"))
        val m = meta(subRuns)
        val (small, big) = thumbs(r.optJSONObject("thumbnailRenderer"))
        val nav = r.optJSONObject("navigationEndpoint")
        nav?.optJSONObject("watchEndpoint")?.let { w ->
            val vid = w.optString("videoId")
            if (vid.isEmpty()) return null
            val pl = w.optString("playlistId")
            // карточка «плейлист / микс», открывающаяся сразу в плеере
            if (pl.startsWith("RD") && !pl.startsWith("RDAMVM")) return YtItem.Playlist(pl, title, subtitle, small, big)
            val vt = videoType(w)
            return YtItem.TrackItem(
                Track(vid, title, m.artist, m.artistId, m.album, m.albumId, m.durationSec, small, big,
                    isVideo = vt.isNotEmpty() && vt != "MUSIC_VIDEO_TYPE_ATV"),
            )
        }
        val bid = browseId(nav)
        if (bid.isEmpty()) return null
        return when (pageType(nav)) {
            "MUSIC_PAGE_TYPE_ALBUM" -> YtItem.Album(
                bid, title, m.artist, m.artistId, m.year, m.plain.firstOrNull { it.lowercase() in TYPE_WORDS }.orEmpty(), small, big,
            )
            "MUSIC_PAGE_TYPE_ARTIST" -> YtItem.Artist(bid, title, subtitle, small, big)
            "MUSIC_PAGE_TYPE_PLAYLIST" -> YtItem.Playlist(bid.removePrefix("VL"), title, subtitle, small, big)
            else -> null
        }
    }

    /** Трек из очереди «Далее» (/next): микс, похожие, плейлист в порядке воспроизведения. */
    fun panelVideo(o: JSONObject): Track? {
        val r = o.optJSONObject("playlistPanelVideoRenderer")
            ?: o.obj("playlistPanelVideoWrapperRenderer", "primaryRenderer", "playlistPanelVideoRenderer") ?: return null
        if (r.has("unplayableText")) return null
        val vid = r.optString("videoId").ifEmpty { r.str("navigationEndpoint", "watchEndpoint", "videoId") }
        if (vid.isEmpty()) return null
        val m = meta(runs(r.optJSONObject("longBylineText") ?: r.optJSONObject("shortBylineText")))
        val (small, big) = thumbs(r.optJSONObject("thumbnail"))
        val vt = videoType(r.obj("navigationEndpoint", "watchEndpoint"))
        return Track(
            videoId = vid, title = text(r.optJSONObject("title")), artist = m.artist, artistId = m.artistId,
            album = m.album, albumId = m.albumId,
            durationSec = Track.parseDuration(text(r.optJSONObject("lengthText"))),
            thumb = small, cover = big, isVideo = vt.isNotEmpty() && vt != "MUSIC_VIDEO_TYPE_ATV",
            explicit = r.toString().contains("MUSIC_EXPLICIT_BADGE"),
        )
    }

    fun anyItem(o: JSONObject, ctx: YtPage? = null): YtItem? = runCatching {
        o.optJSONObject("musicResponsiveListItemRenderer")?.let { return@runCatching listItem(it, ctx) }
        o.optJSONObject("musicTwoRowItemRenderer")?.let { return@runCatching twoRow(it) }
        o.optJSONObject("musicNavigationButtonRenderer")?.let { b ->
            val nav = b.optJSONObject("clickCommand")
            val params = nav.str("browseEndpoint", "params")
            if (params.isEmpty()) return@runCatching null
            return@runCatching YtItem.Mood(params, text(b.optJSONObject("buttonText")), b.optJSONObject("solid")?.optLong("leftStripeColor", 0) ?: 0, browseId(nav))
        }
        null
    }.getOrNull()

    fun <T : YtItem> List<T>.distinctItems(): List<T> = distinctBy { it.key }

    // ------------------------------------------------------------------ полки

    /** Полки из `sectionListRenderer.contents` (главная, исполнитель, подборки, чарты). */
    fun shelves(contents: JSONArray?, ctx: YtPage? = null): List<Shelf> {
        val out = mutableListOf<Shelf>()
        for (s in contents.objects()) {
            val key = s.keys().asSequence().firstOrNull() ?: continue
            val r = s.optJSONObject(key) ?: continue
            when (key) {
                "musicShelfRenderer", "musicPlaylistShelfRenderer" -> {
                    val items = r.optJSONArray("contents").objects().mapNotNull { anyItem(it, ctx) }.distinctItems()
                    val titleNav = runs(r.optJSONObject("title")).firstOrNull()?.optJSONObject("navigationEndpoint")
                    val more = browseId(titleNav).ifEmpty { browseId(r.obj("bottomEndpoint")) }
                    if (items.isNotEmpty()) out += Shelf(text(r.optJSONObject("title")), items, more)
                }
                // новый формат поиска (ноябрь 2026): плоский список, каждый элемент в своём itemSectionRenderer
                "itemSectionRenderer" -> {
                    val items = r.optJSONArray("contents").objects().mapNotNull { anyItem(it, ctx) }
                    if (items.isEmpty()) continue
                    val prev = out.lastOrNull()
                    if (prev != null && prev.title.isEmpty()) out[out.lastIndex] = prev.copy(items = (prev.items + items).distinctItems())
                    else out += Shelf("", items)
                }
                "musicCardShelfRenderer" -> {
                    cardTop(r)?.let { out += Shelf(TOP, listOf(it)) }
                    val items = r.optJSONArray("contents").objects().mapNotNull { anyItem(it, ctx) }.distinctItems()
                    if (items.isNotEmpty()) out += Shelf("", items)
                }
                "musicCarouselShelfRenderer", "musicImmersiveCarouselShelfRenderer" -> {
                    val h = r.obj("header", "musicCarouselShelfBasicHeaderRenderer") ?: r.obj("header", "musicImmersiveCarouselShelfBasicHeaderRenderer")
                    val items = r.optJSONArray("contents").objects().mapNotNull { anyItem(it, ctx) }.distinctItems()
                    val moreNav = h.obj("moreContentButton", "buttonRenderer", "navigationEndpoint")
                    if (items.isNotEmpty()) {
                        out += Shelf(text(h?.optJSONObject("title")), items, browseId(moreNav), moreNav.str("browseEndpoint", "params"))
                    }
                }
                "gridRenderer" -> {
                    val items = r.optJSONArray("items").objects().mapNotNull { anyItem(it, ctx) }.distinctItems()
                    if (items.isNotEmpty()) out += Shelf(text(r.obj("header", "gridHeaderRenderer", "title")), items)
                }
            }
        }
        return out
    }

    const val TOP = "\u0000top"

    /** Карточка «Лучший результат» в поиске. */
    fun cardTop(r: JSONObject): YtItem? {
        val titleRun = runs(r.optJSONObject("title")).firstOrNull() ?: return null
        val title = titleRun.optString("text")
        val nav = titleRun.optJSONObject("navigationEndpoint")
        val m = meta(runs(r.optJSONObject("subtitle")))
        val (small, big) = thumbs(r.optJSONObject("thumbnail"))
        nav?.optJSONObject("watchEndpoint")?.let { w ->
            val vt = videoType(w)
            if (vt.contains("PODCAST")) return null
            return YtItem.TrackItem(Track(w.optString("videoId"), title, m.artist, m.artistId, m.album, m.albumId, m.durationSec, small, big,
                isVideo = vt.isNotEmpty() && vt != "MUSIC_VIDEO_TYPE_ATV"))
        }
        val bid = browseId(nav)
        return when (pageType(nav)) {
            "MUSIC_PAGE_TYPE_ALBUM" -> YtItem.Album(bid, title, m.artist, m.artistId, m.year, m.first, small, big)
            "MUSIC_PAGE_TYPE_ARTIST" -> YtItem.Artist(bid, title, text(r.optJSONObject("subtitle")), small, big)
            "MUSIC_PAGE_TYPE_PLAYLIST" -> YtItem.Playlist(bid.removePrefix("VL"), title, text(r.optJSONObject("subtitle")), small, big)
            else -> null
        }
    }

    /** Токен продолжения (старый nextContinuationData или новый continuationItemRenderer). */
    fun continuation(o: JSONObject?): String {
        o.str("continuations", 0, "nextContinuationData", "continuation").takeIf { it.isNotEmpty() }?.let { return it }
        o.str("continuations", 0, "nextRadioContinuationData", "continuation").takeIf { it.isNotEmpty() }?.let { return it }
        val items = o?.optJSONArray("contents") ?: o?.optJSONArray("continuationItems")
        val last = items?.let { it.optJSONObject(it.length() - 1) }
        return last.str("continuationItemRenderer", "continuationEndpoint", "continuationCommand", "token")
    }

    // ------------------------------------------------------------------ ссылки

    private val VID = Regex("^[A-Za-z0-9_-]{11}$")
    private val HOST = Regex("""^(https?://)?([\w-]+\.)*(youtube\.com|youtu\.be|youtube-nocookie\.com)/""", RegexOption.IGNORE_CASE)

    /** youtube.com / youtu.be / music.youtube.com → что открыть (или null). Как parse_link на ПК. */
    fun parseLink(raw: String?): YtLink? {
        // «Поделиться» из YouTube присылает «Название https://youtu.be/…» — берём ссылку из текста
        val text0 = raw?.trim().orEmpty()
        val text = Regex("""https?://\S+""").find(text0)?.value ?: text0
        if (text.isEmpty() || text.contains(' ') || !HOST.containsMatchIn(text)) return null
        val uri = runCatching { java.net.URI(if ("://" in text) text else "https://$text") }.getOrNull() ?: return null
        val host = uri.host.orEmpty().lowercase()
        val path = uri.rawPath.orEmpty().ifEmpty { "/" }
        val qs = uri.rawQuery.orEmpty().split('&').mapNotNull {
            val i = it.indexOf('='); if (i <= 0) null else it.substring(0, i) to java.net.URLDecoder.decode(it.substring(i + 1), "UTF-8")
        }.toMap()
        val parts = path.split('/').filter { it.isNotEmpty() }
        var vid = when {
            host.endsWith("youtu.be") -> parts.firstOrNull().orEmpty()
            path.startsWith("/watch") -> qs["v"].orEmpty()
            parts.firstOrNull() in setOf("shorts", "live", "embed") -> parts.getOrNull(1).orEmpty()
            else -> ""
        }
        val list = qs["list"].orEmpty()
        if (path.startsWith("/browse/MPRE")) return YtLink(YtLink.Type.ALBUM, parts[1])
        if (path.startsWith("/channel/UC")) return YtLink(YtLink.Type.ARTIST, parts[1])
        if (path.startsWith("/playlist") && list.isNotEmpty()) return YtLink(YtLink.Type.PLAYLIST, list)
        if (!VID.matches(vid)) vid = ""
        if (vid.isNotEmpty()) return YtLink(YtLink.Type.VIDEO, vid, list)
        if (list.isNotEmpty()) return YtLink(YtLink.Type.PLAYLIST, list)
        return null
    }
}
