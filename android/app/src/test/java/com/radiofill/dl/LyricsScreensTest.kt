package com.radiofill.dl

import androidx.activity.ComponentActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.test.core.app.ApplicationProvider
import com.github.takahirom.roborazzi.captureRoboImage
import com.radiofill.dl.core.data.LyricsCacheRow
import com.radiofill.dl.core.data.Settings
import com.radiofill.dl.core.data.Station
import com.radiofill.dl.core.data.nowSec
import com.radiofill.dl.core.player.NowPlaying
import com.radiofill.dl.core.player.PlaybackState
import com.radiofill.dl.core.player.PlayerConnection
import com.radiofill.dl.core.player.QueueState
import com.radiofill.dl.feature.lyrics.LyricsStatus
import com.radiofill.dl.feature.youtube.Track
import com.radiofill.dl.ui.AppActions
import com.radiofill.dl.ui.MainScreen
import com.radiofill.dl.ui.MainViewModel
import com.radiofill.dl.ui.theme.RadioFillTheme
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Текст песни (A4): YouTube по словам, радио с привязкой в один тап, «не найдено», настройки. Без сети — из кэша. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@org.robolectric.annotation.ConscryptMode(org.robolectric.annotation.ConscryptMode.Mode.OFF)
@Config(sdk = [35], qualifiers = "ru-w360dp-h780dp-xxhdpi")
class LyricsScreensTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    private val track = Track("aaaaaaaaaa1", "Тёплый ветер", "Лиса Ветра", album = "Сезоны", durationSec = 214)
    private val night = Station("t-1", "Ночной Джаз FM", "http://example.invalid/1", country = "Россия", codec = "MP3", bitrate = 128)

    private val lrc = """
        [00:08.00]Город засыпает под шум дождя
        [00:12.50]Фонари рисуют на стекле круги
        [00:17.00]Я включаю радио, ищу тебя
        [00:21.50]Между тихих станций и чужой тоски
        [00:26.00]А в эфире снова наша песня
        [00:30.50]Как письмо, что не дошло тогда
        [00:35.00]Сделай громче — станет нам не тесно
        [00:39.50]В этом городе из света и дождя
        [00:52.00]Город засыпает
    """.trimIndent()

    @Before
    fun setUp() = runBlocking {
        android.graphics.Bitmap.createBitmap(1, 1, android.graphics.Bitmap.Config.ARGB_8888).copyPixelsToBuffer(java.nio.ByteBuffer.allocate(4))
        PlaybackState.update { NowPlaying() }
        PlaybackState.updateQueue { QueueState() }
        val raw = JSONObject().put("kind", "lrc").put("text", lrc).put("duration", 214).toString()
        val dao = Graph.db.lyrics()
        dao.put(LyricsCacheRow("yt:${track.videoId}", "lrclib", raw, offset = 13.6))
        dao.put(LyricsCacheRow("s:северные огни|город засыпает", "lrclib", raw))
        dao.put(LyricsCacheRow("s:никто|нет текста", "none", null, updatedAt = nowSec()))
        PlaybackState.remember(night)
    }

    private fun waitStatus(s: LyricsStatus) {
        val until = System.currentTimeMillis() + 8000
        while (Graph.lyrics.ui.value.status != s && System.currentTimeMillis() < until) Thread.sleep(50)
        assertEquals(s, Graph.lyrics.ui.value.status)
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

    private fun playYt() {
        PlaybackState.updateQueue { QueueState(listOf(track), index = 0) }
        PlaybackState.update { it.copy(track = track, playWhenReady = true, isPlaying = false) }
        waitStatus(LyricsStatus.READY)
    }

    private fun playRadio(artist: String, title: String, startKnown: Boolean, agoMs: Long) {
        PlaybackState.update {
            it.copy(station = night, artist = artist, title = title, raw = "$artist - $title", isPlaying = true, playWhenReady = true,
                songStartedAt = System.currentTimeMillis() - agoMs, songStartKnown = startKnown)
        }
    }

    @Test fun ytLyricsWordByWord() {
        playYt()
        show()
        rule.onNodeWithTag("mini-yt").performClick(); idle()
        rule.onNodeWithTag("view-lyrics").performClick(); idle()
        rule.onNodeWithTag("lyrics").assertExists()
        // сдвиг 13,6 с, плеер на нуле → время 13,6 с → текущая «Фонари рисуют…»
        rule.onNodeWithTag("ly-cur", useUnmergedTree = true).assertExists()
        rule.onNodeWithText("Фонари рисуют на стекле круги").assertExists()
        rule.onNodeWithTag("ly-offset").assertTextContains("+13,6 с")
        rule.onNodeWithText("Источник: LRCLIB").assertExists()
        shot("30_lyrics_yt")
        rule.onNodeWithTag("ly-plus").performClick(); idle()
        rule.onNodeWithTag("ly-offset").assertTextContains("+14,1 с")
        val saved = runBlocking { Graph.db.lyrics().get("yt:${track.videoId}")!!.offset }
        assertEquals(14.1, saved, 1e-6)
        rule.onNodeWithTag("ly-minus").performClick(); idle()
        assertEquals(13.6, Graph.lyrics.ui.value.offset, 1e-6)
    }

    @Test fun ytLyricsLightLines() {
        Graph.settings.set(Settings.LYRICS_MODE, "lines")
        playYt()
        show(dark = false)
        rule.onNodeWithTag("mini-yt").performClick(); idle()
        rule.onNodeWithTag("view-lyrics").performClick(); idle()
        rule.onNodeWithText("Построчно ▾").assertExists()
        shot("31_lyrics_yt_light_lines")
        Graph.settings.set(Settings.LYRICS_MODE, "words")
    }

    @Test fun radioUnknownStartOneTapSync() {
        playRadio("Северные огни", "Город засыпает", startKnown = false, agoMs = 5000)
        waitStatus(LyricsStatus.READY)
        show()
        rule.onAllNodesWithText("Город засыпает").onLast().performClick(); idle()
        rule.onNodeWithText("Текст").performClick(); idle()
        rule.onNodeWithTag("ly-hint").assertTextContains("посреди песни", substring = true)
        rule.onNodeWithTag("ly-cur", useUnmergedTree = true).assertDoesNotExist()
        shot("32_lyrics_radio_unknown")
        // эту строку поют сейчас → текст пошёл синхронно
        rule.onNodeWithText("Я включаю радио, ищу тебя").performClick()
        val expect = 17.0 - (System.currentTimeMillis() - PlaybackState.now.value.songStartedAt) / 1000.0 + 0.15
        idle()
        val u = Graph.lyrics.ui.value
        assertTrue(u.manualSynced && u.timeKnown)
        assertEquals(expect, u.offset, 0.6)                                 // строка 17 с − прошло со смены названия + 0,15
        assertEquals(0.0, Graph.settings.double(Settings.LYRICS_STATION_DELAY + night.uuid, 0.0), 1e-9)   // станции не запоминаем
        rule.onNodeWithTag("ly-cur", useUnmergedTree = true).assertExists()
        rule.onNodeWithTag("ly-hint").assertTextContains("по вашей отметке", substring = true)
        shot("33_lyrics_radio_synced")
    }

    @Test fun radioKnownStartSavesStationDelay() {
        playRadio("Северные огни", "Город засыпает", startKnown = true, agoMs = 18_000)
        waitStatus(LyricsStatus.READY)
        show()
        rule.onAllNodesWithText("Город засыпает").onLast().performClick(); idle()
        rule.onNodeWithText("Текст").performClick(); idle()
        rule.onNodeWithTag("ly-cur", useUnmergedTree = true).assertExists()
        shot("34_lyrics_radio")
        rule.onNodeWithText("Между тихих станций и чужой тоски").performClick()
        val expect = 21.5 - (System.currentTimeMillis() - PlaybackState.now.value.songStartedAt) / 1000.0 + 0.15
        idle()
        val d = Graph.settings.double(Settings.LYRICS_STATION_DELAY + night.uuid, 0.0)
        assertEquals(expect, d, 0.6)                                        // поправка запомнилась для станции
        assertEquals(d, Graph.lyrics.ui.value.offset, 1e-9)
    }

    @Test fun notFound() {
        playRadio("Никто", "Нет текста", startKnown = true, agoMs = 1000)
        waitStatus(LyricsStatus.NOTFOUND)
        show()
        rule.onAllNodesWithText("Нет текста").onLast().performClick(); idle()
        rule.onNodeWithText("Текст").performClick(); idle()
        rule.onNodeWithText("Текст не найден").assertExists()
        rule.onNodeWithText("Найти текст").assertExists()
        shot("35_lyrics_notfound")
    }

    @Test fun settingsLyrics() {
        val ctx = ApplicationProvider.getApplicationContext<App>()
        val actions = AppActions(PlayerConnection(ctx), {}, {}, {}, {}, {}, {})
        rule.setContent {
            RadioFillTheme(true) {
                androidx.compose.foundation.layout.Box(Modifier.fillMaxSize().background(com.radiofill.dl.ui.theme.LocalPalette.current.background)) {
                    com.radiofill.dl.ui.screens.SettingsScreen(actions)
                }
            }
        }
        rule.waitForIdle()
        rule.onAllNodes(hasScrollAction()).onFirst().performScrollToNode(hasText("Очистить кэш текстов"))
        shot("36_settings_lyrics")
        rule.onNodeWithText("4 с").performClick(); idle()
        assertEquals(4.0, Graph.settings.lyricsRadioDelay, 1e-9)
        rule.onAllNodes(hasScrollAction()).onFirst().performScrollToNode(hasText("Построчно"))
        rule.onNodeWithText("Построчно").performClick(); idle()
        assertEquals("lines", Graph.settings.lyricsMode)
        Graph.settings.set(Settings.LYRICS_MODE, "words")
        Graph.settings.set(Settings.LYRICS_RADIO_DELAY, 0.0)
    }
}
