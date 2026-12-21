package com.radiofill.dl

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.Modifier
import com.radiofill.dl.ui.AppActions
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.assertEquals
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.doubleClick
import androidx.compose.ui.test.performTouchInput
import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.runtime.collectAsState
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import com.github.takahirom.roborazzi.captureRoboImage
import com.radiofill.dl.core.data.FavoriteRow
import com.radiofill.dl.core.data.HistorySongRow
import com.radiofill.dl.core.data.HistoryStationRow
import com.radiofill.dl.core.data.StarredSongRow
import com.radiofill.dl.core.data.Station
import com.radiofill.dl.core.data.nowSec
import com.radiofill.dl.core.player.AppVolume
import com.radiofill.dl.core.player.PlaybackState
import com.radiofill.dl.core.player.PlayerConnection
import com.radiofill.dl.ui.MainScreen
import com.radiofill.dl.ui.MainViewModel
import com.radiofill.dl.ui.theme.RadioFillTheme
import kotlinx.coroutines.runBlocking
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import kotlinx.coroutines.flow.first
import androidx.compose.ui.test.performTextInput
import com.radiofill.dl.feature.youtube.Track
import com.radiofill.dl.core.player.QueueState

/** Экраны YouTube без сети: Библиотека, плейлист, ♡, плеер с очередью, ссылка в поиске, настройки. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@org.robolectric.annotation.ConscryptMode(org.robolectric.annotation.ConscryptMode.Mode.OFF)
@Config(sdk = [35], qualifiers = "ru-w360dp-h780dp-xxhdpi")
class YtScreensTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    private val tracks = listOf(
        Track("aaaaaaaaaa1", "Тёплый ветер", "Лиса Ветра", album = "Сезоны", albumId = "MPREb_x1", durationSec = 214),
        Track("aaaaaaaaaa2", "Последний трамвай", "Станция Заря", durationSec = 187, explicit = true),
        Track("aaaaaaaaaa3", "Северные огни (Live)", "Северные огни", durationSec = 1260, isVideo = true),
    )

    @Before
    fun warmUp() {
        android.graphics.Bitmap.createBitmap(1, 1, android.graphics.Bitmap.Config.ARGB_8888).copyPixelsToBuffer(java.nio.ByteBuffer.allocate(4))
        PlaybackState.update { com.radiofill.dl.core.player.NowPlaying() }
        PlaybackState.updateQueue { QueueState() }
    }

    private fun show() {
        val ctx = ApplicationProvider.getApplicationContext<App>()
        val conn = PlayerConnection(ctx)
        val vm = MainViewModel()
        rule.setContent { RadioFillTheme(true) { MainScreen(conn, vm, 0, true) { } } }
        rule.waitForIdle()
    }

    private fun idle() { repeat(3) { Thread.sleep(250); org.robolectric.shadows.ShadowLooper.idleMainLooper(); rule.waitForIdle() } }

    private fun shot(name: String) {
        idle(); rule.mainClock.advanceTimeBy(1000); rule.waitForIdle()
        rule.onRoot().captureRoboImage("build/outputs/roborazzi/$name.png")
    }

    @Test fun libraryPlaylistAndLiked() {
        val id = runBlocking { Graph.ytLibrary.createPlaylist("В дорогу", tracks) }
        Graph.ytLibrary.toggleLike(tracks[0])
        idle()
        show()
        rule.onNodeWithText("Библиотека", useUnmergedTree = true).performClick(); idle()
        rule.onNodeWithText("Плейлисты").assertExists()
        rule.onNodeWithText("Любимые треки").assertExists()
        shot("20_library_yt")
        rule.onNodeWithText("Плейлисты").performClick(); idle()
        rule.onNodeWithText("В дорогу").performClick(); idle()
        rule.onNodeWithText("Последний трамвай").assertExists()
        shot("21_local_playlist")
        val name = runBlocking { kotlinx.coroutines.withTimeout(5000) { Graph.ytLibrary.playlistName(id).first { it != null } } }
        assertEquals("В дорогу", name)
    }

    @Test fun likedScreen() {
        tracks.forEach { Graph.ytLibrary.toggleLike(it) }
        idle()
        show()
        rule.onNodeWithText("Библиотека", useUnmergedTree = true).performClick(); idle()
        rule.onNodeWithText("Любимые треки").performClick(); idle()
        rule.onNodeWithText("Тёплый ветер").assertExists()
        shot("22_liked")
        tracks.forEach { Graph.ytLibrary.toggleLike(it) }
    }

    @Test fun fullPlayerWithQueue() {
        PlaybackState.updateQueue { QueueState(tracks, index = 0, repeat = androidx.media3.common.Player.REPEAT_MODE_ONE) }
        PlaybackState.update { it.copy(track = tracks[0], playWhenReady = true, isPlaying = true) }
        show()
        rule.onNodeWithTag("mini-yt").assertExists()
        shot("23_mini_yt")
        rule.onNodeWithTag("mini-yt").performClick(); idle()
        rule.onNodeWithTag("yt-player").assertExists()
        rule.onNodeWithTag("seekbar").assertExists()
        rule.onNodeWithTag("repeat-one").assertExists()
        shot("24_yt_player")
        rule.onNodeWithTag("view-queue").performClick(); idle()
        rule.onNodeWithTag("queue").assertExists()
        rule.onNodeWithText("Северные огни (Live)").assertExists()
        shot("25_yt_queue")
    }

    @Test fun trackMenu() {
        PlaybackState.updateQueue { QueueState(tracks, index = 0) }
        PlaybackState.update { it.copy(track = tracks[0]) }
        show()
        rule.onNodeWithTag("mini-yt").performClick(); idle()
        rule.onAllNodesWithText("Тёплый ветер").onFirst().assertExists()
        rule.onNodeWithTag("like").performClick(); idle()
        assertTrue(tracks[0].videoId in Graph.ytLibrary.likedIds.value)
        rule.onNodeWithTag("like").performClick(); idle()
        assertFalse(tracks[0].videoId in Graph.ytLibrary.likedIds.value)
    }

    @Test fun linkInSearch() {
        show()
        rule.onNodeWithText("Поиск", useUnmergedTree = true).performClick(); idle()
        rule.onNodeWithTag("search-field").performTextInput("https://music.youtube.com/playlist?list=PLabcdefghijklmnop")
        repeat(4) { Thread.sleep(300); org.robolectric.shadows.ShadowLooper.idleMainLooper(); rule.mainClock.advanceTimeBy(600) }
        rule.waitForIdle()
        rule.onNodeWithTag("link-card").assertExists()
        rule.onNodeWithTag("search-tabs").assertDoesNotExist()
        shot("26_search_link")
    }

    @Test fun settingsYouTube() {
        val actions = AppActions(PlayerConnection(ApplicationProvider.getApplicationContext<App>()), {}, {}, {}, {}, {}, {})
        rule.setContent {
            RadioFillTheme(true) {
                androidx.compose.foundation.layout.Box(Modifier.fillMaxSize().background(com.radiofill.dl.ui.theme.LocalPalette.current.background)) {
                    com.radiofill.dl.ui.screens.SettingsScreen(actions)
                }
            }
        }
        rule.waitForIdle()
        rule.onAllNodes(androidx.compose.ui.test.hasScrollAction()).onFirst().performScrollToNode(androidx.compose.ui.test.hasText("Бесконечный микс"))
        shot("27_settings_yt")
        val before = Graph.settings.ytInfiniteMix
        rule.onNodeWithText("Бесконечный микс").performClick(); rule.waitForIdle()
        assertEquals(!before, Graph.settings.ytInfiniteMix)
        rule.onNodeWithText("Бесконечный микс").performClick(); rule.waitForIdle()
        rule.onAllNodes(androidx.compose.ui.test.hasScrollAction()).onFirst().performScrollToNode(androidx.compose.ui.test.hasTestTag("update-components"))
        rule.onNodeWithText("Обновить компоненты").assertExists()
    }
}
