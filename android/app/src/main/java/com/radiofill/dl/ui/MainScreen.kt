package com.radiofill.dl.ui

import androidx.activity.compose.BackHandler
import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsBottomHeight
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.radiofill.dl.Graph
import com.radiofill.dl.R
import com.radiofill.dl.core.data.Station
import com.radiofill.dl.core.player.PlaybackState
import com.radiofill.dl.core.player.PlayerConnection
import com.radiofill.dl.ui.screens.HeardScreen
import com.radiofill.dl.ui.screens.HistoryScreen
import com.radiofill.dl.ui.screens.HomeScreen
import com.radiofill.dl.ui.screens.LibraryScreen
import com.radiofill.dl.ui.screens.MyStationsScreen
import com.radiofill.dl.ui.screens.RadioScreen
import com.radiofill.dl.ui.screens.SearchScreen
import com.radiofill.dl.ui.screens.SettingsScreen
import com.radiofill.dl.ui.screens.StationMenuSheet
import com.radiofill.dl.ui.screens.StationScreen
import com.radiofill.dl.ui.player.FullPlayer
import com.radiofill.dl.ui.theme.LocalPalette

enum class Tab(@StringRes val label: Int, @DrawableRes val icon: Int) {
    HOME(R.string.tab_home, R.drawable.ic_home),
    SEARCH(R.string.tab_search, R.drawable.ic_search),
    RADIO(R.string.tab_radio, R.drawable.ic_radio),
    YOUTUBE(R.string.tab_youtube, R.drawable.ic_yt),
    LIBRARY(R.string.tab_library, R.drawable.ic_lib),
}

sealed interface Page {
    data object MyStations : Page
    data object Heard : Page
    data object History : Page
    data object Settings : Page
    data class StationPage(val station: Station) : Page
    data class YtAlbum(val id: String, val title: String = "") : Page
    data class YtArtist(val id: String, val title: String = "") : Page
    data class YtPlaylist(val id: String, val title: String = "") : Page
    data class YtMood(val browseId: String, val params: String, val title: String = "") : Page
    data class LocalPlaylist(val id: Long) : Page
    data object Playlists : Page
    data object Liked : Page
    data object Recordings : Page
    data object Alarms : Page
    data object Help : Page
}

/** Песня из эфира для меню: артист, название, исходная строка, станция. */
data class SongRef(val artist: String, val title: String, val raw: String = "", val station: Station? = null, val stationName: String = "")

/** Действия, доступные всем экранам. */
class AppActions(
    val player: PlayerConnection,
    val open: (Page) -> Unit,
    val back: () -> Unit,
    val openTab: (Tab) -> Unit,
    val stationMenu: (Station) -> Unit,
    val toggleTheme: () -> Unit,
    val openPlayer: () -> Unit,
    val yt: com.radiofill.dl.ui.yt.YtViewModel = com.radiofill.dl.ui.yt.YtViewModel(),
    val trackMenu: (com.radiofill.dl.feature.youtube.Track, com.radiofill.dl.ui.yt.TrackCtx) -> Unit = { _, _ -> },
    /** Открыть «Поиск» с готовым запросом. */
    val search: (String) -> Unit = {},
    /** Меню песни из эфира («Услышано», история, недавние песни). */
    val songMenu: (SongRef) -> Unit = {},
) {
    fun play(st: Station) = player.playStation(st)

    /** «Включить на YouTube» для песни из эфира (ТЗ §8). */
    fun playOnYt(artist: String, title: String) =
        com.radiofill.dl.feature.youtube.RadioToYt.play(player, artist, title) { q -> search(q) }

    /** Нажатие на элемент каталога: трек — играть (вместе с соседними треками полки), остальное — открыть страницу. */
    fun openItem(item: com.radiofill.dl.feature.youtube.YtItem, siblings: List<com.radiofill.dl.feature.youtube.YtItem> = emptyList()) {
        when (item) {
            is com.radiofill.dl.feature.youtube.YtItem.TrackItem -> {
                val tracks = siblings.filterIsInstance<com.radiofill.dl.feature.youtube.YtItem.TrackItem>().map { it.track }
                if (tracks.size > 1) player.playTracks(tracks, tracks.indexOfFirst { it.videoId == item.track.videoId }.coerceAtLeast(0))
                else player.startMix(item.track)
            }
            is com.radiofill.dl.feature.youtube.YtItem.Album -> open(Page.YtAlbum(item.browseId, item.title))
            is com.radiofill.dl.feature.youtube.YtItem.Artist -> open(Page.YtArtist(item.browseId, item.title))
            is com.radiofill.dl.feature.youtube.YtItem.Playlist -> open(Page.YtPlaylist(item.id, item.title))
            is com.radiofill.dl.feature.youtube.YtItem.Mood -> open(Page.YtMood(item.browseId, item.params, item.title))
        }
    }
}

@Composable
fun MainScreen(
    player: PlayerConnection,
    vm: MainViewModel,
    openPlayerRequest: Int,
    isDark: Boolean,
    ytVm: com.radiofill.dl.ui.yt.YtViewModel = androidx.lifecycle.viewmodel.compose.viewModel(),
    onToggleTheme: () -> Unit,
) {
    val p = LocalPalette.current
    var tab by rememberSaveable { mutableStateOf(Tab.HOME) }
    val pages = remember { mutableStateListOf<Page>() }
    var playerOpen by rememberSaveable { mutableStateOf(false) }
    var menuFor by remember { mutableStateOf<Station?>(null) }
    var trackMenuFor by remember { mutableStateOf<Pair<com.radiofill.dl.feature.youtube.Track, com.radiofill.dl.ui.yt.TrackCtx>?>(null) }
    var eqOpen by remember { mutableStateOf(false) }
    var songMenuFor by remember { mutableStateOf<SongRef?>(null) }
    val now by PlaybackState.now.collectAsStateWithLifecycle()

    // открыть плеер из уведомления
    androidx.compose.runtime.LaunchedEffect(openPlayerRequest) {
        if (openPlayerRequest > 0 && PlaybackState.now.value.active) playerOpen = true
    }
    androidx.compose.runtime.LaunchedEffect(now.active) { if (!now.active) playerOpen = false }

    // лямбда темы меняется при каждой смене темы — берём всегда актуальную (иначе кнопка «залипает» на одной теме)
    val currentToggleTheme by androidx.compose.runtime.rememberUpdatedState(onToggleTheme)
    val actions = remember(player) {
        AppActions(
            player = player,
            open = { pages.add(it); playerOpen = false },
            back = { if (pages.isNotEmpty()) pages.removeAt(pages.lastIndex) },
            openTab = { tab = it; pages.clear() },
            stationMenu = { menuFor = it },
            toggleTheme = { currentToggleTheme() },
            openPlayer = { if (PlaybackState.now.value.active) playerOpen = true },
            yt = ytVm,
            trackMenu = { t, c -> trackMenuFor = t to c },
            search = { q -> vm.setQuery(q); vm.submitSearch(); tab = Tab.SEARCH; pages.clear(); playerOpen = false },
            songMenu = { songMenuFor = it },
        )
    }
    // открыть страницу по ссылке («Поделиться» из YouTube)
    val openRequest by ytVm.openRequest.collectAsStateWithLifecycle()
    androidx.compose.runtime.LaunchedEffect(openRequest) {
        openRequest?.let { pages.add(it); playerOpen = false; ytVm.openRequest.value = null }
    }

    BackHandler(enabled = playerOpen || pages.isNotEmpty() || tab != Tab.HOME) {
        when {
            playerOpen -> playerOpen = false
            pages.isNotEmpty() -> pages.removeAt(pages.lastIndex)
            else -> tab = Tab.HOME
        }
    }

    Box(Modifier.fillMaxSize().background(p.background)) {
        Column(Modifier.fillMaxSize()) {
            Box(Modifier.weight(1f).fillMaxWidth().statusBarsPadding()) {
                when (val page = pages.lastOrNull()) {
                    null -> when (tab) {
                        Tab.HOME -> HomeScreen(vm, actions, isDark)
                        Tab.SEARCH -> SearchScreen(vm, actions)
                        Tab.RADIO -> RadioScreen(vm, actions)
                        Tab.YOUTUBE -> com.radiofill.dl.ui.yt.YouTubeScreen(actions)
                        Tab.LIBRARY -> LibraryScreen(actions)
                    }
                    Page.MyStations -> MyStationsScreen(actions)
                    Page.Heard -> HeardScreen(actions)
                    Page.History -> HistoryScreen(actions)
                    Page.Settings -> SettingsScreen(actions)
                    is Page.StationPage -> StationScreen(page.station, actions)
                    is Page.YtAlbum, is Page.YtArtist, is Page.YtPlaylist, is Page.YtMood ->
                        androidx.compose.runtime.key(page) { com.radiofill.dl.ui.yt.YtPageScreen(page, actions) }
                    is Page.LocalPlaylist -> androidx.compose.runtime.key(page) { com.radiofill.dl.ui.yt.LocalPlaylistScreen(page.id, actions) }
                    Page.Playlists -> com.radiofill.dl.ui.yt.PlaylistsScreen(actions)
                    Page.Liked -> com.radiofill.dl.ui.yt.LikedScreen(actions)
                    Page.Recordings -> com.radiofill.dl.ui.screens.RecordingsScreen(actions)
                    Page.Alarms -> com.radiofill.dl.ui.screens.AlarmsScreen(actions)
                    Page.Help -> com.radiofill.dl.ui.screens.HelpScreen(actions)
                }
            }
            if (now.active) MiniPlayer(actions)
            BottomNav(tab) { t ->
                if (t == tab && pages.isNotEmpty()) pages.clear() else { tab = t; pages.clear() }
                playerOpen = false
            }
        }

        AnimatedVisibility(
            visible = playerOpen,
            enter = slideInVertically(tween(300)) { it } + fadeIn(tween(200)),
            exit = slideOutVertically(tween(260)) { it } + fadeOut(tween(200)),
        ) {
            if (now.track != null) com.radiofill.dl.ui.player.YtFullPlayer(actions, onClose = { playerOpen = false }, openEq = { eqOpen = true })
            else if (now.recording != null) com.radiofill.dl.ui.player.RecFullPlayer(actions, onClose = { playerOpen = false })
            else FullPlayer(actions, onClose = { playerOpen = false })
        }

        menuFor?.let { st -> StationMenuSheet(st, actions, onDismiss = { menuFor = null }) }
        trackMenuFor?.let { (t, c) -> com.radiofill.dl.ui.yt.TrackMenuSheet(t, actions, c, onDismiss = { trackMenuFor = null }) }
        if (eqOpen) com.radiofill.dl.ui.player.EqSheet(onDismiss = { eqOpen = false })
        songMenuFor?.let { r -> com.radiofill.dl.ui.screens.SongMenuSheet(r, actions, onDismiss = { songMenuFor = null }) }
    }
}

@Composable
private fun MiniPlayer(actions: AppActions) {
    val p = LocalPalette.current
    val now by PlaybackState.now.collectAsStateWithLifecycle()
    val starred by Graph.library.starredKeys.collectAsStateWithLifecycle()
    now.track?.let { t ->
        Box(
            Modifier.padding(horizontal = 8.dp, vertical = 4.dp).fillMaxWidth().height(60.dp).clip(RoundedCornerShape(12.dp)).background(p.card)
                .clickable { actions.openPlayer() }
                .pointerInput(Unit) { detectVerticalDragGestures { _, drag -> if (drag < -12) actions.openPlayer() } }
                .testTag("mini-yt"),
        ) { com.radiofill.dl.ui.player.YtMiniContent(actions, t) }
        return
    }
    now.recording?.let { r ->
        Box(
            Modifier.padding(horizontal = 8.dp, vertical = 4.dp).fillMaxWidth().height(60.dp).clip(RoundedCornerShape(12.dp)).background(p.card)
                .clickable { actions.openPlayer() }
                .pointerInput(Unit) { detectVerticalDragGestures { _, drag -> if (drag < -12) actions.openPlayer() } }
                .testTag("mini-rec"),
        ) { com.radiofill.dl.ui.player.RecMiniContent(actions, r) }
        return
    }
    val st = now.station ?: return
    val isStarred = now.songKey.isNotEmpty() && now.songKey in starred
    Row(
        Modifier
            .padding(horizontal = 8.dp, vertical = 4.dp)
            .fillMaxWidth()
            .height(60.dp)
            .clip(RoundedCornerShape(12.dp))
            .background(p.card)
            .clickable { actions.openPlayer() }
            .pointerInput(Unit) {
                detectVerticalDragGestures { _, drag -> if (drag < -12) actions.openPlayer() }
            }
            .padding(start = 8.dp, end = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        StationCover(st, 44.dp, shape = RoundedCornerShape(8.dp))
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f)) {
            Text(
                if (now.hasSong) now.title else st.name, color = p.text, fontSize = 14.sp, fontWeight = FontWeight.SemiBold,
                maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
            Text(
                subtitleOf(now.artist, st.name, now.hasSong, now.error, now.reconnectAttempt),
                color = if (now.error != null) p.red else p.text2, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
        }
        if (now.hasSong) {
            IconBtn(if (isStarred) R.drawable.ic_starf else R.drawable.ic_star, { Graph.library.toggleStarCurrent() })
        }
        PlayPause(now.playWhenReady, now.isBuffering && now.playWhenReady, size = 44.dp, filled = false) { actions.player.toggle() }
    }
}

@Composable
fun subtitleOf(artist: String, station: String, hasSong: Boolean, error: String?, attempt: Int): String {
    if (error != null) return if (attempt > 0) stringResource(R.string.reconnecting, attempt) else error
    return when {
        hasSong && artist.isNotBlank() -> "$artist · $station"
        hasSong -> station
        else -> stringResource(R.string.live_radio)
    }
}

@Composable
fun PlayPause(playing: Boolean, buffering: Boolean, size: androidx.compose.ui.unit.Dp, filled: Boolean, onClick: () -> Unit) {
    val p = LocalPalette.current
    Box(
        Modifier.size(size).clip(androidx.compose.foundation.shape.CircleShape)
            .background(if (filled) p.btn else androidx.compose.ui.graphics.Color.Transparent)
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        val tint = if (filled) p.btnIcon else p.text
        if (buffering) {
            CircularProgressIndicator(color = tint, strokeWidth = 2.dp, modifier = Modifier.size(size * 0.62f))
        }
        Ic(if (playing) R.drawable.ic_pause else R.drawable.ic_play, tint = tint, size = size * 0.42f)
    }
}

@Composable
private fun BottomNav(current: Tab, onSelect: (Tab) -> Unit) {
    val p = LocalPalette.current
    Column(Modifier.fillMaxWidth().background(p.bar)) {
        Row(Modifier.fillMaxWidth().height(64.dp), verticalAlignment = Alignment.CenterVertically) {
            Tab.entries.forEach { t ->
                val sel = t == current
                Column(
                    Modifier.weight(1f).fillMaxWidth().clickable { onSelect(t) }.padding(vertical = 6.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Box(
                        Modifier.width(56.dp).height(30.dp).clip(RoundedCornerShape(15.dp))
                            .background(if (sel) p.hl else androidx.compose.ui.graphics.Color.Transparent),
                        contentAlignment = Alignment.Center,
                    ) { Ic(t.icon, tint = if (sel) p.text else p.text2, size = 21.dp) }
                    Spacer(Modifier.height(3.dp))
                    Text(
                        stringResource(t.label), color = if (sel) p.text else p.text2, style = MaterialTheme.typography.labelSmall,
                        fontWeight = if (sel) FontWeight.Bold else FontWeight.Medium, maxLines = 1,
                    )
                }
            }
        }
        Spacer(Modifier.windowInsetsBottomHeight(WindowInsets.navigationBars))
    }
}
