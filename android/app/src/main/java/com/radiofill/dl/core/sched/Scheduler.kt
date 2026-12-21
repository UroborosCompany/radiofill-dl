package com.radiofill.dl.core.sched

import android.app.AlarmManager
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import android.provider.Settings as AndroidSettings
import android.util.Log
import androidx.core.net.toUri
import com.radiofill.dl.Graph
import com.radiofill.dl.MainActivity
import kotlinx.coroutines.launch

/** Точные будильники Android: запись по расписанию и будильник (ТЗ §5.1, §9.3). */
object ExactAlarms {
    const val ACTION_REC = "com.radiofill.dl.SCHED_REC"
    const val ACTION_RING = "com.radiofill.dl.SCHED_RING"

    private fun am(ctx: Context) = ctx.getSystemService(AlarmManager::class.java)

    /** Разрешены ли точные будильники (Android 12+: «Будильники и напоминания»). */
    fun canExact(ctx: Context): Boolean = Build.VERSION.SDK_INT < 31 || am(ctx).canScheduleExactAlarms()

    /** Экран системы, где разрешают точные будильники. */
    fun requestIntent(ctx: Context): Intent? =
        if (Build.VERSION.SDK_INT >= 31) Intent(AndroidSettings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM, "package:${ctx.packageName}".toUri()) else null

    /** Полноэкранные уведомления (Android 14+): окно будильника поверх экрана блокировки. */
    fun canFullScreen(ctx: Context): Boolean =
        Build.VERSION.SDK_INT < 34 || ctx.getSystemService(NotificationManager::class.java).canUseFullScreenIntent()

    fun fullScreenIntent(ctx: Context): Intent? =
        if (Build.VERSION.SDK_INT >= 34) Intent(AndroidSettings.ACTION_MANAGE_APP_USE_FULL_SCREEN_INTENT, "package:${ctx.packageName}".toUri()) else null

    private fun pi(ctx: Context, action: String, code: Int): PendingIntent =
        PendingIntent.getBroadcast(
            ctx, code, Intent(ctx, SchedReceiver::class.java).setAction(action),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )

    /** Запись по расписанию: точное срабатывание (без значка будильника в строке состояния). */
    fun setRec(ctx: Context, atMs: Long?) {
        val p = pi(ctx, ACTION_REC, 31)
        val am = am(ctx)
        am.cancel(p)
        atMs ?: return
        runCatching {
            if (canExact(ctx)) am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, atMs, p)
            else am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, atMs, p)
        }.onFailure { Log.w("ExactAlarms", "setRec", it) }
    }

    /** Будильник: setAlarmClock — самый надёжный способ (будит из Doze, значок будильника в строке состояния). */
    fun setRing(ctx: Context, atMs: Long?) {
        val p = pi(ctx, ACTION_RING, 32)
        val am = am(ctx)
        am.cancel(p)
        atMs ?: return
        val show = PendingIntent.getActivity(
            ctx, 33, Intent(ctx, MainActivity::class.java).setAction(MainActivity.ACTION_OPEN_ALARMS),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        runCatching {
            if (canExact(ctx)) am.setAlarmClock(AlarmManager.AlarmClockInfo(atMs, show), p)
            else am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, atMs, p)
        }.onFailure { Log.w("ExactAlarms", "setRing", it) }
    }
}

/** Срабатывания будильников Android, перезагрузка, смена времени — всё переназначается заново. */
class SchedReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val pending = goAsync()
        Graph.scope.launch {
            try {
                when (intent.action) {
                    ExactAlarms.ACTION_REC -> Graph.recSchedules.checkNow()
                    ExactAlarms.ACTION_RING -> Graph.alarms.onRing()
                    else -> {   // BOOT_COMPLETED, обновление приложения, смена времени / часового пояса, разрешение на точные будильники
                        Graph.recSchedules.checkNow()
                        Graph.alarms.reschedule()
                    }
                }
            } catch (e: Exception) {
                Log.e("SchedReceiver", "onReceive ${intent.action}", e)
            } finally {
                pending.finish()
            }
        }
    }
}
