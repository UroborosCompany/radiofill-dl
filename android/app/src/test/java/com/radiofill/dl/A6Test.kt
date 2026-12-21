package com.radiofill.dl

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.radiofill.dl.core.audio.AudioTap
import com.radiofill.dl.core.audio.Fft
import com.radiofill.dl.core.audio.Resampler
import com.radiofill.dl.core.data.Station
import com.radiofill.dl.core.player.NowPlaying
import com.radiofill.dl.core.player.PlaybackState
import com.radiofill.dl.feature.lyrics.LyricsModel
import com.radiofill.dl.feature.lyrics.Vocals
import com.radiofill.dl.feature.recognize.RecognizeState
import com.radiofill.dl.feature.recognize.Recognizer
import com.radiofill.dl.feature.recognize.Shazam
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import okhttp3.OkHttpClient
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Base64
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Этап A6: БПФ, пересчёт частоты, отпечаток «Что это за песня?» и анализ голоса «За голосом».
 * Эталоны (src/test/resources/a6) посчитаны кодом ПК-версии (shazam.py, vocals.py) на тех же синтетических сигналах.
 */
@RunWith(RobolectricTestRunner::class)
@org.robolectric.annotation.ConscryptMode(org.robolectric.annotation.ConscryptMode.Mode.OFF)
@Config(sdk = [35], qualifiers = "ru")
class A6Test {
    private val ctx: Context get() = ApplicationProvider.getApplicationContext()
    private var scope: CoroutineScope? = null

    @After fun tearDown() {
        scope?.cancel()
        PlaybackState.update { NowPlaying() }
        AudioTap.reset(16000)
    }

    private fun res(name: String): ByteArray = javaClass.classLoader!!.getResourceAsStream("a6/$name")!!.readBytes()
    private fun s16(name: String): ShortArray {
        val b = ByteBuffer.wrap(res(name)).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
        return ShortArray(b.remaining()).also { b.get(it) }
    }
    private fun json(name: String) = JSONObject(String(res(name)))

    // ------------------------------------------------------------------ БПФ / ресемплер

    @Test fun fftMatchesDft() {
        val n = 64
        val x = DoubleArray(n) { sin(it * 0.37) + 0.3 * cos(it * 1.9) + if (it == 5) 1.0 else 0.0 }
        val y = DoubleArray(n) { 0.2 * sin(it * 0.11) }
        val re = x.copyOf(); val im = y.copyOf()
        Fft(n).transform(re, im)
        for (k in 0 until n) {
            var sr = 0.0; var si = 0.0
            for (t in 0 until n) {
                val a = -2 * PI * k * t / n
                sr += x[t] * cos(a) - y[t] * sin(a)
                si += x[t] * sin(a) + y[t] * cos(a)
            }
            assertEquals("re[$k]", sr, re[k], 1e-9)
            assertEquals("im[$k]", si, im[k], 1e-9)
        }
    }

    @Test fun resamplerKeepsLengthAndTone() {
        for ((from, to) in listOf(44100 to 16000, 48000 to 16000, 22050 to 16000, 16000 to 16000)) {
            val n = from * 2
            val x = FloatArray(n) { sin(2 * PI * 1000.0 * it / from).toFloat() * 0.5f }
            val y = Resampler.mono(x, n, from, to)
            assertTrue("$from→$to: ${y.size}", abs(y.size - n.toLong() * to / from) <= 3)
            // тон 1 кГц сохраняется: сравниваем с идеальным синусом в середине (без краёв)
            var err = 0.0; var cnt = 0
            for (i in to / 4 until y.size - to / 4) {
                val ideal = sin(2 * PI * 1000.0 * i / to) * 0.5
                err += (y[i] - ideal) * (y[i] - ideal); cnt++
            }
            assertTrue("$from→$to rms ${sqrt(err / cnt)}", sqrt(err / cnt) < 0.02)
        }
        // частота выше новой половины (7,9 кГц при 48→16 кГц... берём 12 кГц) заглушается
        val x = FloatArray(48000) { sin(2 * PI * 12000.0 * it / 48000).toFloat() * 0.5f }
        val y = Resampler.mono(x, x.size, 48000, 16000)
        val rms = sqrt(y.drop(4000).dropLast(4000).sumOf { (it * it).toDouble() } / (y.size - 8000))
        assertTrue("alias rms $rms", rms < 0.02)
    }

    // ------------------------------------------------------------------ «Что это за песня?»

    @Test fun shazamSignatureMatchesPc() {
        val pcm = s16("shazam_in.s16")
        val ref = json("shazam_ref.json")
        val sig = Shazam.signatureScaled(DoubleArray(pcm.size) { pcm[it].toDouble() })
        assertEquals(ref.getInt("numberSamples"), sig.numberSamples)
        val rp = ref.getJSONObject("peaks")
        assertEquals(rp.keys().asSequence().map { it.toInt() }.toSortedSet(), sig.peaks.keys.toSortedSet())
        for (band in sig.peaks.keys) {
            val want = rp.getJSONArray(band.toString())
            val got = sig.peaks[band]!!
            assertEquals("band $band", want.length(), got.size)
            for (i in got.indices) {
                val w = want.getJSONArray(i)
                assertEquals("band $band #$i", Shazam.Peak(w.getInt(0), w.getInt(1), w.getInt(2)), got[i])
            }
        }
        assertArrayEquals(Base64.getDecoder().decode(ref.getString("encoded")), sig.encode())
        assertTrue(sig.uri().startsWith("data:audio/vnd.shazam.sig;base64,"))
        // путь из float (как из AudioTap) — тот же результат
        val f = Shazam.signature(FloatArray(pcm.size) { pcm[it] / 32767f })
        assertEquals(sig.peakCount(), f.peakCount())
    }

    @Test fun shazamSilenceHasNoPeaks() {
        assertTrue(Shazam.signature(FloatArray(16000 * 10)).peakCount() < 20)
    }

    @Test fun shazamParseResponse() {
        val data = JSONObject()
            .put("matches", JSONArray().put(JSONObject().put("offset", 63.2)))
            .put("track", JSONObject()
                .put("key", "123").put("title", "Never Gonna Give You Up").put("subtitle", "Rick Astley")
                .put("url", "https://www.shazam.com/track/123").put("isrc", "GBARL9300135")
                .put("images", JSONObject().put("coverart", "http://x/c.jpg").put("coverarthq", "http://x/hq.jpg"))
                .put("sections", JSONArray().put(JSONObject().put("type", "SONG").put("metadata", JSONArray()
                    .put(JSONObject().put("title", "Album").put("text", "Whenever You Need Somebody"))
                    .put(JSONObject().put("title", "Released").put("text", "1987"))
                    .put(JSONObject().put("title", "Label").put("text", "RCA"))))))
        val m = Shazam.parseResponse(data)!!
        assertEquals("Never Gonna Give You Up", m.title); assertEquals("Rick Astley", m.artist)
        assertEquals("Whenever You Need Somebody", m.album); assertEquals("1987", m.year); assertEquals("RCA", m.label)
        assertEquals("http://x/hq.jpg", m.cover); assertEquals(63.2, m.offset, 1e-9)
        assertNull(Shazam.parseResponse(JSONObject().put("matches", JSONArray())))
    }

    @Test fun looseSameTitles() {
        assertTrue(Recognizer.looseSame("Rick Astley", "Never Gonna Give You Up (2022 Remaster)", "Rick Astley", "Never Gonna Give You Up"))
        assertTrue(Recognizer.looseSame("Queen", "Bohemian Rhapsody", "Queen & David Bowie", "Bohemian rhapsody"))
        assertFalse(Recognizer.looseSame("Queen", "Bohemian Rhapsody", "Queen", "Under Pressure"))
    }

    private fun fillTap(sec: Int) {
        AudioTap.reset(44100)
        val x = FloatArray(44100) { sin(2 * PI * 440.0 * it / 44100).toFloat() * 0.3f }
        repeat(sec) { AudioTap.write(x, x.size, 44100) }
    }

    private fun waitFor(r: Recognizer, vararg s: RecognizeState) {
        val until = System.currentTimeMillis() + 8000
        while (r.ui.value.state !in s && System.currentTimeMillis() < until) Thread.sleep(20)
        assertTrue("${r.ui.value}", r.ui.value.state in s)
    }

    @Test fun recognizerRetriesThenFindsAndSyncsRadio() {
        val night = Station("t-1", "Ночной Джаз FM", "http://example.invalid/1")
        PlaybackState.update { NowPlaying(station = night, isPlaying = true, playWhenReady = true, artist = "Ведущий", title = "Утреннее шоу", raw = "Ведущий - Утреннее шоу") }
        fillTap(13)
        val s = CoroutineScope(SupervisorJob() + Dispatchers.IO).also { scope = it }
        val r = Recognizer(ctx, OkHttpClient(), s) { "DE" }
        r.retryGapMs = 10; r.pollMs = 10
        var calls = 0
        var len = 0
        r.engine = { x -> calls++; len = x.size; if (calls < 3) null else Shazam.Match("Take Five", "Dave Brubeck", album = "Time Out", offset = 30.0) }
        r.start()
        waitFor(r, RecognizeState.FOUND)
        assertEquals(3, calls)
        assertTrue("clip $len", abs(len - 12 * 16000) < 200)
        val u = r.ui.value
        assertEquals("Take Five", u.match?.title); assertEquals("Ночной Джаз FM", u.sourceName); assertTrue(u.isRadio)
        assertFalse(u.sameAsMeta)
        // на радио узнанная песня стала текущей, время песни известно точно (~42 с от начала)
        val n = PlaybackState.now.value
        assertEquals("Dave Brubeck", n.artist); assertEquals("Take Five", n.title)
        assertTrue(n.songStartKnown && n.songTimeExact)
        val pos = (System.currentTimeMillis() - n.songStartedAt) / 1000.0
        assertTrue("pos $pos", pos in 41.5..44.0)
        r.dismiss()
        assertEquals(RecognizeState.IDLE, r.ui.value.state)
    }

    @Test fun recognizerNotFoundAndErrors() {
        val s = CoroutineScope(SupervisorJob() + Dispatchers.IO).also { scope = it }
        val r = Recognizer(ctx, OkHttpClient(), s) { "" }
        r.retryGapMs = 10; r.pollMs = 10
        // ничего не играет
        r.start()
        assertEquals(RecognizeState.ERROR, r.ui.value.state)
        assertEquals(ctx.getString(R.string.rec_nothing_playing), r.ui.value.error)
        PlaybackState.update { NowPlaying(station = Station("t", "Тест", "http://x"), isPlaying = true, playWhenReady = true) }
        fillTap(13)
        var calls = 0
        r.engine = { calls++; null }
        r.start()
        waitFor(r, RecognizeState.NOTFOUND)
        assertEquals(Recognizer.ATTEMPTS, calls)
        // сервис занят
        r.engine = { throw Shazam.RecognizeException("429", Shazam.RecognizeException.Kind.BUSY) }
        r.start()
        waitFor(r, RecognizeState.ERROR)
        assertEquals(ctx.getString(R.string.rec_busy), r.ui.value.error)
        // на паузе и звука мало — просим включить
        PlaybackState.update { it.copy(isPlaying = false, playWhenReady = false) }
        AudioTap.reset(44100)
        r.engine = { error("не должен вызываться") }
        r.start()
        waitFor(r, RecognizeState.ERROR)
        assertEquals(ctx.getString(R.string.rec_need_playing), r.ui.value.error)
    }

    // ------------------------------------------------------------------ «За голосом»

    private fun stftOf(pcm: ShortArray): Vocals.Stft {
        val st = Vocals.Stft()
        for (i in 0 until pcm.size / 2) st.push(pcm[2 * i] / 32768f, pcm[2 * i + 1] / 32768f)
        st.finish()
        return st
    }

    private fun refAnalysis(ref: JSONObject): Vocals.Analysis {
        val a = ref.getJSONArray("act"); val v = ref.getJSONArray("voiced"); val o = ref.getJSONArray("onset")
        val n = a.length()
        return Vocals.Analysis(FloatArray(n) { a.getInt(it) / 255f }, BooleanArray(n) { v.getInt(it) != 0 }, FloatArray(n) { o.getInt(it) / 255f }, ref.getDouble("contrast"))
    }

    @Test fun vocalsAnalysisMatchesPc() {
        val ref = json("vocals_ref.json")
        val an = Vocals.analyze(stftOf(s16("vocals_in.s16"))).quantized()
        val want = refAnalysis(ref)
        assertEquals(want.frames, an.frames)
        var actDiff = 0; var onDiff = 0; var vDiff = 0
        for (i in 0 until an.frames) {
            if (abs(an.act[i] - want.act[i]) > 2.5f / 255) actDiff++
            if (abs(an.onset[i] - want.onset[i]) > 2.5f / 255) onDiff++
            if (an.voiced[i] != want.voiced[i]) vDiff++
        }
        // одинаковый алгоритм, разные БПФ/float — допускаем единичные расхождения на границах
        assertTrue("act differs in $actDiff frames", actDiff <= an.frames / 100)
        assertTrue("onset differs in $onDiff frames", onDiff <= an.frames / 100)
        assertTrue("voiced differs in $vDiff frames", vDiff <= 4)
        assertEquals(ref.getDouble("contrast"), an.contrast, 0.02 * ref.getDouble("contrast"))
        assertEquals(ref.getBoolean("reliable"), an.reliable())
    }

    @Test fun vocalsAlignMatchesPc() {
        val ref = json("vocals_ref.json")
        val model = LyricsModel.fromLrc(ref.getString("lrc"), 24.0)
        // модель текста та же, что на ПК
        val rm = ref.getJSONArray("model")
        assertEquals(rm.length(), model.lines.size)
        for (i in model.lines.indices) {
            val l = rm.getJSONObject(i)
            assertEquals("model line $i", l.getDouble("t"), model.lines[i].t, 1e-6)
            assertEquals("model end $i", l.getDouble("end"), model.lines[i].end, 1e-6)
            assertEquals(l.getJSONArray("words").length(), model.lines[i].words.size)
        }
        val r = Vocals.rebuild(model, refAnalysis(ref), 0.0, 24.0)
        assertEquals(ref.getInt("aligned"), r.aligned)
        assertEquals(ref.getInt("total"), r.total)
        val lines = ref.getJSONArray("lines")
        assertEquals(lines.length(), r.lyrics.lines.size)
        for (i in r.lyrics.lines.indices) {
            val l = lines.getJSONObject(i); val got = r.lyrics.lines[i]
            assertEquals("line $i t", l.getDouble("t"), got.t, 1e-6)
            assertEquals("line $i end", l.getDouble("end"), got.end, 1e-6)
            assertEquals("line $i gap", l.getBoolean("gap"), got.gap)
            val ws = l.getJSONArray("words")
            assertEquals("line $i words", ws.length(), got.words.size)
            for (k in got.words.indices) {
                val w = ws.getJSONArray(k)
                assertEquals(w.getString(0), got.words[k].text)
                assertEquals("line $i word $k t", w.getDouble(1), got.words[k].t, 1e-6)
                assertEquals("line $i word $k end", w.getDouble(2), got.words[k].end, 1e-6)
            }
        }
        // поют на 0,15 с позже метки — первое слово сдвинулось
        assertEquals(2.14, r.lyrics.lines.first { !it.gap }.words.first().t, 0.05)
    }

    @Test fun vocalsHelpers() {
        // Оцу — как на ПК (vocals._otsu на тех же данных даёт 0.1548437…: центр последней непустой корзины нижней группы)
        val v = FloatArray(200) { if (it < 120) 0.1f + (it % 7) * 0.01f else 0.8f + (it % 5) * 0.02f }
        assertEquals(0.15484375, Vocals.otsu(v), 1e-6)
        // короткие всплески и короткие паузы убираются
        val m = BooleanArray(30) { it in 3..4 || it in 10..20 && it != 15 }
        val c = Vocals.cleanRuns(m, 4, 5)
        assertFalse(c[3]); assertTrue(c[15]); assertTrue(c[10] && c[20]); assertFalse(c[25])
        // тишина — не надёжно
        val silent = Vocals.analyze(Vocals.Stft().apply { repeat(16000 * 3) { push(0f, 0f) }; finish() })
        assertFalse(silent.reliable())
    }

    @Test fun vocalsCacheRoundTrip() {
        val root = File(ctx.cacheDir, "a6test").apply { deleteRecursively(); mkdirs() }
        val an = refAnalysis(json("vocals_ref.json"))
        Vocals.store(root, "yt-abc_DEF-12", an)
        val back = Vocals.loadCached(root, "yt-abc_DEF-12")
        assertNotNull(back)
        assertEquals(an.frames, back!!.frames)
        assertArrayEquals(an.act, back.act, 1e-6f)
        assertArrayEquals(an.onset, back.onset, 1e-6f)
        assertTrue(an.voiced.contentEquals(back.voiced))
        assertEquals(an.contrast, back.contrast, 1e-5)
        assertNull(Vocals.loadCached(root, "yt-none"))
        // испорченный файл — null, а не падение
        Vocals.cacheFile(root, "yt-bad").apply { parentFile?.mkdirs(); writeBytes(byteArrayOf(1, 2, 3)) }
        assertNull(Vocals.loadCached(root, "yt-bad"))
        root.deleteRecursively()
    }
}
