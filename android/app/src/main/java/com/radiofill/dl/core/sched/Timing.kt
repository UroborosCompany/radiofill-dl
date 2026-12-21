package com.radiofill.dl.core.sched

import java.time.LocalDate
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter

/**
 * Время будильников и расписания записи — чистая логика (порт app/core/alarms.py и app/recorder/schedule.py ПК).
 * days — маска Пн=1 … Вс=64; 0 — разово (onceDate 'YYYY-MM-DD').
 */
object Timing {
    const val ALL_DAYS = 0b1111111
    const val WEEKDAYS = 0b0011111
    const val WEEKEND = 0b1100000
    const val MISSED_GRACE_SEC = 15 * 60L
    private val KEY = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm")

    fun dayMatches(days: Int, onceDate: String?, day: LocalDate): Boolean =
        if (days == 0) onceDate.orEmpty() == day.toString() else days and (1 shl (day.dayOfWeek.value - 1)) != 0

    private fun at(day: LocalDate, min: Int): LocalDateTime = day.atStartOfDay().plusMinutes(min.toLong())

    fun runKey(t: LocalDateTime): String = t.format(KEY)

    fun parseHhmm(text: String): Int? {
        val p = text.trim().split(":")
        if (p.size != 2) return null
        val h = p[0].trim().toIntOrNull() ?: return null
        val m = p[1].trim().toIntOrNull() ?: return null
        return if (h in 0..23 && m in 0..59) h * 60 + m else null
    }

    fun hhmm(min: Int) = "%02d:%02d".format(min / 60, min % 60)

    // ---------- будильник ----------
    /** Ближайшее срабатывание строго позже [now]. */
    fun nextRing(timeMin: Int, days: Int, onceDate: String?, enabled: Boolean, now: LocalDateTime): LocalDateTime? {
        if (!enabled) return null
        for (ahead in 0L..7L) {
            val day = now.toLocalDate().plusDays(ahead)
            if (!dayMatches(days, onceDate, day)) continue
            val w = at(day, timeMin)
            if (w > now) return w
        }
        return null
    }

    /** Срабатывание, которое должно звонить сейчас (наступило не больше grace секунд назад и ещё не звонило). */
    fun due(timeMin: Int, days: Int, onceDate: String?, enabled: Boolean, lastRun: String?, now: LocalDateTime, graceSec: Long = MISSED_GRACE_SEC): LocalDateTime? {
        if (!enabled) return null
        for (back in 0L..1L) {
            val day = now.toLocalDate().minusDays(back)
            if (!dayMatches(days, onceDate, day)) continue
            val w = at(day, timeMin)
            if (w <= now && java.time.Duration.between(w, now).seconds <= graceSec && lastRun != runKey(w)) return w
        }
        return null
    }

    /** Разовый будильник: сегодня, если время ещё не прошло, иначе завтра. */
    fun defaultOnceDate(timeMin: Int, now: LocalDateTime): String {
        val today = at(now.toLocalDate(), timeMin)
        return (if (today > now) now.toLocalDate() else now.toLocalDate().plusDays(1)).toString()
    }

    /** Множитель громкости будильника: от start до 1 за fadeSec (медленно в начале — не пугает). */
    fun alarmFactor(elapsedSec: Double, fadeSec: Double, start: Double = 0.08): Double {
        if (fadeSec <= 0 || elapsedSec >= fadeSec) return 1.0
        val x = maxOf(0.0, elapsedSec) / fadeSec
        return start + (1 - start) * x * x
    }

    // ---------- расписание записи ----------
    /** Если сейчас идёт окно записи и оно ещё не запускалось — (ключ запуска, конец окна), иначе null. Окно через полночь — к дню начала. */
    fun occurrence(startMin: Int, endMin: Int, days: Int, onceDate: String?, enabled: Boolean, lastRun: String?, now: LocalDateTime): Pair<String, LocalDateTime>? {
        if (!enabled) return null
        val length = ((endMin - startMin) % 1440 + 1440) % 1440
        val len = if (length == 0) 1440 else length
        for (back in 0L..1L) {
            val day = now.toLocalDate().minusDays(back)
            if (!dayMatches(days, onceDate, day)) continue
            val t0 = at(day, startMin)
            val t1 = t0.plusMinutes(len.toLong())
            if (t0 <= now && now < t1) {
                val key = day.toString()
                return if (lastRun == key) null else key to t1
            }
        }
        return null
    }

    /** Ближайший будущий запуск записи по расписанию (или идущее сейчас незапущенное окно). */
    fun nextStart(startMin: Int, endMin: Int, days: Int, onceDate: String?, enabled: Boolean, lastRun: String?, now: LocalDateTime): LocalDateTime? {
        if (!enabled) return null
        occurrence(startMin, endMin, days, onceDate, enabled, lastRun, now)?.let { return now }
        for (ahead in 0L..7L) {
            val day = now.toLocalDate().plusDays(ahead)
            if (!dayMatches(days, onceDate, day)) continue
            val t0 = at(day, startMin)
            if (t0 > now) return t0
        }
        return null
    }

    /** «через 7 ч 15 мин» — части (d, h, m) для локализованной строки. */
    fun until(whenT: LocalDateTime, now: LocalDateTime): Triple<Long, Long, Long> {
        val sec = maxOf(0L, java.time.Duration.between(now, whenT).seconds)
        val d = sec / 86400
        var h = sec % 86400 / 3600
        var m = (sec % 3600 + 59) / 60
        if (m == 60L) { h += 1; m = 0 }
        return Triple(d, h, m)
    }
}
