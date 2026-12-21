package com.radiofill.dl.core.data

import android.content.Context
import androidx.room.AutoMigration
import androidx.room.ColumnInfo
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.Index
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.Transaction
import androidx.room.Upsert
import kotlinx.coroutines.flow.Flow

/*
 * Таблицы и столбцы совпадают с ПК-версией (app/core/db.py), время — секунды Unix (REAL), станции — JSON.
 * Остальные таблицы ПК (плейлисты, тексты, записи, будильники…) добавляются на своих этапах миграциями.
 */

@Entity(tableName = "settings")
data class SettingRow(@PrimaryKey val key: String, val value: String)

@Entity(tableName = "station_groups")
data class StationGroup(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val name: String,
    val position: Int = 0,
)

@Entity(tableName = "favorites")
data class FavoriteRow(
    @PrimaryKey val uuid: String,
    val data: String,
    @ColumnInfo(name = "group_id") val groupId: Long? = null,
    val note: String = "",
    val position: Int = 0,
    @ColumnInfo(name = "added_at") val addedAt: Double = 0.0,
    @ColumnInfo(name = "last_played") val lastPlayed: Double? = null,
    @ColumnInfo(name = "volume_offset") val volumeOffset: Double = 0.0,
    @ColumnInfo(name = "eq_preset") val eqPreset: String? = null,
) {
    val station: Station? get() = Station.fromJsonString(data)
}

@Entity(tableName = "history_stations", indices = [Index(value = ["started_at"], name = "ix_stations_time")])
data class HistoryStationRow(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val uuid: String,
    val data: String,
    @ColumnInfo(name = "started_at") val startedAt: Double,
    val duration: Double = 0.0,
) {
    val station: Station? get() = Station.fromJsonString(data)
}

@Entity(
    tableName = "history_songs",
    indices = [
        Index(value = ["played_at"], name = "ix_songs_time"),
        Index(value = ["station_uuid", "played_at"], name = "ix_songs_station"),
    ],
)
data class HistorySongRow(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val artist: String,
    val title: String,
    val raw: String,
    @ColumnInfo(name = "station_uuid") val stationUuid: String,
    @ColumnInfo(name = "station_name") val stationName: String,
    @ColumnInfo(name = "played_at") val playedAt: Double,
)

@Entity(
    tableName = "starred_songs",
    indices = [Index(value = ["key"], unique = true), Index(value = ["starred_at"], name = "ix_starred_time")],
)
data class StarredSongRow(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val key: String,
    val artist: String,
    val title: String,
    val raw: String,
    @ColumnInfo(name = "station_uuid") val stationUuid: String,
    @ColumnInfo(name = "station_name") val stationName: String,
    val station: String,
    @ColumnInfo(name = "starred_at") val starredAt: Double,
    val match: String? = null,
    @ColumnInfo(name = "match_state") val matchState: String = "",
) {
    val stationObj: Station? get() = Station.fromJsonString(station)
}

@Entity(tableName = "station_prefs")
data class StationPrefRow(
    @PrimaryKey val uuid: String,
    @ColumnInfo(name = "volume_offset") val volumeOffset: Double = 0.0,
    @ColumnInfo(name = "eq_preset") val eqPreset: String? = null,
)

/** Свои пресеты эквалайзера (как на ПК: gains — JSON-массив из 10 чисел). */
@Entity(tableName = "eq_presets", indices = [Index(value = ["name"], unique = true)])
data class EqPresetRow(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val name: String,
    val gains: String,
    @ColumnInfo(defaultValue = "0") val preamp: Double = 0.0,
    @ColumnInfo(name = "created_at") val createdAt: Double? = null,
)

@Dao
interface SettingsDao {
    @Query("SELECT * FROM settings")
    suspend fun all(): List<SettingRow>

    @Upsert
    suspend fun put(row: SettingRow)
}

@Dao
interface StationsDao {
    // --- Мои станции ---
    @Query("SELECT * FROM favorites ORDER BY position ASC, added_at DESC")
    fun favorites(): Flow<List<FavoriteRow>>

    @Query("SELECT * FROM favorites WHERE uuid = :uuid")
    suspend fun favorite(uuid: String): FavoriteRow?

    @Query("SELECT MIN(position) FROM favorites")
    suspend fun minPosition(): Int?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun putFavorite(row: FavoriteRow)

    @Query("UPDATE favorites SET data = :data WHERE uuid = :uuid")
    suspend fun updateFavoriteData(uuid: String, data: String)

    @Query("DELETE FROM favorites WHERE uuid = :uuid")
    suspend fun removeFavorite(uuid: String)

    @Query("UPDATE favorites SET group_id = :groupId WHERE uuid = :uuid")
    suspend fun setFavoriteGroup(uuid: String, groupId: Long?)

    @Query("UPDATE favorites SET position = :position WHERE uuid = :uuid")
    suspend fun setFavoritePosition(uuid: String, position: Int)

    @Query("UPDATE favorites SET last_played = :at WHERE uuid = :uuid")
    suspend fun touchFavorite(uuid: String, at: Double)

    // --- группы ---
    @Query("SELECT * FROM station_groups ORDER BY position ASC, id ASC")
    fun groups(): Flow<List<StationGroup>>

    @Insert
    suspend fun addGroup(g: StationGroup): Long

    @Query("UPDATE station_groups SET name = :name WHERE id = :id")
    suspend fun renameGroup(id: Long, name: String)

    @Query("DELETE FROM station_groups WHERE id = :id")
    suspend fun deleteGroupRow(id: Long)

    @Query("UPDATE favorites SET group_id = NULL WHERE group_id = :id")
    suspend fun ungroup(id: Long)

    // --- история станций ---
    @Insert
    suspend fun addHistoryStation(row: HistoryStationRow): Long

    @Query("UPDATE history_stations SET duration = :duration WHERE id = :id")
    suspend fun setHistoryDuration(id: Long, duration: Double)

    @Query("SELECT * FROM history_stations ORDER BY started_at DESC LIMIT :limit")
    fun historyStations(limit: Int = 500): Flow<List<HistoryStationRow>>

    @Query("DELETE FROM history_stations")
    suspend fun clearHistoryStations()

    @Query("DELETE FROM history_stations WHERE started_at < :before")
    suspend fun trimHistoryStations(before: Double)

    // --- предпочтения станций ---
    @Query("SELECT * FROM station_prefs WHERE uuid = :uuid")
    suspend fun pref(uuid: String): StationPrefRow?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun putPref(row: StationPrefRow)

    @Query("DELETE FROM station_prefs WHERE uuid = :uuid")
    suspend fun deletePref(uuid: String)

    @Query("SELECT COUNT(*) FROM station_prefs WHERE eq_preset IS NOT NULL AND eq_preset != ''")
    fun autoPresetCount(): Flow<Int>
}

/** Свои пресеты эквалайзера. На Android 9 SQLite без UPSERT — поэтому «обновить или вставить» вручную. */
@Dao
abstract class EqDao {
    @Query("SELECT * FROM eq_presets ORDER BY created_at, id")
    abstract fun all(): Flow<List<EqPresetRow>>

    @Query("SELECT * FROM eq_presets ORDER BY created_at, id")
    abstract suspend fun list(): List<EqPresetRow>

    @Insert
    abstract suspend fun insert(row: EqPresetRow): Long

    @Query("UPDATE eq_presets SET gains = :gains, preamp = :preamp WHERE name = :name")
    abstract suspend fun update(name: String, gains: String, preamp: Double): Int

    @Transaction
    open suspend fun save(name: String, gains: String, preamp: Double) {
        if (update(name, gains, preamp) == 0) insert(EqPresetRow(name = name, gains = gains, preamp = preamp, createdAt = nowSec()))
    }

    @Query("UPDATE eq_presets SET name = :new WHERE name = :old")
    abstract suspend fun renameRow(old: String, new: String)

    @Query("UPDATE station_prefs SET eq_preset = :new WHERE eq_preset = :old")
    abstract suspend fun relinkStations(old: String, new: String)

    @Query("DELETE FROM eq_presets WHERE name = :name")
    abstract suspend fun deleteRow(name: String)

    @Query("UPDATE station_prefs SET eq_preset = NULL WHERE eq_preset = :id")
    abstract suspend fun unlinkStations(id: String)

    @Query("DELETE FROM station_prefs WHERE (eq_preset IS NULL OR eq_preset = '') AND COALESCE(volume_offset, 0) = 0")
    abstract suspend fun dropEmptyPrefs()

    @Transaction
    open suspend fun rename(old: String, new: String) {
        renameRow(old, new)
        relinkStations("user:$old", "user:$new")
    }

    @Transaction
    open suspend fun delete(name: String) {
        deleteRow(name)
        unlinkStations("user:$name")
        dropEmptyPrefs()
    }
}

@Dao
interface SongsDao {
    @Query("SELECT * FROM history_songs WHERE station_uuid = :uuid ORDER BY played_at DESC LIMIT 1")
    suspend fun lastForStation(uuid: String): HistorySongRow?

    @Insert
    suspend fun addSong(row: HistorySongRow): Long

    @Query("SELECT * FROM history_songs ORDER BY played_at DESC LIMIT :limit")
    fun recent(limit: Int = 1000): Flow<List<HistorySongRow>>

    @Query("SELECT * FROM history_songs WHERE station_uuid = :uuid ORDER BY played_at DESC LIMIT :limit")
    fun forStation(uuid: String, limit: Int = 50): Flow<List<HistorySongRow>>

    @Query("DELETE FROM history_songs")
    suspend fun clear()

    @Query("DELETE FROM history_songs WHERE played_at < :before")
    suspend fun trim(before: Double)

    // --- «Услышано на радио» ---
    @Query("SELECT * FROM starred_songs ORDER BY starred_at DESC")
    fun starred(): Flow<List<StarredSongRow>>

    @Query("SELECT key FROM starred_songs")
    fun starredKeys(): Flow<List<String>>

    @Query("SELECT * FROM starred_songs WHERE key = :key")
    suspend fun starredByKey(key: String): StarredSongRow?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun putStarred(row: StarredSongRow)

    @Query("DELETE FROM starred_songs WHERE key = :key")
    suspend fun unstar(key: String)

    /** Найденный трек YouTube Music для песни из «Услышано» (match — JSON трека, match_state: found | none). */
    @Query("UPDATE starred_songs SET `match` = :match, match_state = :state WHERE key = :key")
    suspend fun setMatch(key: String, match: String?, state: String)
}

@Database(
    entities = [
        SettingRow::class, StationGroup::class, FavoriteRow::class, HistoryStationRow::class,
        HistorySongRow::class, StarredSongRow::class, StationPrefRow::class, EqPresetRow::class,
        LikedTrackRow::class, PlaylistRow::class, PlaylistTrackRow::class, HistoryTrackRow::class, TrackPositionRow::class,
        LyricsCacheRow::class, RecordingRow::class, RecordScheduleRow::class, AlarmRow::class,
    ],
    version = 5,
    exportSchema = true,
    autoMigrations = [
        AutoMigration(from = 1, to = 2),   // v2: таблица eq_presets (этап A2)
        AutoMigration(from = 2, to = 3),   // v3: YouTube — плейлисты, ♡, история треков, позиции (этап A3)
        AutoMigration(from = 3, to = 4),   // v4: кэш текстов песен (этап A4)
        AutoMigration(from = 4, to = 5),   // v5: записи, расписание записи, будильники (этап A5)
    ],
)
abstract class AppDatabase : RoomDatabase() {
    abstract fun settings(): SettingsDao
    abstract fun stations(): StationsDao
    abstract fun songs(): SongsDao
    abstract fun eq(): EqDao
    abstract fun yt(): YtDao
    abstract fun lyrics(): LyricsDao
    abstract fun rec(): RecDao

    companion object {
        fun create(context: Context): AppDatabase =
            Room.databaseBuilder(context, AppDatabase::class.java, "radiofill.db").build()
    }
}

fun nowSec(): Double = System.currentTimeMillis() / 1000.0
