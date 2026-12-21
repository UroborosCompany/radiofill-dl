package com.radiofill.dl

import com.radiofill.dl.core.data.LyricsCacheRow
import com.radiofill.dl.core.data.LyricsDao
import com.radiofill.dl.feature.lyrics.Lrclib
import com.radiofill.dl.feature.lyrics.LyricsModel
import com.radiofill.dl.feature.lyrics.LyricsRequest
import com.radiofill.dl.feature.lyrics.LyricsService
import com.radiofill.dl.feature.lyrics.Lyricsfile
import com.radiofill.dl.ui.player.sungChars
import kotlinx.coroutines.runBlocking
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Текст песни: разбор LRC / Lyricsfile, оценка слов, LRCLIB, поиск с кэшем. Без сети. */
class LyricsTest {

    // ------------------------------------------------------------------ модель

    @Test fun parsesLrcWithTagsRepeatsAndOffset() {
        val lrc = """
            [ar:Лиса Ветра]
            [ti:Тёплый ветер]
            [offset:+500]
            [00:12.00]Город засыпает под шум дождя
            [00:15.50][01:15.50]Фонари рисуют на стекле круги
            [00:19.250]
            [00:30:10]Старый формат
        """.trimIndent()
        val (rows, tags) = LyricsModel.parseLrc(lrc)
        assertEquals("Лиса Ветра", tags["ar"])
        assertEquals(5, rows.size)
        assertEquals(11.5, rows[0].t, 1e-6)                      // offset +500 мс — текст раньше
        assertEquals("Фонари рисуют на стекле круги", rows[1].text)
        assertEquals(30.1 - 0.5, rows[3].t, 1e-6)                 // [mm:ss:xx]
        assertEquals(75.0, rows.last().t, 1e-6)                   // вторая метка той же строки
        assertTrue(LyricsModel.looksLikeLrc(lrc))
        assertFalse(LyricsModel.looksLikeLrc("Просто текст\nбез меток"))
    }

    @Test fun buildAddsGapsAndFindsLine() {
        val m = LyricsModel.fromLrc(
            """
            [00:10.00]Первая строка песни
            [00:13.00]Вторая строка песни
            [00:40.00]После проигрыша
            """.trimIndent(),
            duration = 60.0,
        )
        assertTrue(m.synced)
        assertFalse(m.wordSync)
        // вступление ≥ 6 с → «• • •» в начале; между 13 и 40 с — проигрыш
        assertTrue(m.lines[0].gap)
        assertEquals(0.0, m.lines[0].t, 1e-6)
        val gaps = m.lines.filter { it.gap }
        assertEquals(2, gaps.size)
        assertEquals(LyricsModel.GAP_TEXT, gaps[1].text)
        assertTrue(gaps[1].t > 13.0 && gaps[1].t < 20.0)
        assertEquals(-1, m.lineAt(-1.0))
        assertEquals("Первая строка песни", m.lines[m.lineAt(11.0)].text)
        assertEquals("После проигрыша", m.lines[m.lineAt(45.0)].text)
        // слова по слогам: возрастают, не выходят за строку
        val ws = m.lines[1].words
        assertEquals(3, ws.size)
        for (k in 1 until ws.size) assertTrue(ws[k].t >= ws[k - 1].end - 1e-6)
        assertTrue(ws.last().end <= 13.0)
        assertEquals("Первая строка песни", m.plain.lines().first())
        assertEquals(m.lines.size, m.lineMode().lines.size)
        assertTrue(m.lineMode().lines.all { it.words.isEmpty() })
    }

    @Test fun enhancedLrcHasRealWordTiming() {
        val m = LyricsModel.fromLrc("[00:05.00]<00:05.00>Hello <00:05.60>my <00:06.00>friend<00:07.00>\n[00:09.00]Next")
        assertTrue(m.wordSync)
        val ln = m.lines.first { it.text.startsWith("Hello") }
        assertEquals("Hello my friend", ln.text)
        assertEquals(listOf(5.0, 5.6, 6.0), ln.words.map { it.t })
        assertEquals(7.0, ln.words.last().end, 1e-6)
        assertTrue(ln.real)
    }

    @Test fun syllablesRuEnDe() {
        assertEquals(3, LyricsModel.syllables("молоко", "ru"))
        assertEquals(1, LyricsModel.syllables("make", "en"))       // немое e
        assertEquals(2, LyricsModel.syllables("Mädchen", "de"))
        assertEquals(1, LyricsModel.syllables("встр", "ru"))       // без гласных — всё равно слог
        assertEquals("ru", LyricsModel.guessLang("Я включаю радио"))
        assertEquals("de", LyricsModel.guessLang("Ich bin nicht du und wir"))
        assertEquals("en", LyricsModel.guessLang("I know you love me"))
        val (ws, end) = LyricsModel.estimateWords("Раз, два. Три", 0.0, 10.0)
        assertEquals(3, ws.size)
        assertTrue(end < 10.0)
        assertTrue(ws[1].t - ws[0].end > 0.0)                     // пауза после запятой
    }

    @Test fun toLrcRoundTrip() {
        val m = LyricsModel.fromLrc("[00:01.50]Раз\n[01:02.25]Два")
        val again = LyricsModel.fromLrc(LyricsModel.toLrc(m))
        assertEquals(m.lines.map { it.text }, again.lines.map { it.text })
        assertEquals(62.25, again.lines.last().t, 1e-6)
    }

    @Test fun sungCharsFollowsWords() {
        val m = LyricsModel.fromLrc("[00:05.00]<00:05.00>Hello <00:06.00>world<00:07.00>")
        val ln = m.lines.first { !it.gap }
        assertEquals(0.0, sungChars(ln, 4.0), 1e-6)
        assertEquals(2.5, sungChars(ln, 5.5), 1e-6)               // половина «Hello»
        assertEquals(6.0, sungChars(ln, 6.0), 1e-6)               // начало «world»
        assertEquals(ln.text.length.toDouble(), sungChars(ln, 8.0), 1e-6)
    }

    // ------------------------------------------------------------------ Lyricsfile

    private val yaml = """
        version: '1.0'
        metadata:
          title: Тёплое место
          artist: Лиса Ветра
          duration_ms: 214000
        lines:
        - text: Тёплое место, но улицы ждут
          start_ms: 45570
          end_ms: 49085
          words:
          - text: 'Тёплое '
            start_ms: 45570
            end_ms: 46200
          - text: "место, "
            start_ms: 46200
          - text: no
            start_ms: 46900
        - text: 'It''s yes'
          start_ms: 50000
        plain: |
          Тёплое место, но улицы ждут
          It's yes
    """.trimIndent()

    @Test fun parsesLyricsfile() {
        val doc = Lyricsfile.parse(yaml)
        assertEquals(2, doc.lines.size)
        assertEquals(45.57, doc.lines[0].start, 1e-6)
        assertEquals(49.085, doc.lines[0].end!!, 1e-6)
        assertEquals(listOf("Тёплое ", "место, ", "no"), doc.lines[0].words.map { it.text })   // «no» — строка, не false
        assertEquals("It's yes", doc.lines[1].text)
        assertEquals("Тёплое место, но улицы ждут\nIt's yes", doc.plain)
        assertEquals("Лиса Ветра", doc.metadata["artist"])
        val m = LyricsModel.fromLyricsfile(doc, 214.0)
        assertTrue(m.wordSync)
        assertTrue(m.lines[0].gap)                                 // вступление 45 с
        assertEquals(3, m.lines[1].words.size)
    }

    // ------------------------------------------------------------------ LRCLIB

    private fun rec(id: Long, track: String, artist: String, dur: Double, synced: Boolean = true, plain: Boolean = true) =
        JSONObject().put("id", id).put("trackName", track).put("artistName", artist).put("albumName", "").put("duration", dur)
            .put("instrumental", false).put("plainLyrics", if (plain) "Строка один\nСтрока два" else JSONObject.NULL)
            .put("syncedLyrics", if (synced) "[00:01.00]Строка один\n[00:04.00]Строка два" else JSONObject.NULL)

    private class FakeLrclib(val handler: (okhttp3.Request) -> Pair<Int, String>) : Interceptor {
        val calls = ArrayList<String>()
        override fun intercept(chain: Interceptor.Chain): Response {
            val req = chain.request()
            calls += req.url.encodedPath + "?" + (req.url.query ?: "")
            val (code, body) = handler(req)
            return Response.Builder().request(req).protocol(Protocol.HTTP_1_1).code(code).message("x")
                .header("Content-Type", "application/json").apply { if (code == 429) header("Retry-After", "0") }
                .body(body.toResponseBody("application/json".toMediaType())).build()
        }
    }

    private fun client(fake: FakeLrclib) = Lrclib(OkHttpClient.Builder().addInterceptor(fake).build(), "RadioFillDL-Test")

    @Test fun lrclibGet404AndRetryAfter() = runBlocking {
        var n = 0
        val fake = FakeLrclib { r ->
            when {
                r.url.encodedPath == "/api/get" && r.url.queryParameter("track_name") == "Нет такой" -> 404 to """{"code":404}"""
                r.url.encodedPath == "/api/get" -> if (n++ == 0) 429 to "{}" else 200 to rec(7, "Тёплый ветер", "Лиса Ветра", 214.0).toString()
                else -> 200 to "[]"
            }
        }
        val c = client(fake)
        assertNull(c.get("Нет такой", "Лиса Ветра"))
        val r = c.get("Тёплый ветер", "Лиса Ветра", duration = 214.4)
        assertNotNull(r)
        assertEquals(7L, r!!.id)
        assertTrue(r.syncedLyrics.startsWith("[00:01.00]"))
        assertTrue(fake.calls.last().contains("duration=214"))
        assertEquals(3, fake.calls.size)                          // 404, 429, 200
    }

    @Test fun scoringPrefersMatchingDurationAndSync() {
        val a = Lrclib.Record.of(rec(1, "Тёплый ветер", "Лиса Ветра", 300.0))
        val b = Lrclib.Record.of(rec(2, "Тёплый ветер (Remastered)", "Лиса Ветра", 214.0))
        val c = Lrclib.Record.of(rec(3, "Тёплый ветер", "Лиса Ветра", 215.0, synced = false))
        val other = Lrclib.Record.of(rec(4, "Совсем другое", "Кто-то", 214.0))
        assertEquals(2L, Lrclib.best(listOf(a, b, c, other), "Тёплый ветер", "Лиса Ветра", 214.0)!!.id)
        assertNull(Lrclib.best(listOf(other), "Тёплый ветер", "Лиса Ветра", 0.0))
        assertEquals("тёплый ветер".replace('ё', 'е'), Lrclib.norm("Тёплый  ВЕТЕР (feat. X)"))
        assertEquals("Song", Lrclib.cleanTrack("Song (Official Video) [4K]"))
        assertEquals("Song", Lrclib.cleanTrack("Song - Remastered 2011"))
    }

    // ------------------------------------------------------------------ сервис

    private class MemDao : LyricsDao {
        val rows = HashMap<String, LyricsCacheRow>()
        override suspend fun get(key: String) = rows[key]
        override suspend fun put(row: LyricsCacheRow) { rows[row.key] = row }
        override suspend fun setOffset(key: String, offset: Double): Int {
            val r = rows[key] ?: return 0
            rows[key] = r.copy(offset = offset); return 1
        }
        override suspend fun clearPlain() { rows.values.removeAll { it.offset == 0.0 && it.vocals == null } }
        override suspend fun clearData() { rows.replaceAll { _, r -> r.copy(source = null, data = null) } }
        override suspend fun trim() {}
    }

    @Test fun queriesSplitVideoTitles() {
        val q = LyricsService.queries(LyricsRequest("Лиса Ветра - Тёплый ветер (Official Video)", "Лиса Ветра VEVO", videoId = "x", isVideo = true))
        assertEquals("Тёплый ветер" to "Лиса Ветра", q[0])
        val q2 = LyricsService.queries(LyricsRequest("Тёплый ветер", "Лиса Ветра - Topic", videoId = "y"))
        assertEquals("Тёплый ветер" to "Лиса Ветра", q2[0])
        assertEquals("s:лиса ветра|теплый ветер", LyricsRequest("Тёплый ветер", "Лиса Ветра").key)
        assertEquals("yt:abc", LyricsRequest("t", videoId = "abc").key)
    }

    @Test fun lookupCachesAndKeepsOffset() = runBlocking {
        val fake = FakeLrclib { r ->
            when (r.url.encodedPath) {
                "/api/get" -> 404 to "{}"
                "/api/search" -> 200 to JSONArray().put(rec(11, "Тёплый ветер", "Лиса Ветра", 214.0)).toString()
                else -> 404 to "{}"
            }
        }
        val dao = MemDao()
        val svc = LyricsService(dao, client(fake), null)
        val req = LyricsRequest("Тёплый ветер", "Лиса Ветра", duration = 214.0)
        svc.setOffset(req.key, 1.5)
        val res = svc.lookup(req)
        assertTrue(res is LyricsService.Result.Ready)
        val raw = (res as LyricsService.Result.Ready).raw
        assertEquals("lrc", raw.getString("kind"))
        assertEquals(1.5, svc.offset(req.key), 1e-9)              // сдвиг не потерялся
        val m = LyricsService.buildModel(raw, 214.0)
        assertTrue(m.synced)
        // второй раз — из кэша, без сети
        val calls = fake.calls.size
        assertTrue(svc.lookup(req) is LyricsService.Result.Ready)
        assertEquals(calls, fake.calls.size)
        // очистка кэша: текст забыт, сдвиг остался
        svc.clearCache()
        assertNull(dao.rows[req.key]!!.data)
        assertEquals(1.5, svc.offset(req.key), 1e-9)
    }

    @Test fun lookupNotFoundIsRemembered() = runBlocking {
        val fake = FakeLrclib { r -> if (r.url.encodedPath == "/api/get") 404 to "{}" else 200 to "[]" }
        val svc = LyricsService(MemDao(), client(fake), null)
        val req = LyricsRequest("Нет такой", "Никто")
        assertEquals(LyricsService.Result.NotFound, svc.lookup(req))
        val calls = fake.calls.size
        assertEquals(LyricsService.Result.NotFound, svc.lookup(req))
        assertEquals(calls, fake.calls.size)
    }

    @Test fun manualSearchSortsAndFileLoads() = runBlocking {
        val fake = FakeLrclib { r ->
            when {
                r.url.encodedPath == "/api/search" -> 200 to JSONArray()
                    .put(rec(1, "A", "B", 100.0, synced = false))
                    .put(rec(2, "A", "B", 214.0)).toString()
                r.url.encodedPath == "/api/get/2" -> 200 to rec(2, "A", "B", 214.0).toString()
                else -> 404 to "{}"
            }
        }
        val dao = MemDao()
        val svc = LyricsService(dao, client(fake), null)
        val c = svc.search("B A", 214.0)
        assertEquals(listOf(2L, 1L), c.map { it.id })
        assertTrue(c[0].durationMatch && c[0].synced)
        assertEquals("Строка один", c[0].preview)
        assertNotNull(svc.choose("k", 2))
        assertEquals("manual", dao.rows["k"]!!.source)
        val raw = svc.loadText("k", "[00:01.00]Своя строка", "my.lrc")
        assertEquals("lrc", raw.getString("kind"))
        assertEquals("Своя строка", LyricsService.buildModel(raw).lines.first { !it.gap }.text)
        assertEquals("file", dao.rows["k"]!!.source)
    }

    @Test fun decodesCp1251AndUtf16() {
        val text = "[00:01.00]Привет"
        assertEquals(text, LyricsService.decodeText(text.toByteArray(charset("windows-1251"))))
        assertEquals(text, LyricsService.decodeText(byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte()) + text.toByteArray()))
        assertEquals(text, LyricsService.decodeText(text.toByteArray(Charsets.UTF_16)))
    }
}
