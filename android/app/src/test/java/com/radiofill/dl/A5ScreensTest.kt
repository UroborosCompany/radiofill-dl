package com.radiofill.dl

import androidx.activity.ComponentActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.longClick
import androidx.test.core.app.ApplicationProvider
import com.github.takahirom.roborazzi.captureRoboImage
import com.radiofill.dl.core.data.AlarmRow
import com.radiofill.dl.core.data.FavoriteRow
import com.radiofill.dl.core.data.RecordScheduleRow
import com.radiofill.dl.core.data.RecordingRow
import com.radiofill.dl.core.data.Station
import com.radiofill.dl.core.data.nowSec
import com.radiofill.dl.core.player.NowPlaying
import com.radiofill.dl.core.player.PlaybackState
import com.radiofill.dl.core.player.PlayerConnection
import com.radiofill.dl.core.sched.AlarmScreen
import com.radiofill.dl.core.sched.AlarmSource
import com.radiofill.dl.core.sched.Ring
import com.radiofill.dl.core.sched.Timing
import com.radiofill.dl.feature.widget.Widgets
import com.radiofill.dl.ui.AppActions
import com.radiofill.dl.ui.theme.LocalPalette
import com.radiofill.dl.ui.theme.RadioFillTheme
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Экраны этапа A5: «Записи», «Будильники», окно будильника, настройки, виджеты. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@org.robolectric.annotation.ConscryptMode(org.robolectric.annotation.ConscryptMode.Mode.OFF)
@Config(sdk = [35], qualifiers = "ru-w360dp-h780dp-xxhdpi")
class A5ScreensTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    private val night = Station("t-1", "Ночной Джаз FM", "http://example.invalid/1", country = "Россия", tags = listOf("jazz"), codec = "MP3", bitrate = 128)
    private val rock = Station("t-3", "Rock Wave", "http://example.invalid/3", country = "Германия", tags = listOf("rock"), codec = "MP3", bitrate = 192)

    @Before
    fun seed() = runBlocking {
        android.graphics.Bitmap.createBitmap(1, 1, android.graphics.Bitmap.Config.ARGB_8888).copyPixelsToBuffer(java.nio.ByteBuffer.allocate(4))
        val db = Graph.db
        val now = nowSec()
        listOf(night, rock).forEachIndexed { i, st -> db.stations().putFavorite(FavoriteRow(st.uuid, st.toJson().toString(), position = i, addedAt = now)) }
        val rec = db.rec()
        rec.addRecording(RecordingRow(kind = "song", path = "/nonexistent/a.mp3", stationUuid = night.uuid, stationName = night.name, station = night.toJson().toString(),
            artist = "Северные огни", title = "Город засыпает", startedAt = now - 600, duration = 232.0, size = 5_870_000, fmt = "mp3"))
        rec.addRecording(RecordingRow(kind = "song", path = "/nonexistent/b.mp3", stationUuid = night.uuid, stationName = night.name, station = night.toJson().toString(),
            artist = "Лиса Ветра", title = "Тёплый ветер", startedAt = now - 300, duration = 187.0, size = 4_400_000, fmt = "mp3", incomplete = true))
        rec.addRecording(RecordingRow(kind = "full", path = "/nonexistent/c.aac", stationUuid = rock.uuid, stationName = rock.name, station = rock.toJson().toString(),
            startedAt = now - 86400, duration = 7200.0, size = 115_000_000, fmt = "aac",
            songs = """[{"t":0,"artist":"Queen","title":"Bohemian Rhapsody"},{"t":355,"artist":"","title":""}]"""))
        rec.addSchedule(RecordScheduleRow(station = rock.toJson().toString(), stationName = rock.name, startMin = 20 * 60, endMin = 22 * 60, days = 1 or 4 or 16, mode = "full"))
        rec.addAlarm(AlarmRow(timeMin = 7 * 60, days = Timing.WEEKDAYS, source = AlarmSource(AlarmSource.STATION, night, name = night.name).toJson(), label = "Работа"))
        rec.addAlarm(AlarmRow(timeMin = 9 * 60 + 30, days = Timing.WEEKEND, source = AlarmSource(AlarmSource.LIKED, name = "").toJson(), enabled = false))
        PlaybackState.remember(night)
        PlaybackState.update { it.copy(station = night, artist = "Северные огни", title = "Город засыпает", songKey = "северные огни|город засыпает", isPlaying = true, playWhenReady = true) }
        Thread.sleep(400)
    }

    private fun actions() = AppActions(PlayerConnection(ApplicationProvider.getApplicationContext<App>()), {}, {}, {}, {}, {}, {})

    private fun screen(content: @Composable () -> Unit) {
        rule.setContent {
            RadioFillTheme(true) {
                Box(Modifier.fillMaxSize().background(LocalPalette.current.background)) { content() }
            }
        }
        rule.waitForIdle()
    }

    private fun shot(name: String) {
        repeat(3) { Thread.sleep(250); org.robolectric.shadows.ShadowLooper.idleMainLooper(); rule.waitForIdle() }
        rule.mainClock.advanceTimeBy(1200)
        rule.waitForIdle()
        rule.onRoot().captureRoboImage("build/outputs/roborazzi/$name.png")
    }

    @Test fun recordings() {
        val a = actions()
        screen { com.radiofill.dl.ui.screens.RecordingsScreen(a) }
        rule.onNodeWithText("Записи").assertExists()
        rule.onNodeWithText("Северные огни — Город засыпает").assertExists()
        rule.onAllNodesWithText("Rock Wave · 20:00–22:00", substring = true).onFirst().assertExists()
        rule.onNodeWithText("Пн, Ср, Пт · весь эфир").assertExists()
        rule.onNodeWithText("Сегодня").assertExists()
        shot("11_recordings")
        // меню записи: песни внутри «весь эфир»
        rule.onAllNodes(hasScrollAction()).onFirst().performScrollToNode(hasText("Rock Wave — ", substring = true))
        rule.onNodeWithText("Rock Wave — ", substring = true).performClick(); rule.waitForIdle()
        // файла нет — сообщение, а не падение
    }

    @Test fun scheduleSheet() {
        val a = actions()
        screen { com.radiofill.dl.ui.screens.RecordingsScreen(a) }
        rule.onNodeWithTag("sched-add").performClick(); rule.waitForIdle()
        rule.onNodeWithTag("sched-sheet").assertExists()
        rule.onNodeWithText("Каждый день").assertExists()
        shot("11b_schedule")
        rule.onNodeWithText("По будням").performClick(); rule.waitForIdle()
        rule.onNodeWithTag("sched-save").performClick(); rule.waitForIdle()
        Thread.sleep(500); rule.waitForIdle()
        val all = runBlocking { Graph.db.rec().schedulesNow() }
        assertEquals(2, all.size)
        assertTrue(all.any { it.days == Timing.WEEKDAYS && it.stationName == night.name && it.startMin == 20 * 60 })
    }

    @Test fun alarms() {
        val a = actions()
        screen { com.radiofill.dl.ui.screens.AlarmsScreen(a) }
        rule.onNodeWithText("07:00").assertExists()
        rule.onNodeWithText("Работа · По будням · Ночной Джаз FM").assertExists()
        rule.onNodeWithText("Следующий:", substring = true).assertExists()
        shot("14_alarms")
        rule.onNodeWithTag("alarm-add").performClick(); rule.waitForIdle()
        rule.onNodeWithTag("alarm-sheet").assertExists()
        shot("14b_alarm_new")
        rule.onNodeWithTag("alarm-save").performClick(); rule.waitForIdle()
        Thread.sleep(500); rule.waitForIdle()
        assertEquals(3, runBlocking { Graph.db.rec().alarmsNow() }.size)
    }

    /** Долгое нажатие на будильник — удалить (с подтверждением). */
    @Test fun alarmLongPressDelete() {
        val a = actions()
        screen { com.radiofill.dl.ui.screens.AlarmsScreen(a) }
        rule.onNodeWithText("07:00").performTouchInput { longClick() }; rule.waitForIdle()
        rule.onNodeWithText("Удалить будильник на 07:00?").assertExists()
        rule.onNodeWithTag("alarm-delete-ok").performClick(); rule.waitForIdle()
        Thread.sleep(500); rule.waitForIdle()
        val left = runBlocking { Graph.db.rec().alarmsNow() }
        assertEquals(listOf(9 * 60 + 30), left.map { it.timeMin })
    }

    /** Уведомление будильника не должно быть «тихим» (тихая группа AndroidX отключает полноэкранное окно). */
    @Test fun alarmNotificationNotSilentGroup() {
        val ctx = ApplicationProvider.getApplicationContext<App>()
        val r = Ring(1, "", AlarmSource(AlarmSource.STATION, night, name = night.name), 35.0, 3, false, System.currentTimeMillis())
        val svc = org.robolectric.Robolectric.buildService(com.radiofill.dl.core.sched.AlarmService::class.java).create().get()
        val m = com.radiofill.dl.core.sched.AlarmService::class.java.getDeclaredMethod("build", Ring::class.java).apply { isAccessible = true }
        val n = m.invoke(svc, r) as android.app.Notification
        assertTrue("есть полноэкранное окно", n.fullScreenIntent != null)
        assertTrue("не в «тихой» группе: ${n.group}", n.group == null)
        val ch = ctx.getSystemService(android.app.NotificationManager::class.java).getNotificationChannel(n.channelId)
        assertEquals(android.app.NotificationManager.IMPORTANCE_HIGH, ch.importance)
    }

    @Test fun alarmRinging() {
        val r = Ring(1, "", AlarmSource(AlarmSource.STATION, night, name = night.name), 35.0, 3, false, System.currentTimeMillis())
        rule.setContent { RadioFillTheme(true) { AlarmScreen(r, {}, {}) } }
        rule.waitForIdle()
        rule.onNodeWithText("Отложить 10 мин").assertExists()
        rule.onNodeWithText("Стоп").assertExists()
        rule.onNodeWithText("Громкость плавно растёт").assertExists()
        shot("14c_alarm_ring")
    }

    @Test fun settingsA5() {
        val a = actions()
        screen { com.radiofill.dl.ui.screens.SettingsScreen(a) }
        val list = rule.onAllNodes(hasScrollAction()).onFirst()
        list.performScrollToNode(hasText("Режим записи")); rule.onNodeWithText("Режим записи").assertExists()
        shot("12_settings_rec")
        list.performScrollToNode(hasText("О смене песни")); rule.onNodeWithText("О смене песни").performClick(); rule.waitForIdle()
        assertTrue(Graph.settings.notifyEnabled)
        list.performScrollToNode(hasText("Только когда свёрнуто")); rule.onNodeWithText("Только когда свёрнуто").assertExists()
        shot("12b_settings_notify")
        list.performScrollToNode(hasText("Продолжать при подключении наушников"))
        rule.onNodeWithText("Продолжать при подключении наушников").performClick(); rule.waitForIdle()
        assertTrue(Graph.settings.resumeOnHeadphones)
        list.performScrollToNode(hasText("Ставить на паузу")); rule.onNodeWithText("Ставить на паузу").performClick(); rule.waitForIdle()
        assertEquals("pause", Graph.settings.duckMode)
    }

    @Test fun widgetsInflate() = runBlocking {
        val ctx = ApplicationProvider.getApplicationContext<App>()
        val now = PlaybackState.now.value
        assertEquals("Город засыпает" to "Северные огни · Ночной Джаз FM", Widgets.texts(ctx, now))
        assertEquals("RadioFill DL" to "Нажмите ▶ — включится последняя станция", Widgets.texts(ctx, NowPlaying()))
        Thread.sleep(300)
        for ((layout, large) in listOf(R.layout.widget_small to false, R.layout.widget_large to true)) {
            val v = Widgets.build(layout, now, null, large).apply(ctx, android.widget.FrameLayout(ctx))
            assertEquals("Город засыпает", v.findViewById<android.widget.TextView>(R.id.w_title).text.toString())
            if (large) assertEquals("Rock Wave", v.findViewById<android.widget.TextView>(R.id.w_t1_name).text.toString())
        }
    }
}
