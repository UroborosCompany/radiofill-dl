package com.radiofill.dl.core.player

import android.content.Context
import androidx.annotation.OptIn
import androidx.core.net.toUri
import androidx.media3.common.ForwardingSimpleBasePlayer
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import com.google.common.util.concurrent.ListenableFuture
import com.google.common.util.concurrent.SettableFuture
import com.radiofill.dl.R
import com.radiofill.dl.core.data.Station
import com.radiofill.dl.feature.radio.Metadata
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Плеер, который видит система (уведомление, экран блокировки, наушники, интерфейс через MediaController).
 *
 * Построен на [ForwardingSimpleBasePlayer]: все события ExoPlayer доходят до MediaSession сами,
 * а мы лишь подменяем «снимок» состояния — очищенное название песни вместо сырого StreamTitle
 * и набор команд без перемотки (для радио; у треков YouTube перемотка и очередь есть). Пауза — с коротким затуханием, старт — с плавным нарастанием.
 */
@OptIn(UnstableApi::class)
class RadioPlayer(
    private val context: Context,
    val exo: Player,
    private val scope: CoroutineScope,
) : ForwardingSimpleBasePlayer(exo) {

    /** Вызывается при каждой команде «играть» (сброс счётчика переподключений). */
    var onPlayRequested: () -> Unit = {}

    private var fade = 1f
    private var fadeJob: Job? = null

    private var memoRaw: MediaMetadata? = null
    private var memoStation: String? = null
    private var memoOut: MediaMetadata = MediaMetadata.EMPTY

    init {
        exo.addListener(object : Player.Listener {
            override fun onIsPlayingChanged(isPlaying: Boolean) {
                if (isPlaying && fade < 1f) fadeTo(1f, 600)
            }
        })
    }

    // ---------------------------------------------------------------- состояние для системы

    override fun getState(): State {
        val s = super.getState()
        // трек YouTube: обычный плеер с перемоткой, «назад»/«вперёд» и метаданными трека
        if (YtMedia.isYt(exo.currentMediaItem) || RecMedia.isRec(exo.currentMediaItem)) return s
        val commands = s.availableCommands.buildUpon()
            .removeAll(
                COMMAND_SEEK_TO_PREVIOUS, COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM,
                COMMAND_SEEK_TO_NEXT, COMMAND_SEEK_TO_NEXT_MEDIA_ITEM,
                COMMAND_SEEK_BACK, COMMAND_SEEK_FORWARD, COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM,
            )
            .build()
        return s.buildUpon()
            .setAvailableCommands(commands)
            .setPlaylist(exo.currentTimeline, exo.currentTracks, displayMetadata(exo.mediaMetadata))
            .build()
    }

    fun currentStation(): Station? {
        val item = exo.currentMediaItem ?: return null
        if (YtMedia.isYt(item) || RecMedia.isRec(item)) return null
        return PlaybackState.station(item.mediaId)
            ?: item.mediaMetadata.extras?.getString(PlaybackService.EXTRA_STATION)
                ?.let { Station.fromJsonString(it) }?.also { PlaybackState.remember(it) }
    }

    private fun displayMetadata(raw: MediaMetadata): MediaMetadata {
        val st = currentStation() ?: return raw
        if (raw === memoRaw && st.uuid == memoStation) return memoOut
        memoRaw = raw
        memoStation = st.uuid
        memoOut = buildDisplay(raw, st)
        return memoOut
    }

    private fun buildDisplay(raw: MediaMetadata, st: Station): MediaMetadata {
        val song = songOf(raw, st)
        val b = MediaMetadata.Builder()
            .setStation(st.name)
            .setAlbumTitle(st.name)
            .setMediaType(MediaMetadata.MEDIA_TYPE_RADIO_STATION)
            .setIsPlayable(true)
            .setIsBrowsable(false)
        if (st.favicon.isNotBlank()) b.setArtworkUri(st.favicon.toUri())
        if (song != null) {
            b.setTitle(song.title)
            b.setArtist(if (song.artist.isNotBlank()) "${song.artist} · ${st.name}" else st.name)
            b.setDisplayTitle(song.title)
        } else {
            b.setTitle(st.name)
            b.setArtist(context.getString(R.string.radio_word) + (if (st.formatBadge.isNotBlank()) " · ${st.formatBadge}" else ""))
            b.setDisplayTitle(st.name)
        }
        return b.build()
    }

    // ---------------------------------------------------------------- громкость и плавность

    fun applyVolume() {
        val target = if (AppVolume.muted.value) 0f else AppVolume.gain(AppVolume.volume.value, AppVolume.curve.value)
        exo.volume = (target * fade * AppVolume.alarmFactor.value).coerceIn(0f, 1f)
    }

    /** Плавно меняет множитель; [then] — только если затухание дошло до конца, [finally] — всегда. */
    private fun fadeTo(target: Float, ms: Long, finally: (() -> Unit)? = null, then: (() -> Unit)? = null) {
        fadeJob?.cancel()
        if (!AppVolume.fadeEnabled.value) {
            fade = target; applyVolume(); then?.invoke(); finally?.invoke(); return
        }
        val job = scope.launch {
            val start = fade
            val steps = (ms / 16).coerceAtLeast(1)
            for (i in 1..steps) {
                fade = start + (target - start) * i / steps
                applyVolume()
                delay(16)
            }
            fade = target; applyVolume()
            then?.invoke()
        }
        if (finally != null) job.invokeOnCompletion { finally() }
        fadeJob = job
    }

    // ---------------------------------------------------------------- команды

    override fun handleSetPlayWhenReady(playWhenReady: Boolean): ListenableFuture<*> {
        if (playWhenReady) {
            onPlayRequested()
            fadeJob?.cancel()
            if (exo.playbackState == STATE_IDLE && exo.mediaItemCount > 0) exo.prepare()
            if (AppVolume.fadeEnabled.value) {
                if (exo.isPlaying) fadeTo(1f, 300)            // нажали «играть» во время затухания
                else { fade = 0f; applyVolume() }              // нарастание — в onIsPlayingChanged
            } else { fade = 1f; applyVolume() }
            return super.handleSetPlayWhenReady(true)
        }
        if (exo.isPlaying && AppVolume.fadeEnabled.value) {
            val done = SettableFuture.create<Any?>()
            fadeTo(0f, 220, finally = { done.set(null) }) {
                exo.playWhenReady = false
                fade = 1f; applyVolume()
            }
            return done
        }
        fadeJob?.cancel(); fade = 1f; applyVolume()
        return super.handleSetPlayWhenReady(false)
    }

    override fun handleStop(): ListenableFuture<*> {
        fadeJob?.cancel(); fade = 1f; applyVolume()
        return super.handleStop()
    }

    data class Song(val artist: String, val title: String, val raw: String)

    companion object {
        /** Песня из «сырых» метаданных потока: ICY StreamTitle («Исполнитель - Название») или ID3 (HLS). */
        fun songOf(raw: MediaMetadata, st: Station): Song? {
            val rawTitle = raw.title?.toString().orEmpty().trim()
            val rawArtist = raw.artist?.toString().orEmpty().trim()
            if (rawArtist.isNotBlank() && rawTitle.isNotBlank() && rawTitle != st.name) {
                val a = Metadata.cleanTitle(rawArtist)
                val t = Metadata.cleanTitle(rawTitle)
                if (!Metadata.isJunk("$a - $t", st.name) && t.isNotBlank()) return Song(a, t, "$rawArtist - $rawTitle")
            }
            if (rawTitle.isBlank() || rawTitle == st.name) return null
            val p = Metadata.parseTitle(rawTitle, st.name) ?: return null
            return Song(p.first, p.second, rawTitle)
        }
    }
}
