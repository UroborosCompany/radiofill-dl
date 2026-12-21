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

/**
 * Скриншоты основных экранов (Robolectric + Roborazzi): проверка, что всё запускается и выглядит как в макете.
 * Картинки — app/build/outputs/roborazzi/. Данные — придуманные, как в макете.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@org.robolectric.annotation.ConscryptMode(org.robolectric.annotation.ConscryptMode.Mode.OFF)   // нативный Conscrypt падает при параллельных HTTPS
@Config(sdk = [35], qualifiers = "ru-w360dp-h780dp-xxhdpi")
class ScreensTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    private val night = Station("t-1", "Ночной Джаз FM", "http://example.invalid/1", country = "Россия", tags = listOf("jazz", "smooth"), codec = "MP3", bitrate = 128)
    private val lofi = Station("t-2", "Lo-Fi Café", "http://example.invalid/2", country = "Франция", tags = listOf("lofi", "chill"), codec = "AAC", bitrate = 128)
    private val rock = Station("t-3", "Rock Wave", "http://example.invalid/3", country = "Германия", tags = listOf("rock"), codec = "MP3", bitrate = 192)
    private val retro = Station("t-4", "Ретро 80", "http://example.invalid/4", country = "Россия", tags = listOf("80s", "retro"), codec = "OGG", bitrate = 160)

    @Before
    fun seed() = runBlocking {
        // JniConstants нативной среды Robolectric инициализируются при первом обращении; если первым окажется
        // фоновый поток (декодер картинок, SQLite), FindClass падает «Class not found: java/nio/FloatBuffer».
        android.graphics.Bitmap.createBitmap(1, 1, android.graphics.Bitmap.Config.ARGB_8888)
            .copyPixelsToBuffer(java.nio.ByteBuffer.allocate(4))
        val db = Graph.db
        val now = nowSec()
        listOf(night, lofi, rock, retro).forEachIndexed { i, st ->
            db.stations().putFavorite(FavoriteRow(st.uuid, st.toJson().toString(), position = i, addedAt = now))
            db.stations().addHistoryStation(HistoryStationRow(uuid = st.uuid, data = st.toJson().toString(), startedAt = now - i * 3600, duration = 1800.0))
        }
        listOf("Северные огни" to "Город засыпает", "Лиса Ветра" to "Тёплый ветер", "Станция Заря" to "Последний трамвай").forEachIndexed { i, (a, t) ->
            db.songs().addSong(HistorySongRow(artist = a, title = t, raw = "$a - $t", stationUuid = night.uuid, stationName = night.name, playedAt = now - i * 240))
        }
        db.songs().putStarred(
            StarredSongRow(key = "северные огни|город засыпает", artist = "Северные огни", title = "Город засыпает", raw = "", stationUuid = night.uuid,
                stationName = night.name, station = night.toJson().toString(), starredAt = now),
        )
        AppVolume.volume.value = 37.0
        PlaybackState.remember(night)
        PlaybackState.update {
            it.copy(station = night, artist = "Северные огни", title = "Город засыпает", raw = "Северные огни - Город засыпает",
                songKey = "северные огни|город засыпает", isPlaying = true, playWhenReady = true)
        }
        Thread.sleep(300)
    }

    private fun show(dark: Boolean = true) {
        val ctx = ApplicationProvider.getApplicationContext<App>()
        rule.setContent {
            var d by mutableStateOf(dark)
            RadioFillTheme(d) {
                MainScreen(PlayerConnection(ctx), MainViewModel(), 0, d) { d = !d }
            }
        }
        rule.waitForIdle()
    }

    private fun shot(name: String) {
        repeat(3) { Thread.sleep(300); org.robolectric.shadows.ShadowLooper.idleMainLooper(); rule.waitForIdle() }
        rule.mainClock.advanceTimeBy(1500)
        rule.waitForIdle()
        rule.onRoot().captureRoboImage("build/outputs/roborazzi/$name.png")
    }

    /** Как в MainActivity: лямбда темы зависит от текущей темы — кнопка должна переключать туда и обратно. */
    @Test fun themeToggleBothWays() {
        Graph.settings.set(com.radiofill.dl.core.data.Settings.THEME, "dark")
        val ctx = ApplicationProvider.getApplicationContext<App>()
        val conn = PlayerConnection(ctx)   // один объект, как в MainActivity
        val vm = MainViewModel()
        rule.setContent {
            val values by Graph.settings.values.collectAsState()
            val dark = com.radiofill.dl.ui.theme.isDarkTheme(values[com.radiofill.dl.core.data.Settings.THEME] as? String ?: "dark")
            RadioFillTheme(dark) {
                MainScreen(conn, vm, 0, dark) {
                    Graph.settings.set(com.radiofill.dl.core.data.Settings.THEME, if (dark) "light" else "dark")
                }
            }
        }
        fun theme() = Graph.settings.values.value[com.radiofill.dl.core.data.Settings.THEME]
        rule.waitForIdle()
        rule.onNodeWithTag("theme_toggle").performClick(); rule.waitForIdle()
        org.junit.Assert.assertEquals("light", theme())
        rule.onNodeWithTag("theme_toggle").performClick(); rule.waitForIdle()
        org.junit.Assert.assertEquals("dark", theme())
        rule.onNodeWithTag("theme_toggle").performClick(); rule.waitForIdle()
        org.junit.Assert.assertEquals("light", theme())
    }

    @Test fun home() { show(); shot("01_home") }

    @Test fun homeLight() { show(dark = false); shot("01b_home_light") }

    @Test fun radio() { show(); rule.onNodeWithText("Радио", useUnmergedTree = true).performClick(); Thread.sleep(4000); shot("03_radio") }

    @Test fun library() { show(); rule.onNodeWithText("Библиотека").performClick(); shot("09_library") }

    @Test fun myStations() {
        show(); rule.onNodeWithText("Библиотека").performClick(); rule.waitForIdle()
        rule.onNodeWithText("Мои станции").performClick(); shot("09b_my_stations")
    }

    @Test fun heard() {
        show(); rule.onNodeWithText("Библиотека").performClick(); rule.waitForIdle()
        rule.onNodeWithText("Услышано на радио").performClick(); shot("09c_heard")
    }

    @Test fun player() { show(); rule.onAllNodesWithText("Город засыпает").onLast().performClick(); shot("04_player") }

    @Test fun playerRecent() {
        show(); rule.onAllNodesWithText("Город засыпает").onLast().performClick(); rule.waitForIdle()
        rule.onNodeWithText("Недавние песни").performClick(); shot("04b_player_recent")
    }

    @Test fun settings() { show(); rule.onNodeWithText("Главная", useUnmergedTree = true); shotSettings() }

    private fun shotSettings() {
        rule.onRoot()
        // шестерёнка — первая кнопка с иконкой настроек на главной; проще открыть через Библиотеку
        rule.onNodeWithText("Библиотека").performClick(); rule.waitForIdle()
        rule.onNodeWithText("История").performClick(); shot("09d_history")
    }

    // ---------- A2: эквалайзер ----------
    @Test fun eqSheet() {
        Graph.eq.applyPreset("Jazz")
        show(); rule.onAllNodesWithText("Город засыпает").onLast().performClick(); rule.waitForIdle()
        rule.onNodeWithTag("eq_button").performClick(); rule.waitForIdle()
        rule.onNodeWithTag("eq_sheet").assertExists()
        shot("07_eq")
        rule.onNodeWithTag("eq_presets").performScrollToNode(androidx.compose.ui.test.hasText("Rock")); rule.onNodeWithText("Rock").performClick(); rule.waitForIdle()
        assertEquals("Rock", Graph.eq.ui.value.presetId)
        // двойной тап по полосе — 0 дБ
        rule.onNodeWithTag("eq_band_0").performTouchInput { doubleClick() }
        rule.waitForIdle()
        assertEquals(0.0, Graph.eq.ui.value.gains[0], 0.0)
        // A/B
        rule.onNodeWithTag("eq_ab").performClick(); rule.waitForIdle()
        assertTrue(com.radiofill.dl.core.audio.AudioFx.state.bypass)
        rule.onNodeWithTag("eq_ab").performClick(); rule.waitForIdle()
        assertFalse(com.radiofill.dl.core.audio.AudioFx.state.bypass)
        // выключатель
        rule.onNodeWithTag("eq_switch").performClick(); rule.waitForIdle()
        assertFalse(Graph.eq.ui.value.enabled)
        shot("07c_eq_off")      // точка выключенного переключателя видна на фоне
        rule.onNodeWithTag("eq_switch").performClick(); rule.waitForIdle()
    }

    @Test fun eqSheetLight() {
        Graph.eq.applyPreset("Bass Boost")
        show(dark = false); rule.onAllNodesWithText("Город засыпает").onLast().performClick(); rule.waitForIdle()
        rule.onNodeWithTag("eq_button").performClick(); shot("07b_eq_light")
        rule.onNodeWithTag("eq_switch").performClick(); rule.waitForIdle()
        shot("07d_eq_off_light")
        rule.onNodeWithTag("eq_switch").performClick(); rule.waitForIdle()
    }

    @Test fun settingsSound() {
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
        rule.onAllNodes(androidx.compose.ui.test.hasScrollAction()).onFirst().performScrollToNode(androidx.compose.ui.test.hasText("Пресет для радио"))
        shot("10b_settings_sound")
        rule.onNodeWithText("Моно").performClick(); rule.waitForIdle()
        assertTrue(Graph.eq.ui.value.mono)
        rule.onNodeWithText("Моно").performClick(); rule.waitForIdle()
        assertFalse(Graph.eq.ui.value.mono)
    }

    /** Выбор найденной станции не должен запускать поиск заново (ошибка 0.1.1). Нужна сеть. */
    @Test fun searchResultClickKeepsResults() {
        val ctx = ApplicationProvider.getApplicationContext<App>()
        // служба воспроизведения без сети (как в PlaybackServiceTest)
        com.radiofill.dl.core.player.PlaybackService.playerFactory = { c ->
            androidx.media3.test.utils.TestExoPlayerBuilder(c).setMediaSourceFactory(PlaybackServiceTest.IcyFactory()).build()
        }
        val sc = org.robolectric.Robolectric.buildService(com.radiofill.dl.core.player.PlaybackService::class.java).create()
        val cn = android.content.ComponentName(ctx, com.radiofill.dl.core.player.PlaybackService::class.java)
        val binder = sc.get().onBind(android.content.Intent(androidx.media3.session.MediaSessionService.SERVICE_INTERFACE).setComponent(cn))
        org.robolectric.Shadows.shadowOf(ctx as android.app.Application).setComponentNameAndServiceForBindService(cn, binder)
        val vm = MainViewModel()
        val conn = PlayerConnection(ctx)
        rule.setContent { RadioFillTheme(true) { MainScreen(conn, vm, 0, true) { } } }
        rule.onNodeWithText("Поиск", useUnmergedTree = true).performClick(); rule.waitForIdle()
        vm.setQuery("jazz")
        val deadline = System.currentTimeMillis() + 25_000
        while (System.currentTimeMillis() < deadline && (vm.results.value.loading || vm.results.value.items.isEmpty() && vm.results.value.error == null)) {
            Thread.sleep(200); org.robolectric.shadows.ShadowLooper.idleMainLooper(); rule.mainClock.advanceTimeBy(500)
        }
        val before = vm.results.value
        org.junit.Assume.assumeTrue("нет сети", before.items.isNotEmpty())
        rule.waitForIdle()
        rule.onAllNodesWithText(before.items.first().name).onFirst().performClick()
        repeat(5) { Thread.sleep(150); org.robolectric.shadows.ShadowLooper.idleMainLooper(); rule.mainClock.advanceTimeBy(600) }
        rule.waitForIdle()
        assertTrue("список пересоздан", vm.results.value === before)
        assertEquals("jazz", vm.searchHistory.value.first())
        // «Найти» на клавиатуре по тому же запросу тоже не перезапускает поиск
        vm.submitSearch()
        assertTrue(vm.results.value === before)
        sc.destroy()
        com.radiofill.dl.core.player.PlaybackService.playerFactory = null
    }
}
