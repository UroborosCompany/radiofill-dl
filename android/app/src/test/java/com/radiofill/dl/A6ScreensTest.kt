package com.radiofill.dl

import androidx.activity.ComponentActivity
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import com.github.takahirom.roborazzi.captureRoboImage
import com.radiofill.dl.core.audio.AudioTap
import com.radiofill.dl.core.data.LyricsCacheRow
import com.radiofill.dl.core.data.Settings
import com.radiofill.dl.core.data.Station
import com.radiofill.dl.core.player.NowPlaying
import com.radiofill.dl.core.player.PlaybackState
import com.radiofill.dl.core.player.PlayerConnection
import com.radiofill.dl.core.player.QueueState
import com.radiofill.dl.feature.lyrics.LyricsStatus
import com.radiofill.dl.feature.lyrics.VocalState
import com.radiofill.dl.feature.lyrics.Vocals
import com.radiofill.dl.feature.radio.Metadata
import com.radiofill.dl.feature.recognize.RecognizeState
import com.radiofill.dl.feature.recognize.Shazam
import com.radiofill.dl.feature.youtube.Track
import com.radiofill.dl.ui.MainScreen
import com.radiofill.dl.ui.MainViewModel
import com.radiofill.dl.ui.theme.RadioFillTheme
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.sin

/** A6 на экране: «Что это за песня?» в плеере радио и текст «За голосом» для трека YouTube. Без сети. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@org.robolectric.annotation.ConscryptMode(org.robolectric.annotation.ConscryptMode.Mode.OFF)
@Config(sdk = [35], qualifiers = "ru-w360dp-h780dp-xxhdpi")
class A6ScreensTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    private val night = Station("t-1", "Ночной Джаз FM", "http://example.invalid/1", country = "Россия", codec = "MP3", bitrate = 128)
    private val track = Track("aaaaaaaaaa6", "Раз два три", "Синтетика", album = "Тест", durationSec = 24)
    private val lrc = "[00:02.00]one two three four five\n[00:06.10]and six seven eight nine ten\n[00:11.00]here we go now\n[00:16.20]la la la la la laaa\n[00:22.00]\n"

    @Before
    fun setUp() = runBlocking {
        android.graphics.Bitmap.createBitmap(1, 1, android.graphics.Bitmap.Config.ARGB_8888).copyPixelsToBuffer(java.nio.ByteBuffer.allocate(4))
        PlaybackState.update { NowPlaying() }
        PlaybackState.updateQueue { QueueState() }
        PlaybackState.remember(night)
        val raw = JSONObject().put("kind", "lrc").put("text", lrc).put("duration", 24).toString()
        Graph.db.lyrics().put(LyricsCacheRow("yt:${track.videoId}", "lrclib", raw))
        File(ApplicationProvider.getApplicationContext<App>().cacheDir, "vocals").deleteRecursively()
        Unit
    }

    @After fun tearDown() {
        Graph.recognizer.stop()
        Graph.settings.set(Settings.LYRICS_MODE, "words")
        PlaybackState.update { NowPlaying() }
    }

    private fun show(dark: Boolean = true) {
        val ctx = ApplicationProvider.getApplicationContext<App>()
        val conn = PlayerConnection(ctx)
        val vm = MainViewModel()
        rule.setContent { RadioFillTheme(dark) { MainScreen(conn, vm, 0, dark) { } } }
        rule.waitForIdle()
    }

    private fun idle() { repeat(3) { Thread.sleep(250); org.robolectric.shadows.ShadowLooper.idleMainLooper(); rule.waitForIdle() } }

    private fun shot(name: String) {
        idle(); rule.mainClock.advanceTimeBy(1200); rule.waitForIdle()
        rule.onRoot().captureRoboImage("build/outputs/roborazzi/$name.png")
    }

    private fun until(what: String, ms: Long = 10_000, ok: () -> Boolean) {
        val end = System.currentTimeMillis() + ms
        while (!ok() && System.currentTimeMillis() < end) { Thread.sleep(50); org.robolectric.shadows.ShadowLooper.idleMainLooper() }
        assertTrue(what, ok())
    }

    @Test fun recognizeOnRadio() {
        PlaybackState.update {
            it.copy(station = night, artist = "Ведущий", title = "Утреннее шоу", raw = "Ведущий - Утреннее шоу", isPlaying = true, playWhenReady = true,
                songKey = Metadata.songKey("Ведущий", "Утреннее шоу"))
        }
        AudioTap.reset(44100)
        val x = FloatArray(44100) { sin(2 * PI * 440.0 * it / 44100).toFloat() * 0.3f }
        repeat(13) { AudioTap.write(x, x.size, 44100) }
        val r = Graph.recognizer
        r.retryGapMs = 10; r.pollMs = 10
        r.engine = { Shazam.Match("Take Five", "Dave Brubeck", album = "Time Out", year = "1959", offset = 30.0) }
        show()
        rule.onAllNodesWithText("Утреннее шоу").onLast().performClick(); idle()
        rule.onNodeWithTag("recognize").performClick()
        until("найдено") { r.ui.value.state == RecognizeState.FOUND }
        idle()
        rule.onNodeWithTag("recognize-sheet").assertExists()
        rule.onNodeWithTag("recognize-title").assertTextContains("Take Five")
        rule.onNodeWithText("Сохранить", substring = true).assertExists()
        rule.onNodeWithText("На YouTube", substring = true).assertExists()
        shot("60_recognize_found")
        // на радио песня стала текущей
        assertEquals("Take Five", PlaybackState.now.value.title)
        rule.onNodeWithTag("recognize-save").performClick(); idle()
        until("в избранном") { Metadata.songKey("Dave Brubeck", "Take Five") in Graph.library.starredKeys.value }
    }

    @Test fun recognizeNotFound() {
        PlaybackState.update { it.copy(station = night, isPlaying = true, playWhenReady = true) }
        AudioTap.reset(44100)
        val x = FloatArray(44100) { sin(2 * PI * 440.0 * it / 44100).toFloat() * 0.3f }
        repeat(13) { AudioTap.write(x, x.size, 44100) }
        val r = Graph.recognizer
        r.retryGapMs = 10; r.pollMs = 10
        r.engine = { null }
        show(dark = false)
        rule.onAllNodesWithText("Ночной Джаз FM").onLast().performClick(); idle()
        rule.onNodeWithTag("recognize").performClick()
        until("не найдено") { r.ui.value.state == RecognizeState.NOTFOUND }
        idle()
        rule.onNodeWithTag("recognize-status").assertExists()
        shot("61_recognize_notfound_light")
    }

    @Test fun lyricsFollowTheVoice() {
        // звук трека — тот же синтетический сигнал, что в A6Test (вместо скачивания)
        val bytes = javaClass.classLoader!!.getResourceAsStream("a6/vocals_in.s16")!!.readBytes()
        val sb = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
        val pcm = ShortArray(sb.remaining()).also { sb.get(it) }
        var calls = 0
        Graph.vocals.analyzer = { _, progress, _ ->
            calls++
            progress(0, 0.5)
            Vocals.Stft().apply { for (i in 0 until pcm.size / 2) push(pcm[2 * i] / 32768f, pcm[2 * i + 1] / 32768f); finish() }
        }
        Graph.settings.set(Settings.LYRICS_MODE, "vocals")
        PlaybackState.updateQueue { QueueState(listOf(track), index = 0) }
        PlaybackState.update { it.copy(track = track, playWhenReady = true, isPlaying = false) }
        until("текст загружен") { Graph.lyrics.ui.value.status == LyricsStatus.READY }
        show()
        rule.onNodeWithTag("mini-yt").performClick(); idle()
        rule.onNodeWithTag("view-lyrics").performClick(); idle()
        until("голос разобран: ${Graph.vocals.ui.value}", 20_000) { Graph.vocals.ui.value.state == VocalState.READY }
        idle()
        val v = Graph.vocals.ui.value
        assertEquals(4, v.aligned); assertEquals(4, v.total)
        assertEquals(1, calls)
        rule.onNodeWithTag("ly-vocal").assertExists()
        rule.onNodeWithTag("ly-mode").assertTextContains("За голосом", substring = true)
        // показан подогнанный текст: первое слово с 2,14 с (а не 2,00 из LRC)
        assertEquals(2.14, v.lyrics!!.lines.first { !it.gap }.words.first().t, 0.05)
        shot("62_lyrics_vocals")
        // результат запомнен — файл в кэше
        assertNotNull(Vocals.loadCached(ApplicationProvider.getApplicationContext<App>().cacheDir, "yt-${track.videoId}"))
    }
}
