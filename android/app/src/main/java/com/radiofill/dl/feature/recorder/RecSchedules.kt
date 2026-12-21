package com.radiofill.dl.feature.recorder

import android.content.Context
import com.radiofill.dl.R
import com.radiofill.dl.core.data.RecDao
import com.radiofill.dl.core.data.RecordScheduleRow
import com.radiofill.dl.core.sched.ExactAlarms
import com.radiofill.dl.core.sched.Timing
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.time.LocalDateTime
import java.time.ZoneId

/** Запись по расписанию: разово, ежедневно, по будням или по дням недели; точное время, переживает перезагрузку. */
class RecSchedules(private val ctx: Context, private val dao: RecDao, private val recorder: Recorder, private val scope: CoroutineScope) {
    val list: StateFlow<List<RecordScheduleRow>> = dao.schedules().stateIn(scope, SharingStarted.Eagerly, emptyList())
    private val lock = Mutex()

    init {
        scope.launch { checkNow() }
    }

    fun save(row: RecordScheduleRow) = scope.launch {
        if (row.id == 0L) dao.addSchedule(row) else dao.updateSchedule(row)
        checkNow()
    }

    fun setEnabled(row: RecordScheduleRow, on: Boolean) = save(row.copy(enabled = on, lastRun = if (on) row.lastRun else row.lastRun))

    fun delete(id: Long) = scope.launch { dao.deleteSchedule(id); checkNow() }

    /** Запустить окна, которые идут сейчас и ещё не запускались; поставить будильник на ближайший запуск. */
    suspend fun checkNow() = lock.withLock {
        val now = LocalDateTime.now()
        val all = withContext(Dispatchers.IO) { dao.schedulesNow() }
        for (s in all) {
            val occ = Timing.occurrence(s.startMin, s.endMin, s.days, s.onceDate, s.enabled, s.lastRun, now) ?: continue
            val st = s.stationObj ?: continue
            val stopAt = occ.second.atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
            val started = withContext(Dispatchers.Main) { recorder.start(st, s.mode, stopAt, scheduled = true) }
            if (started || recorder.isRecording(st)) {
                // разовая запись после запуска выключается; повторяющиеся помнят, за какой день уже запускались
                dao.updateSchedule(s.copy(lastRun = occ.first, enabled = s.enabled && s.days != 0))
            }
        }
        reschedule()
    }

    private suspend fun reschedule() {
        val now = LocalDateTime.now()
        val next = withContext(Dispatchers.IO) { dao.schedulesNow() }
            .mapNotNull { s ->
                Timing.nextStart(s.startMin, s.endMin, s.days, s.onceDate, s.enabled, s.lastRun, now)?.takeIf { it > now }
                    ?: nextAfterToday(s, now)
            }
            .minOrNull()
        ExactAlarms.setRec(ctx, next?.atZone(ZoneId.systemDefault())?.toInstant()?.toEpochMilli())
    }

    /** Окно идёт, но уже запускалось — следующий запуск ищем со следующего дня. */
    private fun nextAfterToday(s: RecordScheduleRow, now: LocalDateTime): LocalDateTime? {
        if (!s.enabled) return null
        val from = now.toLocalDate().plusDays(1).atStartOfDay()
        return Timing.nextStart(s.startMin, s.endMin, s.days, s.onceDate, true, null, from.minusSeconds(1))
    }

    fun describe(s: RecordScheduleRow): String {
        val days = daysText(ctx, s.days, s.onceDate)
        return "$days, ${Timing.hhmm(s.startMin)}–${Timing.hhmm(s.endMin)}"
    }

    companion object {
        val DAY_SHORT = listOf(R.string.d_mon, R.string.d_tue, R.string.d_wed, R.string.d_thu, R.string.d_fri, R.string.d_sat, R.string.d_sun)

        fun daysText(ctx: Context, days: Int, onceDate: String?): String = when (days) {
            0 -> runCatching {
                val d = java.time.LocalDate.parse(onceDate)
                val today = java.time.LocalDate.now()
                when (d) {
                    today -> ctx.getString(R.string.today_lower)
                    today.plusDays(1) -> ctx.getString(R.string.tomorrow)
                    else -> ctx.getString(R.string.once_on, "%02d.%02d".format(d.dayOfMonth, d.monthValue))
                }
            }.getOrDefault(ctx.getString(R.string.once))
            Timing.ALL_DAYS -> ctx.getString(R.string.every_day)
            Timing.WEEKDAYS -> ctx.getString(R.string.weekdays)
            Timing.WEEKEND -> ctx.getString(R.string.weekend)
            else -> {
                (0..6).filter { days and (1 shl it) != 0 }.joinToString(", ") { ctx.getString(DAY_SHORT[it]) }
            }
        }
    }
}
