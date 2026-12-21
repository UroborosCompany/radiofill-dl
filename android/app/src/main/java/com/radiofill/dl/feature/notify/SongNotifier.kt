package com.radiofill.dl.feature.notify

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ProcessLifecycleOwner
import com.radiofill.dl.Graph
import com.radiofill.dl.MainActivity
import com.radiofill.dl.R
import com.radiofill.dl.core.data.Settings
import com.radiofill.dl.core.data.Station
import com.radiofill.dl.core.player.NowPlaying
import com.radiofill.dl.core.player.PlaybackState
import com.radiofill.dl.feature.radio.Metadata
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Уведомления о смене песни (ТЗ §9.2): отдельный канал, «только когда свёрнуто», «только радио»,
 * «только мои станции», со звуком или без; кнопки ☆ «Отметить» и «На YouTube».
 * И «Песня из записи сохранена» (если включено).
 */
object SongNotifier {
    const val CH_SILENT = "songs"
    const val CH_SOUND = "songs_sound"
    const val CH_SAVED = "rec_saved"
    private const val ID_SONG = 7301
    private const val ID_SAVED = 7302
    const val ACTION_STAR = "com.radiofill.dl.NOTIFY_STAR"
    const val EXTRA_ARTIST = "artist"
    const val EXTRA_TITLE = "title"
    const val EXTRA_RAW = "raw"
    const val EXTRA_STATION = "station"

    private lateinit var app: Context
    private lateinit var settings: Settings

    /** Что считается «новой песней»: ключ + станция/трек. */
    data class Key(val song: String, val source: String)

    fun init(ctx: Context, s: Settings, scope: CoroutineScope) {
        app = ctx
        settings = s
        if (Build.FINGERPRINT == "robolectric") return
        ensureChannels(ctx)
        scope.launch {
            var prev: Key? = null
            PlaybackState.now.map { n -> n to keyOf(n) }.distinctUntilChanged { a, b -> a.second == b.second }.collect { (n, k) ->
                val p = prev
                prev = k
                // первое название после включения станции — не «смена песни»
                if (k == null || p == null || p.source != k.source) return@collect
                if (shouldNotify(n)) withContext(Dispatchers.Main) { show(n) }
            }
        }
        scope.launch {
            Graph.recorder.savedSongs.collect { s ->
                if (!settings.notifyRecord || !canPost()) return@collect
                val n = NotificationCompat.Builder(app, CH_SAVED)
                    .setSmallIcon(R.drawable.ic_recdisk)
                    .setContentTitle(app.getString(R.string.rec_saved_notif))
                    .setContentText(listOf(s.artist, s.title).filter { it.isNotBlank() }.joinToString(" — ") + " · " + s.station)
                    .setContentIntent(openIntent(MainActivity.ACTION_OPEN_RECORDINGS, 51))
                    .setAutoCancel(true)
                    .setSilent(true)
                    .build()
                runCatching { NotificationManagerCompat.from(app).notify(ID_SAVED, n) }
            }
        }
    }

    fun keyOf(n: NowPlaying): Key? = when {
        n.track != null -> Key("yt:" + n.track.videoId, "yt")
        n.station != null && n.hasSong -> Key(n.songKey.ifEmpty { n.title }, "st:" + n.station.uuid)
        else -> null
    }

    /** Условия из настроек (чистая логика — проверяется тестами). */
    fun allowed(n: NowPlaying, enabled: Boolean, whenMode: String, radioOnly: Boolean, favOnly: Boolean, appVisible: Boolean, isFavorite: (String) -> Boolean): Boolean {
        if (!enabled || !n.playWhenReady) return false
        if (whenMode == "hidden" && appVisible) return false
        if (radioOnly && n.station == null) return false
        if (favOnly && (n.station == null || !isFavorite(n.station.uuid))) return false
        return n.hasSong
    }

    private fun shouldNotify(n: NowPlaying): Boolean {
        val visible = ProcessLifecycleOwner.get().lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)
        return canPost() && allowed(n, settings.notifyEnabled, settings.notifyWhen, settings.notifyRadioOnly, settings.notifyFavOnly, visible) { Graph.library.isFavorite(it) }
    }

    private fun canPost() = Build.VERSION.SDK_INT < 33 || ContextCompat.checkSelfPermission(app, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED

    private fun openIntent(action: String, code: Int, extras: Intent.() -> Unit = {}) = PendingIntent.getActivity(
        app, code, Intent(app, MainActivity::class.java).setAction(action).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP).apply(extras),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    private fun show(n: NowPlaying) {
        val source = n.station?.name ?: n.track?.album?.ifBlank { "YouTube Music" } ?: ""
        val b = NotificationCompat.Builder(app, if (settings.notifySound) CH_SOUND else CH_SILENT)
            .setSmallIcon(R.drawable.ic_note)
            .setContentTitle(n.title)
            .setContentText(listOf(n.artist, source).filter { it.isNotBlank() }.joinToString(" · "))
            .setContentIntent(openIntent(MainActivity.ACTION_OPEN_PLAYER, 52))
            .setAutoCancel(true)
            .setTimeoutAfter(5 * 60_000L)
            .setCategory(NotificationCompat.CATEGORY_STATUS)
            .setOnlyAlertOnce(false)
        if (!settings.notifySound) b.setSilent(true)
        n.station?.let { st ->
            val key = Metadata.songKey(n.artist, n.title)
            if (key !in Graph.library.starredKeys.value) {
                val star = PendingIntent.getBroadcast(
                    app, 53, Intent(app, NotifyReceiver::class.java).setAction(ACTION_STAR)
                        .putExtra(EXTRA_ARTIST, n.artist).putExtra(EXTRA_TITLE, n.title).putExtra(EXTRA_RAW, n.raw).putExtra(EXTRA_STATION, st.toJson().toString()),
                    PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
                )
                b.addAction(R.drawable.ic_star, app.getString(R.string.star_short), star)
            }
            b.addAction(R.drawable.ic_ytplay, app.getString(R.string.on_youtube), openIntent(MainActivity.ACTION_PLAY_ON_YT, 54) {
                putExtra(EXTRA_ARTIST, n.artist); putExtra(EXTRA_TITLE, n.title)
            })
        }
        runCatching { NotificationManagerCompat.from(app).notify(ID_SONG, b.build()) }
    }

    fun cancelSong() = runCatching { NotificationManagerCompat.from(app).cancel(ID_SONG) }

    fun ensureChannels(ctx: Context) {
        val nm = ctx.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CH_SILENT, ctx.getString(R.string.ch_songs), NotificationManager.IMPORTANCE_LOW).apply { setShowBadge(false) })
        nm.createNotificationChannel(NotificationChannel(CH_SOUND, ctx.getString(R.string.ch_songs_sound), NotificationManager.IMPORTANCE_DEFAULT).apply { setShowBadge(false) })
        nm.createNotificationChannel(NotificationChannel(CH_SAVED, ctx.getString(R.string.ch_rec_saved), NotificationManager.IMPORTANCE_LOW).apply { setShowBadge(false) })
        com.radiofill.dl.feature.recorder.RecorderService.ensureChannels(ctx)
        com.radiofill.dl.core.sched.AlarmService.ensureChannel(ctx)
    }
}

/** ☆ «Отметить» из уведомления о смене песни. */
class NotifyReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != SongNotifier.ACTION_STAR) return
        val artist = intent.getStringExtra(SongNotifier.EXTRA_ARTIST).orEmpty()
        val title = intent.getStringExtra(SongNotifier.EXTRA_TITLE).orEmpty()
        val raw = intent.getStringExtra(SongNotifier.EXTRA_RAW).orEmpty()
        val st = Station.fromJsonString(intent.getStringExtra(SongNotifier.EXTRA_STATION))
        Graph.library.star(artist, title, raw.ifBlank { listOf(artist, title).filter { it.isNotBlank() }.joinToString(" - ") }, st)
        SongNotifier.cancelSong()
        android.widget.Toast.makeText(context, context.getString(R.string.starred_toast, title), android.widget.Toast.LENGTH_SHORT).show()
    }
}
