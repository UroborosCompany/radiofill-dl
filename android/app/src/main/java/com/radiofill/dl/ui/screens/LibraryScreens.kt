package com.radiofill.dl.ui.screens

import android.content.Intent
import android.text.format.DateUtils
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.clickable
import androidx.compose.ui.platform.testTag
import com.radiofill.dl.ui.PillButton
import kotlinx.coroutines.launch
import androidx.compose.runtime.rememberCoroutineScope
import android.widget.Toast
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.radiofill.dl.Graph
import com.radiofill.dl.R
import com.radiofill.dl.core.data.HistorySongRow
import com.radiofill.dl.core.data.Station
import com.radiofill.dl.core.data.StarredSongRow
import com.radiofill.dl.core.player.PlaybackState
import com.radiofill.dl.ui.AppActions
import com.radiofill.dl.ui.Chip
import com.radiofill.dl.ui.EmptyState
import com.radiofill.dl.ui.Ic
import com.radiofill.dl.ui.IconBtn
import com.radiofill.dl.ui.MenuRow
import com.radiofill.dl.ui.yt.ytHistoryItems
import com.radiofill.dl.ui.Page
import com.radiofill.dl.ui.ScreenHeader
import com.radiofill.dl.ui.SectionTitle
import com.radiofill.dl.ui.StationCover
import com.radiofill.dl.ui.StationRow
import com.radiofill.dl.ui.theme.LocalPalette
import java.text.DateFormat
import java.util.Date

@Composable
fun LibraryScreen(a: AppActions) {
    val p = LocalPalette.current
    val favs by Graph.library.favorites.collectAsStateWithLifecycle()
    val groups by Graph.library.groups.collectAsStateWithLifecycle()
    val starred by Graph.library.starred.collectAsStateWithLifecycle()
    val now by PlaybackState.now.collectAsStateWithLifecycle()
    LazyColumn(contentPadding = PaddingValues(bottom = 16.dp)) {
        item {
            ScreenHeader(stringResource(R.string.tab_library)) {
                IconBtn(R.drawable.ic_gear, { a.open(Page.Settings) })
            }
        }
        item {
            MenuRow(
                R.drawable.ic_starf, stringResource(R.string.my_stations),
                pluralStringResource(R.plurals.n_stations, favs.size, favs.size) +
                    if (groups.isNotEmpty()) " · " + pluralStringResource(R.plurals.n_groups, groups.size, groups.size) else "",
                onClick = { a.open(Page.MyStations) }, iconBg = Color(0xFF6E737C),
            )
        }
        item {
            MenuRow(
                R.drawable.ic_star, stringResource(R.string.heard_on_radio),
                pluralStringResource(R.plurals.n_songs, starred.size, starred.size),
                onClick = { a.open(Page.Heard) }, iconBg = Color(0xFF8C7A5A),
            )
        }
        item { com.radiofill.dl.ui.yt.YtLibraryRows(a) }
        item {
            MenuRow(
                R.drawable.ic_clock, stringResource(R.string.history), stringResource(R.string.history_sub),
                onClick = { a.open(Page.History) }, iconBg = Color(0xFF5A7F8C),
            )
        }
        item {
            val recs by Graph.recorder.recordings.collectAsStateWithLifecycle()
            val active by Graph.recorder.active.collectAsStateWithLifecycle()
            MenuRow(
                R.drawable.ic_recdisk, stringResource(R.string.recordings),
                if (active.isNotEmpty()) stringResource(R.string.rec_now_n, active.size) else pluralStringResource(R.plurals.n_recordings, recs.size, recs.size),
                onClick = { a.open(Page.Recordings) }, iconBg = Color(0xFF9C4A4A),
            )
        }
        item {
            val alarms by Graph.alarms.list.collectAsStateWithLifecycle()
            MenuRow(
                R.drawable.ic_alarm, stringResource(R.string.alarms),
                Graph.alarms.nextText(alarms) ?: stringResource(R.string.alarms_sub),
                onClick = { a.open(Page.Alarms) }, iconBg = Color(0xFF7A5A8C),
            )
        }
        if (now.active) item { Spacer(Modifier.height(4.dp)) }
    }
}

// ------------------------------------------------------------------ Мои станции

@Composable
fun MyStationsScreen(a: AppActions) {
    val favs by Graph.library.favorites.collectAsStateWithLifecycle()
    val groups by Graph.library.groups.collectAsStateWithLifecycle()
    val now by PlaybackState.now.collectAsStateWithLifecycle()
    var group by remember { mutableStateOf<Long?>(-1L) }   // -1 — все
    var menuFor by remember { mutableStateOf<Station?>(null) }
    var newGroup by remember { mutableStateOf(false) }
    var editGroup by remember { mutableStateOf<com.radiofill.dl.core.data.StationGroup?>(null) }
    var groupMenu by remember { mutableStateOf(false) }

    val shown = favs.filter { group == -1L || it.groupId == group }
    Column {
        ScreenHeader(stringResource(R.string.my_stations), onBack = a.back) {
            IconBtn(R.drawable.ic_plus, { newGroup = true })
            Column {
                IconBtn(R.drawable.ic_more, { groupMenu = true }, enabled = group != null && group!! > 0)
                DropdownMenu(groupMenu, { groupMenu = false }) {
                    DropdownMenuItem({ Text(stringResource(R.string.rename_group)) }, onClick = {
                        groupMenu = false; editGroup = groups.firstOrNull { it.id == group }
                    })
                    DropdownMenuItem({ Text(stringResource(R.string.delete_group)) }, onClick = {
                        groupMenu = false; group?.let { Graph.library.deleteGroup(it) }; group = -1L
                    })
                }
            }
        }
        LazyRow(contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            item { Chip(stringResource(R.string.all), group == -1L, { group = -1L }) }
            items(groups, key = { it.id }) { g -> Chip(g.name, group == g.id, { group = g.id }) }
            if (groups.isNotEmpty()) item { Chip(stringResource(R.string.no_group), group == null, { group = null }) }
        }
        Spacer(Modifier.height(6.dp))
        if (favs.isEmpty()) {
            EmptyState(R.drawable.ic_star, stringResource(R.string.my_stations_empty), stringResource(R.string.my_stations_empty_hint))
        } else {
            LazyColumn(contentPadding = PaddingValues(bottom = 16.dp)) {
                items(shown, key = { it.uuid }) { row ->
                    val st = row.station ?: return@items
                    val gName = groups.firstOrNull { it.id == row.groupId }?.name
                    StationRow(
                        st, listOfNotNull(gName, stationSub(st).ifBlank { null }).joinToString(" · "), true, now.station?.uuid == st.uuid,
                        onClick = { a.play(st) }, onFav = { Graph.library.removeFavorite(st.uuid) }, onLong = { menuFor = st },
                    )
                }
            }
        }
    }
    menuFor?.let { StationMenuSheet(it, a, onDismiss = { menuFor = null }, inMyStations = true) }
    if (newGroup) TextInputDialog(stringResource(R.string.new_group), "", { newGroup = false }) { Graph.library.addGroup(it) }
    editGroup?.let { g -> TextInputDialog(stringResource(R.string.rename_group), g.name, { editGroup = null }) { Graph.library.renameGroup(g.id, it) } }
}

// ------------------------------------------------------------------ Услышано на радио

@Composable
fun HeardScreen(a: AppActions) {
    val starred by Graph.library.starred.collectAsStateWithLifecycle()
    val ctx = LocalContext.current
    val p = LocalPalette.current
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf<String?>(null) }
    val found = starred.count { it.matchState == "found" }
    Column {
        ScreenHeader(stringResource(R.string.heard_on_radio), onBack = a.back) {
            if (starred.isNotEmpty()) IconBtn(R.drawable.ic_share, {
                val text = starred.joinToString("\n") { listOf(it.artist, it.title).filter { s -> s.isNotBlank() }.joinToString(" — ") }
                ctx.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text), null))
            })
        }
        if (starred.isEmpty()) {
            EmptyState(R.drawable.ic_star, stringResource(R.string.heard_empty), stringResource(R.string.heard_empty_text))
        } else {
            LazyColumn(contentPadding = PaddingValues(bottom = 16.dp)) {
                item {
                    Row(Modifier.padding(horizontal = 16.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                        PillButton(
                            busy ?: stringResource(R.string.create_playlist),
                            onClick = {
                                if (busy != null) return@PillButton
                                busy = ctx.getString(R.string.heard_matching, 0, starred.size)
                                scope.launch {
                                    val res = runCatching {
                                        com.radiofill.dl.feature.youtube.RadioToYt.createPlaylistFromHeard { i, n -> busy = ctx.getString(R.string.heard_matching, i, n) }
                                    }
                                    busy = null
                                    val (id, missing) = res.getOrNull() ?: run {
                                        Toast.makeText(ctx, R.string.err_yt_offline, Toast.LENGTH_SHORT).show(); return@launch
                                    }
                                    if (id == null) {
                                        Toast.makeText(ctx, R.string.heard_none_found, Toast.LENGTH_SHORT).show()
                                    } else {
                                        Toast.makeText(
                                            ctx, if (missing > 0) ctx.getString(R.string.heard_playlist_done, missing) else ctx.getString(R.string.heard_playlist_done_all),
                                            Toast.LENGTH_SHORT,
                                        ).show()
                                        a.open(Page.LocalPlaylist(id))
                                    }
                                }
                            },
                            icon = R.drawable.ic_list,
                            modifier = Modifier.testTag("heard-playlist"),
                        )
                    }
                }
                item {
                    Text(
                        stringResource(R.string.heard_hint) + if (found > 0) " · " + stringResource(R.string.heard_found_count, found) else "",
                        color = p.text2, style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
                    )
                }
                items(starred, key = { it.key }) { s -> HeardRow(s, a) }
            }
        }
    }
}

// ------------------------------------------------------------------ История

@Composable
fun HistoryScreen(a: AppActions) {
    val p = LocalPalette.current
    val stations by Graph.library.historyStations.collectAsStateWithLifecycle(emptyList())
    val songs by Graph.library.historySongs.collectAsStateWithLifecycle(emptyList())
    val starredKeys by Graph.library.starredKeys.collectAsStateWithLifecycle()
    val ytHistory by Graph.ytLibrary.history.collectAsStateWithLifecycle(emptyList())
    val liked by Graph.ytLibrary.likedIds.collectAsStateWithLifecycle()
    val now by PlaybackState.now.collectAsStateWithLifecycle()
    var tab by remember { mutableIntStateOf(0) }
    var confirm by remember { mutableStateOf(false) }
    val today = stringResource(R.string.today)
    val yesterday = stringResource(R.string.yesterday)
    Column {
        ScreenHeader(stringResource(R.string.history), onBack = a.back) {
            if (stations.isNotEmpty() || songs.isNotEmpty() || ytHistory.isNotEmpty()) IconBtn(R.drawable.ic_x, { confirm = true })
        }
        Row(Modifier.padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Chip(stringResource(R.string.stations), tab == 0, { tab = 0 })
            Chip(stringResource(R.string.songs), tab == 1, { tab = 1 })
            Chip("YouTube", tab == 2, { tab = 2 })
        }
        Spacer(Modifier.height(6.dp))
        LazyColumn(contentPadding = PaddingValues(bottom = 16.dp)) {
            if (tab == 0) {
                if (stations.isEmpty()) item { EmptyState(R.drawable.ic_clock, stringResource(R.string.history_empty)) }
                var lastDay = ""
                stations.forEach { row ->
                    val st = row.station ?: return@forEach
                    val day = dayLabel(row.startedAt, today, yesterday)
                    if (day != lastDay) { lastDay = day; item(key = "d$day${row.id}") { DayHeader(day) } }
                    item(key = "h${row.id}") {
                        StationRow(
                            st, formatClock(row.startedAt) + (if (row.duration >= 60) " · " + DateUtils.formatElapsedTime(row.duration.toLong()) else ""),
                            Graph.library.isFavorite(st.uuid), false,
                            onClick = { a.play(st) }, onFav = { Graph.library.toggleFavorite(st) }, onLong = { a.stationMenu(st) },
                        )
                    }
                }
            } else if (tab == 2) {
                ytHistoryItems(ytHistory, now.track?.videoId, liked, a, { dayLabel(it, today, yesterday) }) { DayHeader(it) }
            } else {
                if (songs.isEmpty()) item { EmptyState(R.drawable.ic_note, stringResource(R.string.history_empty)) }
                var lastDay = ""
                songs.forEach { s ->
                    val day = dayLabel(s.playedAt, today, yesterday)
                    if (day != lastDay) { lastDay = day; item(key = "sd$day${s.id}") { DayHeader(day) } }
                    item(key = "s${s.id}") { SongRow(s, s.let { com.radiofill.dl.feature.radio.Metadata.songKey(it.artist, it.title) } in starredKeys, onClick = { a.songMenu(s.ref()) }) }
                }
            }
        }
    }
    if (confirm) {
        AlertDialog(
            onDismissRequest = { confirm = false },
            containerColor = p.sheet,
            title = { Text(stringResource(R.string.clear_history_q), color = p.text) },
            confirmButton = { TextButton({ Graph.library.clearHistory(); Graph.ytLibrary.clearHistory(); confirm = false }) { Text(stringResource(R.string.clear), color = p.red) } },
            dismissButton = { TextButton({ confirm = false }) { Text(stringResource(R.string.cancel), color = p.text2) } },
        )
    }
}

@Composable
private fun DayHeader(day: String) {
    Text(day, color = LocalPalette.current.text2, style = MaterialTheme.typography.labelMedium, modifier = Modifier.padding(start = 16.dp, top = 12.dp, bottom = 4.dp))
}

/** Песня из истории (и «Недавние песни» станции): ☆ — отметить в «Услышано на радио». */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun SongRow(s: HistorySongRow, starred: Boolean, showStation: Boolean = true, onClick: (() -> Unit)? = null) {
    val p = LocalPalette.current
    Row(
        Modifier.fillMaxWidth().then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier)
            .padding(start = 16.dp, end = 4.dp, top = 4.dp, bottom = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Ic(R.drawable.ic_note, tint = p.text2, size = 18.dp)
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            Text(s.title, color = p.text, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(
                listOfNotNull(s.artist.ifBlank { null }, if (showStation) s.stationName else null, formatClock(s.playedAt)).joinToString(" · "),
                color = p.text2, style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
        }
        IconBtn(if (starred) R.drawable.ic_starf else R.drawable.ic_star, {
            val key = com.radiofill.dl.feature.radio.Metadata.songKey(s.artist, s.title)
            if (starred) Graph.library.unstar(key)
            else Graph.library.star(s.artist, s.title, s.raw, PlaybackState.station(s.stationUuid) ?: Graph.library.favorites.value.firstOrNull { it.uuid == s.stationUuid }?.station ?: Station(s.stationUuid, s.stationName, ""))
        }, tint = if (starred) p.text else p.text2)
    }
}

/** Песня из истории → ссылка для меню (станция — из запущенных или «Моих станций»). */
fun HistorySongRow.ref(): com.radiofill.dl.ui.SongRef {
    val st = PlaybackState.station(stationUuid) ?: Graph.library.favorites.value.firstOrNull { it.uuid == stationUuid }?.station
    return com.radiofill.dl.ui.SongRef(artist, title, raw, st, stationName)
}

fun formatClock(sec: Double): String = DateFormat.getTimeInstance(DateFormat.SHORT).format(Date((sec * 1000).toLong()))

fun formatTime(sec: Double): String = DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date((sec * 1000).toLong()))

fun dayLabel(sec: Double, today: String, yesterday: String): String {
    val ms = (sec * 1000).toLong()
    val zone = java.time.ZoneId.systemDefault()
    val day = java.time.Instant.ofEpochMilli(ms).atZone(zone).toLocalDate()
    val now = java.time.LocalDate.now(zone)
    return when (day) {
        now -> today
        now.minusDays(1) -> yesterday
        else -> DateFormat.getDateInstance(DateFormat.LONG).format(Date(ms))
    }
}

