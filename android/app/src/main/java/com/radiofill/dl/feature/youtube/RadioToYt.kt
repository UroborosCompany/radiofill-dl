package com.radiofill.dl.feature.youtube

import android.widget.Toast
import com.radiofill.dl.Graph
import com.radiofill.dl.R
import com.radiofill.dl.core.data.Station
import com.radiofill.dl.core.player.PlaybackState
import com.radiofill.dl.core.player.PlayerConnection
import com.radiofill.dl.feature.radio.Metadata
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.util.Calendar
import java.util.concurrent.ConcurrentHashMap

/**
 * Связка «Радио → YouTube» (ТЗ §8): песня из эфира → лучший трек YouTube Music; радио — на паузу,
 * трек играет, станция запоминается, чтобы вернуться на неё, когда трек доиграет.
 */
object RadioToYt {
    /** Найденное для песен вне «Услышано» (история, эфир): ключ песни → трек (null — не нашлось). */
    private val cache = ConcurrentHashMap<String, Optional>()
    private data class Optional(val track: Track?)

    /** Поиск «песен» на YouTube Music — подменяется в тестах. */
    @Volatile
    var search: suspend (String) -> List<Track> = { q ->
        Graph.yt.search(q, YtClient.Filter.SONGS).items.filterIsInstance<YtItem.TrackItem>().map { it.track }
    }

    /** Лучший трек для песни; результат запоминается (в «Услышано» — в базе, как на ПК). Ошибка сети — исключение. */
    suspend fun find(artist: String, title: String): Track? = withContext(Dispatchers.IO) {
        val key = Metadata.songKey(artist, title)
        val row = Graph.library.starredRow(key)
        if (row != null && row.matchState == "found") {
            Track.fromJson(row.match?.let { runCatching { JSONObject(it) }.getOrNull() })?.let { return@withContext it }
        }
        cache[key]?.let { return@withContext it.track }
        val t = SongMatch.find(artist, title, search)
        cache[key] = Optional(t)
        if (row != null) Graph.library.setMatch(key, t)
        t
    }

    /** Откуда пришли: станция, которая играет сейчас (или та, на которую уже предлагали вернуться). */
    fun backStation(): Station? = PlaybackState.now.value.let { if (it.track == null) it.station else it.returnStation }

    /**
     * «Включить на YouTube». Не нашлось точного совпадения — [onNotFound] с поисковой строкой (открыть поиск).
     */
    fun play(player: PlayerConnection, artist: String, title: String, onNotFound: (String) -> Unit) {
        val ctx = Graph.app
        if (title.isBlank()) return
        val back = backStation()
        Toast.makeText(ctx, ctx.getString(R.string.yt_searching_song, title), Toast.LENGTH_SHORT).show()
        Graph.scope.launch {
            val res = runCatching { find(artist, title) }
            withContext(Dispatchers.Main) {
                val t = res.getOrNull()
                when {
                    res.isFailure -> Toast.makeText(ctx, R.string.err_yt_offline, Toast.LENGTH_SHORT).show()
                    t == null -> {
                        Toast.makeText(ctx, R.string.yt_no_exact_match, Toast.LENGTH_SHORT).show()
                        onNotFound(listOf(artist, title).filter { it.isNotBlank() }.joinToString(" "))
                    }
                    else -> player.playTracks(listOf(t), returnTo = back)
                }
            }
        }
    }

    /** Песня, которая сейчас в эфире. */
    fun playCurrent(player: PlayerConnection, onNotFound: (String) -> Unit) {
        val now = PlaybackState.now.value
        if (now.track != null || !now.hasSong) {
            Toast.makeText(Graph.app, R.string.no_song_now, Toast.LENGTH_SHORT).show()
            return
        }
        play(player, now.artist, now.title, onNotFound)
    }

    /**
     * «Услышано на радио» → плейлист из всех найденных песен. [progress] — сколько найдено из скольких.
     * Возвращает id плейлиста (null — ничего не нашлось) и число не найденных.
     */
    suspend fun createPlaylistFromHeard(progress: (Int, Int) -> Unit = { _, _ -> }): Pair<Long?, Int> = withContext(Dispatchers.IO) {
        val rows = Graph.library.starred.value
        val tracks = ArrayList<Track>()
        var missing = 0
        var failed = 0
        rows.forEachIndexed { i, r ->
            progress(i, rows.size)
            val t = runCatching { find(r.artist, r.title) }.onFailure { failed++ }.getOrNull()
            if (t != null) tracks += t else missing++
            if (failed >= 3 && tracks.isEmpty()) throw java.io.IOException("offline")
        }
        progress(rows.size, rows.size)
        if (tracks.isEmpty()) return@withContext null to missing
        val name = uniqueName(heardPlaylistName())
        Graph.ytLibrary.createPlaylist(name, tracks.distinctBy { it.videoId }, source = "heard") to missing
    }

    /** «Услышано на радио — 30 ноября» (как на ПК). */
    fun heardPlaylistName(cal: Calendar = Calendar.getInstance()): String {
        // «d MMMM» даёт месяц в родительном падеже: «30 ноября»
        val day = java.text.SimpleDateFormat("d MMMM", java.util.Locale.getDefault()).format(cal.time)
        return Graph.app.getString(R.string.heard_playlist_name, day)
    }

    private fun uniqueName(base: String): String {
        val names = Graph.ytLibrary.playlists.value.map { it.name }.toSet()
        var name = base
        var n = 2
        while (name in names) { name = "$base ($n)"; n++ }
        return name
    }
}
