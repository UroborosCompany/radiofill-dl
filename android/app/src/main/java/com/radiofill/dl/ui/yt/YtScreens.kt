package com.radiofill.dl.ui.yt

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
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
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import kotlinx.coroutines.launch
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.radiofill.dl.Graph
import com.radiofill.dl.R
import com.radiofill.dl.core.data.PlaylistEntry
import com.radiofill.dl.core.player.PlaybackState
import com.radiofill.dl.feature.youtube.Shelf
import com.radiofill.dl.feature.youtube.YtItem
import com.radiofill.dl.feature.youtube.YtPage
import com.radiofill.dl.ui.AppActions
import com.radiofill.dl.ui.Chip
import com.radiofill.dl.ui.EmptyState
import com.radiofill.dl.ui.Ic
import com.radiofill.dl.ui.IconBtn
import com.radiofill.dl.ui.Loading
import com.radiofill.dl.ui.MenuRow
import com.radiofill.dl.ui.Page
import com.radiofill.dl.ui.PillButton
import com.radiofill.dl.ui.ScreenHeader
import com.radiofill.dl.ui.SectionTitle
import com.radiofill.dl.ui.theme.LocalPalette
import sh.calvin.reorderable.ReorderableItem
import sh.calvin.reorderable.rememberReorderableLazyListState

// ------------------------------------------------------------------ вкладка YouTube

@Composable
fun YouTubeScreen(a: AppActions) {
    val vm = a.yt
    val tab by vm.homeTab.collectAsStateWithLifecycle()
    val home by vm.home.collectAsStateWithLifecycle()
    val charts by vm.charts.collectAsStateWithLifecycle()
    val moods by vm.moods.collectAsStateWithLifecycle()
    LaunchedEffect(tab) { vm.ensureHomeTab(tab) }
    val state = when (tab) { HomeTab.HOME -> home; HomeTab.CHARTS -> charts; HomeTab.MOODS -> moods }

    LazyColumn(contentPadding = PaddingValues(bottom = 16.dp), modifier = Modifier.testTag("yt-home")) {
        item {
            ScreenHeader(stringResource(R.string.tab_youtube)) {
                IconBtn(R.drawable.ic_search, { a.openTab(com.radiofill.dl.ui.Tab.SEARCH) })
                IconBtn(R.drawable.ic_gear, { a.open(Page.Settings) })
            }
        }
        item {
            LazyRow(contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                item { Chip(stringResource(R.string.yt_home), tab == HomeTab.HOME, { vm.setHomeTab(HomeTab.HOME) }) }
                item { Chip(stringResource(R.string.yt_charts), tab == HomeTab.CHARTS, { vm.setHomeTab(HomeTab.CHARTS) }) }
                item { Chip(stringResource(R.string.yt_moods), tab == HomeTab.MOODS, { vm.setHomeTab(HomeTab.MOODS) }) }
            }
        }
        val shelves = state.data
        when {
            shelves == null && state.error != null -> item {
                Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.fillMaxWidth()) {
                    EmptyState(R.drawable.ic_wifi, stringResource(R.string.yt_error_title), stringResource(R.string.yt_error_text))
                    PillButton(stringResource(R.string.retry), { vm.ensureHomeTab(tab, force = true) }, icon = R.drawable.ic_rep)
                }
            }
            shelves == null -> item { Loading() }
            tab == HomeTab.MOODS -> shelves.forEach { shelf -> moodGrid(shelf, a) }
            else -> items(shelves, key = { "shelf:" + it.title + it.items.firstOrNull()?.key }) { shelf -> ShelfOrList(shelf, a) }
        }
    }
}

/** Полка: карусель карточек, а для треков-строк (чарты) — список. */
@Composable
fun ShelfOrList(shelf: Shelf, a: AppActions) {
    ShelfRow(shelf, onItem = { item, all -> a.openItem(item, all) }, onLong = { item ->
        (item as? YtItem.TrackItem)?.let { a.trackMenu(it.track, TrackCtx()) }
    })
    Spacer(Modifier.height(4.dp))
}

private fun androidx.compose.foundation.lazy.LazyListScope.moodGrid(shelf: Shelf, a: AppActions) {
    item(key = "mt:" + shelf.title) { SectionTitle(shelf.title) }
    val moods = shelf.items.filterIsInstance<YtItem.Mood>()
    items(moods.chunked(2), key = { "m:" + it.first().key }) { row ->
        Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            row.forEach { m -> MoodTile(m, { a.open(Page.YtMood(m.browseId, m.params, m.title)) }, Modifier.weight(1f)) }
            if (row.size == 1) Spacer(Modifier.weight(1f))
        }
    }
}

// ------------------------------------------------------------------ страница альбома / плейлиста / исполнителя / подборки

@Composable
fun YtPageScreen(page: Page, a: AppActions) {
    val p = LocalPalette.current
    val ctx = LocalContext.current
    val vm = a.yt
    val key = when (page) {
        is Page.YtAlbum -> "a:" + page.id
        is Page.YtArtist -> "r:" + page.id
        is Page.YtPlaylist -> "p:" + page.id
        is Page.YtMood -> "m:" + page.browseId + page.params
        else -> return
    }
    val load: (Boolean) -> Unit = { force ->
        when (page) {
            is Page.YtAlbum -> vm.loadPage(key, force) { album(page.id) }
            is Page.YtArtist -> vm.loadPage(key, force) { artist(page.id) }
            is Page.YtPlaylist -> vm.loadPage(key, force) { playlist(page.id) }
            is Page.YtMood -> vm.loadPage(key, force) { browseShelves(page.browseId, page.params) }
            else -> Unit
        }
    }
    LaunchedEffect(key) { load(false) }
    val state by vm.page(key).collectAsStateWithLifecycle()
    val now by PlaybackState.now.collectAsStateWithLifecycle()
    val liked by Graph.ytLibrary.likedIds.collectAsStateWithLifecycle()
    val initialTitle = when (page) { is Page.YtAlbum -> page.title; is Page.YtArtist -> page.title; is Page.YtPlaylist -> page.title; is Page.YtMood -> page.title; else -> "" }
    val data = state.data

    LazyColumn(contentPadding = PaddingValues(bottom = 16.dp), modifier = Modifier.testTag("yt-page")) {
        item { ScreenHeader(if (page is Page.YtMood) data?.title?.ifBlank { initialTitle } ?: initialTitle else "", onBack = a.back) }
        when {
            data == null && state.error != null -> item {
                Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.fillMaxWidth()) {
                    EmptyState(R.drawable.ic_wifi, stringResource(R.string.yt_error_title), stringResource(R.string.yt_error_text))
                    PillButton(stringResource(R.string.retry), { load(true) }, icon = R.drawable.ic_rep)
                }
            }
            data == null -> item { Loading() }
            data.kind == YtPage.Kind.MOOD -> items(data.sections, key = { "s:" + it.title + it.items.firstOrNull()?.key }) { ShelfOrList(it, a) }
            else -> {
                item {
                    val isArtist = data.kind == YtPage.Kind.ARTIST
                    CollectionHeader(
                        data.cover.ifBlank { data.thumb }, data.id, data.title.ifBlank { initialTitle },
                        if (isArtist) data.subtitle else data.subtitle,
                        if (isArtist) "" else data.label, round = isArtist,
                        onSubtitle = if (!isArtist && data.artistId.isNotBlank()) ({ a.open(Page.YtArtist(data.artistId, data.artist)) }) else null,
                    ) {
                        if (isArtist) {
                            if (data.radioPlaylistId.isNotBlank()) PillButton(stringResource(R.string.mix), { a.player.playRadio(data.radioVideoId, data.radioPlaylistId) }, icon = R.drawable.ic_infinity)
                            PillButton(stringResource(R.string.shuffle), {
                                if (data.playlistId.isNotBlank()) a.player.playRadio("", data.playlistId, shuffle = true) else a.player.playTracks(data.tracks, shuffle = true)
                            }, icon = R.drawable.ic_shuf, primary = data.radioPlaylistId.isBlank())
                        } else {
                            HeaderButtons(
                                onPlay = { a.player.playTracks(data.tracks) },
                                onShuffle = { a.player.playTracks(data.tracks, shuffle = true) },
                            ) {
                                IconBtn(R.drawable.ic_save, { vm.saveAsPlaylist(data) { toast(ctx, ctx.getString(R.string.saved_to_library)) } }, tint = p.text)
                            }
                        }
                    }
                }
                if (data.kind == YtPage.Kind.ARTIST && data.tracks.isNotEmpty()) {
                    item { SectionTitle(stringResource(R.string.artist_top), if (data.playlistId.isNotBlank()) stringResource(R.string.all_songs) else null) { a.open(Page.YtPlaylist(data.playlistId)) } }
                }
                itemsIndexed(data.tracks, key = { i, t -> "t$i:" + t.videoId }) { i, t ->
                    TrackRow(
                        t, now.track?.videoId == t.videoId, t.videoId in liked,
                        onClick = { a.player.playTracks(data.tracks, i) },
                        onMenu = { a.trackMenu(t, TrackCtx()) },
                        index = if (data.kind == YtPage.Kind.ALBUM) i + 1 else null,
                    )
                }
                if (data.description.isNotBlank() && data.kind == YtPage.Kind.ARTIST) {
                    item { Text(data.description, color = p.text2, style = MaterialTheme.typography.bodySmall, maxLines = 6, modifier = Modifier.padding(16.dp)) }
                }
                items(data.sections, key = { "s:" + it.title + it.items.firstOrNull()?.key }) { ShelfOrList(it, a) }
            }
        }
    }
}

// ------------------------------------------------------------------ Библиотека: плейлисты, ♡, история

@Composable
fun PlaylistsScreen(a: AppActions) {
    val ctx = LocalContext.current
    val lists by Graph.ytLibrary.playlists.collectAsStateWithLifecycle()
    val importing by a.yt.importing.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    var create by remember { mutableStateOf(false) }
    var import by remember { mutableStateOf(false) }
    LazyColumn(contentPadding = PaddingValues(bottom = 16.dp)) {
        item {
            ScreenHeader(stringResource(R.string.playlists), onBack = a.back) {
                IconBtn(R.drawable.ic_plus, { create = true })
            }
        }
        item { MenuRow(R.drawable.ic_plus, stringResource(R.string.new_playlist), onClick = { create = true }, iconBg = Color(0xFF5A7F8C), trailing = {}) }
        item {
            MenuRow(R.drawable.ic_yt, stringResource(R.string.import_playlist), if (importing) stringResource(R.string.importing) else stringResource(R.string.import_hint),
                onClick = { if (!importing) import = true }, iconBg = Color(0xFF8C5A5A), trailing = {})
        }
        if (lists.isEmpty()) item { EmptyState(R.drawable.ic_list, stringResource(R.string.playlists), stringResource(R.string.playlists_empty)) }
        items(lists, key = { it.id }) { pl ->
            Row(
                Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
            ) {
                ItemRow(
                    YtItem.Playlist(pl.id.toString(), pl.name, pluralStringResource(R.plurals.n_tracks, pl.count, pl.count), pl.cover),
                    onClick = { a.open(Page.LocalPlaylist(pl.id)) },
                )
            }
        }
    }
    if (create) NameDialog(stringResource(R.string.new_playlist), "", stringResource(R.string.create), onDismiss = { create = false }) { name ->
        scope.launch { val id = Graph.ytLibrary.createPlaylist(name); create = false; a.open(Page.LocalPlaylist(id)) }
    }
    if (import) NameDialog(stringResource(R.string.import_playlist), "", stringResource(R.string.ok), label = stringResource(R.string.import_hint), onDismiss = { import = false }) { text ->
        val link = com.radiofill.dl.feature.youtube.YtParser.parseLink(text)
        val id = link?.playlistId?.ifBlank { null } ?: link?.takeIf { it.type == com.radiofill.dl.feature.youtube.YtLink.Type.PLAYLIST }?.id
            ?: text.trim().takeIf { Regex("^(PL|OLAK|RD|VL)[A-Za-z0-9_-]{8,}$").matches(it) }
        if (id == null) { toast(ctx, ctx.getString(R.string.import_bad_link)); return@NameDialog }
        import = false
        toast(ctx, ctx.getString(R.string.importing))
        a.yt.importPlaylist(id) { name -> toast(ctx, if (name != null) ctx.getString(R.string.imported, name) else ctx.getString(R.string.err_yt_offline)) }
    }
}


@Composable
fun LocalPlaylistScreen(id: Long, a: AppActions) {
    val p = LocalPalette.current
    val nameFlow = remember(id) { Graph.ytLibrary.playlistName(id) }
    val tracksFlow = remember(id) { Graph.ytLibrary.playlistTracks(id) }
    val name by nameFlow.collectAsStateWithLifecycle(null)
    val rows by tracksFlow.collectAsStateWithLifecycle(emptyList())
    val now by PlaybackState.now.collectAsStateWithLifecycle()
    val liked by Graph.ytLibrary.likedIds.collectAsStateWithLifecycle()
    var menu by remember { mutableStateOf(false) }
    var rename by remember { mutableStateOf(false) }
    var delete by remember { mutableStateOf(false) }
    // локальный порядок на время перетаскивания; в базу — когда отпустили
    var order by remember(id) { mutableStateOf<List<PlaylistEntry>>(emptyList()) }
    LaunchedEffect(rows) { order = rows }
    val tracks = order.map { it.track }
    val listState = rememberLazyListState()
    val reorder = rememberReorderableLazyListState(listState) { from, to ->
        val fromKey = from.key as? Long ?: return@rememberReorderableLazyListState
        val toKey = to.key as? Long ?: return@rememberReorderableLazyListState
        val i = order.indexOfFirst { it.rowId == fromKey }; val j = order.indexOfFirst { it.rowId == toKey }
        if (i >= 0 && j >= 0) order = order.toMutableList().apply { add(j, removeAt(i)) }
    }

    LazyColumn(state = listState, contentPadding = PaddingValues(bottom = 16.dp), modifier = Modifier.testTag("local-playlist")) {
        item(key = "hdr") {
            ScreenHeader("", onBack = a.back) {
                Box {
                    IconBtn(R.drawable.ic_more, { menu = true })
                    DropdownMenu(menu, { menu = false }, containerColor = p.sheet) {
                        DropdownMenuItem({ Text(stringResource(R.string.rename), color = p.text) }, onClick = { menu = false; rename = true })
                        DropdownMenuItem({ Text(stringResource(R.string.delete_playlist), color = p.red) }, onClick = { menu = false; delete = true })
                    }
                }
            }
        }
        item(key = "cover") {
            CollectionHeader(tracks.firstOrNull()?.coverOrDefault.orEmpty(), "pl$id", name.orEmpty(), "", pluralStringResource(R.plurals.n_tracks, tracks.size, tracks.size)) {
                if (tracks.isNotEmpty()) HeaderButtons({ a.player.playTracks(tracks) }, { a.player.playTracks(tracks, shuffle = true) })
            }
        }
        if (order.isEmpty()) item(key = "empty") { EmptyState(R.drawable.ic_list, name.orEmpty(), stringResource(R.string.playlist_empty)) }
        itemsIndexed(order, key = { _, e -> e.rowId }) { i, e ->
            ReorderableItem(reorder, key = e.rowId) { dragging ->
                TrackRow(
                    e.track, now.track?.videoId == e.track.videoId, e.track.videoId in liked,
                    onClick = { a.player.playTracks(tracks, i) },
                    onMenu = { a.trackMenu(e.track, TrackCtx(R.string.remove_from_playlist, { Graph.ytLibrary.removeFromPlaylist(e.rowId) })) },
                    modifier = Modifier.background(if (dragging) p.cardHover else Color.Transparent),
                    trailing = {
                        IconBtn(R.drawable.ic_more, { a.trackMenu(e.track, TrackCtx(R.string.remove_from_playlist, { Graph.ytLibrary.removeFromPlaylist(e.rowId) })) }, tint = p.text2, size = 20.dp)
                        Box(Modifier.draggableHandle(onDragStopped = { Graph.ytLibrary.reorderPlaylist(id, order.map { it.rowId }) }).padding(10.dp)) {
                            Ic(R.drawable.ic_drag, tint = p.text2, size = 20.dp)
                        }
                    },
                )
            }
        }
    }
    if (rename) NameDialog(stringResource(R.string.rename), name.orEmpty(), stringResource(R.string.ok), onDismiss = { rename = false }) {
        Graph.ytLibrary.renamePlaylist(id, it); rename = false
    }
    if (delete) {
        androidx.compose.material3.AlertDialog(
            onDismissRequest = { delete = false }, containerColor = p.sheet,
            text = { Text(stringResource(R.string.delete_playlist_q, name.orEmpty()), color = p.text) },
            confirmButton = { androidx.compose.material3.TextButton({ delete = false; Graph.ytLibrary.deletePlaylist(id); a.back() }) { Text(stringResource(R.string.delete), color = p.red) } },
            dismissButton = { androidx.compose.material3.TextButton({ delete = false }) { Text(stringResource(R.string.cancel), color = p.text2) } },
        )
    }
}

@Composable
fun LikedScreen(a: AppActions) {
    val tracks by Graph.ytLibrary.liked.collectAsStateWithLifecycle()
    val now by PlaybackState.now.collectAsStateWithLifecycle()
    LazyColumn(contentPadding = PaddingValues(bottom = 16.dp)) {
        item { ScreenHeader(stringResource(R.string.liked_tracks), onBack = a.back) }
        if (tracks.isEmpty()) item { EmptyState(R.drawable.ic_heart, stringResource(R.string.liked_tracks), stringResource(R.string.liked_empty)) }
        else item {
            Row(Modifier.padding(horizontal = 16.dp, vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                HeaderButtons({ a.player.playTracks(tracks) }, { a.player.playTracks(tracks, shuffle = true) })
            }
        }
        itemsIndexed(tracks, key = { _, t -> t.videoId }) { i, t ->
            TrackRow(t, now.track?.videoId == t.videoId, true, onClick = { a.player.playTracks(tracks, i) }, onMenu = { a.trackMenu(t, TrackCtx()) })
        }
    }
}

/** История треков YouTube (вкладка на экране «История»). */
fun androidx.compose.foundation.lazy.LazyListScope.ytHistoryItems(
    entries: List<com.radiofill.dl.core.data.HistoryEntry>,
    playingId: String?,
    liked: Set<String>,
    a: AppActions,
    dayOf: (Double) -> String,
    dayHeader: @Composable (String) -> Unit,
) {
    if (entries.isEmpty()) { item { EmptyState(R.drawable.ic_clock, stringResource(R.string.history_yt_empty)) }; return }
    val tracks = entries.map { it.track }
    var lastDay = ""
    entries.forEachIndexed { i, e ->
        val day = dayOf(e.playedAt)
        if (day != lastDay) { lastDay = day; item(key = "d:$day:$i") { dayHeader(day) } }
        item(key = "h:" + e.id) {
            TrackRow(
                e.track, playingId == e.track.videoId, e.track.videoId in liked,
                onClick = { a.player.playTracks(tracks, i) },
                onMenu = { a.trackMenu(e.track, TrackCtx(R.string.remove_from_history, { Graph.ytLibrary.deleteHistory(e.id) })) },
            )
        }
    }
}

/** Ряд кнопок-фильтров «Плейлисты / ♡» для Библиотеки. */
@Composable
fun YtLibraryRows(a: AppActions) {
    val lists by Graph.ytLibrary.playlists.collectAsStateWithLifecycle()
    val liked by Graph.ytLibrary.liked.collectAsStateWithLifecycle()
    MenuRow(
        R.drawable.ic_list, stringResource(R.string.playlists), pluralStringResource(R.plurals.n_playlists, lists.size, lists.size),
        onClick = { a.open(Page.Playlists) }, iconBg = Color(0xFF6B5A8C),
    )
    MenuRow(
        R.drawable.ic_heartf, stringResource(R.string.liked_tracks), pluralStringResource(R.plurals.n_tracks, liked.size, liked.size),
        onClick = { a.open(Page.Liked) }, iconBg = Color(0xFF8C5A75),
    )
}
