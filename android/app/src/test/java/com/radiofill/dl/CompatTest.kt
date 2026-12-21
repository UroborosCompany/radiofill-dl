package com.radiofill.dl

import android.app.AlarmManager
import android.app.Application
import android.app.Notification
import android.app.NotificationManager
import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaController
import androidx.media3.session.MediaSessionService
import androidx.media3.session.SessionToken
import androidx.media3.test.utils.TestExoPlayerBuilder
import androidx.test.core.app.ApplicationProvider
import com.radiofill.dl.core.data.Station
import com.radiofill.dl.core.player.AppVolume
import com.radiofill.dl.core.player.NowPlaying
import com.radiofill.dl.core.player.PlaybackService
import com.radiofill.dl.core.player.PlaybackState
import com.radiofill.dl.core.player.PlayerConnection
import com.radiofill.dl.core.sched.AlarmService
import com.radiofill.dl.core.sched.AlarmSource
import com.radiofill.dl.core.sched.Ring
import com.radiofill.dl.core.sched.ExactAlarms
import com.radiofill.dl.feature.recorder.RecInfo
import com.radiofill.dl.feature.recorder.RecorderService
import com.radiofill.dl.feature.widget.SmallWidget
import com.radiofill.dl.feature.widget.Widgets
import com.radiofill.dl.ui.MainScreen
import com.radiofill.dl.ui.MainViewModel
import com.radiofill.dl.ui.theme.RadioFillTheme
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.time.Duration

/**
 * Проверка на разных версиях Android (A7): 9, 11, 13, 14, 15, 16. Всё, что зависит от версии системы:
 * служба воспроизведения и её уведомление, каналы уведомлений, будильник (точное время, полноэкранное окно),
 * служба записи, виджет, папка записей, главный экран и «Помощь».
 */
@androidx.annotation.OptIn(UnstableApi::class)
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@org.robolectric.annotation.ConscryptMode(org.robolectric.annotation.ConscryptMode.Mode.OFF)
@Config(sdk = [28, 30, 33, 34, 35, 36], qualifiers = "ru-w360dp-h780dp-xxhdpi")
class CompatTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()
    private val ctx get() = ApplicationProvider.getApplicationContext<Context>()
    private val st = Station("t-compat", "Ночной Джаз FM", "http://example.invalid/compat", codec = "MP3", bitrate = 128)
    private var controller: MediaController? = null
    private var svc: org.robolectric.android.controller.ServiceController<PlaybackService>? = null

    @After fun tearDown() {
        controller?.release()
        svc?.destroy()
        PlaybackService.playerFactory = null
        PlaybackState.update { NowPlaying() }
    }

    private fun until(what: String, cond: () -> Boolean) {
        repeat(600) {
            if (cond()) return
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(20))
            Thread.sleep(2)
        }
        fail("SDK ${Build.VERSION.SDK_INT}: не дождались — $what")
    }

    @Test fun playbackServiceNotification() {
        AppVolume.fadeEnabled.value = false
        PlaybackService.playerFactory = { c -> TestExoPlayerBuilder(c).setMediaSourceFactory(PlaybackServiceTest.IcyFactory()).build() }
        val sc = Robolectric.buildService(PlaybackService::class.java).create().also { svc = it }
        val cn = ComponentName(ctx, PlaybackService::class.java)
        val binder = sc.get().onBind(Intent(MediaSessionService.SERVICE_INTERFACE).setComponent(cn))
        shadowOf(ctx as Application).setComponentNameAndServiceForBindService(cn, binder)
        val future = MediaController.Builder(ctx, SessionToken(ctx, cn)).buildAsync()
        until("подключение к службе") { future.isDone }
        val c = future.get().also { controller = it }
        PlaybackState.remember(st)
        c.setMediaItem(PlaybackService.mediaItemFor(st)); c.prepare(); c.play()
        until("песня") { PlaybackState.now.value.title == "Город засыпает" }
        var n: Notification? = null
        until("уведомление плеера") {
            n = shadowOf(sc.get()).lastForegroundNotification
            n?.extras?.getCharSequence(Notification.EXTRA_TITLE)?.toString() == "Город засыпает"
        }
        assertTrue((n!!.actions?.size ?: 0) >= 1)
        c.pause()
        until("пауза") { !PlaybackState.now.value.playWhenReady }
    }

    @Test fun alarmAndChannels() {
        val nm = ctx.getSystemService(NotificationManager::class.java)
        val r = Ring(1, "", AlarmSource(AlarmSource.STATION, st, name = st.name), 35.0, 3, false, System.currentTimeMillis())
        val service = Robolectric.buildService(AlarmService::class.java).create().get()
        val m = AlarmService::class.java.getDeclaredMethod("build", Ring::class.java).apply { isAccessible = true }
        val n = m.invoke(service, r) as Notification
        assertNotNull("полноэкранное окно будильника", n.fullScreenIntent)
        assertEquals(NotificationManager.IMPORTANCE_HIGH, nm.getNotificationChannel(n.channelId).importance)
        // точное время: на 12+ разрешение может быть не дано — тогда будильник всё равно ставится (неточно), без падения
        val at = System.currentTimeMillis() + 3_600_000
        ExactAlarms.setRing(ctx, at)
        val am = ctx.getSystemService(AlarmManager::class.java)
        val next = shadowOf(am).scheduledAlarms.maxByOrNull { it.triggerAtTime }
        assertNotNull("SDK ${Build.VERSION.SDK_INT}: будильник поставлен", next)
        assertEquals(at, next!!.triggerAtTime)
        if (Build.VERSION.SDK_INT >= 34) ExactAlarms.fullScreenIntent(ctx)   // не падает
    }

    @Suppress("UNCHECKED_CAST")
    private fun setActive(list: List<RecInfo>) {
        val f = Graph.recorder.javaClass.getDeclaredField("_active").apply { isAccessible = true }
        (f.get(Graph.recorder) as kotlinx.coroutines.flow.MutableStateFlow<List<RecInfo>>).value = list
    }

    private fun rec(elapsed: Long, title: String) =
        RecInfo(1, st, "songs", "recording", "", elapsed, elapsed * 16_000, 0, "Северные огни", title, 0, false, "original")

    @Test fun recorderServiceForeground() {
        setActive(listOf(rec(5, "Город засыпает")))
        try {
            val sc = Robolectric.buildService(RecorderService::class.java).create().startCommand(0, 1)
            shadowOf(Looper.getMainLooper()).idle()
            val nm = ctx.getSystemService(NotificationManager::class.java)
            fun text() = shadowOf(nm).getNotification(RecorderService.NOTIF_ID)?.extras?.getCharSequence(Notification.EXTRA_TEXT)?.toString().orEmpty()
            val n = shadowOf(sc.get()).lastForegroundNotification
            assertNotNull("SDK ${Build.VERSION.SDK_INT}: уведомление записи", n)
            assertNotNull(nm.getNotificationChannel(n!!.channelId))
            assertTrue(text(), text().contains("0:05"))
            // экран включён — время идёт каждую секунду
            setActive(listOf(rec(6, "Город засыпает"))); shadowOf(Looper.getMainLooper()).idle()
            assertTrue(text(), text().contains("0:06"))
            // экран выключен — секунды не обновляют уведомление (батарея), а смена песни — обновляет
            shadowOf(ctx.getSystemService(android.os.PowerManager::class.java)).setIsInteractive(false)
            setActive(listOf(rec(7, "Город засыпает"))); shadowOf(Looper.getMainLooper()).idle()
            assertTrue(text(), text().contains("0:06"))
            setActive(listOf(rec(8, "Фонари"))); shadowOf(Looper.getMainLooper()).idle()
            assertTrue(text(), text().contains("0:08"))
            shadowOf(ctx.getSystemService(android.os.PowerManager::class.java)).setIsInteractive(true)
            // запись кончилась — служба уходит
            setActive(emptyList()); shadowOf(Looper.getMainLooper()).idle()
            assertTrue(shadowOf(sc.get()).isStoppedBySelf)
            sc.destroy()
        } finally {
            setActive(emptyList())
        }
        // папка записей по умолчанию — «Музыка/RadioFill DL/Записи»
        val base = Graph.recorder.storage.defaultBase().absolutePath
        assertTrue(base, base.endsWith("Music/RadioFill DL/Записи"))
    }

    @Test fun widgetUpdates() {
        val mgr = AppWidgetManager.getInstance(ctx)
        val id = shadowOf(mgr).createWidget(SmallWidget::class.java, R.layout.widget_small)
        PlaybackState.update { NowPlaying(station = st, artist = "Северные огни", title = "Город засыпает", isPlaying = true, playWhenReady = true) }
        Widgets.requestUpdate()
        until("виджет обновлён") {
            val v = shadowOf(mgr).getViewFor(id)
            v?.findViewById<android.widget.TextView>(R.id.w_title)?.text?.toString() == "Город засыпает"
        }
    }

    @Test fun mainScreenAndHelp() {
        val conn = PlayerConnection(ctx)
        val vm = MainViewModel()
        rule.setContent { RadioFillTheme(true) { MainScreen(conn, vm, 0, true) { } } }
        rule.waitForIdle()
        // Главная → ⚙ → «Помощь» → вопрос раскрывается
        rule.onAllNodesWithTag("gear").onFirst().performClick(); rule.waitForIdle()
        rule.onAllNodes(hasScrollAction()).onFirst().performScrollToNode(hasTestTag("s_help"))
        rule.onNodeWithTag("s_help").performClick(); rule.waitForIdle()
        rule.onNodeWithTag("help").assertExists()
        rule.onNodeWithTag("help-7").performClick(); rule.waitForIdle()
        rule.onNodeWithTag("help-answer", useUnmergedTree = true).assertExists()
    }
}
