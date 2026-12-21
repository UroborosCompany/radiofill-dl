package com.radiofill.dl

import androidx.activity.ComponentActivity
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.performScrollToNode
import androidx.test.core.app.ApplicationProvider
import com.github.takahirom.roborazzi.captureRoboImage
import com.radiofill.dl.core.player.NowPlaying
import com.radiofill.dl.core.player.PlaybackState
import com.radiofill.dl.core.player.PlayerConnection
import com.radiofill.dl.ui.MainScreen
import com.radiofill.dl.ui.MainViewModel
import com.radiofill.dl.ui.screens.HELP_TOPICS
import com.radiofill.dl.ui.theme.RadioFillTheme
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** A7: раздел «Помощь». */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@org.robolectric.annotation.ConscryptMode(org.robolectric.annotation.ConscryptMode.Mode.OFF)
@Config(sdk = [35], qualifiers = "ru-w360dp-h780dp-xxhdpi")
class A7ScreensTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    private fun idle() { repeat(3) { Thread.sleep(200); org.robolectric.shadows.ShadowLooper.idleMainLooper(); rule.waitForIdle() } }

    private fun openHelp(dark: Boolean) {
        PlaybackState.update { NowPlaying() }
        val ctx = ApplicationProvider.getApplicationContext<App>()
        val conn = PlayerConnection(ctx)
        val vm = MainViewModel()
        rule.setContent { RadioFillTheme(dark) { MainScreen(conn, vm, 0, dark) { } } }
        rule.waitForIdle()
        rule.onNodeWithTag("gear").performClick(); idle()
        rule.onAllNodes(androidx.compose.ui.test.hasScrollAction()).onFirst().performScrollToNode(androidx.compose.ui.test.hasTestTag("s_help"))
        rule.onNodeWithTag("s_help").performClick(); idle()
    }

    @Test fun helpDark() {
        openHelp(true)
        rule.onNodeWithText("Как обновить приложение").assertExists()
        rule.onNodeWithTag("help-7").performClick(); idle()
        rule.onNodeWithText("Разрешить", substring = true).assertExists()
        rule.onRoot().captureRoboImage("build/outputs/roborazzi/70_help_dark.png")
    }

    @Test fun helpLightAndAllTopicsResolve() {
        openHelp(false)
        rule.onNodeWithTag("help-3").performClick(); idle()
        rule.onRoot().captureRoboImage("build/outputs/roborazzi/71_help_light.png")
        val ctx = ApplicationProvider.getApplicationContext<App>()
        for ((q, a) in HELP_TOPICS) {
            assertTrue(ctx.getString(q).isNotBlank())
            val ans = ctx.getString(a)
            assertTrue(ans, ans.length > 60 && !ans.contains("\\\\n"))
        }
    }

    @Test fun ytDlpErrorIsReadable() {
        // так выглядела ошибка 1.0.0: класс упал при инициализации, а снаружи видно только сжатое имя «a31»
        val e = ExceptionInInitializerError(RuntimeException("class a31 is not a concrete class"))
        val text = com.radiofill.dl.feature.youtube.YtDlp.describe(e)
        assertTrue(text, text == "RuntimeException: class a31 is not a concrete class")
        val ctx = ApplicationProvider.getApplicationContext<App>()
        val msg = ctx.getString(R.string.ytdlp_init_failed, text)
        assertTrue(msg, msg.startsWith("yt-dlp не запустился (RuntimeException"))
    }

    @Test fun aboutShowsLogoLinkAndUpdates() {
        PlaybackState.update { NowPlaying() }
        val ctx = ApplicationProvider.getApplicationContext<App>()
        val conn = PlayerConnection(ctx)
        val vm = MainViewModel()
        rule.setContent { RadioFillTheme(true) { MainScreen(conn, vm, 0, true) { } } }
        rule.waitForIdle()
        rule.onNodeWithTag("gear").performClick(); idle()
        val list = rule.onAllNodes(androidx.compose.ui.test.hasScrollAction()).onFirst()
        list.performScrollToNode(androidx.compose.ui.test.hasTestTag("about_logo"))
        rule.onNodeWithTag("about_logo").assertExists()
        rule.onNodeWithText("github.com/UroborosCompany").assertExists()
        list.performScrollToNode(androidx.compose.ui.test.hasTestTag("app_update_check"))
        rule.onNodeWithText("Обновлять приложение автоматически").assertExists()
        rule.onRoot().captureRoboImage("build/outputs/roborazzi/72_about_dark.png")
    }

    @Test fun updaterPicksNewestApk() {
        val json = """[
          {"draft":false,"prerelease":false,"html_url":"h1","assets":[{"name":"RadioFill_DL_1.1.0_setup.exe","browser_download_url":"x","size":1}]},
          {"draft":false,"prerelease":false,"html_url":"h2","assets":[{"name":"RadioFill_DL_1.1.0_android.apk","browser_download_url":"u110","size":50,"digest":"sha256:ABCD"}]},
          {"draft":true,"prerelease":false,"html_url":"h3","assets":[{"name":"RadioFill_DL_9.0.0_android.apk","browser_download_url":"bad","size":1}]},
          {"draft":false,"prerelease":false,"html_url":"h4","assets":[{"name":"RadioFill_DL_1.0.10_android.apk","browser_download_url":"u1010","size":1}]}
        ]"""
        val r = com.radiofill.dl.feature.update.AppUpdater.parse(json)!!
        assertTrue(r.toString(), r.version == "1.1.0" && r.url == "u110" && r.sha256 == "abcd" && r.size == 50L)
        val u = com.radiofill.dl.feature.update.AppUpdater
        assertTrue(u.compare("1.0.10", "1.0.9") > 0 && u.compare("1.1", "1.1.0") == 0 && u.compare("1.0.1", "1.1.0") < 0)
        assertTrue(u.isNewer(r, "1.0.1") && !u.isNewer(r, "1.1.0"))
    }
}
