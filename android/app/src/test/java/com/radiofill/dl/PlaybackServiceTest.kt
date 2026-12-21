package com.radiofill.dl

import android.app.Application
import android.app.Notification
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Looper
import androidx.media3.common.Format
import androidx.media3.common.MediaItem
import androidx.media3.common.Metadata
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.drm.DrmSessionManagerProvider
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.upstream.LoadErrorHandlingPolicy
import androidx.media3.extractor.metadata.icy.IcyInfo
import androidx.media3.session.MediaController
import androidx.media3.session.MediaSessionService
import androidx.media3.session.SessionToken
import androidx.media3.test.utils.FakeMediaSource
import androidx.media3.test.utils.FakeTimeline
import androidx.media3.test.utils.TestExoPlayerBuilder
import androidx.test.core.app.ApplicationProvider
import com.radiofill.dl.core.data.Station
import com.radiofill.dl.core.player.AppVolume
import com.radiofill.dl.core.player.PlaybackService
import com.radiofill.dl.core.player.PlaybackState
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ServiceController
import org.robolectric.annotation.Config
import java.time.Duration

/** Настоящая служба воспроизведения: после старта станции появляется уведомление (шторка, экран блокировки) с песней. */
@androidx.annotation.OptIn(UnstableApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "ru")
class PlaybackServiceTest {
    private val ctx = ApplicationProvider.getApplicationContext<Context>()
    private val st = Station("t-svc", "Ночной Джаз FM", "http://example.invalid/svc", codec = "MP3", bitrate = 128)
    private var svc: ServiceController<PlaybackService>? = null
    private var controller: MediaController? = null

    /** Источник без сети: поток «играет» сразу и несёт ICY-название песни. */
    internal class IcyFactory : MediaSource.Factory {
        override fun setDrmSessionManagerProvider(p: DrmSessionManagerProvider) = this
        override fun setLoadErrorHandlingPolicy(p: LoadErrorHandlingPolicy) = this
        override fun getSupportedTypes() = intArrayOf(androidx.media3.common.C.CONTENT_TYPE_OTHER)
        override fun createMediaSource(mediaItem: MediaItem): MediaSource {
            val format = Format.Builder().setSampleMimeType(MimeTypes.AUDIO_MPEG).setChannelCount(2).setSampleRate(44100)
                .setMetadata(Metadata(IcyInfo(ByteArray(0), "Северные огни - Город засыпает", null))).build()
            val window = FakeTimeline.TimelineWindowDefinition.Builder()
                .setMediaItem(mediaItem).setDurationUs(3_600_000_000L).setSeekable(false).build()
            return FakeMediaSource(FakeTimeline(window), format)
        }
    }

    private fun until(what: String, cond: () -> Boolean) {
        repeat(600) {
            if (cond()) return
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(20))
            Thread.sleep(2)
        }
        fail("Не дождались: $what")
    }

    @After fun tearDown() {
        controller?.release()
        svc?.destroy()
        PlaybackService.playerFactory = null
    }

    @Test fun notificationAppearsWithSong() {
        AppVolume.fadeEnabled.value = false
        PlaybackService.playerFactory = { c -> TestExoPlayerBuilder(c).setMediaSourceFactory(IcyFactory()).build() }
        val sc = Robolectric.buildService(PlaybackService::class.java).create()
        svc = sc
        val cn = ComponentName(ctx, PlaybackService::class.java)
        val binder = sc.get().onBind(Intent(MediaSessionService.SERVICE_INTERFACE).setComponent(cn))
        shadowOf(ctx as Application).setComponentNameAndServiceForBindService(cn, binder)

        val future = MediaController.Builder(ctx, SessionToken(ctx, cn)).buildAsync()
        until("подключение к службе") { future.isDone }
        val c = future.get().also { controller = it }

        PlaybackState.remember(st)
        c.setMediaItem(PlaybackService.mediaItemFor(st))
        c.prepare()
        c.play()
        until("воспроизведение") { c.isPlaying }
        until("песня в PlaybackState") { PlaybackState.now.value.title == "Город засыпает" }
        assertEquals("Северные огни", PlaybackState.now.value.artist)
        assertTrue(PlaybackState.now.value.playWhenReady)

        // уведомление переднего плана со встроенными кнопками Media3
        var n: Notification? = null
        until("уведомление") {
            n = shadowOf(sc.get()).lastForegroundNotification
            n?.extras?.getCharSequence(Notification.EXTRA_TITLE)?.toString() == "Город засыпает"
        }
        assertNotNull(n)
        assertEquals("Северные огни · Ночной Джаз FM", n!!.extras.getCharSequence(Notification.EXTRA_TEXT)?.toString())
        assertTrue("в уведомлении есть кнопки", (n!!.actions?.size ?: 0) >= 1)

        // пауза из «шторки» = пауза через сессию
        c.pause()
        until("пауза") { !PlaybackState.now.value.playWhenReady }
    }
}
