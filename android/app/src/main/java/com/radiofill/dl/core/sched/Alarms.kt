package com.radiofill.dl.core.sched

import android.content.Context
import com.radiofill.dl.R
import com.radiofill.dl.core.data.AlarmRow
import com.radiofill.dl.core.data.RecDao
import com.radiofill.dl.core.data.Settings
import com.radiofill.dl.core.data.Station
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId

/** Источник будильника: станция, плейлист или «Любимые треки» (JSON как на ПК). */
data class AlarmSource(val kind: String, val station: Station? = null, val id: Long = 0, val name: String = "") {
    fun toJson(): String = JSONObject().apply {
        put("kind", kind)
        station?.let { put("station", it.toJson()) }
        if (id != 0L) put("id", id)
        put("name", name)
    }.toString()

    companion object {
        const val STATION = "station"
        const val PLAYLIST = "playlist"
        const val LIKED = "liked"

        fun parse(s: String?): AlarmSource = runCatching {
            val o = JSONObject(s!!)
            AlarmSource(o.optString("kind", STATION), o.optJSONObject("station")?.let { Station.fromJson(it) }, o.optLong("id"), o.optString("name"))
        }.getOrDefault(AlarmSource(STATION))
    }
}

/** Что сейчас звонит (для окна будильника). */
data class Ring(val alarmId: Long, val label: String, val source: AlarmSource, val volume: Double, val fadeMin: Int, val shuffle: Boolean, val startedAt: Long, val test: Boolean = false)

/**
 * Будильники (ТЗ §9.3, логика как app/core/alarms.py ПК): несколько будильников с днями недели, точное время,
 * переживают перезагрузку; «Отложить» хранится в настройках, чтобы пережить и закрытие приложения.
 */
class Alarms(private val ctx: Context, private val dao: RecDao, private val settings: Settings, private val scope: CoroutineScope) {
    val list: StateFlow<List<AlarmRow>> = dao.alarms().stateIn(scope, SharingStarted.Eagerly, emptyList())
    private val lock = Mutex()

    /** Запуск звонка (задаётся в App: служба будильника). */
    var onRing: (Ring) -> Unit = {}

    init {
        scope.launch { reschedule() }
    }

    val snoozeAtMs: Long get() = (settings.raw(SNOOZE_AT) as? Number)?.toLong() ?: 0L

    fun save(row: AlarmRow) = scope.launch {
        val r = if (row.days == 0 && row.onceDate.isNullOrBlank()) row.copy(onceDate = Timing.defaultOnceDate(row.timeMin, LocalDateTime.now())) else row
        if (r.id == 0L) dao.addAlarm(r) else dao.updateAlarm(r)
        reschedule()
    }

    fun setEnabled(row: AlarmRow, on: Boolean) {
        // разовый будильник, включённый снова, звонит в ближайшее это время
        val r = if (on && row.days == 0) row.copy(enabled = true, onceDate = Timing.defaultOnceDate(row.timeMin, LocalDateTime.now())) else row.copy(enabled = on)
        save(r)
    }

    fun delete(id: Long) = scope.launch { dao.deleteAlarm(id); reschedule() }

    fun snooze(r: Ring) {
        if (r.test) return
        val at = System.currentTimeMillis() + settings.alarmSnoozeMin * 60_000L
        settings.set(SNOOZE_AT, at)
        settings.set(SNOOZE_RING, JSONObject().put("id", r.alarmId).put("label", r.label).put("source", r.source.toJson())
            .put("volume", r.volume).put("fade", r.fadeMin).put("shuffle", r.shuffle))
        scope.launch { reschedule() }
    }

    fun cancelSnooze() {
        settings.set(SNOOZE_AT, 0L)
        scope.launch { reschedule() }
    }

    /** Ближайшее срабатывание (мс) с учётом «Отложить». */
    fun nextAt(rows: List<AlarmRow> = list.value): Long? {
        val now = LocalDateTime.now()
        val best = rows.mapNotNull { Timing.nextRing(it.timeMin, it.days, it.onceDate, it.enabled, now) }.minOrNull()
            ?.atZone(ZoneId.systemDefault())?.toInstant()?.toEpochMilli()
        val sn = snoozeAtMs.takeIf { it > System.currentTimeMillis() }
        return listOfNotNull(best, sn).minOrNull()
    }

    suspend fun reschedule() = lock.withLock {
        val rows = withContext(Dispatchers.IO) { dao.alarmsNow() }
        ExactAlarms.setRing(ctx, nextAt(rows))
    }

    /** Будильник Android сработал: какой из наших будильников звонит (или «Отложить»). */
    suspend fun onRing() {
        val now = LocalDateTime.now()
        val nowMs = System.currentTimeMillis()
        var ring: Ring? = null
        lock.withLock {
            val sn = snoozeAtMs
            if (sn in 1..nowMs + 30_000 && nowMs - sn < Timing.MISSED_GRACE_SEC * 1000) {
                settings.set(SNOOZE_AT, 0L)
                (settings.raw(SNOOZE_RING) as? JSONObject)?.let { o ->
                    ring = Ring(o.optLong("id"), o.optString("label"), AlarmSource.parse(o.optString("source")), o.optDouble("volume", 35.0), o.optInt("fade", 0), o.optBoolean("shuffle"), nowMs)
                }
            } else if (sn in 1 until nowMs) {
                settings.set(SNOOZE_AT, 0L)   // давно просроченное «Отложить»
            }
            if (ring == null) {
                for (a in withContext(Dispatchers.IO) { dao.alarmsNow() }) {
                    // будильник Android может прийти на пару секунд раньше — считаем «сейчас» с запасом
                    val due = Timing.due(a.timeMin, a.days, a.onceDate, a.enabled, a.lastRun, now.plusSeconds(30)) ?: continue
                    dao.updateAlarm(a.copy(lastRun = Timing.runKey(due), enabled = a.enabled && a.days != 0))
                    ring = Ring(a.id, a.label, AlarmSource.parse(a.source), a.volume, a.fadeMin, a.shuffle, nowMs)
                    break
                }
            }
        }
        ring?.let { r -> withContext(Dispatchers.Main) { onRing(r) } }
        reschedule()
    }

    fun test(row: AlarmRow) {
        onRing(Ring(row.id, row.label.ifBlank { ctx.getString(R.string.alarm_test) }, AlarmSource.parse(row.source), row.volume, 0, row.shuffle, System.currentTimeMillis(), test = true))
    }

    /** «Следующий: завтра в 07:00» для библиотеки. */
    fun nextText(rows: List<AlarmRow>): String? {
        val at = nextAt(rows) ?: return null
        return ctx.getString(R.string.alarm_next, whenText(ctx, LocalDateTime.ofInstant(Instant.ofEpochMilli(at), ZoneId.systemDefault()), LocalDateTime.now()))
    }

    companion object {
        const val SNOOZE_AT = "s.alarmSnoozeAt"
        const val SNOOZE_RING = "s.alarmSnoozeRing"

        /** «сегодня в 07:00» / «завтра в 07:00» / «пт в 07:00». */
        fun whenText(ctx: Context, w: LocalDateTime, now: LocalDateTime): String {
            val t = "%02d:%02d".format(w.hour, w.minute)
            return when (w.toLocalDate()) {
                now.toLocalDate() -> ctx.getString(R.string.today_at, t)
                now.toLocalDate().plusDays(1) -> ctx.getString(R.string.tomorrow_at, t)
                else -> ctx.getString(R.string.day_at, ctx.getString(com.radiofill.dl.feature.recorder.RecSchedules.DAY_SHORT[w.dayOfWeek.value - 1]).lowercase(), t)
            }
        }

        /** «через 7 ч 15 мин». */
        fun untilText(ctx: Context, w: LocalDateTime, now: LocalDateTime): String {
            val (d, h, m) = Timing.until(w, now)
            return when {
                d > 0 -> if (h > 0) ctx.getString(R.string.in_d_h, d, h) else ctx.getString(R.string.in_d, d)
                h > 0 -> if (m > 0) ctx.getString(R.string.in_h_m, h, m) else ctx.getString(R.string.in_h, h)
                else -> ctx.getString(R.string.in_m, maxOf(1L, m))
            }
        }
    }
}
