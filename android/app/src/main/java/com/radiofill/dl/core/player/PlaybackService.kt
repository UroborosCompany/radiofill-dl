package com.radiofill.dl.core.player

import android.app.PendingIntent
import android.content.Intent
import android.os.Bundle
import android.util.Log
import androidx.annotation.OptIn
import androidx.core.net.toUri
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.DefaultAudioSink
import com.radiofill.dl.core.audio.SoundProcessor
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.session.CommandButton
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import androidx.media3.session.SessionCommand
import androidx.media3.session.SessionCommands
import androidx.media3.session.SessionError
import androidx.media3.session.SessionResult
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import com.radiofill.dl.Graph
import com.radiofill.dl.MainActivity
import com.radiofill.dl.R
import com.radiofill.dl.core.data.Settings
import com.radiofill.dl.core.data.Station
import com.radiofill.dl.feature.radio.Metadata
import com.radiofill.dl.feature.youtube.Track
import com.radiofill.dl.feature.youtube.YtException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.json.JSONObject

/**
 * Служба воспроизведения: ExoPlayer + MediaSession. Даёт фоновую игру, уведомление с кнопками,
 * экран блокировки, кнопки наушников и Bluetooth. Обёртка [RadioPlayer] показывает системе очищенное
 * название песни ([RadioPlayer]), громкость приложения и плавность применяет он же.
 */
@OptIn(UnstableApi::class)
class PlaybackService : MediaSessionService() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private lateinit var exo: ExoPlayer
    private lateinit var player: RadioPlayer
    private var session: MediaSession? = null

    private var retryJob: Job? = null
    private var retries = 0
    private var historyId = 0L
    private var historyStart = 0L
    private var lastSongKey = ""
    /** Сколько названий пришло с подключения к станции: первое — подключились посреди песни, начало неизвестно. */
    private var metaSeen = 0
    private var lastMetaRaw = ""

    // YouTube
    private var ytRetries = 0
    private var mixJob: Job? = null
    private var mixContinuation = ""
    private var mixSeed = ""
    private var positionJob: Job? = null
    private var skipJob: Job? = null

    override fun onCreate() {
        super.onCreate()
        // файлы записей (file:// и content://) — DefaultDataSource, сеть — okhttp
        val radioSource = androidx.media3.datasource.DefaultDataSource.Factory(this, OkHttpDataSource.Factory(Graph.streamHttp).setUserAgent(Graph.USER_AGENT))
        val ytSource = YtMedia.dataSourceFactory(OkHttpDataSource.Factory(Graph.streamHttp), Graph.ytStreams, Graph.audioCache)
        val dataSource = RoutingDataSource.Factory(radioSource, ytSource)
        // своя обработка звука (EQ, нормализация, баланс…) внутри ExoPlayer — одинаково на любом телефоне
        val renderers = object : DefaultRenderersFactory(this) {
            override fun buildAudioSink(context: android.content.Context, enableFloatOutput: Boolean, enableAudioTrackPlaybackParams: Boolean): AudioSink =
                DefaultAudioSink.Builder(context).setAudioProcessors(arrayOf(SoundProcessor(tap = true))).build()
        }
        exo = playerFactory?.invoke(this) ?: ExoPlayer.Builder(this, renderers)
            .setMediaSourceFactory(DefaultMediaSourceFactory(this).setDataSourceFactory(dataSource))
            .setAudioAttributes(audioAttrs(Graph.settings.duckMode), /* handleAudioFocus = */ true)
            .setHandleAudioBecomingNoisy(true)
            .setWakeMode(C.WAKE_MODE_NETWORK)
            .setLoadControl(
                DefaultLoadControl.Builder()
                    // радио: быстрый старт и запас на плохую мобильную сеть; трек YouTube докачивается целиком заранее
                    .setBufferDurationsMs(15_000, 120_000, 1_500, 3_000)
                    .build(),
            )
            .build()
        exo.addListener(ExoListener())

        player = RadioPlayer(this, exo, scope)
        player.onPlayRequested = { retries = 0 }

        val open = PendingIntent.getActivity(
            this, 0,
            Intent(this, MainActivity::class.java).setAction(MainActivity.ACTION_OPEN_PLAYER)
                .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        session = MediaSession.Builder(this, player)
            .setSessionActivity(open)
            .setCallback(SessionCallback())
            .build()

        // громкость приложения: кривая × без звука × плавность
        scope.launch {
            combine(AppVolume.volume, AppVolume.muted, AppVolume.curve, AppVolume.alarmFactor) { v, m, c, f -> if (m) 0f else AppVolume.gain(v, c) * f }
                .distinctUntilChanged()
                .collect { player.applyVolume() }
        }
        // кнопка ☆ (радио) / ♡ (YouTube) в уведомлении отражает, отмечена ли песня
        scope.launch {
            combine(
                PlaybackState.now.map { it.songKey to it.track?.videoId }.distinctUntilChanged(),
                Graph.library.starredKeys, Graph.ytLibrary.likedIds,
            ) { (key, vid), keys, liked ->
                if (vid != null) Btn(true, vid in liked) else Btn(false, key.isNotEmpty() && key in keys)
            }.distinctUntilChanged().collect { updateButtons(it) }
        }
        // приглушение (ТЗ §9.1): «тише» — ExoPlayer сам снижает громкость; «пауза» — тип «речь», ExoPlayer ставит на паузу
        scope.launch {
            Graph.settings.values.map { Graph.settings.duckMode }.distinctUntilChanged().collect { exo.setAudioAttributes(audioAttrs(it), true) }
        }
        // «Продолжить при подключении наушников»: только если пауза была из-за их отключения
        audioManager().registerAudioDeviceCallback(deviceCallback, android.os.Handler(mainLooper))
        publishQueue()
    }

    private fun audioAttrs(duck: String) = AudioAttributes.Builder().setUsage(C.USAGE_MEDIA)
        .setContentType(if (duck == "pause") C.AUDIO_CONTENT_TYPE_SPEECH else C.AUDIO_CONTENT_TYPE_MUSIC).build()

    private fun audioManager() = getSystemService(android.media.AudioManager::class.java)

    /** Когда плеер встал на паузу из-за отключения наушников (0 — не из-за них). */
    private var noisyPauseAt = 0L

    private val deviceCallback = object : android.media.AudioDeviceCallback() {
        override fun onAudioDevicesAdded(added: Array<out android.media.AudioDeviceInfo>) {
            if (noisyPauseAt == 0L || !Graph.settings.resumeOnHeadphones) return
            if (added.none { isHeadphones(it.type) }) return
            if (System.currentTimeMillis() - noisyPauseAt > 60 * 60_000L) { noisyPauseAt = 0; return }
            noisyPauseAt = 0
            if (exo.mediaItemCount > 0 && !exo.playWhenReady) player.play()
        }
    }

    private fun isHeadphones(type: Int) = type == android.media.AudioDeviceInfo.TYPE_WIRED_HEADPHONES ||
        type == android.media.AudioDeviceInfo.TYPE_WIRED_HEADSET || type == android.media.AudioDeviceInfo.TYPE_BLUETOOTH_A2DP ||
        type == android.media.AudioDeviceInfo.TYPE_USB_HEADSET ||
        (android.os.Build.VERSION.SDK_INT >= 31 && (type == android.media.AudioDeviceInfo.TYPE_BLE_HEADSET || type == android.media.AudioDeviceInfo.TYPE_BLE_SPEAKER))

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession? = session

    override fun onTaskRemoved(rootIntent: Intent?) {
        // смахнули приложение из «Недавних»: если ничего не играет — закрываемся
        if (!exo.playWhenReady || exo.mediaItemCount == 0) {
            stopSelf()
        }
    }

    override fun onDestroy() {
        runCatching { audioManager().unregisterAudioDeviceCallback(deviceCallback) }
        closeHistory()
        saveYtPosition()
        session?.run { release() }
        session = null
        exo.release()
        scope.cancel()
        PlaybackState.update { it.copy(isPlaying = false, playWhenReady = false, isBuffering = false) }
        super.onDestroy()
    }

    // ---------------------------------------------------------------- события ExoPlayer

    private inner class ExoListener : Player.Listener {
        override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
            closeHistory()
            lastSongKey = ""
            metaSeen = 0; lastMetaRaw = ""
            skipJob?.cancel()
            val track = YtMedia.trackOf(mediaItem)
            if (track != null) {
                ytRetries = 0
                PlaybackState.update {
                    it.copy(station = null, track = track, recording = null, artist = track.artist, title = track.title, raw = "", songKey = "", songTimeExact = false, error = null, reconnectAttempt = 0)
                }
                onYtTrackStarted(track, reason)
                publishQueue()
                return
            }
            RecMedia.refOf(mediaItem)?.let { r ->
                PlaybackState.update {
                    it.copy(station = null, track = null, recording = r, returnStation = null, artist = r.artist, title = r.title, raw = "", songKey = "", songTimeExact = false, error = null, reconnectAttempt = 0)
                }
                publishQueue()
                return
            }
            val st = player.currentStation()
            PlaybackState.update { it.copy(station = st, track = null, recording = null, artist = "", title = "", raw = "", songKey = "", songTimeExact = false, error = null, reconnectAttempt = 0) }
            if (st != null) openHistory(st)
            publishQueue()
        }

        override fun onTimelineChanged(timeline: androidx.media3.common.Timeline, reason: Int) {
            if (reason == Player.TIMELINE_CHANGE_REASON_PLAYLIST_CHANGED) publishQueue()
        }

        override fun onShuffleModeEnabledChanged(shuffleModeEnabled: Boolean) = publishQueue()
        override fun onRepeatModeChanged(repeatMode: Int) = publishQueue()

        override fun onMediaMetadataChanged(mediaMetadata: MediaMetadata) {
            if (YtMedia.isYt(exo.currentMediaItem)) return
            val st = player.currentStation() ?: return
            val song = RadioPlayer.songOf(mediaMetadata, st)
            val key = song?.let { Metadata.songKey(it.artist, it.title) }.orEmpty()
            val raw = song?.raw.orEmpty()
            val prev = PlaybackState.now.value
            val known = metaSeen > 0
            if (raw.isNotEmpty() && raw != lastMetaRaw) { metaSeen++; lastMetaRaw = raw }
            // песню узнали по звуку: то же название от станции (в другом написании) или мусор вместо него не сбивают время
            if (prev.songTimeExact && prev.hasSong) {
                val keep = if (song == null) System.currentTimeMillis() - prev.songStartedAt < 6 * 60_000L
                else com.radiofill.dl.feature.recognize.Recognizer.looseSame(prev.artist, prev.title, song.artist, song.title)
                if (keep) return
            }
            val newSong = song?.artist.orEmpty() != prev.artist || song?.title.orEmpty() != prev.title
            PlaybackState.update {
                it.copy(
                    artist = song?.artist.orEmpty(), title = song?.title.orEmpty(), raw = raw, songKey = key,
                    songStartedAt = if (newSong) System.currentTimeMillis() else it.songStartedAt,
                    songStartKnown = if (newSong) known && song?.title.orEmpty().isNotBlank() else it.songStartKnown,
                    songTimeExact = if (newSong) false else it.songTimeExact,
                )
            }
            if (song != null && key != lastSongKey) {
                lastSongKey = key
                Graph.library.addSong(song.artist, song.title, song.raw, st)
            }
        }

        override fun onIsPlayingChanged(isPlaying: Boolean) {
            PlaybackState.update { it.copy(isPlaying = isPlaying) }
            if (isPlaying) {
                scope.launch { delay(10_000); if (exo.isPlaying) { retries = 0; ytRetries = 0 } }
                startPositionSaver()
            } else {
                saveYtPosition()
            }
        }

        override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
            PlaybackState.update { it.copy(playWhenReady = playWhenReady) }
            noisyPauseAt = if (!playWhenReady && reason == Player.PLAY_WHEN_READY_CHANGE_REASON_AUDIO_BECOMING_NOISY) System.currentTimeMillis() else 0L
            if (!playWhenReady) { retryJob?.cancel(); PlaybackState.update { it.copy(reconnectAttempt = 0) } }
        }

        override fun onPlaybackStateChanged(playbackState: Int) {
            PlaybackState.update { it.copy(isBuffering = playbackState == Player.STATE_BUFFERING, ended = playbackState == Player.STATE_ENDED) }
            if (playbackState == Player.STATE_READY) PlaybackState.update { it.copy(error = null, reconnectAttempt = 0) }
            if (playbackState == Player.STATE_ENDED && exo.playWhenReady) {
                if (YtMedia.isYt(exo.currentMediaItem)) {
                    // очередь YouTube закончилась: дослушали — место не храним; бесконечный микс — догружаем
                    YtMedia.trackOf(exo.currentMediaItem)?.let { Graph.ytLibrary.clearPosition(it.videoId) }
                    val back = PlaybackState.now.value.returnStation
                    if (back != null) {
                        // трек включали из эфира — вернуться на станцию (или предложить кнопкой в плеере)
                        if (Graph.settings.returnToRadio) returnToRadio(back)
                    } else if (Graph.settings.ytInfiniteMix) ensureMix(force = true, playAfter = true)
                } else if (RecMedia.isRec(exo.currentMediaItem)) {
                    // запись дослушана — ничего не делаем
                } else {
                    scheduleRetry(null)          // прямой эфир «закончился» — это обрыв соединения
                }
            }
        }

        override fun onPositionDiscontinuity(oldPosition: Player.PositionInfo, newPosition: Player.PositionInfo, reason: Int) {
            val old = YtMedia.trackOf(oldPosition.mediaItem) ?: return
            if (reason == Player.DISCONTINUITY_REASON_AUTO_TRANSITION) {
                Graph.ytLibrary.clearPosition(old.videoId)      // дослушан до конца — место больше не нужно
            } else if (oldPosition.mediaItem?.mediaId != newPosition.mediaItem?.mediaId) {
                savePositionOf(old, oldPosition.positionMs)     // переключили трек посередине — запомнить место
            }
        }

        override fun onPlayerError(error: PlaybackException) {
            Log.w(TAG, "Ошибка воспроизведения: ${error.errorCodeName}", error)
            when {
                YtMedia.isYt(exo.currentMediaItem) -> onYtError(error)
                RecMedia.isRec(exo.currentMediaItem) -> PlaybackState.update { it.copy(error = getString(R.string.rec_play_error)) }
                else -> { metaSeen = 0; lastMetaRaw = ""; scheduleRetry(error) }
            }
        }
    }

    // ---------------------------------------------------------------- YouTube

    /** Очередь для интерфейса (тот же процесс): треки, текущий, перемешивание, повтор. */
    private fun publishQueue() {
        val n = exo.mediaItemCount
        val items = ArrayList<Track>(n)
        var yt = true
        for (i in 0 until n) {
            val t = YtMedia.trackOf(exo.getMediaItemAt(i))
            if (t == null) { yt = false; break }
            items += t
        }
        PlaybackState.updateQueue {
            it.copy(items = if (yt) items else emptyList(), index = if (yt) exo.currentMediaItemIndex else -1,
                shuffle = exo.shuffleModeEnabled, repeat = exo.repeatMode)
        }
    }

    private fun onYtTrackStarted(t: Track, reason: Int) {
        Graph.ytLibrary.addHistory(t)
        Graph.settings.set(Settings.LAST_TRACK, t.toJson())
        Graph.settings.set(Settings.LAST_KIND, "yt")
        // место в длинном треке (подкасты, миксы, концерты)
        if (Graph.settings.ytRememberPosition && t.durationSec > com.radiofill.dl.core.data.YtLibrary.LONG_TRACK_SEC &&
            reason != Player.MEDIA_ITEM_TRANSITION_REASON_REPEAT
        ) {
            val id = t.videoId
            scope.launch {
                val pos = Graph.ytLibrary.position(id) ?: return@launch
                if (pos > 30 && pos < t.durationSec - 30 && YtMedia.trackOf(exo.currentMediaItem)?.videoId == id && exo.currentPosition < 5_000) {
                    exo.seekTo((pos * 1000).toLong())
                }
            }
        }
        prefetchNext()
        ensureMix(force = false, playAfter = false)
    }

    /** Ссылку на следующий трек получаем заранее — переход без паузы. */
    private fun prefetchNext() {
        val next = exo.nextMediaItemIndex.takeIf { it != C.INDEX_UNSET } ?: return
        val t = YtMedia.trackOf(exo.getMediaItemAt(next)) ?: return
        Graph.scope.launch { runCatching { Graph.ytStreams.resolve(t.videoId) } }
    }

    /** Бесконечный микс: когда до конца очереди ≤ 2 трека, догружаем похожие (как «Микс» в YouTube Music). */
    private fun ensureMix(force: Boolean, playAfter: Boolean) {
        if (!Graph.settings.ytInfiniteMix || exo.repeatMode != Player.REPEAT_MODE_OFF) return
        if (PlaybackState.now.value.returnStation != null) return     // трек из эфира — после него радио, а не микс
        if (mixJob?.isActive == true) return
        val n = exo.mediaItemCount
        if (n == 0) return
        val left = n - 1 - exo.currentMediaItemIndex
        if (!force && (left > 2 || exo.shuffleModeEnabled)) return
        val last = YtMedia.trackOf(exo.getMediaItemAt(n - 1)) ?: return
        PlaybackState.updateQueue { it.copy(loadingMore = true) }
        mixJob = scope.launch {
            try {
                val have = (0 until exo.mediaItemCount).mapNotNullTo(HashSet()) { YtMedia.trackOf(exo.getMediaItemAt(it))?.videoId }
                var add = emptyList<Track>()
                repeat(3) {
                    if (add.isNotEmpty()) return@repeat
                    val r = if (mixContinuation.isNotEmpty() && mixSeed.isNotEmpty()) {
                        Graph.yt.radio(mixSeed, continuation = mixContinuation)
                    } else {
                        mixSeed = last.videoId
                        Graph.yt.radio(last.videoId)
                    }
                    mixContinuation = r.continuation
                    add = r.tracks.filter { it.videoId !in have }.distinctBy { it.videoId }.take(25)
                    if (mixContinuation.isEmpty()) return@repeat
                }
                if (add.isNotEmpty()) {
                    val wasEnded = exo.playbackState == Player.STATE_ENDED
                    exo.addMediaItems(add.map(YtMedia::mediaItemFor))
                    if (wasEnded && playAfter) {
                        exo.seekTo(exo.currentMediaItemIndex + 1, 0)
                        exo.prepare(); exo.play()
                    }
                }
            } catch (e: Exception) {
                Log.w(TAG, "Микс не загрузился: ${e.message}")
                if (playAfter) PlaybackState.update { it.copy(error = getString(R.string.err_yt_offline)) }
            } finally {
                PlaybackState.updateQueue { it.copy(loadingMore = false) }
            }
        }
    }

    /** Новая очередь от интерфейса — микс начинается заново. */
    internal fun resetMix() { mixContinuation = ""; mixSeed = ""; mixJob?.cancel() }

    private fun startPositionSaver() {
        positionJob?.cancel()
        positionJob = scope.launch {
            while (isActive) {
                delay(15_000)
                if (exo.isPlaying) saveYtPosition()
            }
        }
    }

    private fun saveYtPosition() {
        val t = YtMedia.trackOf(exo.currentMediaItem) ?: return
        savePositionOf(t, exo.currentPosition)
    }

    private fun savePositionOf(t: Track, posMs: Long) {
        if (!Graph.settings.ytRememberPosition || t.durationSec <= com.radiofill.dl.core.data.YtLibrary.LONG_TRACK_SEC) return
        if (posMs > 30_000 && posMs < (t.durationSec - 30) * 1000L) Graph.ytLibrary.savePosition(t.videoId, posMs / 1000.0)
    }

    private fun ytErrorKind(e: PlaybackException): YtException.Kind? {
        var c: Throwable? = e
        while (c != null) { if (c is YtException) return c.kind; c = c.cause }
        return null
    }

    /** Ошибки YouTube: просроченная ссылка — новая; трек недоступен — следующий; нет сети — повтор как у радио. */
    private fun onYtError(e: PlaybackException) {
        val t = YtMedia.trackOf(exo.currentMediaItem) ?: return
        val kind = ytErrorKind(e)
        val http = e.errorCode == PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS
        if ((http || kind == null && e.errorCode != PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED) && ytRetries < 2) {
            // 403 / 410: ссылка устарела или привязана к другому IP — берём новую и продолжаем с того же места
            ytRetries++
            Graph.ytStreams.invalidate(t.videoId)
            exo.prepare(); exo.play()
            return
        }
        val text = when {
            kind == YtException.Kind.UNAVAILABLE -> getString(R.string.err_yt_unavailable)
            kind == YtException.Kind.NETWORK || e.errorCode == PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED ||
                e.errorCode == PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT -> getString(R.string.err_yt_offline)
            kind == YtException.Kind.EXTRACT || kind == YtException.Kind.PARSE || http -> getString(R.string.err_yt_update)
            else -> errorText(e)
        }
        PlaybackState.update { it.copy(error = text, isBuffering = false) }
        val hasNext = exo.hasNextMediaItem()
        if ((kind == YtException.Kind.UNAVAILABLE || kind == YtException.Kind.EXTRACT || http) && hasNext) {
            // недоступный трек пропускаем, как YouTube Music
            skipJob?.cancel()
            skipJob = scope.launch {
                delay(1500)
                if (YtMedia.trackOf(exo.currentMediaItem)?.videoId == t.videoId) { exo.seekToNextMediaItem(); exo.prepare(); exo.play() }
            }
        } else if (kind == YtException.Kind.NETWORK || kind == null) {
            scheduleRetry(e, text)
        }
    }

    private fun errorText(e: PlaybackException?): String = when (e?.errorCode) {
        null -> getString(R.string.err_stream_ended)
        PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED,
        PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT -> getString(R.string.err_network)
        PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS,
        PlaybackException.ERROR_CODE_IO_FILE_NOT_FOUND -> getString(R.string.err_station_offline)
        PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED,
        PlaybackException.ERROR_CODE_DECODER_INIT_FAILED,
        PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED -> getString(R.string.err_format)
        else -> getString(R.string.err_generic, e.errorCodeName)
    }

    /** Переподключение: 1, 2, 4, 8, 15, 30 с …, до 12 попыток (настройка «Переподключаться»). */
    private fun scheduleRetry(e: PlaybackException?, message: String? = null) {
        val text = message ?: errorText(e)
        val canRetry = Graph.settings.reconnect && exo.playWhenReady && retries < MAX_RETRIES &&
            e?.errorCode != PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED &&
            e?.errorCode != PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED
        if (!canRetry) {
            PlaybackState.update { it.copy(error = text, reconnectAttempt = 0, isBuffering = false) }
            return
        }
        retries++
        val wait = listOf(1, 2, 4, 8, 15, 30).getOrElse(retries - 1) { 30 } * 1000L
        PlaybackState.update { it.copy(error = text, reconnectAttempt = retries) }
        retryJob?.cancel()
        retryJob = scope.launch {
            delay(wait)
            if (!isActive || !exo.playWhenReady) return@launch
            if (e?.errorCode == PlaybackException.ERROR_CODE_BEHIND_LIVE_WINDOW) exo.seekToDefaultPosition()
            exo.prepare()
            exo.play()
        }
    }

    /** Снова включить станцию, с которой ушли на YouTube. */
    private fun returnToRadio(st: Station) {
        PlaybackState.remember(st)
        PlaybackState.update { it.copy(returnStation = null, ended = false) }
        exo.setMediaItem(mediaItemFor(st))
        exo.prepare()
        exo.play()
    }

    // ---------------------------------------------------------------- история станций

    private fun openHistory(st: Station) {
        historyStart = System.currentTimeMillis()
        scope.launch { historyId = Graph.library.openStationHistory(st) }
    }

    private fun closeHistory() {
        val id = historyId
        if (id > 0) {
            val dur = (System.currentTimeMillis() - historyStart) / 1000.0
            Graph.library.closeStationHistory(id, dur)
        }
        historyId = 0
    }

    // ---------------------------------------------------------------- кнопки уведомления и команды

    private data class Btn(val yt: Boolean, val on: Boolean)

    private fun starButton(b: Btn): CommandButton {
        val icon = if (b.yt) (if (b.on) CommandButton.ICON_HEART_FILLED else CommandButton.ICON_HEART_UNFILLED)
        else (if (b.on) CommandButton.ICON_STAR_FILLED else CommandButton.ICON_STAR_UNFILLED)
        val name = if (b.yt) (if (b.on) R.string.unlike_track else R.string.like_track) else (if (b.on) R.string.unstar_song else R.string.star_song)
        return CommandButton.Builder(icon)
            .setDisplayName(getString(name))
            .setSessionCommand(SessionCommand(CMD_STAR, Bundle.EMPTY))
            // у радио нет «назад» — звезда на его месте; у YouTube — справа от «вперёд»
            .setSlots(if (b.yt) CommandButton.SLOT_OVERFLOW else CommandButton.SLOT_BACK)
            .build()
    }

    private fun updateButtons(b: Btn) {
        session?.setMediaButtonPreferences(listOf(starButton(b)))
    }

    private inner class SessionCallback : MediaSession.Callback {
        override fun onConnect(session: MediaSession, controller: MediaSession.ControllerInfo): MediaSession.ConnectionResult {
            val commands = MediaSession.ConnectionResult.DEFAULT_SESSION_COMMANDS.buildUpon()
                .add(SessionCommand(CMD_STAR, Bundle.EMPTY))
                .add(SessionCommand(CMD_RESET_MIX, Bundle.EMPTY))
                .build()
            return MediaSession.ConnectionResult.AcceptedResultBuilder(session)
                .setAvailableSessionCommands(commands)
                .setMediaButtonPreferences(listOf(starButton(Btn(YtMedia.isYt(exo.currentMediaItem), false))))
                .build()
        }

        override fun onCustomCommand(
            session: MediaSession,
            controller: MediaSession.ControllerInfo,
            customCommand: SessionCommand,
            args: Bundle,
        ): ListenableFuture<SessionResult> {
            if (customCommand.customAction == CMD_STAR) {
                val t = YtMedia.trackOf(exo.currentMediaItem)
                if (t != null) Graph.ytLibrary.toggleLike(t) else Graph.library.toggleStarCurrent()
                return Futures.immediateFuture(SessionResult(SessionResult.RESULT_SUCCESS))
            }
            if (customCommand.customAction == CMD_RESET_MIX) {
                resetMix()
                return Futures.immediateFuture(SessionResult(SessionResult.RESULT_SUCCESS))
            }
            return Futures.immediateFuture(SessionResult(SessionError.ERROR_NOT_SUPPORTED))
        }

        /** Ссылка потока передаётся в requestMetadata: у MediaItem от контроллера localConfiguration может не быть. */
        override fun onAddMediaItems(
            mediaSession: MediaSession,
            controller: MediaSession.ControllerInfo,
            mediaItems: MutableList<MediaItem>,
        ): ListenableFuture<MutableList<MediaItem>> = Futures.immediateFuture(mediaItems.map(::restoreUri).toMutableList())

        override fun onPlaybackResumption(
            mediaSession: MediaSession,
            controller: MediaSession.ControllerInfo,
            isForPlayback: Boolean,
        ): ListenableFuture<MediaSession.MediaItemsWithStartPosition> {
            if (Graph.settings.string(Settings.LAST_KIND, "radio") == "yt") {
                val t = (Graph.settings.raw(Settings.LAST_TRACK) as? JSONObject)?.let { Track.fromJson(it) }
                if (t != null) return Futures.immediateFuture(MediaSession.MediaItemsWithStartPosition(listOf(YtMedia.mediaItemFor(t)), 0, C.TIME_UNSET))
            }
            val st = (Graph.settings.raw(Settings.LAST_STATION) as? JSONObject)?.let { Station.fromJson(it) }
                ?: return Futures.immediateFailedFuture(UnsupportedOperationException())
            PlaybackState.remember(st)
            return Futures.immediateFuture(MediaSession.MediaItemsWithStartPosition(listOf(mediaItemFor(st)), 0, C.TIME_UNSET))
        }
    }

    companion object {
        private const val TAG = "PlaybackService"
        const val CMD_STAR = "rf.star"
        const val CMD_RESET_MIX = "rf.resetMix"
        const val EXTRA_STATION = "rf.station"
        private const val MAX_RETRIES = 12

        /** Только для тестов: подменить ExoPlayer (фейковый источник и часы). */
        @androidx.annotation.VisibleForTesting
        internal var playerFactory: ((android.content.Context) -> ExoPlayer)? = null

        fun mediaItemFor(st: Station): MediaItem {
            val extras = Bundle().apply { putString(EXTRA_STATION, st.toJson().toString()) }
            val uri = st.url.toUri()
            return MediaItem.Builder()
                .setMediaId(st.uuid)
                .setUri(uri)
                .setMimeType(if (st.hls) androidx.media3.common.MimeTypes.APPLICATION_M3U8 else null)
                .setLiveConfiguration(MediaItem.LiveConfiguration.Builder().build())
                .setRequestMetadata(MediaItem.RequestMetadata.Builder().setMediaUri(uri).setExtras(extras).build())
                .setMediaMetadata(
                    // Без setTitle: заголовок MediaItem в ExoPlayer важнее ICY/ID3 и скрыл бы песню.
                    MediaMetadata.Builder()
                        .setStation(st.name)
                        .setArtworkUri(st.favicon.takeIf { it.isNotBlank() }?.toUri())
                        .setMediaType(MediaMetadata.MEDIA_TYPE_RADIO_STATION)
                        .setIsPlayable(true)
                        .setIsBrowsable(false)
                        .setExtras(extras)
                        .build(),
                )
                .build()
        }

        private fun restoreUri(item: MediaItem): MediaItem {
            if (YtMedia.isYt(item)) return YtMedia.restore(item)
            if (item.localConfiguration != null) return item
            val uri = item.requestMetadata.mediaUri ?: return item
            val json = item.requestMetadata.extras?.getString(EXTRA_STATION)
            val st = Station.fromJsonString(json)
            return item.buildUpon().setUri(uri)
                .setMimeType(if (st?.hls == true) androidx.media3.common.MimeTypes.APPLICATION_M3U8 else null)
                .build()
        }
    }
}
