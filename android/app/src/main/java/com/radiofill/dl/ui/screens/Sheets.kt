package com.radiofill.dl.ui.screens

import android.content.ClipData
import android.content.Intent
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.toClipEntry
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.radiofill.dl.Graph
import com.radiofill.dl.R
import com.radiofill.dl.core.data.Station
import com.radiofill.dl.feature.radio.StreamResolver
import com.radiofill.dl.ui.AppActions
import com.radiofill.dl.ui.MenuRow
import com.radiofill.dl.ui.Page
import com.radiofill.dl.ui.StationCover
import com.radiofill.dl.ui.theme.LocalPalette
import kotlinx.coroutines.launch
import java.util.UUID

/** Меню станции по долгому нажатию. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun StationMenuSheet(st: Station, a: AppActions, onDismiss: () -> Unit, inMyStations: Boolean = false) {
    val p = LocalPalette.current
    val ctx = LocalContext.current
    val clipboard = LocalClipboard.current
    val scope = rememberCoroutineScope()
    val favUuids by Graph.library.favoriteUuids.collectAsStateWithLifecycle()
    val groups by Graph.library.groups.collectAsStateWithLifecycle()
    val isFav = st.uuid in favUuids
    var groupPicker by remember { mutableStateOf(false) }

    ModalBottomSheet(onDismissRequest = onDismiss, containerColor = p.sheet) {
        Column(Modifier.verticalScroll(rememberScrollState()).padding(bottom = 16.dp)) {
            Row(Modifier.padding(horizontal = 16.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                StationCover(st, 48.dp)
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text(st.name, color = p.text, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(stationSub(st).ifBlank { st.formatBadge }, color = p.text2, style = MaterialTheme.typography.bodySmall, maxLines = 1)
                }
            }
            Spacer(Modifier.height(8.dp))
            MenuRow(R.drawable.ic_play, stringResource(R.string.play), onClick = { a.play(st); onDismiss() }, trailing = {})
            MenuRow(
                if (isFav) R.drawable.ic_starf else R.drawable.ic_star,
                stringResource(if (isFav) R.string.remove_from_my_stations else R.string.add_to_my_stations),
                onClick = { Graph.library.toggleFavorite(st); onDismiss() }, trailing = {},
            )
            if (isFav) {
                MenuRow(R.drawable.ic_list, stringResource(R.string.move_to_group), onClick = { groupPicker = true }, trailing = {})
                if (inMyStations) {
                    MenuRow(R.drawable.ic_down, stringResource(R.string.move_up), onClick = { Graph.library.move(st.uuid, -1); onDismiss() }, trailing = {})
                    MenuRow(R.drawable.ic_down, stringResource(R.string.move_down), onClick = { Graph.library.move(st.uuid, 1); onDismiss() }, trailing = {})
                }
            }
            MenuRow(R.drawable.ic_info, stringResource(R.string.station_page), onClick = { a.open(Page.StationPage(st)); onDismiss() }, trailing = {})
            if (st.homepage.isNotBlank()) {
                MenuRow(R.drawable.ic_globe, stringResource(R.string.open_homepage), subtitle = st.homepage, onClick = {
                    runCatching { ctx.startActivity(Intent(Intent.ACTION_VIEW, st.homepage.toUri())) }
                    onDismiss()
                }, trailing = {})
            }
            MenuRow(R.drawable.ic_share, stringResource(R.string.share), onClick = {
                val text = listOf(st.name, st.homepage.ifBlank { st.url }).filter { it.isNotBlank() }.joinToString("\n")
                ctx.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text), null))
                onDismiss()
            }, trailing = {})
            MenuRow(R.drawable.ic_save, stringResource(R.string.copy_stream_link), onClick = {
                scope.launch { clipboard.setClipEntry(ClipData.newPlainText("url", st.url).toClipEntry()) }
                Toast.makeText(ctx, R.string.copied, Toast.LENGTH_SHORT).show()
                onDismiss()
            }, trailing = {})
        }
    }

    if (groupPicker) {
        AlertDialog(
            onDismissRequest = { groupPicker = false },
            containerColor = p.sheet,
            title = { Text(stringResource(R.string.move_to_group), color = p.text) },
            text = {
                Column {
                    TextButton({ Graph.library.setGroup(st.uuid, null); groupPicker = false; onDismiss() }) {
                        Text(stringResource(R.string.no_group), color = p.text)
                    }
                    groups.forEach { g ->
                        TextButton({ Graph.library.setGroup(st.uuid, g.id); groupPicker = false; onDismiss() }) { Text(g.name, color = p.text) }
                    }
                    if (groups.isEmpty()) Text(stringResource(R.string.no_groups_hint), color = p.text2, style = MaterialTheme.typography.bodySmall)
                }
            },
            confirmButton = { TextButton({ groupPicker = false }) { Text(stringResource(R.string.cancel), color = p.text2) } },
        )
    }
}

/** «+» — своя станция по ссылке (поток или плейлист M3U/PLS). */
@Composable
fun AddStationDialog(a: AppActions, onDismiss: () -> Unit) {
    val p = LocalPalette.current
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var url by remember { mutableStateOf("") }
    var name by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val colors = OutlinedTextFieldDefaults.colors(
        focusedTextColor = p.text, unfocusedTextColor = p.text, focusedBorderColor = p.text2, unfocusedBorderColor = p.track,
        focusedLabelColor = p.text2, unfocusedLabelColor = p.text2, cursorColor = p.text,
    )
    AlertDialog(
        onDismissRequest = { if (!busy) onDismiss() },
        containerColor = p.sheet,
        title = { Text(stringResource(R.string.add_station_title), color = p.text) },
        text = {
            Column {
                Text(stringResource(R.string.add_station_text), color = p.text2, style = MaterialTheme.typography.bodySmall)
                Spacer(Modifier.height(10.dp))
                OutlinedTextField(url, { url = it; error = null }, label = { Text(stringResource(R.string.stream_url)) }, singleLine = true, colors = colors, modifier = Modifier.fillMaxWidth())
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(name, { name = it }, label = { Text(stringResource(R.string.station_name_optional)) }, singleLine = true, colors = colors, modifier = Modifier.fillMaxWidth())
                error?.let { Spacer(Modifier.height(8.dp)); Text(it, color = p.red, style = MaterialTheme.typography.bodySmall) }
                if (busy) { Spacer(Modifier.height(8.dp)); Text(stringResource(R.string.checking_link), color = p.text2, style = MaterialTheme.typography.bodySmall) }
            }
        },
        confirmButton = {
            TextButton(enabled = !busy && url.isNotBlank(), onClick = {
                if (StreamResolver.normalizeUrl(url) == null) { error = ctx.getString(R.string.bad_link); return@TextButton }
                busy = true
                scope.launch {
                    try {
                        val r = Graph.resolver.resolve(url)
                        val st = Station(
                            uuid = Station.CUSTOM_PREFIX + UUID.randomUUID().toString(),
                            name = name.trim().ifBlank { r.name.ifBlank { r.url.toUri().host ?: ctx.getString(R.string.my_station) } },
                            url = r.url, codec = r.codec, hls = r.hls,
                        )
                        Graph.library.addFavorite(st)
                        a.play(st)
                        onDismiss()
                    } catch (e: Exception) {
                        error = ctx.getString(R.string.link_failed, e.message ?: "")
                    } finally {
                        busy = false
                    }
                }
            }) { Text(stringResource(R.string.add), color = p.text) }
        },
        dismissButton = { TextButton({ onDismiss() }, enabled = !busy) { Text(stringResource(R.string.cancel), color = p.text2) } },
    )
}

/** Диалог ввода текста (название группы и т. п.). */
@Composable
fun TextInputDialog(title: String, initial: String, onDismiss: () -> Unit, onOk: (String) -> Unit) {
    val p = LocalPalette.current
    var v by remember { mutableStateOf(initial) }
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = p.sheet,
        title = { Text(title, color = p.text) },
        text = {
            OutlinedTextField(
                v, { v = it }, singleLine = true,
                colors = OutlinedTextFieldDefaults.colors(focusedTextColor = p.text, unfocusedTextColor = p.text, focusedBorderColor = p.text2, unfocusedBorderColor = p.track, cursorColor = p.text),
                modifier = Modifier.fillMaxWidth().background(p.sheet, RoundedCornerShape(4.dp)),
            )
        },
        confirmButton = { TextButton({ if (v.isNotBlank()) { onOk(v.trim()); onDismiss() } }) { Text(stringResource(R.string.ok), color = p.text) } },
        dismissButton = { TextButton(onDismiss) { Text(stringResource(R.string.cancel), color = p.text2) } },
    )
}

/** Меню песни из эфира: «Включить на YouTube», поиск, ☆, станция, копировать, поделиться (ТЗ §8). */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SongMenuSheet(r: com.radiofill.dl.ui.SongRef, a: AppActions, onDismiss: () -> Unit) {
    val p = LocalPalette.current
    val ctx = LocalContext.current
    val clipboard = LocalClipboard.current
    val scope = rememberCoroutineScope()
    val starredKeys by Graph.library.starredKeys.collectAsStateWithLifecycle()
    val key = com.radiofill.dl.feature.radio.Metadata.songKey(r.artist, r.title)
    val starred = key in starredKeys
    val name = listOf(r.artist, r.title).filter { it.isNotBlank() }.joinToString(" — ")
    ModalBottomSheet(onDismissRequest = onDismiss, containerColor = p.sheet) {
        Column(Modifier.verticalScroll(rememberScrollState()).padding(bottom = 16.dp).testTag("song-menu")) {
            Column(Modifier.padding(horizontal = 16.dp, vertical = 4.dp)) {
                Text(r.title, color = p.text, style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                Text(
                    listOf(r.artist, r.station?.name ?: r.stationName).filter { it.isNotBlank() }.joinToString(" · "),
                    color = p.text2, style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
            }
            Spacer(Modifier.height(8.dp))
            MenuRow(R.drawable.ic_ytplay, stringResource(R.string.play_on_yt), onClick = { onDismiss(); a.playOnYt(r.artist, r.title) }, trailing = {})
            MenuRow(R.drawable.ic_search, stringResource(R.string.find_on_yt), onClick = { onDismiss(); a.search(listOf(r.artist, r.title).filter { it.isNotBlank() }.joinToString(" ")) }, trailing = {})
            MenuRow(
                if (starred) R.drawable.ic_starf else R.drawable.ic_star,
                stringResource(if (starred) R.string.unstar_song else R.string.star_song),
                onClick = {
                    if (starred) Graph.library.unstar(key) else Graph.library.star(r.artist, r.title, r.raw.ifBlank { name }, r.station)
                    onDismiss()
                }, trailing = {},
            )
            r.station?.takeIf { it.url.isNotBlank() }?.let { st ->
                MenuRow(R.drawable.ic_radio, stringResource(R.string.listen_station), subtitle = st.name, onClick = { onDismiss(); a.play(st) }, trailing = {})
            }
            MenuRow(R.drawable.ic_save, stringResource(R.string.copy_song_name), onClick = {
                scope.launch { clipboard.setClipEntry(ClipData.newPlainText("song", name).toClipEntry()) }
                Toast.makeText(ctx, R.string.copied, Toast.LENGTH_SHORT).show()
                onDismiss()
            }, trailing = {})
            MenuRow(R.drawable.ic_share, stringResource(R.string.share), onClick = {
                ctx.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, name), null))
                onDismiss()
            }, trailing = {})
        }
    }
}
