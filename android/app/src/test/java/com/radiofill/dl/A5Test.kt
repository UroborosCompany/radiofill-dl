package com.radiofill.dl

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.radiofill.dl.core.data.Station
import com.radiofill.dl.core.player.NowPlaying
import com.radiofill.dl.core.sched.AlarmService
import com.radiofill.dl.core.sched.AlarmSource
import com.radiofill.dl.core.sched.Alarms
import com.radiofill.dl.core.sched.Timing
import com.radiofill.dl.feature.notify.SongNotifier
import com.radiofill.dl.feature.recorder.RecSchedules
import com.radiofill.dl.feature.youtube.RadioToYt
import com.radiofill.dl.feature.youtube.SongMatch
import com.radiofill.dl.feature.youtube.Track
import com.radiofill.dl.ui.screens.brandHintRes
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.time.LocalDate
import java.time.LocalDateTime
import java.util.Calendar

/** Этап A5: радио → YouTube, будильники, расписания, уведомления о песнях (русский интерфейс). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "ru")
class A5Test {
    private val ctx: Context get() = ApplicationProvider.getApplicationContext()
    private val st = Station("u1", "Rock FM", "http://rock.example/stream")

    @Test fun songMatchPrefersOriginalSong() {
        val cands = listOf(
            Track("v1", "Bohemian Rhapsody (Official Video)", "Queen", isVideo = true),
            Track("v2", "Bohemian Rhapsody (Karaoke Version)", "Sing King"),
            Track("v3", "Bohemian Rhapsody", "Queen", album = "A Night at the Opera"),
            Track("v4", "Bohemian Rhapsody (Live Aid)", "Queen"),
        )
        assertEquals("v3", SongMatch.pick(cands, "Queen", "Bohemian Rhapsody")?.videoId)
        // в эфире live — live и подходит
        assertEquals("v4", SongMatch.pick(cands, "Queen", "Bohemian Rhapsody (Live Aid)")?.videoId)
        // ничего похожего — null (откроется поиск)
        assertNull(SongMatch.pick(listOf(Track("x", "Совсем другое", "Кто-то")), "Queen", "Bohemian Rhapsody"))
        // несколько исполнителей
        assertEquals("f", SongMatch.pick(listOf(Track("f", "Stay", "The Kid LAROI, Justin Bieber")), "Justin Bieber feat. The Kid Laroi", "Stay")?.videoId)
    }

    @Test fun heardPlaylistName() {
        val cal = Calendar.getInstance().apply { set(2026, Calendar.NOVEMBER, 30) }
        val name = RadioToYt.heardPlaylistName(cal)
        assertTrue(name, name.startsWith("Услышано на радио — 30 "))
    }

    @Test fun alarmSourceJson() {
        val s = AlarmSource(AlarmSource.STATION, st, name = st.name)
        val back = AlarmSource.parse(s.toJson())
        assertEquals(AlarmSource.STATION, back.kind); assertEquals("Rock FM", back.station?.name); assertEquals(st.url, back.station?.url)
        val pl = AlarmSource.parse(AlarmSource(AlarmSource.PLAYLIST, id = 42, name = "Утро").toJson())
        assertEquals(42L, pl.id); assertEquals("Утро", pl.name)
        assertEquals(AlarmSource.STATION, AlarmSource.parse("мусор").kind)
        assertEquals("Утро", AlarmService.sourceName(ctx, pl))
        assertEquals("Любимые треки", AlarmService.sourceName(ctx, AlarmSource(AlarmSource.LIKED)))
        assertEquals("Последняя станция", AlarmService.sourceName(ctx, AlarmSource(AlarmSource.STATION)))
    }

    @Test fun alarmTexts() {
        val now = LocalDateTime.of(2026, 11, 30, 23, 0)   // понедельник
        assertEquals("сегодня в 23:30", Alarms.whenText(ctx, now.plusMinutes(30), now))
        assertEquals("завтра в 07:00", Alarms.whenText(ctx, LocalDateTime.of(2026, 12, 1, 7, 0), now))
        assertEquals("пт в 07:00", Alarms.whenText(ctx, LocalDateTime.of(2026, 12, 4, 7, 0), now))
        assertEquals("через 8 ч", Alarms.untilText(ctx, LocalDateTime.of(2026, 12, 1, 7, 0), now))
        assertEquals("через 7 ч 15 мин", Alarms.untilText(ctx, LocalDateTime.of(2026, 12, 1, 6, 15), now))
        assertEquals("через 1 мин", Alarms.untilText(ctx, now.plusSeconds(10), now))
        assertEquals("через 2 д 3 ч", Alarms.untilText(ctx, now.plusDays(2).plusHours(3), now))
    }

    @Test fun scheduleDaysText() {
        assertEquals("Каждый день", RecSchedules.daysText(ctx, Timing.ALL_DAYS, null))
        assertEquals("По будням", RecSchedules.daysText(ctx, Timing.WEEKDAYS, null))
        assertEquals("По выходным", RecSchedules.daysText(ctx, Timing.WEEKEND, null))
        assertEquals("Пн, Ср, Пт", RecSchedules.daysText(ctx, 1 or 4 or 16, null))
        assertEquals("сегодня", RecSchedules.daysText(ctx, 0, LocalDate.now().toString()))
        assertEquals("завтра", RecSchedules.daysText(ctx, 0, LocalDate.now().plusDays(1).toString()))
        assertEquals("однократно, 05.01", RecSchedules.daysText(ctx, 0, LocalDate.now().plusYears(1).withMonth(1).withDayOfMonth(5).toString()))
    }

    @Test fun songNotifierConditions() {
        val radio = NowPlaying(station = st, artist = "A", title = "T", playWhenReady = true)
        val yt = NowPlaying(track = Track("v", "T", "A"), artist = "A", title = "T", playWhenReady = true)
        val fav: (String) -> Boolean = { it == "u1" }
        fun ok(n: NowPlaying, whenMode: String = "hidden", radioOnly: Boolean = false, favOnly: Boolean = false, visible: Boolean = false) =
            SongNotifier.allowed(n, true, whenMode, radioOnly, favOnly, visible, fav)
        assertTrue(ok(radio)); assertTrue(ok(yt))
        assertFalse("приложение на экране", ok(radio, visible = true))
        assertTrue(ok(radio, whenMode = "always", visible = true))
        assertFalse(ok(yt, radioOnly = true))
        assertTrue(ok(radio, favOnly = true))
        assertFalse(ok(radio.copy(station = st.copy(uuid = "other")), favOnly = true))
        assertFalse("на паузе", ok(radio.copy(playWhenReady = false)))
        assertFalse("выключено", SongNotifier.allowed(radio, false, "always", false, false, false, fav))
        // смена песни: ключ меняется, станция та же
        assertEquals(SongNotifier.keyOf(radio)?.source, SongNotifier.keyOf(radio.copy(title = "T2", songKey = "a|t2"))?.source)
        assertNull(SongNotifier.keyOf(NowPlaying(station = st)))
    }

    @Test fun brandHints() {
        assertNotNull(brandHintRes("Xiaomi")); assertNotNull(brandHintRes("HUAWEI")); assertNotNull(brandHintRes("HONOR"))
        assertNotNull(brandHintRes("samsung")); assertNotNull(brandHintRes("realme")); assertNull(brandHintRes("Google"))
        assertTrue(ctx.getString(brandHintRes("HONOR")!!).startsWith("Honor"))
    }
}
