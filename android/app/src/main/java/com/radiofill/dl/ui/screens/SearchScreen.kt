package com.radiofill.dl.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.radiofill.dl.Graph
import com.radiofill.dl.R
import com.radiofill.dl.core.data.Station
import com.radiofill.dl.core.player.PlaybackState
import com.radiofill.dl.feature.youtube.Track
import com.radiofill.dl.feature.youtube.YtItem
import com.radiofill.dl.feature.youtube.YtLink
import com.radiofill.dl.ui.AppActions
import com.radiofill.dl.ui.Chip
import com.radiofill.dl.ui.EmptyState
import com.radiofill.dl.ui.Ic
import com.radiofill.dl.ui.IconBtn
import com.radiofill.dl.ui.Loading
import com.radiofill.dl.ui.MainViewModel
import com.radiofill.dl.ui.Page
import com.radiofill.dl.ui.ScreenHeader
import com.radiofill.dl.ui.SectionTitle
import com.radiofill.dl.ui.StationList
import com.radiofill.dl.ui.StationRow
import com.radiofill.dl.ui.theme.LocalPalette
import com.radiofill.dl.ui.yt.Cover
import com.radiofill.dl.ui.yt.ItemCard
import com.radiofill.dl.ui.yt.ItemRow
import com.radiofill.dl.ui.yt.SearchTab
import com.radiofill.dl.ui.yt.TrackCtx
import com.radiofill.dl.ui.yt.TrackRow

/** Поиск: станции и YouTube Music, вкладки «Всё / Станции / Треки / Альбомы / Исполнители / Плейлисты». */
@Composable
fun SearchScreen(vm: MainViewModel, a: AppActions) {
    val p = LocalPalette.current
    val ytVm = a.yt
    val query by vm.query.collectAsStateWithLifecycle()
    val searched by vm.searched.collectAsStateWithLifecycle()
    val res by vm.results.collectAsStateWithLifecycle()
    val history by vm.searchHistory.collectAsStateWithLifecycle()
    val tab by ytVm.tab.collectAsStateWithLifecycle()
    val linkState by ytVm.link.collectAsStateWithLifecycle()
    // ссылку распознаём сразу, без задержки поиска
    val queryLink = remember(query) { com.radiofill.dl.feature.youtube.YtParser.parseLink(query) }
    val link = linkState?.takeIf { queryLink != null }
    val focus = remember { FocusRequester() }
    val fm = LocalFocusManager.current
    LaunchedEffect(Unit) { if (query.isEmpty()) runCatching { focus.requestFocus() } }
    // результаты YouTube для уже найденного запроса не перезапрашиваются (возврат со страницы альбома)
    LaunchedEffect(searched, tab, queryLink) {
        when {
            queryLink != null -> ytVm.ensureSearch(query, tab)
            searched.isBlank() -> ytVm.clearSearch()
            else -> ytVm.ensureSearch(searched, tab)
        }
    }

    Column {
        ScreenHeader(stringResource(R.string.tab_search))
        Row(
            Modifier.padding(horizontal = 16.dp).fillMaxWidth().height(48.dp).clip(RoundedCornerShape(24.dp)).background(p.card)
                .padding(start = 16.dp, end = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Ic(R.drawable.ic_search, tint = p.text2, size = 20.dp)
            Spacer(Modifier.width(10.dp))
            Box(Modifier.weight(1f)) {
                if (query.isEmpty()) Text(stringResource(R.string.search_hint_all), color = p.text2, fontSize = 15.sp)
                BasicTextField(
                    value = query,
                    onValueChange = vm::setQuery,
                    singleLine = true,
                    textStyle = TextStyle(color = p.text, fontSize = 15.sp),
                    cursorBrush = SolidColor(p.text),
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                    keyboardActions = KeyboardActions(onSearch = {
                        vm.submitSearch(); fm.clearFocus()
                        link?.let { l -> openLink(l, a) }
                    }),
                    modifier = Modifier.fillMaxWidth().focusRequester(focus).testTag("search-field"),
                )
            }
            if (query.isNotEmpty()) IconBtn(R.drawable.ic_x, { vm.setQuery("") }, tint = p.text2, size = 18.dp)
        }
        if (query.isNotBlank() && link == null) {
            LazyRow(
                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.testTag("search-tabs"),
            ) {
                items(SearchTab.entries) { t -> Chip(stringResource(tabLabel(t)), t == tab, { ytVm.setTab(t) }, Modifier.testTag("tab:${t.name}")) }
            }
        } else Spacer(Modifier.height(6.dp))

        if (query.isBlank()) {
            LazyColumn(contentPadding = PaddingValues(bottom = 16.dp)) {
                if (history.isEmpty()) {
                    item { EmptyState(R.drawable.ic_search, stringResource(R.string.search_empty_title), stringResource(R.string.search_empty_text_yt)) }
                } else {
                    item { SectionTitle(stringResource(R.string.recent_searches), stringResource(R.string.clear), vm::clearSearchHistory) }
                    items(history) { h ->
                        Row(
                            Modifier.fillMaxWidth().clickable { vm.setQuery(h); vm.submitSearch() }.padding(horizontal = 16.dp, vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Ic(R.drawable.ic_clock, tint = p.text2, size = 18.dp)
                            Spacer(Modifier.width(14.dp))
                            Text(h, color = p.text, style = MaterialTheme.typography.bodyLarge)
                        }
                    }
                }
            }
        } else if (link != null) {
            LinkCard(link, a)
        } else {
            when (tab) {
                SearchTab.ALL -> AllResults(vm, a, res)
                SearchTab.STATIONS -> LazyColumn(contentPadding = PaddingValues(bottom = 16.dp)) { stationItems(res, vm, a, limit = Int.MAX_VALUE) }
                else -> YtList(tab, vm, a)
            }
        }
    }
}

private fun tabLabel(t: SearchTab) = when (t) {
    SearchTab.ALL -> R.string.st_all
    SearchTab.STATIONS -> R.string.st_stations
    SearchTab.TRACKS -> R.string.st_tracks
    SearchTab.ALBUMS -> R.string.st_albums
    SearchTab.ARTISTS -> R.string.st_artists
    SearchTab.PLAYLISTS -> R.string.st_playlists
}

private fun openLink(l: com.radiofill.dl.ui.yt.YtViewModel.LinkResult, a: AppActions) {
    when (l.link.type) {
        YtLink.Type.VIDEO -> {
            val t = l.track ?: Track(l.link.id, "YouTube")
            if (l.link.playlistId.isNotBlank() && !l.link.playlistId.startsWith("RD")) {
                a.player.playTracks(listOf(t)); a.open(Page.YtPlaylist(l.link.playlistId))
            } else a.player.startMix(t)
        }
        YtLink.Type.PLAYLIST -> a.open(Page.YtPlaylist(l.link.id))
        YtLink.Type.ALBUM -> a.open(Page.YtAlbum(l.link.id))
        YtLink.Type.ARTIST -> a.open(Page.YtArtist(l.link.id))
    }
}

@Composable
private fun LinkCard(l: com.radiofill.dl.ui.yt.YtViewModel.LinkResult, a: AppActions) {
    val p = LocalPalette.current
    Column(Modifier.padding(16.dp)) {
        Text(stringResource(R.string.link_found), color = p.text2, style = MaterialTheme.typography.labelMedium)
        Spacer(Modifier.height(8.dp))
        Row(
            Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(p.card).clickable { openLink(l, a) }.padding(10.dp).testTag("link-card"),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            val t = l.track
            Cover(t?.thumbOrDefault ?: "", 56.dp, l.link.id, icon = if (l.link.type == YtLink.Type.VIDEO) R.drawable.ic_note else R.drawable.ic_list)
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    t?.title ?: stringResource(if (l.link.type == YtLink.Type.VIDEO) R.string.link_play else R.string.link_open),
                    color = p.text, style = MaterialTheme.typography.bodyLarge, maxLines = 2,
                )
                Text(t?.artist?.ifBlank { null } ?: l.link.id, color = p.text2, style = MaterialTheme.typography.bodySmall, maxLines = 1)
            }
            if (l.loading) Loading(Modifier.width(48.dp)) else Ic(if (l.link.type == YtLink.Type.VIDEO) R.drawable.ic_play else R.drawable.ic_chev, size = 22.dp)
        }
    }
}

private fun LazyListScope.stationItems(res: StationList, vm: MainViewModel, a: AppActions, limit: Int, onMore: (() -> Unit)? = null) {
    when {
        res.loading -> item { Loading() }
        res.error != null -> item { EmptyState(R.drawable.ic_wifi, stringResource(R.string.net_error), stringResource(R.string.net_error_text)) }
        res.items.isEmpty() -> if (limit == Int.MAX_VALUE) item { EmptyState(R.drawable.ic_search, stringResource(R.string.nothing_found)) }
        else -> {
            if (onMore != null) item { SectionTitle(stringResource(R.string.stations), if (res.items.size > limit) stringResource(R.string.show_all) else null, onMore) }
            items(res.items.take(limit), key = { "st:" + it.uuid }) { st -> StationItem(st, vm, a) }
        }
    }
}

@Composable
private fun StationItem(st: Station, vm: MainViewModel, a: AppActions) {
    val favUuids by Graph.library.favoriteUuids.collectAsStateWithLifecycle()
    val now by PlaybackState.now.collectAsStateWithLifecycle()
    StationRow(
        st, stationSub(st), st.uuid in favUuids, now.station?.uuid == st.uuid,
        onClick = { vm.rememberQuery(); a.play(st) },
        onFav = { Graph.library.toggleFavorite(st) },
        onLong = { a.stationMenu(st) },
    )
}

@Composable
private fun AllResults(vm: MainViewModel, a: AppActions, res: StationList) {
    val ytVm = a.yt
    val all by ytVm.all.collectAsStateWithLifecycle()
    val now by PlaybackState.now.collectAsStateWithLifecycle()
    val liked by Graph.ytLibrary.likedIds.collectAsStateWithLifecycle()
    val r = all.data
    LazyColumn(contentPadding = PaddingValues(bottom = 16.dp), modifier = Modifier.testTag("search-all")) {
        // лучший результат YouTube
        r?.top?.let { top ->
            item { SectionTitle(stringResource(R.string.top_result)) }
            item(key = "top") {
                when (top) {
                    is YtItem.TrackItem -> TrackRow(top.track, now.track?.videoId == top.track.videoId, top.track.videoId in liked,
                        onClick = { vm.rememberQuery(); a.player.startMix(top.track) }, onMenu = { a.trackMenu(top.track, TrackCtx()) })
                    else -> ItemRow(top, { vm.rememberQuery(); a.openItem(top) })
                }
            }
        }
        stationItems(res, vm, a, limit = 3, onMore = { ytVm.setTab(SearchTab.STATIONS) })
        when {
            r == null && all.loading -> item { Loading() }
            r == null && all.error != null -> item { EmptyState(R.drawable.ic_wifi, stringResource(R.string.yt_error_title), stringResource(R.string.yt_error_text)) }
            r != null -> {
                if (r.tracks.isNotEmpty()) {
                    item { SectionTitle(stringResource(R.string.st_tracks), stringResource(R.string.show_all)) { ytVm.setTab(SearchTab.TRACKS) } }
                    val tracks = r.tracks.take(5)
                    itemsIndexed(tracks, key = { _, t -> "at:" + t.videoId }) { i, t ->
                        TrackRow(t, now.track?.videoId == t.videoId, t.videoId in liked,
                            onClick = { vm.rememberQuery(); a.player.startMix(t) }, onMenu = { a.trackMenu(t, TrackCtx()) })
                    }
                }
                carousel((R.string.st_albums), r.albums, a, vm) { ytVm.setTab(SearchTab.ALBUMS) }
                carousel((R.string.st_artists), r.artists, a, vm) { ytVm.setTab(SearchTab.ARTISTS) }
                carousel((R.string.st_playlists), r.playlists, a, vm) { ytVm.setTab(SearchTab.PLAYLISTS) }
                if (r.isEmpty && res.items.isEmpty() && !res.loading) item { EmptyState(R.drawable.ic_search, stringResource(R.string.nothing_found)) }
            }
        }
    }
}

private fun LazyListScope.carousel(titleRes: Int, list: List<YtItem>, a: AppActions, vm: MainViewModel, onMore: () -> Unit) {
    if (list.isEmpty()) return
    item(key = "c:$titleRes") {
        Column {
            SectionTitle(stringResource(titleRes), stringResource(R.string.show_all), onMore)
            LazyRow(contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                items(list, key = { it.key }) { item -> ItemCard(item, onClick = { vm.rememberQuery(); a.openItem(item) }, width = 128.dp) }
            }
        }
    }
}

@Composable
private fun YtList(tab: SearchTab, vm: MainViewModel, a: AppActions) {
    val ytVm = a.yt
    val lists by ytVm.lists.collectAsStateWithLifecycle()
    val now by PlaybackState.now.collectAsStateWithLifecycle()
    val liked by Graph.ytLibrary.likedIds.collectAsStateWithLifecycle()
    val l = lists[tab]
    val state = rememberLazyListState()
    val nearEnd by remember { derivedStateOf { state.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0 >= state.layoutInfo.totalItemsCount - 5 } }
    LaunchedEffect(nearEnd, l?.items?.size) { if (nearEnd && l != null && l.items.isNotEmpty()) ytVm.loadMore(tab) }

    LazyColumn(state = state, contentPadding = PaddingValues(bottom = 16.dp), modifier = Modifier.testTag("search-list")) {
        when {
            l == null || l.loading -> item { Loading() }
            l.error != null -> item { EmptyState(R.drawable.ic_wifi, stringResource(R.string.yt_error_title), stringResource(R.string.yt_error_text)) }
            l.items.isEmpty() -> item { EmptyState(R.drawable.ic_search, stringResource(R.string.nothing_yt)) }
            else -> {
                val tracks = l.items.filterIsInstance<YtItem.TrackItem>().map { it.track }
                items(l.items, key = { it.key }) { item ->
                    when (item) {
                        is YtItem.TrackItem -> TrackRow(item.track, now.track?.videoId == item.track.videoId, item.track.videoId in liked,
                            onClick = { vm.rememberQuery(); a.player.playTracks(tracks, tracks.indexOf(item.track).coerceAtLeast(0)) },
                            onMenu = { a.trackMenu(item.track, TrackCtx()) }, showAlbum = true)
                        else -> ItemRow(item, { vm.rememberQuery(); a.openItem(item) })
                    }
                }
                if (l.loadingMore) item { Loading() }
            }
        }
    }
}
