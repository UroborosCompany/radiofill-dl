package com.radiofill.dl.ui.screens

import androidx.compose.foundation.ExperimentalFoundationApi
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
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.radiofill.dl.Graph
import com.radiofill.dl.R
import com.radiofill.dl.core.data.Station
import com.radiofill.dl.core.player.PlaybackState
import com.radiofill.dl.ui.AppActions
import com.radiofill.dl.ui.IconBtn
import com.radiofill.dl.ui.Loading
import com.radiofill.dl.ui.MainViewModel
import com.radiofill.dl.ui.Page
import com.radiofill.dl.ui.ScreenHeader
import com.radiofill.dl.ui.SectionTitle
import com.radiofill.dl.ui.StationCover
import com.radiofill.dl.ui.StationRow
import com.radiofill.dl.ui.StationTile
import com.radiofill.dl.ui.Tab
import com.radiofill.dl.ui.theme.LocalPalette

@Composable
fun HomeScreen(vm: MainViewModel, a: AppActions, isDark: Boolean) {
    val p = LocalPalette.current
    val favs by Graph.library.favorites.collectAsStateWithLifecycle()
    val favUuids by Graph.library.favoriteUuids.collectAsStateWithLifecycle()
    val history by Graph.library.historyStations.collectAsStateWithLifecycle(emptyList())
    val starred by Graph.library.starred.collectAsStateWithLifecycle()
    val popular by vm.popular.collectAsStateWithLifecycle()
    val now by PlaybackState.now.collectAsStateWithLifecycle()
    LaunchedEffect(Unit) { vm.loadPopular() }

    val recent: List<Station> = remember(history) {
        history.mapNotNull { it.station }.distinctBy { it.uuid }.take(10)
    }
    val myStations = remember(favs) { favs.mapNotNull { it.station } }

    LazyColumn(contentPadding = PaddingValues(bottom = 16.dp)) {
        item {
            ScreenHeader(stringResource(R.string.tab_home)) {
                IconBtn(if (isDark) R.drawable.ic_moon else R.drawable.ic_sun, a.toggleTheme, Modifier.testTag("theme_toggle"))
                IconBtn(R.drawable.ic_gear, { a.open(Page.Settings) }, modifier = Modifier.testTag("gear"))
            }
        }
        if (recent.isNotEmpty()) {
            item { SectionTitle(stringResource(R.string.continue_listening)) }
            item {
                LazyRow(contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    items(recent, key = { "r" + it.uuid }) { st ->
                        StationTile(st, stationSub(st), onClick = { a.play(st) }, onLong = { a.stationMenu(st) })
                    }
                }
            }
        }
        item {
            SectionTitle(
                stringResource(R.string.my_stations),
                action = if (myStations.isNotEmpty()) stringResource(R.string.all) else null,
                onAction = { a.open(Page.MyStations) },
            )
        }
        if (myStations.isEmpty()) {
            item {
                Text(
                    stringResource(R.string.my_stations_empty_hint), color = p.text2, style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.padding(horizontal = 16.dp),
                )
            }
        } else {
            item {
                LazyRow(contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    items(myStations, key = { "f" + it.uuid }) { st ->
                        StationTile(st, stationSub(st), onClick = { a.play(st) }, onLong = { a.stationMenu(st) })
                    }
                }
            }
        }
        if (starred.isNotEmpty()) {
            item {
                SectionTitle(stringResource(R.string.heard_on_radio), action = starred.size.toString(), onAction = { a.open(Page.Heard) })
            }
            items(starred.take(3), key = { "s" + it.key }) { s ->
                HeardRow(s, a)
            }
        }
        item {
            SectionTitle(stringResource(R.string.popular_in_country), action = stringResource(R.string.all), onAction = { a.openTab(Tab.RADIO) })
        }
        when {
            popular.loading -> item { Loading() }
            popular.error != null -> item {
                Text(stringResource(R.string.net_error), color = p.text2, modifier = Modifier.padding(16.dp))
            }
            else -> items(popular.items.take(12), key = { "p" + it.uuid }) { st ->
                StationRow(
                    st, stationSub(st), st.uuid in favUuids, now.station?.uuid == st.uuid,
                    onClick = { a.play(st) }, onFav = { Graph.library.toggleFavorite(st) }, onLong = { a.stationMenu(st) },
                )
            }
        }
    }
}

/** «США · jazz, swing» — подпись станции. */
fun stationSub(st: Station): String =
    listOf(st.country, st.tags.take(2).joinToString(", ")).filter { it.isNotBlank() }.joinToString(" · ")

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun HeardRow(s: com.radiofill.dl.core.data.StarredSongRow, a: AppActions, onLong: (() -> Unit)? = null) {
    val p = LocalPalette.current
    val st = s.stationObj
    val ref = com.radiofill.dl.ui.SongRef(s.artist, s.title, s.raw, st, s.stationName)
    Row(
        Modifier.fillMaxWidth()
            .combinedClickable(onClick = { a.songMenu(ref) }, onLongClick = onLong ?: { a.songMenu(ref) })
            .padding(start = 16.dp, end = 4.dp, top = 7.dp, bottom = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        StationCover(st, 46.dp, shape = RoundedCornerShape(10.dp))
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(s.title, color = p.text, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(
                listOf(s.artist, s.stationName).filter { it.isNotBlank() }.joinToString(" · "),
                color = p.text2, style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
        }
        IconBtn(R.drawable.ic_ytplay, { a.playOnYt(s.artist, s.title) }, tint = p.text2, modifier = Modifier.testTag("heard-yt"))
        IconBtn(R.drawable.ic_starf, { Graph.library.unstar(s.key) })
    }
    Spacer(Modifier.height(0.dp))
}
