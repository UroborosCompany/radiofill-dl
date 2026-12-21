package com.radiofill.dl.ui.yt

import android.content.Intent
import android.widget.Toast
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.radiofill.dl.Graph
import com.radiofill.dl.R
import com.radiofill.dl.feature.youtube.Track
import com.radiofill.dl.ui.AppActions
import com.radiofill.dl.ui.MenuRow
import com.radiofill.dl.ui.Page
import com.radiofill.dl.ui.theme.LocalPalette
import kotlinx.coroutines.launch

/** Что ещё можно сделать с треком в этом месте (убрать из плейлиста / истории). */
data class TrackCtx(val removeLabel: Int = 0, val onRemove: (() -> Unit)? = null, val inQueue: Boolean = false)

fun toast(ctx: android.content.Context, text: String) = Toast.makeText(ctx, text, Toast.LENGTH_SHORT).show()

/** Меню трека (⋮ или долгое нажатие). */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TrackMenuSheet(t: Track, a: AppActions, ctxOpts: TrackCtx, onDismiss: () -> Unit) {
    val p = LocalPalette.current
    val ctx = LocalContext.current
    val liked by Graph.ytLibrary.likedIds.collectAsStateWithLifecycle()
    val isLiked = t.videoId in liked
    var pickPlaylist by remember { mutableStateOf(false) }
    val none: @Composable () -> Unit = {}

    if (!pickPlaylist) ModalBottomSheet(onDismissRequest = onDismiss, containerColor = p.sheet) {
        Column(Modifier.verticalScroll(rememberScrollState()).padding(bottom = 16.dp)) {
            Row(Modifier.padding(horizontal = 16.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                Cover(t.thumbOrDefault, 48.dp, t.videoId, shape = RoundedCornerShape(6.dp))
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text(t.title, color = p.text, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(listOf(t.artist, t.album).filter { it.isNotBlank() }.joinToString(" · "), color = p.text2, style = MaterialTheme.typography.bodySmall, maxLines = 1)
                }
            }
            Spacer(Modifier.height(8.dp))
            if (!ctxOpts.inQueue) {
                MenuRow(R.drawable.ic_next, stringResource(R.string.play_next), onClick = {
                    a.player.playNext(listOf(t)); toast(ctx, ctx.getString(R.string.added_next)); onDismiss()
                }, trailing = none)
                MenuRow(R.drawable.ic_queue, stringResource(R.string.add_to_queue), onClick = {
                    a.player.addToQueue(listOf(t)); toast(ctx, ctx.getString(R.string.added_queue)); onDismiss()
                }, trailing = none)
            }
            MenuRow(R.drawable.ic_infinity, stringResource(R.string.start_mix), onClick = { a.player.startMix(t); onDismiss() }, trailing = none)
            MenuRow(
                if (isLiked) R.drawable.ic_heartf else R.drawable.ic_heart,
                stringResource(if (isLiked) R.string.unlike_track else R.string.like_track),
                onClick = { Graph.ytLibrary.toggleLike(t); onDismiss() }, trailing = none,
            )
            MenuRow(R.drawable.ic_plus, stringResource(R.string.add_to_playlist), onClick = { pickPlaylist = true }, trailing = none)
            if (t.albumId.isNotBlank()) {
                MenuRow(R.drawable.ic_note, stringResource(R.string.go_to_album), onClick = { onDismiss(); a.open(Page.YtAlbum(t.albumId, t.album)) }, trailing = none)
            }
            if (t.artistId.isNotBlank()) {
                MenuRow(R.drawable.ic_mic, stringResource(R.string.go_to_artist), onClick = { onDismiss(); a.open(Page.YtArtist(t.artistId, t.artist)) }, trailing = none)
            }
            MenuRow(R.drawable.ic_share, stringResource(R.string.share), onClick = {
                val text = listOf(t.artist, t.title).filter { it.isNotBlank() }.joinToString(" — ") + "\n" + t.url
                runCatching { ctx.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text), null)) }
                onDismiss()
            }, trailing = none)
            if (ctxOpts.onRemove != null && ctxOpts.removeLabel != 0) {
                MenuRow(R.drawable.ic_x, stringResource(ctxOpts.removeLabel), onClick = { ctxOpts.onRemove.invoke(); onDismiss() }, trailing = none)
            }
        }
    }
    if (pickPlaylist) AddToPlaylistSheet(listOf(t), onDismiss = { pickPlaylist = false; onDismiss() })
}

/** Выбор своего плейлиста (или новый) для треков. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AddToPlaylistSheet(tracks: List<Track>, onDismiss: () -> Unit) {
    val p = LocalPalette.current
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val lists by Graph.ytLibrary.playlists.collectAsStateWithLifecycle()
    var newName by remember { mutableStateOf(false) }
    ModalBottomSheet(onDismissRequest = onDismiss, containerColor = p.sheet) {
        Column(Modifier.verticalScroll(rememberScrollState()).padding(bottom = 16.dp)) {
            Text(stringResource(R.string.add_to_playlist), color = p.text, style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(16.dp, 4.dp, 16.dp, 8.dp))
            MenuRow(R.drawable.ic_plus, stringResource(R.string.new_playlist), onClick = { newName = true }, iconBg = Color(0xFF5A7F8C), trailing = {})
            lists.forEach { pl ->
                MenuRow(R.drawable.ic_list, pl.name, pluralStringResource(R.plurals.n_tracks, pl.count, pl.count), onClick = {
                    Graph.ytLibrary.addToPlaylist(pl.id, tracks)
                    toast(ctx, ctx.getString(R.string.added_to_playlist, pl.name))
                    onDismiss()
                }, iconBg = Color(0xFF6E737C), trailing = {})
            }
        }
    }
    if (newName) NameDialog(stringResource(R.string.new_playlist), "", stringResource(R.string.create), onDismiss = { newName = false }) { name ->
        scope.launch {
            Graph.ytLibrary.createPlaylist(name, tracks)
            toast(ctx, ctx.getString(R.string.added_to_playlist, name))
            newName = false
            onDismiss()
        }
    }
}

@Composable
fun NameDialog(title: String, initial: String, okText: String, label: String = "", onDismiss: () -> Unit, onOk: (String) -> Unit) {
    val p = LocalPalette.current
    var text by remember { mutableStateOf(initial) }
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = p.sheet,
        title = { Text(title, color = p.text) },
        text = {
            OutlinedTextField(
                value = text, onValueChange = { text = it }, singleLine = true,
                label = { Text(label.ifBlank { stringResource(R.string.playlist_name) }) },
                colors = OutlinedTextFieldDefaults.colors(
                    focusedTextColor = p.text, unfocusedTextColor = p.text, focusedBorderColor = p.text2, unfocusedBorderColor = p.track,
                    focusedLabelColor = p.text2, unfocusedLabelColor = p.text2, cursorColor = p.text,
                ),
            )
        },
        confirmButton = { TextButton({ if (text.isNotBlank()) onOk(text.trim()) }, enabled = text.isNotBlank()) { Text(okText, color = p.text) } },
        dismissButton = { TextButton(onDismiss) { Text(stringResource(R.string.cancel), color = p.text2) } },
    )
}
