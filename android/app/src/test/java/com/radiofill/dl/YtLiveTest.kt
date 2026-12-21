package com.radiofill.dl

import com.radiofill.dl.feature.youtube.AudioQuality
import com.radiofill.dl.feature.youtube.NewPipeAudioExtractor
import com.radiofill.dl.feature.youtube.YtClient
import com.radiofill.dl.feature.youtube.YtItem
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.Request
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.BeforeClass
import org.junit.Test
import java.util.concurrent.TimeUnit

/** Живая проверка YouTube (пропускается без интернета): каталог, продолжения, ссылка на звук через NewPipe. */
class YtLiveTest {
    companion object {
        private val http = OkHttpClient.Builder().connectTimeout(10, TimeUnit.SECONDS).readTimeout(20, TimeUnit.SECONDS).build()
        private var online = false

        @BeforeClass @JvmStatic
        fun check() {
            online = runCatching {
                http.newCall(Request.Builder().url("https://music.youtube.com/").head().build()).execute().use { it.code < 500 }
            }.getOrDefault(false)
        }
    }

    private val yt = YtClient(http, { "ru" }, { "DE" })

    @Test
    fun searchAndPages() = runBlocking {
        assumeTrue(online)
        val all = yt.searchAll("Кино Группа крови")
        assertTrue(all.tracks.isNotEmpty() || all.top != null)
        val songs = yt.search("Кино", YtClient.Filter.SONGS)
        assertTrue(songs.items.size >= 10)
        val more = yt.search("Кино", YtClient.Filter.SONGS, songs.next)
        assertTrue("вторая страница поиска", more.items.isNotEmpty())
        val album = all.albums.firstOrNull() ?: return@runBlocking
        val page = yt.album(album.browseId)
        assertTrue(page.tracks.isNotEmpty())
    }

    @Test
    fun longPlaylistContinues() = runBlocking {
        assumeTrue(online)
        val pl = yt.search("top 500 songs of all time", YtClient.Filter.PLAYLISTS).items.filterIsInstance<YtItem.Playlist>().first()
        val page = yt.playlist(pl.id, limit = 250)
        assertTrue("больше одной страницы (${page.tracks.size})", page.tracks.size > 100)
    }

    /** A4: текст песни — LRCLIB (синхронный) и YouTube Music (простой, с указанием источника). */
    @Test
    fun lyricsSources() = runBlocking {
        assumeTrue(online)
        val svc = com.radiofill.dl.feature.lyrics.LyricsService(
            object : com.radiofill.dl.core.data.LyricsDao {
                val m = HashMap<String, com.radiofill.dl.core.data.LyricsCacheRow>()
                override suspend fun get(key: String) = m[key]
                override suspend fun put(row: com.radiofill.dl.core.data.LyricsCacheRow) { m[row.key] = row }
                override suspend fun setOffset(key: String, offset: Double) = 0
                override suspend fun clearPlain() {}
                override suspend fun clearData() {}
                override suspend fun trim() {}
            },
            com.radiofill.dl.feature.lyrics.Lrclib(http, "RadioFillDL-Android-test v0 (unit test)"), yt,
        )
        val res = svc.lookup(com.radiofill.dl.feature.lyrics.LyricsRequest("Bohemian Rhapsody", "Queen", duration = 355.0))
        assertTrue("LRCLIB: $res", res is com.radiofill.dl.feature.lyrics.LyricsService.Result.Ready)
        val m = com.radiofill.dl.feature.lyrics.LyricsService.buildModel((res as com.radiofill.dl.feature.lyrics.LyricsService.Result.Ready).raw, 355.0)
        assertTrue(m.synced && m.lines.size > 20)
        val y = yt.lyrics("fJ9rUzIMcZQ")
        assertTrue("YouTube Music: $y", y != null && y.text.contains("real life", ignoreCase = true))
        assertTrue(y!!.source.isNotBlank())
    }

    @Test
    fun radioContinues() = runBlocking {
        assumeTrue(online)
        val r = yt.radio("xtxjm7ciwmc")
        assertTrue(r.tracks.size >= 20)
        val r2 = yt.radio("xtxjm7ciwmc", continuation = r.continuation)
        assertTrue("бесконечный микс: следующая порция", r2.tracks.isNotEmpty())
        val home = yt.home()
        assertTrue(home.size >= 3)
    }

    @Test
    fun newPipeAudio() = runBlocking {
        assumeTrue(online)
        val ex = NewPipeAudioExtractor(http, { "ru" }, { "DE" })
        val s = ex.extract("xtxjm7ciwmc", AudioQuality.HIGH)
        assertTrue(s.url.contains("googlevideo"))
        assertTrue(s.mime.contains("webm"))
        assertTrue(s.expiresAt > System.currentTimeMillis())
        val n = ex.extract("xtxjm7ciwmc", AudioQuality.NORMAL)
        assertTrue(n.mime.contains("mp4"))
        val code = http.newCall(Request.Builder().url(s.url).header("Range", "bytes=0-1023").build()).execute().use { it.code }
        assertTrue("googlevideo отдаёт звук: $code", code == 206 || code == 200)
    }
}
