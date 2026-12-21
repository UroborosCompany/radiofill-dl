package com.radiofill.dl.core.sched

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.AudioAttributes
import android.media.MediaPlayer
import android.media.RingtoneManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.radiofill.dl.Graph
import com.radiofill.dl.R
import com.radiofill.dl.core.player.AppVolume
import com.radiofill.dl.core.player.PlaybackState
import com.radiofill.dl.core.player.PlayerConnection
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/**
 * Звонок будильника: полноэкранное окно поверх экрана блокировки, станция/плейлист через основной плеер
 * с плавным нарастанием громкости; нет сети или звук не пошёл — встроенный сигнал будильника.
 */
class AlarmService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var player: PlayerConnection? = null
    private var tone: MediaPlayer? = null
    private var rampJob: Job? = null
    private var wake: PowerManager.WakeLock? = null
    private var prevVolume: Double? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        ensureChannel(this)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_SNOOZE -> { _ring.value?.let { Graph.alarms.snooze(it) }; finishRing(); return START_NOT_STICKY }
            ACTION_DISMISS -> { finishRing(); return START_NOT_STICKY }
        }
        val r = pending ?: run { if (_ring.value == null) stopSelf(); return START_NOT_STICKY }
        pending = null
        startFg(build(r))
        acquire()
        stopSound()
        _ring.value = r
        showWindow()
        play(r)
        // будильник не звонит вечно: через час — тишина
        scope.launch { delay(60 * 60_000L); if (_ring.value === r) finishRing() }
        return START_NOT_STICKY
    }

    private fun startFg(n: Notification) {
        val type = if (Build.VERSION.SDK_INT >= 29) ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK else 0
        runCatching { ServiceCompat.startForeground(this, NOTIF_ID, n, type) }.onFailure { Log.w(TAG, "startForeground", it) }
    }

    /**
     * Окно будильника. Полноэкранное уведомление Android открывает само, только когда экран выключен или заблокирован;
     * если телефон в руках (или «Проверить» из приложения) — открываем окно сами. Экран будим на пару секунд.
     */
    @Suppress("DEPRECATION")
    private fun showWindow() {
        runCatching {
            (getSystemService(POWER_SERVICE) as PowerManager).newWakeLock(
                PowerManager.SCREEN_BRIGHT_WAKE_LOCK or PowerManager.ACQUIRE_CAUSES_WAKEUP or PowerManager.ON_AFTER_RELEASE, "RadioFill:alarmScreen",
            ).acquire(10_000L)
        }
        runCatching { startActivity(windowIntent(this)) }.onFailure { Log.w(TAG, "window", it) }
    }

    private fun acquire() {
        if (wake == null) wake = (getSystemService(POWER_SERVICE) as PowerManager).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "RadioFill:alarm").apply {
            setReferenceCounted(false); acquire(65 * 60_000L)
        }
    }

    private fun online(): Boolean = runCatching {
        val cm = getSystemService(ConnectivityManager::class.java)
        cm.getNetworkCapabilities(cm.activeNetwork)?.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED) == true
    }.getOrDefault(false)

    private fun play(r: Ring) {
        val fadeSec = if (r.test) 15.0 else r.fadeMin * 60.0
        AppVolume.alarmFactor.value = if (fadeSec > 0) Timing.alarmFactor(0.0, fadeSec).toFloat() else 1f
        if (r.volume > 0) {
            if (prevVolume == null) prevVolume = AppVolume.volume.value
            AppVolume.volume.value = AppVolume.round(r.volume)
        }
        if (!online()) { playTone(fadeSec); return }
        val p = player ?: PlayerConnection(applicationContext).also { it.connect(); player = it }
        val src = r.source
        scope.launch {
            val started = when (src.kind) {
                AlarmSource.PLAYLIST, AlarmSource.LIKED -> {
                    val tracks = if (src.kind == AlarmSource.LIKED) Graph.ytLibrary.liked.value
                    else Graph.ytLibrary.playlistTracks(src.id).first().map { it.track }
                    if (tracks.isNotEmpty()) {
                        p.playTracks(tracks, if (r.shuffle) tracks.indices.random() else 0, r.shuffle); true
                    } else false
                }
                else -> src.station?.takeIf { it.url.isNotBlank() }?.let { p.playStation(it); true } ?: false
            }
            if (!started) {
                // плейлист пуст / станция не задана — последняя станция
                val last = (Graph.settings.raw(com.radiofill.dl.core.data.Settings.LAST_STATION) as? org.json.JSONObject)?.let { com.radiofill.dl.core.data.Station.fromJson(it) }
                if (last != null) p.playStation(last) else { playTone(fadeSec); return@launch }
            }
            // нарастание громкости — с момента, когда пошёл звук; звук не пошёл за 25 с — встроенный сигнал
            val t0 = System.currentTimeMillis()
            while (!PlaybackState.now.value.isPlaying) {
                if (System.currentTimeMillis() - t0 > 25_000) { p.stop(); playTone(fadeSec); return@launch }
                delay(250)
            }
            ramp(fadeSec)
        }
    }

    private fun ramp(fadeSec: Double) {
        rampJob?.cancel()
        if (fadeSec <= 0) { AppVolume.alarmFactor.value = 1f; tone?.setVolume(1f, 1f); return }
        rampJob = scope.launch {
            val t0 = System.currentTimeMillis()
            while (true) {
                val f = Timing.alarmFactor((System.currentTimeMillis() - t0) / 1000.0, fadeSec).toFloat()
                AppVolume.alarmFactor.value = f
                tone?.setVolume(f, f)
                if (f >= 1f) break
                delay(500)
            }
        }
    }

    private fun playTone(fadeSec: Double) {
        runCatching {
            val uri = RingtoneManager.getActualDefaultRingtoneUri(this, RingtoneManager.TYPE_ALARM)
                ?: RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM) ?: RingtoneManager.getDefaultUri(RingtoneManager.TYPE_RINGTONE)
            tone = MediaPlayer().apply {
                setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ALARM).setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build())
                setDataSource(this@AlarmService, uri)
                isLooping = true
                prepare()
                start()
            }
            AppVolume.alarmFactor.value = 1f
            ramp(fadeSec)
        }.onFailure { Log.w(TAG, "tone", it) }
    }

    private fun stopSound() {
        rampJob?.cancel()
        runCatching { tone?.stop(); tone?.release() }
        tone = null
    }

    private fun finishRing() {
        val wasRinging = _ring.value != null
        _ring.value = null
        stopSound()
        if (wasRinging) {
            player?.stop() ?: PlayerConnection(applicationContext).also { player = it; it.connect() }.stop()
        }
        AppVolume.alarmFactor.value = 1f
        prevVolume?.let { AppVolume.volume.value = it }
        prevVolume = null
        runCatching { wake?.release() }
        wake = null
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        stopSound()
        AppVolume.alarmFactor.value = 1f
        player?.release()
        scope.cancel()
        runCatching { wake?.release() }
        super.onDestroy()
    }

    private fun build(r: Ring): Notification {
        val full = PendingIntent.getActivity(
            this, 40, windowIntent(this),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val snooze = PendingIntent.getService(this, 41, Intent(this, AlarmService::class.java).setAction(ACTION_SNOOZE), PendingIntent.FLAG_IMMUTABLE)
        val dismiss = PendingIntent.getService(this, 42, Intent(this, AlarmService::class.java).setAction(ACTION_DISMISS), PendingIntent.FLAG_IMMUTABLE)
        val time = java.text.DateFormat.getTimeInstance(java.text.DateFormat.SHORT).format(java.util.Date(r.startedAt))
        return NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_alarm)
            .setContentTitle("$time · ${r.label.ifBlank { getString(R.string.alarm_word) }}")
            .setContentText(sourceName(this, r.source))
            .setPriority(NotificationCompat.PRIORITY_MAX)
            .setCategory(NotificationCompat.CATEGORY_ALARM)
            .setFullScreenIntent(full, true)
            .setContentIntent(full)
            .setOngoing(true)
            // НЕ setSilent(true): AndroidX кладёт такое уведомление в «тихую» группу, и Android не открывает
            // полноэкранное окно (только уведомление). Тишину даёт канал без звука.
            .setOnlyAlertOnce(true)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .addAction(R.drawable.ic_clock, getString(R.string.snooze_n, Graph.settings.alarmSnoozeMin), snooze)
            .addAction(R.drawable.ic_stop, getString(R.string.alarm_stop), dismiss)
            .build()
    }

    companion object {
        private const val TAG = "AlarmService"
        const val CHANNEL = "alarm_v2"
        private const val OLD_CHANNEL = "alarm"
        const val NOTIF_ID = 7201
        const val ACTION_SNOOZE = "com.radiofill.dl.ALARM_SNOOZE"
        const val ACTION_DISMISS = "com.radiofill.dl.ALARM_DISMISS"

        private val _ring = MutableStateFlow<Ring?>(null)
        val ring: StateFlow<Ring?> = _ring.asStateFlow()
        @Volatile private var pending: Ring? = null

        fun windowIntent(ctx: Context): Intent = Intent(ctx, AlarmActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_USER_ACTION or Intent.FLAG_ACTIVITY_SINGLE_TOP)

        fun start(ctx: Context, r: Ring) {
            pending = r
            runCatching { ContextCompat.startForegroundService(ctx, Intent(ctx, AlarmService::class.java)) }
                .onFailure { Log.w(TAG, "start", it) }
        }

        fun command(ctx: Context, action: String) {
            runCatching { ctx.startService(Intent(ctx, AlarmService::class.java).setAction(action)) }
        }

        fun ensureChannel(ctx: Context) {
            val nm = ctx.getSystemService(NotificationManager::class.java)
            runCatching { nm.deleteNotificationChannel(OLD_CHANNEL) }
            nm.createNotificationChannel(
                NotificationChannel(CHANNEL, ctx.getString(R.string.ch_alarm), NotificationManager.IMPORTANCE_HIGH).apply {
                    setSound(null, null)
                    setBypassDnd(true)
                    lockscreenVisibility = Notification.VISIBILITY_PUBLIC
                },
            )
        }

        fun sourceName(ctx: Context, s: AlarmSource): String = when (s.kind) {
            AlarmSource.LIKED -> ctx.getString(R.string.liked_tracks)
            AlarmSource.PLAYLIST -> s.name.ifBlank { ctx.getString(R.string.playlist_word) }
            else -> s.station?.name ?: s.name.ifBlank { ctx.getString(R.string.last_station) }
        }
    }
}
