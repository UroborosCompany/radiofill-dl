package com.radiofill.dl.feature.recorder

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.wifi.WifiManager
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.radiofill.dl.Graph
import com.radiofill.dl.MainActivity
import com.radiofill.dl.R
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch

/**
 * Служба записи: держит процесс живым при выключенном экране (wake lock + Wi-Fi lock только пока идёт запись),
 * показывает уведомление «Идёт запись · Станция · 00:12:34 · 18 МБ» с кнопкой «Стоп».
 */
class RecorderService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var job: Job? = null
    private var wake: PowerManager.WakeLock? = null
    private var wifi: WifiManager.WifiLock? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        ensureChannels(this)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP_ALL -> Graph.recorder.stopAll()
            ACTION_STOP -> Graph.recorder.stop(intent.getIntExtra(EXTRA_SID, -1))
        }
        startFg(build(Graph.recorder.active.value))
        acquire()
        if (job == null) job = scope.launch {
            var lastKey: Any? = null
            Graph.recorder.active.collectLatest { list ->
                if (list.isEmpty()) {
                    stopSelfNow()
                } else {
                    // Время и размер меняются каждую секунду. Экран выключен — их никто не видит: обновляем
                    // уведомление только при настоящих изменениях (песня, часть сохранена, ошибка, пауза).
                    val key = list.map { listOf(it.sid, it.state, it.error, it.saved, it.artist, it.title, it.mode, it.stopAtMs) }
                    if (key != lastKey || screenOn()) {
                        lastKey = key
                        nm().notify(NOTIF_ID, build(list))
                    }
                }
            }
        }
        return START_NOT_STICKY
    }

    private fun startFg(n: Notification) {
        val type = if (Build.VERSION.SDK_INT >= 29) ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK else 0
        runCatching { ServiceCompat.startForeground(this, NOTIF_ID, n, type) }
    }

    private fun stopSelfNow() {
        release()
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    @SuppressLint("WakelockTimeout")
    private fun acquire() {
        if (wake == null) wake = (getSystemService(POWER_SERVICE) as PowerManager).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "RadioFill:rec").apply {
            setReferenceCounted(false); acquire()
        }
        if (wifi == null) wifi = runCatching {
            @Suppress("DEPRECATION")
            val mode = if (Build.VERSION.SDK_INT >= 29) WifiManager.WIFI_MODE_FULL_HIGH_PERF else WifiManager.WIFI_MODE_FULL
            (applicationContext.getSystemService(WIFI_SERVICE) as WifiManager).createWifiLock(mode, "RadioFill:rec").apply { setReferenceCounted(false); acquire() }
        }.getOrNull()
    }

    private fun release() {
        runCatching { wake?.release() }; wake = null
        runCatching { wifi?.release() }; wifi = null
    }

    override fun onDestroy() {
        release()
        scope.cancel()
        super.onDestroy()
    }

    private fun nm() = getSystemService(NotificationManager::class.java)
    private fun screenOn() = (getSystemService(POWER_SERVICE) as PowerManager).isInteractive

    private fun build(list: List<RecInfo>): Notification {
        val open = PendingIntent.getActivity(
            this, 20, Intent(this, MainActivity::class.java).setAction(MainActivity.ACTION_OPEN_RECORDINGS).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val stop = PendingIntent.getService(
            this, 21, Intent(this, RecorderService::class.java).setAction(ACTION_STOP_ALL), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val first = list.firstOrNull()
        val title = if (list.size > 1) getString(R.string.rec_notif_many, list.size) else getString(R.string.rec_notif_title)
        val text = list.joinToString("\n") { r -> line(this, r) }
        return NotificationCompat.Builder(this, CHANNEL_REC)
            .setSmallIcon(R.drawable.ic_rec)
            .setContentTitle(title)
            .setContentText(first?.let { line(this, it) } ?: "")
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setContentIntent(open)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setShowWhen(false)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .addAction(R.drawable.ic_stop, getString(R.string.stop), stop)
            .addAction(R.drawable.ic_recdisk, getString(R.string.open), open)
            .build()
    }

    companion object {
        const val CHANNEL_REC = "rec"
        const val CHANNEL_SONGS = "songs"
        const val CHANNEL_ALARM = "alarm"
        const val NOTIF_ID = 7101
        const val ACTION_STOP_ALL = "com.radiofill.dl.REC_STOP_ALL"
        const val ACTION_STOP = "com.radiofill.dl.REC_STOP"
        const val EXTRA_SID = "sid"

        fun line(ctx: Context, r: RecInfo): String {
            val parts = mutableListOf(r.station.name, Recorder.fmtDur(r.elapsedSec), sizeText(ctx, r.bytes))
            if (r.state == "reconnecting") parts += ctx.getString(R.string.rec_reconnecting)
            return parts.joinToString(" · ")
        }

        fun sizeText(ctx: Context, bytes: Long): String {
            val mb = bytes / 1048576.0
            return if (mb >= 1024) ctx.getString(R.string.size_gb, String.format(java.util.Locale.getDefault(), "%.1f", mb / 1024))
            else ctx.getString(R.string.size_mb, if (mb < 10) String.format(java.util.Locale.getDefault(), "%.1f", mb) else mb.toInt().toString())
        }

        fun ensureChannels(ctx: Context) {
            val nm = ctx.getSystemService(NotificationManager::class.java)
            nm.createNotificationChannel(NotificationChannel(CHANNEL_REC, ctx.getString(R.string.ch_rec), NotificationManager.IMPORTANCE_LOW).apply { setShowBadge(false) })
        }

        fun start(ctx: Context) {
            runCatching { ContextCompat.startForegroundService(ctx, Intent(ctx, RecorderService::class.java)) }
        }
    }
}
