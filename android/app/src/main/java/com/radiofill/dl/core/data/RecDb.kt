package com.radiofill.dl.core.data

import androidx.room.ColumnInfo
import androidx.room.Dao
import androidx.room.Entity
import androidx.room.Index
import androidx.room.Insert
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Update
import kotlinx.coroutines.flow.Flow

/*
 * Записи эфира, расписание записи, будильники (этап A5, база v5). Столбцы — как в ПК-версии (app/core/db.py),
 * чтобы резервная копия переносилась между телефоном и компьютером.
 */

@Entity(
    tableName = "recordings",
    indices = [Index(value = ["started_at"], name = "ix_rec_time"), Index(value = ["key"], name = "ix_rec_key")],
)
data class RecordingRow(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    /** full — весь эфир, song — песня. */
    val kind: String,
    /** Путь к файлу или content:// (папка, выбранная через системный диалог). */
    val path: String,
    @ColumnInfo(name = "station_uuid") val stationUuid: String = "",
    @ColumnInfo(name = "station_name") val stationName: String = "",
    val station: String = "",
    val artist: String = "",
    val title: String = "",
    val key: String = "",
    @ColumnInfo(name = "started_at") val startedAt: Double = nowSec(),
    @ColumnInfo(defaultValue = "0") val duration: Double = 0.0,
    @ColumnInfo(defaultValue = "0") val size: Long = 0,
    val fmt: String = "",
    @ColumnInfo(defaultValue = "0") val incomplete: Boolean = false,
    val thumb: String = "",
    /** «Весь эфир»: JSON [{t, artist, title}]. */
    val songs: String = "",
    /** recording / done. */
    @ColumnInfo(defaultValue = "'done'") val state: String = "done",
) {
    val stationObj: Station? get() = Station.fromJsonString(station)
}

@Entity(tableName = "record_schedules")
data class RecordScheduleRow(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val station: String,
    @ColumnInfo(name = "station_name") val stationName: String = "",
    @ColumnInfo(name = "start_min") val startMin: Int,
    @ColumnInfo(name = "end_min") val endMin: Int,
    /** Маска Пн=1 … Вс=64; 0 — разово ([onceDate]). */
    @ColumnInfo(defaultValue = "0") val days: Int = 0,
    @ColumnInfo(name = "once_date") val onceDate: String? = null,
    @ColumnInfo(defaultValue = "'full'") val mode: String = "full",
    @ColumnInfo(defaultValue = "1") val enabled: Boolean = true,
    @ColumnInfo(name = "last_run") val lastRun: String? = null,
    @ColumnInfo(name = "created_at") val createdAt: Double = nowSec(),
) {
    val stationObj: Station? get() = Station.fromJsonString(station)
}

@Entity(tableName = "alarms")
data class AlarmRow(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    @ColumnInfo(defaultValue = "''") val label: String = "",
    @ColumnInfo(name = "time_min") val timeMin: Int,
    @ColumnInfo(defaultValue = "0") val days: Int = 0,
    @ColumnInfo(name = "once_date") val onceDate: String? = null,
    /** JSON: {kind: station|playlist|liked, station?, id?, name}. */
    val source: String,
    @ColumnInfo(defaultValue = "35") val volume: Double = 35.0,
    @ColumnInfo(name = "fade_min", defaultValue = "3") val fadeMin: Int = 3,
    /** Для ПК (будить компьютер); на телефоне будильник будит всегда. */
    @ColumnInfo(defaultValue = "1") val wake: Boolean = true,
    @ColumnInfo(defaultValue = "0") val shuffle: Boolean = false,
    @ColumnInfo(defaultValue = "1") val enabled: Boolean = true,
    @ColumnInfo(name = "last_run") val lastRun: String? = null,
    @ColumnInfo(name = "created_at") val createdAt: Double = nowSec(),
)

@Dao
interface RecDao {
    @Query("SELECT * FROM recordings ORDER BY started_at DESC LIMIT 2000")
    fun recordings(): Flow<List<RecordingRow>>

    @Query("SELECT * FROM recordings ORDER BY started_at DESC LIMIT 2000")
    suspend fun recordingsNow(): List<RecordingRow>

    @Query("SELECT * FROM recordings WHERE id = :id")
    suspend fun recording(id: Long): RecordingRow?

    @Insert
    suspend fun addRecording(r: RecordingRow): Long

    @Update
    suspend fun updateRecording(r: RecordingRow)

    @Query("DELETE FROM recordings WHERE id = :id")
    suspend fun deleteRecording(id: Long)

    @Query("SELECT * FROM recordings WHERE kind = 'song' AND key = :key")
    suspend fun songRecordings(key: String): List<RecordingRow>

    @Query("SELECT * FROM recordings WHERE state = 'recording'")
    suspend fun unfinished(): List<RecordingRow>

    @Query("SELECT * FROM record_schedules ORDER BY start_min, id")
    fun schedules(): Flow<List<RecordScheduleRow>>

    @Query("SELECT * FROM record_schedules ORDER BY start_min, id")
    suspend fun schedulesNow(): List<RecordScheduleRow>

    @Query("SELECT * FROM record_schedules WHERE id = :id")
    suspend fun schedule(id: Long): RecordScheduleRow?

    @Insert
    suspend fun addSchedule(s: RecordScheduleRow): Long

    @Update
    suspend fun updateSchedule(s: RecordScheduleRow)

    @Query("DELETE FROM record_schedules WHERE id = :id")
    suspend fun deleteSchedule(id: Long)

    @Query("SELECT * FROM alarms ORDER BY time_min, id")
    fun alarms(): Flow<List<AlarmRow>>

    @Query("SELECT * FROM alarms ORDER BY time_min, id")
    suspend fun alarmsNow(): List<AlarmRow>

    @Query("SELECT * FROM alarms WHERE id = :id")
    suspend fun alarm(id: Long): AlarmRow?

    @Insert
    suspend fun addAlarm(a: AlarmRow): Long

    @Update
    suspend fun updateAlarm(a: AlarmRow)

    @Query("DELETE FROM alarms WHERE id = :id")
    suspend fun deleteAlarm(id: Long)
}
