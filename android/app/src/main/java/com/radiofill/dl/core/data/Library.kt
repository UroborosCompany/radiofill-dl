package com.radiofill.dl.core.data

import com.radiofill.dl.core.player.PlaybackState
import com.radiofill.dl.feature.radio.Metadata
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/** Мои станции (с группами), история и «Услышано на радио». Логика как в app/core/db.py ПК-версии. */
class Library(private val db: AppDatabase, private val scope: CoroutineScope) {
    private val st = db.stations()
    private val songs = db.songs()

    // ---------- Мои станции ----------
    val favorites: StateFlow<List<FavoriteRow>> = st.favorites().stateIn(scope, SharingStarted.Eagerly, emptyList())
    val favoriteUuids: StateFlow<Set<String>> =
        favorites.map { list -> list.map { it.uuid }.toSet() }.stateIn(scope, SharingStarted.Eagerly, emptySet())
    val groups: StateFlow<List<StationGroup>> = st.groups().stateIn(scope, SharingStarted.Eagerly, emptyList())

    fun isFavorite(uuid: String) = uuid in favoriteUuids.value

    fun addFavorite(station: Station, groupId: Long? = null) = scope.launch {
        val existing = st.favorite(station.uuid)
        if (existing != null) {
            st.updateFavoriteData(station.uuid, station.toJson().toString())
            return@launch
        }
        val top = st.minPosition() ?: 0
        st.putFavorite(
            FavoriteRow(uuid = station.uuid, data = station.toJson().toString(), groupId = groupId, position = top - 1, addedAt = nowSec()),
        )
    }

    fun removeFavorite(uuid: String) = scope.launch { st.removeFavorite(uuid) }

    fun toggleFavorite(station: Station) {
        if (isFavorite(station.uuid)) removeFavorite(station.uuid) else addFavorite(station)
    }

    fun setGroup(uuid: String, groupId: Long?) = scope.launch { st.setFavoriteGroup(uuid, groupId) }

    /** Переставить станцию внутри своего списка (вверх −1 / вниз +1). */
    fun move(uuid: String, delta: Int) = scope.launch {
        val list = favorites.value
        val row = list.firstOrNull { it.uuid == uuid } ?: return@launch
        val same = list.filter { it.groupId == row.groupId }
        val i = same.indexOf(row)
        val j = i + delta
        if (j !in same.indices) return@launch
        val reordered = same.toMutableList().apply { add(j, removeAt(i)) }
        reordered.forEachIndexed { pos, r -> st.setFavoritePosition(r.uuid, pos) }
    }

    fun addGroup(name: String) = scope.launch {
        st.addGroup(StationGroup(name = name.trim(), position = groups.value.size))
    }

    fun renameGroup(id: Long, name: String) = scope.launch { st.renameGroup(id, name.trim()) }

    fun deleteGroup(id: Long) = scope.launch { st.ungroup(id); st.deleteGroupRow(id) }

    // ---------- история ----------
    val historyStations: Flow<List<HistoryStationRow>> = st.historyStations()
    val historySongs: Flow<List<HistorySongRow>> = songs.recent()
    fun songsForStation(uuid: String): Flow<List<HistorySongRow>> = songs.forStation(uuid)

    suspend fun openStationHistory(station: Station): Long {
        val now = nowSec()
        if (isFavorite(station.uuid)) st.touchFavorite(station.uuid, now)
        // история хранится 90 дней
        st.trimHistoryStations(now - 90 * 86400)
        return st.addHistoryStation(HistoryStationRow(uuid = station.uuid, data = station.toJson().toString(), startedAt = now))
    }

    fun closeStationHistory(id: Long, duration: Double) = scope.launch { st.setHistoryDuration(id, duration) }

    /** Записать песню. Повтор той же строки на той же станции в течение 10 минут игнорируется (как на ПК). */
    fun addSong(artist: String, title: String, raw: String, station: Station) = scope.launch {
        val now = nowSec()
        val last = songs.lastForStation(station.uuid)
        if (last != null && last.raw == raw && now - last.playedAt < 600) return@launch
        songs.addSong(HistorySongRow(artist = artist, title = title, raw = raw, stationUuid = station.uuid, stationName = station.name, playedAt = now))
        songs.trim(now - 90 * 86400)
    }

    fun clearHistory() = scope.launch { st.clearHistoryStations(); songs.clear() }

    // ---------- «Услышано на радио» ----------
    val starred: StateFlow<List<StarredSongRow>> = songs.starred().stateIn(scope, SharingStarted.Eagerly, emptyList())
    val starredKeys: StateFlow<Set<String>> =
        songs.starredKeys().map { it.toSet() }.stateIn(scope, SharingStarted.Eagerly, emptySet())

    fun star(artist: String, title: String, raw: String, station: Station?) = scope.launch {
        val key = Metadata.songKey(artist, title)
        val old = songs.starredByKey(key)
        songs.putStarred(
            StarredSongRow(
                id = old?.id ?: 0, key = key, artist = artist, title = title, raw = raw,
                stationUuid = station?.uuid.orEmpty(), stationName = station?.name.orEmpty(),
                station = station?.toJson()?.toString() ?: "{}", starredAt = nowSec(),
                match = old?.match, matchState = old?.matchState.orEmpty(),
            ),
        )
    }

    fun unstar(key: String) = scope.launch { songs.unstar(key) }

    suspend fun starredRow(key: String): StarredSongRow? = songs.starredByKey(key)

    suspend fun setMatch(key: String, track: com.radiofill.dl.feature.youtube.Track?) =
        songs.setMatch(key, track?.toJson()?.toString(), if (track != null) "found" else "none")

    /** ☆ для песни, которая сейчас в эфире (кнопка плеера, уведомления, виджета). Возвращает новое состояние. */
    fun toggleStarCurrent(): Boolean? {
        val now = PlaybackState.now.value
        if (!now.hasSong) return null
        return if (now.songKey in starredKeys.value) {
            unstar(now.songKey); false
        } else {
            star(now.artist, now.title, now.raw, now.station); true
        }
    }
}
