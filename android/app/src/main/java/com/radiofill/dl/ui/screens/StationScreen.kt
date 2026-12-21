package com.radiofill.dl.ui.screens

import android.content.Intent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.radiofill.dl.Graph
import com.radiofill.dl.R
import com.radiofill.dl.core.data.Station
import com.radiofill.dl.core.player.PlaybackState
import com.radiofill.dl.feature.radio.Metadata
import com.radiofill.dl.ui.AppActions
import com.radiofill.dl.ui.FormatBadge
import com.radiofill.dl.ui.IconBtn
import com.radiofill.dl.ui.PillButton
import com.radiofill.dl.ui.ScreenHeader
import com.radiofill.dl.ui.SectionTitle
import com.radiofill.dl.ui.StationCover
import com.radiofill.dl.ui.theme.LocalPalette

@Composable
fun StationScreen(st: Station, a: AppActions) {
    val p = LocalPalette.current
    val ctx = LocalContext.current
    val favUuids by Graph.library.favoriteUuids.collectAsStateWithLifecycle()
    val now by PlaybackState.now.collectAsStateWithLifecycle()
    val songsFlow = remember(st.uuid) { Graph.library.songsForStation(st.uuid) }
    val songs by songsFlow.collectAsStateWithLifecycle(emptyList())
    val starred by Graph.library.starredKeys.collectAsStateWithLifecycle()
    val isFav = st.uuid in favUuids
    val playingThis = now.station?.uuid == st.uuid && now.playWhenReady

    LazyColumn(contentPadding = PaddingValues(bottom = 16.dp)) {
        item {
            ScreenHeader("", onBack = a.back) {
                IconBtn(R.drawable.ic_share, {
                    val text = listOf(st.name, st.homepage.ifBlank { st.url }).filter { it.isNotBlank() }.joinToString("\n")
                    ctx.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text), null))
                })
            }
        }
        item {
            Column(Modifier.fillMaxWidth().padding(horizontal = 24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                StationCover(st, 180.dp, shape = RoundedCornerShape(20.dp))
                Spacer(Modifier.height(14.dp))
                Text(st.name, color = p.text, style = MaterialTheme.typography.headlineMedium, textAlign = TextAlign.Center)
                Spacer(Modifier.height(4.dp))
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    val meta = listOf(st.country, st.language).filter { it.isNotBlank() }.joinToString(" · ")
                    if (meta.isNotBlank()) Text(meta, color = p.text2, style = MaterialTheme.typography.bodyMedium)
                    FormatBadge(st.formatBadge)
                }
                if (st.tags.isNotEmpty()) {
                    Spacer(Modifier.height(4.dp))
                    Text(st.tags.joinToString(", "), color = p.text2, style = MaterialTheme.typography.bodySmall, textAlign = TextAlign.Center)
                }
                Spacer(Modifier.height(16.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                    PillButton(
                        stringResource(if (playingThis) R.string.pause else R.string.play),
                        { if (now.station?.uuid == st.uuid) a.player.toggle() else a.play(st) },
                        icon = if (playingThis) R.drawable.ic_pause else R.drawable.ic_play,
                    )
                    PillButton(
                        stringResource(if (isFav) R.string.in_my_stations else R.string.add_to_my_stations_short),
                        { Graph.library.toggleFavorite(st) },
                        icon = if (isFav) R.drawable.ic_starf else R.drawable.ic_star, primary = false,
                    )
                }
                if (st.homepage.isNotBlank()) {
                    Spacer(Modifier.height(6.dp))
                    PillButton(st.homepage.toUri().host ?: st.homepage, {
                        runCatching { ctx.startActivity(Intent(Intent.ACTION_VIEW, st.homepage.toUri())) }
                    }, icon = R.drawable.ic_globe, primary = false)
                }
            }
        }
        item { SectionTitle(stringResource(R.string.recent_songs)) }
        if (songs.isEmpty()) {
            item {
                Text(stringResource(R.string.recent_songs_empty), color = p.text2, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(horizontal = 16.dp))
            }
        }
        items(songs, key = { it.id }) { s -> SongRow(s, Metadata.songKey(s.artist, s.title) in starred, showStation = false, onClick = { a.songMenu(s.ref().copy(station = st)) }) }
    }
}
