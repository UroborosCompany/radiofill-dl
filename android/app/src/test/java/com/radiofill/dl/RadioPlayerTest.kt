package com.radiofill.dl

import android.content.Context
import android.os.Looper
import androidx.media3.common.Format
import androidx.media3.common.Metadata
import androidx.media3.common.MimeTypes
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.extractor.metadata.icy.IcyInfo
import androidx.media3.session.MediaController
import androidx.media3.session.MediaSession
import androidx.media3.test.utils.FakeMediaSource
import androidx.media3.test.utils.FakeTimeline
import androidx.media3.test.utils.TestExoPlayerBuilder
import androidx.test.core.app.ApplicationProvider
import com.radiofill.dl.core.data.Station
import com.radiofill.dl.core.player.AppVolume
import com.radiofill.dl.core.player.PlaybackService
import com.radiofill.dl.core.player.PlaybackState
import com.radiofill.dl.core.player.RadioPlayer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.time.Duration

/**
 * Связка «плеер ↔ MediaSession ↔ MediaController» — то же, через что работают интерфейс,
 * уведомление и экран блокировки. Проверяем, что контроллер видит состояние, песню из ICY и может поставить паузу.
 */
@androidx.annotation.OptIn(UnstableApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "ru")
class RadioPlayerTest {
    private val ctx = ApplicationProvider.getApplicationContext<Context>()
    private val st = Station("t-1", "Ночной Джаз FM", "http://example.invalid/1", codec = "MP3", bitrate = 128)
    private lateinit var scope: CoroutineScope
    private lateinit var session: MediaSession
    private lateinit var player: RadioPlayer
    private lateinit var controller: MediaController

    private fun until(what: String, cond: () -> Boolean) {
        repeat(600) {
            if (cond()) return
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(20))
            Thread.sleep(2)
        }
        fail("Не дождались: $what")
    }

    private fun setUp(streamTitle: String?) {
        PlaybackState.remember(st)
        scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        val exo = TestExoPlayerBuilder(ctx).build()
        player = RadioPlayer(ctx, exo, scope)
        session = MediaSession.Builder(ctx, player).setId("test-" + System.nanoTime()).build()

        val format = Format.Builder().setSampleMimeType(MimeTypes.AUDIO_MPEG).setChannelCount(2).setSampleRate(44100)
            .apply { if (streamTitle != null) setMetadata(Metadata(IcyInfo(ByteArray(0), streamTitle, null))) }
            .build()
        val window = FakeTimeline.TimelineWindowDefinition.Builder()
            .setMediaItem(PlaybackService.mediaItemFor(st))
            .setDurationUs(3_600_000_000L)
            .setSeekable(false)
            .build()
        exo.setMediaSource(FakeMediaSource(FakeTimeline(window), format))
        exo.prepare()

        val future = MediaController.Builder(ctx, session.token).buildAsync()
        until("подключение контроллера") { future.isDone }
        controller = future.get()
    }

    @Before fun volume() {
        AppVolume.volume.value = 50.0
        AppVolume.muted.value = false
    }

    @After fun tearDown() {
        if (::controller.isInitialized) controller.release()
        if (::session.isInitialized) session.release()
        if (::player.isInitialized) player.exo.release()
        if (::scope.isInitialized) scope.cancel()
        AppVolume.fadeEnabled.value = true
    }

    @Test fun controllerSeesSongAndPlayingState() {
        AppVolume.fadeEnabled.value = false
        setUp("Северные огни - Город засыпает")
        controller.play()
        until("isPlaying у контроллера") { controller.isPlaying }
        until("название песни у контроллера") { controller.mediaMetadata.title?.toString() == "Город засыпает" }
        assertEquals("Северные огни · Ночной Джаз FM", controller.mediaMetadata.artist?.toString())
        assertEquals("Ночной Джаз FM", controller.mediaMetadata.station?.toString())
        assertTrue(controller.playWhenReady)
        assertTrue(controller.isCommandAvailable(Player.COMMAND_PLAY_PAUSE))
        assertFalse(controller.isCommandAvailable(Player.COMMAND_SEEK_TO_NEXT))
        assertFalse(controller.isCommandAvailable(Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM))
    }

    @Test fun pauseAndResumeFromController() {
        AppVolume.fadeEnabled.value = false
        setUp("Северные огни - Город засыпает")
        controller.play()
        until("старт") { controller.isPlaying }
        controller.pause()
        until("пауза в ExoPlayer") { !player.exo.playWhenReady }
        until("пауза у контроллера") { !controller.playWhenReady && !controller.isPlaying }
        controller.play()
        until("снова играет") { controller.isPlaying && player.exo.playWhenReady }
    }

    @Test fun pauseWithFade() {
        AppVolume.fadeEnabled.value = true
        setUp("Северные огни - Город засыпает")
        controller.play()
        until("старт") { controller.isPlaying }
        until("громкость нарастает до 50 %") { player.exo.volume > 0.12f }
        controller.pause()
        until("пауза после затухания") { !player.exo.playWhenReady && !controller.playWhenReady }
        // после паузы множитель плавности снова 1 — следующий старт будет с нарастанием, но громкость не «потеряется»
        assertEquals(0.125f, player.exo.volume, 0.001f)
    }

    @Test fun noSongShowsStation() {
        AppVolume.fadeEnabled.value = false
        setUp(null)
        controller.play()
        until("старт") { controller.isPlaying }
        assertEquals("Ночной Джаз FM", controller.mediaMetadata.title?.toString())
        assertEquals("Радио · MP3 128", controller.mediaMetadata.artist?.toString())
    }

    @Test fun junkTitleIsIgnored() {
        AppVolume.fadeEnabled.value = false
        setUp("Ночной Джаз FM")
        controller.play()
        until("старт") { controller.isPlaying }
        assertEquals("Ночной Джаз FM", controller.mediaMetadata.title?.toString())
    }
}
