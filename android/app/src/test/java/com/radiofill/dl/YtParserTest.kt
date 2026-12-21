package com.radiofill.dl

import com.radiofill.dl.feature.youtube.AudioExtractor
import com.radiofill.dl.feature.youtube.AudioQuality
import com.radiofill.dl.feature.youtube.AudioStreamUrl
import com.radiofill.dl.feature.youtube.Track
import com.radiofill.dl.feature.youtube.YtClient
import com.radiofill.dl.feature.youtube.YtDlpAudioExtractor
import com.radiofill.dl.feature.youtube.YtException
import com.radiofill.dl.feature.youtube.YtItem
import com.radiofill.dl.feature.youtube.YtLink
import com.radiofill.dl.feature.youtube.YtParser
import com.radiofill.dl.feature.youtube.YtStreams
import kotlinx.coroutines.runBlocking
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/**
 * Разбор ответов YouTube Music. Образцы — настоящие ответы InnerTube (ноябрь 2026, hl=ru, gl=DE),
 * сохранены в src/test/resources/yt/ без служебных полей.
 */
class YtParserTest {

    private fun fixture(name: String) = javaClass.classLoader!!.getResource("yt/$name.json")!!.readText()

    /** Клиент, который вместо сети отдаёт образец по типу запроса. */
    private fun client(pick: (endpoint: String, body: JSONObject) -> String): YtClient {
        val http = OkHttpClient.Builder().addInterceptor(Interceptor { chain ->
            val req = chain.request()
            val buf = Buffer(); req.body?.writeTo(buf)
            val body = JSONObject(buf.readUtf8())
            val endpoint = req.url.pathSegments.last()
            Response.Builder().request(req).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                .body(fixture(pick(endpoint, body)).toResponseBody("application/json".toMediaType())).build()
        }).build()
        return YtClient(http, { "ru" }, { "DE" })
    }

    @Test
    fun searchAllGroupsResultsByKind() = runBlocking {
        val r = client { _, _ -> "all" }.searchAll("кино группа крови")
        val top = r.top as YtItem.TrackItem
        assertEquals("Группа крови", top.track.title)
        assertEquals("Кино", top.track.artist)
        assertEquals(285, top.track.durationSec)
        assertFalse(top.track.isVideo)
        assertTrue(r.albums.any { it.title == "Группа крови" && it.browseId.startsWith("MPRE") && it.year == "1988" && it.artist == "Кино" })
        val kino = r.artists.first { it.title == "Кино" }
        assertTrue(kino.browseId.startsWith("UC"))
        assertTrue(r.tracks.any { it.title == "Пачка сигарет" })
        assertTrue("видео помечены", r.tracks.filter { it.title.contains("Remake") }.all { it.isVideo })
        assertTrue(r.playlists.any { it.title == "Presenting Кино" })
        // выпуски подкастов и профили — не музыка
        assertTrue(r.tracks.none { it.title.contains("Цой жив") })
        assertTrue(r.artists.none { it.title == "Tural" })
    }

    @Test
    fun songsSearchHasArtistAlbumDuration() = runBlocking {
        val r = client { _, b -> assertTrue(b.has("params")); "songs" }.search("кино", YtClient.Filter.SONGS)
        val first = (r.items.first() as YtItem.TrackItem).track
        assertEquals("Группа крови", first.title)
        assertEquals("Кино", first.artist)
        assertEquals("Группа крови", first.album)
        assertTrue(first.albumId.startsWith("MPRE"))
        assertTrue(first.artistId.startsWith("UC"))
        assertEquals(285, first.durationSec)
        assertTrue(first.thumb.contains("w226-h226"))
        assertTrue(first.cover.contains("w544-h544"))
        assertTrue(r.items.size >= 15)
        assertTrue("есть продолжение", r.next.isNotEmpty())
    }

    @Test
    fun albumPage() = runBlocking {
        val p = client { _, _ -> "album" }.album("MPREb_test")
        assertEquals("Группа крови", p.title)
        assertEquals("Кино", p.artist)
        assertTrue(p.artistId.startsWith("UC"))
        assertTrue(p.label, p.label.contains("11"))
        assertEquals(11, p.tracks.size)
        assertTrue(p.playlistId.startsWith("OLAK"))
        p.tracks.forEach {
            assertEquals("Кино", it.artist)
            assertEquals("Группа крови", it.album)
            assertTrue(it.durationSec > 60)
            assertTrue("обложка альбома у треков", it.cover.isNotEmpty())
        }
    }

    @Test
    fun artistPage() = runBlocking {
        val p = client { _, _ -> "artist" }.artist("UCtest")
        assertEquals("Кино", p.title)
        assertTrue(p.tracks.isNotEmpty())
        assertTrue(p.tracks.all { it.artist.isNotEmpty() })
        assertTrue(p.radioPlaylistId.startsWith("RDEM"))
        assertTrue(p.playlistId.startsWith("OLAK"))
        val albums = p.sections.first { s -> s.items.any { it is YtItem.Album } }
        assertTrue(albums.items.size >= 3)
        assertTrue(p.sections.any { s -> s.items.any { it is YtItem.Artist } })   // «Похожие исполнители»
    }

    @Test
    fun playlistPage() = runBlocking {
        val p = client { _, _ -> "playlist" }.playlist("VLPLtest")
        assertEquals("Presenting Кино", p.title)
        assertEquals(25, p.tracks.size)
        assertTrue(p.tracks.all { it.artist.isNotEmpty() && it.durationSec > 0 })
    }

    @Test
    fun homeMoodsCharts() = runBlocking {
        val c = client { ep, b ->
            when (b.optString("browseId")) {
                "FEmusic_moods_and_genres" -> "moods"
                "FEmusic_charts" -> "charts"
                else -> if (ep == "browse") "home" else fail("unexpected $ep").let { "" }
            }
        }
        val home = c.home(pages = 1)
        assertTrue(home.size >= 2)
        assertTrue(home.all { it.title.isNotBlank() && it.items.isNotEmpty() })
        val moods = c.moods()
        assertEquals(2, moods.size)
        val m = moods[0].items[0] as YtItem.Mood
        assertEquals("В дороге", m.title)
        assertTrue(m.params.isNotEmpty())
        assertTrue(m.color != 0L)
        val charts = c.charts()
        assertTrue(charts.any { s -> s.items.any { it is YtItem.Artist } })
    }

    @Test
    fun radioQueue() = runBlocking {
        val r = client { ep, b -> assertEquals("next", ep); assertTrue(b.getString("playlistId").startsWith("RDAMVM")); "next" }.radio("xtxjm7ciwmc")
        assertTrue(r.tracks.size >= 40)
        val t = r.tracks[1]
        assertEquals("Звезда по имени Солнце", t.title)
        assertEquals("Кино", t.artist)
        assertEquals("Легенда", t.album)
        assertEquals(204, t.durationSec)
        assertTrue(r.continuation.isNotEmpty())
        assertTrue(r.lyricsBrowseId.startsWith("MPLY"))
    }

    @Test
    fun parseLinks() {
        fun l(s: String) = YtParser.parseLink(s)
        assertEquals(YtLink(YtLink.Type.VIDEO, "dQw4w9WgXcQ"), l("https://youtu.be/dQw4w9WgXcQ?si=abc"))
        assertEquals(YtLink(YtLink.Type.VIDEO, "dQw4w9WgXcQ"), l("https://www.youtube.com/watch?v=dQw4w9WgXcQ&t=42"))
        assertEquals(YtLink(YtLink.Type.VIDEO, "dQw4w9WgXcQ", "RDAMVMdQw4w9WgXcQ"), l("https://music.youtube.com/watch?v=dQw4w9WgXcQ&list=RDAMVMdQw4w9WgXcQ"))
        assertEquals(YtLink(YtLink.Type.VIDEO, "dQw4w9WgXcQ"), l("https://m.youtube.com/shorts/dQw4w9WgXcQ"))
        assertEquals(YtLink(YtLink.Type.VIDEO, "dQw4w9WgXcQ"), l("youtube.com/live/dQw4w9WgXcQ"))
        assertEquals(YtLink(YtLink.Type.PLAYLIST, "PLabc123"), l("https://music.youtube.com/playlist?list=PLabc123"))
        assertEquals(YtLink(YtLink.Type.ALBUM, "MPREb_xyz"), l("https://music.youtube.com/browse/MPREb_xyz"))
        assertEquals(YtLink(YtLink.Type.ARTIST, "UCabc"), l("https://music.youtube.com/channel/UCabc"))
        // «Поделиться» из приложения YouTube: текст + ссылка
        assertEquals(YtLink(YtLink.Type.VIDEO, "dQw4w9WgXcQ"), l("Rick Astley - Never Gonna Give You Up https://youtu.be/dQw4w9WgXcQ"))
        assertNull(l("кино группа крови"))
        assertNull(l("https://example.com/watch?v=dQw4w9WgXcQ"))
        assertNull(l("https://youtube.com/watch?v=short"))
    }

    @Test
    fun trackJsonMatchesDesktop() {
        val t = Track("abc", "Title", "Artist", "UC1", "Album", "MPRE1", 245, "t", "c", isVideo = false, explicit = true)
        val j = t.toJson()
        listOf("kind", "videoId", "title", "artist", "artistId", "album", "albumId", "duration", "durationSec", "thumb", "cover", "isVideo", "explicit")
            .forEach { assertTrue(it, j.has(it)) }
        assertEquals("4:05", j.getString("duration"))
        assertEquals(t, Track.fromJson(j))
        // строка из ПК-версии (без durationSec, только «duration»)
        val desk = Track.fromJsonString("""{"kind":"track","videoId":"x","title":"T","artist":"A","duration":"1:02:03"}""")!!
        assertEquals(3723, desk.durationSec)
        assertEquals("https://i.ytimg.com/vi/x/mqdefault.jpg", desk.thumbOrDefault)
        assertNull(Track.fromJsonString("""{"title":"no id"}"""))
    }

    @Test
    fun resizeThumbnails() {
        assertEquals(
            "https://lh3.googleusercontent.com/abc=w544-h544-l90-rj",
            YtParser.resize("https://lh3.googleusercontent.com/abc=w60-h60-l90-rj", 544),
        )
        assertEquals("https://i.ytimg.com/vi/x/sddefault.jpg", YtParser.resize("https://i.ytimg.com/vi/x/sddefault.jpg", 544))
    }

    @Test
    fun ytDlpOutput() {
        val out = "[youtube] x: Downloading\n251|webm|123.846|4396891|284|https://rr3---sn.googlevideo.com/videoplayback?expire=1796143240&ei=K\n"
        val s = YtDlpAudioExtractor.parseOutput("x", out)!!
        assertEquals("audio/webm", s.mime)
        assertEquals(123, s.bitrate)
        assertEquals(4396891L, s.contentLength)
        assertEquals(1796143240_000L, s.expiresAt)
        assertEquals(284L, s.durationSec)
        assertNull(YtDlpAudioExtractor.parseOutput("x", "ERROR: Video unavailable"))
    }

    private class FakeEx(override val id: String, val fail: YtException? = null) : AudioExtractor {
        var calls = 0
        override suspend fun extract(videoId: String, quality: AudioQuality): AudioStreamUrl {
            calls++
            fail?.let { throw it }
            return AudioStreamUrl(videoId, "https://g/$id?expire=2000", "audio/webm", 160, 1, 2_000_000, id)
        }
    }

    @Test
    fun streamsFallbackAndCache() = runBlocking {
        val np = FakeEx("newpipe", YtException("sig", YtException.Kind.EXTRACT))
        val dlp = FakeEx("ytdlp")
        var now = 1_000_000L
        val s = YtStreams({ listOf(np, dlp) }, { AudioQuality.HIGH }, { now })
        assertEquals("ytdlp", s.resolve("v").source)          // первый не смог — второй
        assertEquals("ytdlp", s.resolve("v").source)
        assertEquals("кэш до срока", 1, dlp.calls)
        now = 2_000_000L - YtStreams.MARGIN_MS + 1             // ссылка вот-вот истечёт — новая
        s.resolve("v")
        assertEquals(2, dlp.calls)
        s.invalidate("v"); s.resolve("v")
        assertEquals(3, dlp.calls)

        val bad = YtStreams({ listOf(FakeEx("a", YtException("x", YtException.Kind.UNAVAILABLE)), FakeEx("b", YtException("y", YtException.Kind.NETWORK))) }, { AudioQuality.HIGH })
        try { bad.resolve("z"); fail() } catch (e: YtException) { assertEquals("ошибка первого способа", YtException.Kind.UNAVAILABLE, e.kind) }
        assertNotNull(bad.lastError)
    }

    @Test
    fun expiryFromUrl() {
        assertEquals(1796143240_000L, YtStreams.expiryOf("https://x/videoplayback?expire=1796143240&a=b"))
        assertEquals(5 * 3600_000L + 7, YtStreams.expiryOf("https://x/none", now = 7))
    }
}
