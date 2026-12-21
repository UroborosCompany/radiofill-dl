package com.radiofill.dl.core.player

import android.content.ComponentName
import android.content.Context
import android.os.Bundle
import androidx.media3.common.C
import androidx.media3.common.Player
import androidx.media3.session.SessionCommand
import com.radiofill.dl.feature.youtube.Track
import androidx.core.content.ContextCompat
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import com.google.common.util.concurrent.ListenableFuture
import com.radiofill.dl.Graph
import com.radiofill.dl.core.data.Settings
import com.radiofill.dl.core.data.Station
import kotlinx.coroutines.launch

/**
 * Связь интерфейса со службой воспроизведения через MediaController.
 * Команды, отданные до подключения, выполняются сразу после него.
 */
class PlayerConnection(private val context: Context) {
    private var future: ListenableFuture<MediaController>? = null
    private var controller: MediaController? = null
    private val pending = mutableListOf<(MediaController) -> Unit>()

    fun connect() {
        if (future != null) return
        val token = SessionToken(context, ComponentName(context, PlaybackService::class.java))
        val f = MediaController.Builder(context, token).buildAsync()
        future = f
        f.addListener({
            controller = runCatching { f.get() }.getOrNull()
            controller?.let { c -> pending.forEach { it(c) } }
            pending.clear()
        }, ContextCompat.getMainExecutor(context))
    }

    fun release() {
        future?.let { MediaController.releaseFuture(it) }
        future = null
        controller = null
    }

    private fun withController(block: (MediaController) -> Unit) {
        val c = controller
        if (c != null) block(c) else { pending += block; connect() }
    }

    fun playStation(st: Station) {
        PlaybackState.remember(st)
        PlaybackState.update { it.copy(station = st, track = null, recording = null, artist = "", title = "", raw = "", songKey = "", songTimeExact = false, error = null, isBuffering = true, returnStation = null, ended = false) }
        Graph.settings.set(Settings.LAST_STATION, st.toJson())
        Graph.settings.set(Settings.LAST_KIND, "radio")
        if (!st.isCustom) Graph.scope.launch { Graph.radio.click(st.uuid) }
        withController { c ->
            c.setMediaItem(PlaybackService.mediaItemFor(st))
            c.prepare()
            c.play()
        }
    }

    fun toggle() {
        val now = PlaybackState.now.value
        if (!now.active) return
        withController { c ->
            if (c.mediaItemCount == 0) {
                now.station?.let { playStation(it) } ?: now.track?.let { playTracks(listOf(it)) }
            } else if (c.playWhenReady) {
                c.pause()
            } else {
                c.play()
            }
        }
    }

    /** Запись эфира из «Записей»: файл с перемоткой, [startMs] — с какого места. */
    fun playRecording(r: RecMedia.Ref, uri: android.net.Uri, startMs: Long = 0) {
        PlaybackState.update {
            it.copy(station = null, track = null, recording = r, artist = r.artist, title = r.title, raw = "", songKey = "", error = null, isBuffering = true,
                returnStation = null, ended = false)
        }
        withController { c ->
            c.shuffleModeEnabled = false
            c.setMediaItem(RecMedia.mediaItemFor(r, uri), startMs.coerceAtLeast(0))
            c.prepare()
            c.play()
        }
    }

    fun retry() {
        val now = PlaybackState.now.value
        if (now.track != null) {
            Graph.ytStreams.invalidate(now.track.videoId)
            PlaybackState.update { it.copy(error = null, isBuffering = true) }
            withController { it.prepare(); it.play() }
            return
        }
        now.station?.let { playStation(it) }
    }

    // ---------------------------------------------------------------- YouTube

    /** Новая очередь: [tracks], начать с [start]; [shuffle] — перемешать. */
    fun playTracks(tracks: List<Track>, start: Int = 0, shuffle: Boolean = false, returnTo: Station? = null) {
        if (tracks.isEmpty()) return
        val first = tracks.getOrNull(start) ?: tracks.first()
        PlaybackState.update {
            it.copy(station = null, track = first, recording = null, artist = first.artist, title = first.title, raw = "", songKey = "", error = null, isBuffering = true,
                returnStation = returnTo, ended = false)
        }
        Graph.scope.launch { runCatching { Graph.ytStreams.resolve(first.videoId) } }   // ссылку — сразу, пока подключаемся
        withController { c ->
            c.sendCustomCommand(SessionCommand(PlaybackService.CMD_RESET_MIX, Bundle.EMPTY), Bundle.EMPTY)
            c.shuffleModeEnabled = shuffle
            val startIndex = if (shuffle && start == 0) tracks.indices.random() else start.coerceIn(0, tracks.lastIndex)
            c.setMediaItems(tracks.map(YtMedia::mediaItemFor), startIndex, 0L)
            c.prepare()
            c.play()
        }
    }

    /** «Микс» по треку: трек играет сразу, похожие догружаются следом. */
    fun startMix(t: Track) {
        playTracks(listOf(t))
        Graph.scope.launch {
            val more = runCatching { Graph.yt.radio(t.videoId).tracks }.getOrDefault(emptyList()).filter { it.videoId != t.videoId }
            if (more.isNotEmpty()) withMain { c ->
                if (YtMedia.trackOf(c.getMediaItemAt(0))?.videoId == t.videoId) c.addMediaItems(more.map(YtMedia::mediaItemFor))
            }
        }
    }

    /** Микс исполнителя / плейлиста-микса (RD…): первая порция — и сразу играть. */
    fun playRadio(videoId: String, playlistId: String, shuffle: Boolean = false) {
        Graph.scope.launch {
            val r = runCatching { Graph.yt.radio(videoId, playlistId) }.getOrNull()
            if (r != null && r.tracks.isNotEmpty()) withMain { playTracks(r.tracks, 0, shuffle) }
            else PlaybackState.update { it.copy(error = context.getString(com.radiofill.dl.R.string.err_yt_offline)) }
        }
    }

    private fun isYtQueue(c: MediaController) = c.mediaItemCount > 0 && YtMedia.isYt(c.currentMediaItem)

    fun playNext(tracks: List<Track>) = withController { c ->
        if (!isYtQueue(c)) { playTracks(tracks); return@withController }
        c.addMediaItems(c.currentMediaItemIndex + 1, tracks.map(YtMedia::mediaItemFor))
    }

    fun addToQueue(tracks: List<Track>) = withController { c ->
        if (!isYtQueue(c)) { playTracks(tracks); return@withController }
        c.addMediaItems(tracks.map(YtMedia::mediaItemFor))
    }

    fun playQueueItem(index: Int) = withController { c ->
        if (index in 0 until c.mediaItemCount) { c.seekTo(index, 0); c.prepare(); c.play() }
    }

    fun moveQueueItem(from: Int, to: Int) = withController { c ->
        if (from in 0 until c.mediaItemCount && to in 0 until c.mediaItemCount && from != to) c.moveMediaItem(from, to)
    }

    fun removeQueueItem(index: Int) = withController { c ->
        if (index in 0 until c.mediaItemCount && c.mediaItemCount > 1) c.removeMediaItem(index)
    }

    fun clearQueueAfterCurrent() = withController { c ->
        val i = c.currentMediaItemIndex
        if (i + 1 < c.mediaItemCount) c.removeMediaItems(i + 1, c.mediaItemCount)
    }

    fun next() = withController { it.seekToNextMediaItem() }

    /** ⏮: в начале трека — предыдущий, иначе — к началу (как в любом плеере). */
    fun previous() = withController { it.seekToPrevious() }

    fun seekTo(ms: Long) = withController { it.seekTo(ms.coerceAtLeast(0)) }
    fun seekBy(ms: Long) = withController { c ->
        val dur = c.duration.takeIf { it != C.TIME_UNSET } ?: Long.MAX_VALUE
        c.seekTo((c.currentPosition + ms).coerceIn(0, dur))
    }

    fun toggleShuffle() = withController { it.shuffleModeEnabled = !it.shuffleModeEnabled }

    /** Повтор: выкл → очередь → трек → выкл. */
    fun cycleRepeat() = withController { c ->
        c.repeatMode = when (c.repeatMode) {
            Player.REPEAT_MODE_OFF -> Player.REPEAT_MODE_ALL
            Player.REPEAT_MODE_ALL -> Player.REPEAT_MODE_ONE
            else -> Player.REPEAT_MODE_OFF
        }
    }

    /** Позиция и длительность для полосы перемотки (мс); null — не подключены. */
    fun progress(): Pair<Long, Long>? {
        val c = controller ?: return null
        val d = c.duration
        return c.currentPosition to (if (d == C.TIME_UNSET) 0L else d)
    }

    fun bufferedPosition(): Long = controller?.bufferedPosition ?: 0L

    private fun withMain(block: (MediaController) -> Unit) {
        ContextCompat.getMainExecutor(context).execute { withController(block) }
    }

    fun stop() = withController { it.stop(); it.clearMediaItems() }
}
