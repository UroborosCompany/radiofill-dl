package com.radiofill.dl.ui.player

import android.content.ClipData
import android.content.Intent
import android.widget.Toast
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.toClipEntry
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.radiofill.dl.Graph
import com.radiofill.dl.R
import com.radiofill.dl.ui.screens.RecButton
import com.radiofill.dl.core.data.Settings
import com.radiofill.dl.core.player.AppVolume
import com.radiofill.dl.core.player.PlaybackState
import com.radiofill.dl.feature.radio.Metadata
import com.radiofill.dl.ui.AppActions
import com.radiofill.dl.ui.EmptyState
import com.radiofill.dl.ui.Ic
import com.radiofill.dl.ui.IconBtn
import com.radiofill.dl.ui.Page
import com.radiofill.dl.ui.PillButton
import com.radiofill.dl.ui.PlayPause
import com.radiofill.dl.ui.StationCover
import com.radiofill.dl.ui.screens.SongRow
import com.radiofill.dl.ui.subtitleOf
import com.radiofill.dl.ui.theme.LocalPalette
import com.radiofill.dl.ui.theme.tintFor
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

/** Полноэкранный плеер: виды «Обложка / Текст / Недавние песни», точная громкость. */
@Composable
fun FullPlayer(a: AppActions, onClose: () -> Unit) {
    val p = LocalPalette.current
    val ctx = LocalContext.current
    val clipboard = LocalClipboard.current
    val scope = rememberCoroutineScope()
    val now by PlaybackState.now.collectAsStateWithLifecycle()
    val starred by Graph.library.starredKeys.collectAsStateWithLifecycle()
    val st = now.station ?: return
    var view by remember { mutableIntStateOf(0) }
    var menu by remember { mutableStateOf(false) }
    var eqOpen by remember { mutableStateOf(false) }
    var recTimer by remember { mutableStateOf(false) }
    val eqUi by Graph.eq.ui.collectAsStateWithLifecycle()
    var dragY by remember { mutableFloatStateOf(0f) }
    val isStarred = now.songKey.isNotEmpty() && now.songKey in starred
    val tint = tintFor(st.name)
    val blur by remember { Graph.settings.values }.collectAsStateWithLifecycle()
    androidx.compose.runtime.DisposableEffect(Unit) {
        Graph.lyrics.playerOpen = true
        onDispose { Graph.lyrics.playerOpen = false }
    }

    Box(
        Modifier
            .fillMaxSize()
            .offset { IntOffset(0, dragY.coerceAtLeast(0f).roundToInt()) }
            .background(Brush.verticalGradient(listOf(tint.copy(alpha = 0.35f).compositeOver(p.bg1), p.bg2)))
            .pointerInput(Unit) { detectTapGestures { } }   // не пропускать нажатия под плеер
            .statusBarsPadding()
            .navigationBarsPadding(),
    ) {
        if (view == 1 && blur[Settings.LYRICS_BLUR] as? Boolean != false) BlurredCover(st.favicon)
        Column(Modifier.fillMaxSize()) {
            // ---------- шапка: свайп вниз закрывает ----------
            Row(
                Modifier.fillMaxWidth().height(56.dp).padding(horizontal = 4.dp)
                    .pointerInput(Unit) {
                        detectVerticalDragGestures(
                            onDragEnd = { if (dragY > 160f) onClose(); dragY = 0f },
                            onDragCancel = { dragY = 0f },
                        ) { _, d -> dragY += d }
                    },
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconBtn(R.drawable.ic_down, onClose)
                Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(st.name, color = p.text, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(
                        listOf(stringResource(R.string.radio_word), st.formatBadge).filter { it.isNotBlank() }.joinToString(" · "),
                        color = p.text2, fontSize = 11.5.sp, maxLines = 1,
                    )
                }
                RecognizeButton()
                IconBtn(
                    if (eqUi.isActive) R.drawable.ic_eqbars else R.drawable.ic_eq, { eqOpen = true },
                    tint = if (eqUi.isActive) p.text else p.text2, modifier = Modifier.testTag("eq_button"),
                )
                Box {
                    IconBtn(R.drawable.ic_more, { menu = true })
                    DropdownMenu(menu, { menu = false }) {
                        DropdownMenuItem({ Text(stringResource(R.string.station_page)) }, onClick = { menu = false; a.open(Page.StationPage(st)) })
                        if (now.hasSong) {
                            DropdownMenuItem({ Text(stringResource(R.string.play_on_yt)) }, onClick = { menu = false; a.playOnYt(now.artist, now.title) })
                        }
                        DropdownMenuItem({ Text(stringResource(R.string.rec_timer)) }, onClick = { menu = false; recTimer = true })
                        DropdownMenuItem({ Text(stringResource(R.string.share)) }, onClick = {
                            menu = false
                            val text = if (now.hasSong) listOf(now.artist, now.title).filter { it.isNotBlank() }.joinToString(" — ") + " (${st.name})" else st.name
                            ctx.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text), null))
                        })
                        if (now.hasSong) {
                            DropdownMenuItem({ Text(stringResource(R.string.copy_song_name)) }, onClick = {
                                menu = false
                                val text = listOf(now.artist, now.title).filter { it.isNotBlank() }.joinToString(" — ")
                                scope.launch { clipboard.setClipEntry(ClipData.newPlainText("song", text).toClipEntry()) }
                                Toast.makeText(ctx, R.string.copied, Toast.LENGTH_SHORT).show()
                            })
                        }
                        DropdownMenuItem(
                            { Text(stringResource(if (Graph.library.isFavorite(st.uuid)) R.string.remove_from_my_stations else R.string.add_to_my_stations)) },
                            onClick = { menu = false; Graph.library.toggleFavorite(st) },
                        )
                        DropdownMenuItem({ Text(stringResource(R.string.stop)) }, onClick = { menu = false; a.player.stop() })
                    }
                }
            }

            // ---------- содержимое ----------
            Box(Modifier.weight(1f).fillMaxWidth()) {
                when (view) {
                    0 -> BoxWithConstraints(Modifier.fillMaxSize().padding(horizontal = 24.dp, vertical = 8.dp), contentAlignment = Alignment.Center) {
                        val side = minOf(maxWidth, maxHeight)
                        StationCover(st, side, shape = RoundedCornerShape(18.dp))
                    }
                    1 -> LyricsPane(a)
                    else -> RecentSongs(st, a)
                }
            }

            // ---------- песня ----------
            Row(Modifier.fillMaxWidth().padding(start = 24.dp, end = 12.dp, top = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(
                        if (now.hasSong) now.title else st.name, color = p.text, fontSize = 21.sp, fontWeight = FontWeight.Bold,
                        maxLines = 2, overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        subtitleOf(now.artist, st.name, now.hasSong, now.error, now.reconnectAttempt),
                        color = if (now.error != null) p.red else p.text2, fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    )
                }
                if (now.hasSong) {
                    IconBtn(if (isStarred) R.drawable.ic_starf else R.drawable.ic_star, { Graph.library.toggleStarCurrent() }, size = 24.dp)
                }
            }

            // ---------- вкладки видов ----------
            Row(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 10.dp), horizontalArrangement = Arrangement.SpaceEvenly) {
                listOf(R.string.view_cover, R.string.view_lyrics, R.string.view_recent).forEachIndexed { i, label ->
                    Text(
                        stringResource(label),
                        color = if (view == i) p.text else p.text2,
                        fontSize = 12.5.sp, fontWeight = if (view == i) FontWeight.Bold else FontWeight.Medium,
                        modifier = Modifier.clip(RoundedCornerShape(14.dp)).background(if (view == i) p.hl else androidx.compose.ui.graphics.Color.Transparent)
                            .clickable { view = i }.padding(horizontal = 14.dp, vertical = 6.dp),
                    )
                }
            }

            // ---------- кнопки ----------
            Box(Modifier.fillMaxWidth().padding(vertical = 4.dp), contentAlignment = Alignment.Center) {
                if (now.error != null && now.reconnectAttempt == 0) {
                    PillButton(stringResource(R.string.retry), { a.player.retry() }, icon = R.drawable.ic_rep)
                } else {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly, verticalAlignment = Alignment.CenterVertically) {
                        RecButton(st, a, Modifier.width(88.dp))
                        PlayPause(now.playWhenReady, now.isBuffering && now.playWhenReady, size = 68.dp, filled = true) { a.player.toggle() }
                        Box(Modifier.width(88.dp), contentAlignment = Alignment.Center) {
                            IconBtn(
                                R.drawable.ic_ytplay, { com.radiofill.dl.feature.youtube.RadioToYt.playCurrent(a.player) { a.search(it) } },
                                size = 26.dp, box = 52.dp, modifier = Modifier.testTag("player-yt"),
                                tint = if (now.hasSong) p.text else p.dim,
                            )
                        }
                    }
                }
            }

            // ---------- громкость ----------
            VolumeRow(Modifier.padding(start = 12.dp, end = 16.dp, top = 8.dp, bottom = 18.dp))
        }
    }
    if (eqOpen) EqSheet(onDismiss = { eqOpen = false })
    RecognizeSheet(a, onLyrics = { view = 1 })
    if (recTimer) com.radiofill.dl.ui.screens.RecTimerSheet(st, onDismiss = { recTimer = false })
}

@Composable
private fun RecentSongs(st: com.radiofill.dl.core.data.Station, a: AppActions) {
    val uuid = st.uuid
    val flow = remember(uuid) { Graph.library.songsForStation(uuid) }
    val songs by flow.collectAsStateWithLifecycle(emptyList())
    val starred by Graph.library.starredKeys.collectAsStateWithLifecycle()
    if (songs.isEmpty()) {
        EmptyState(R.drawable.ic_note, stringResource(R.string.recent_songs_empty))
        return
    }
    LazyColumn(Modifier.fillMaxSize()) {
        items(songs, key = { it.id }) { s -> SongRow(s, Metadata.songKey(s.artist, s.title) in starred, showStation = false, onClick = { a.songMenu(com.radiofill.dl.ui.SongRef(s.artist, s.title, s.raw, st, s.stationName)) }) }
    }
}

/** Точная громкость приложения: −/+ по 1 % (долгое нажатие — 0,5 %), ползунок, тап по числу — ввод значения. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun VolumeRow(modifier: Modifier = Modifier) {
    val p = LocalPalette.current
    val vol by AppVolume.volume.collectAsStateWithLifecycle()
    val muted by AppVolume.muted.collectAsStateWithLifecycle()
    var input by remember { mutableStateOf(false) }

    fun set(v: Double, save: Boolean = true) {
        AppVolume.volume.value = AppVolume.round(v)
        if (AppVolume.muted.value && v > 0) { AppVolume.muted.value = false; Graph.settings.set(Settings.MUTED, false) }
        if (save) Graph.settings.set(Settings.VOLUME, AppVolume.volume.value)
    }

    Row(modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        IconBtn(
            if (muted || vol == 0.0) R.drawable.ic_vol1 else R.drawable.ic_vol2,
            { AppVolume.muted.value = !muted; Graph.settings.set(Settings.MUTED, !muted) },
            tint = if (muted) p.red else p.text, size = 20.dp, box = 40.dp,
        )
        Box(
            Modifier.size(40.dp).clip(CircleShape).combinedClickable(onClick = { set(vol - AppVolume.STEP) }, onLongClick = { set(vol - AppVolume.FINE_STEP) }),
            contentAlignment = Alignment.Center,
        ) { Ic(R.drawable.ic_minus, size = 18.dp) }
        FineSlider(
            value = (vol / 100.0).toFloat(),
            dimmed = muted,
            onChange = { set(it * 100.0, save = false) },
            onDone = { Graph.settings.set(Settings.VOLUME, AppVolume.volume.value) },
            modifier = Modifier.weight(1f),
        )
        Box(
            Modifier.size(40.dp).clip(CircleShape).combinedClickable(onClick = { set(vol + AppVolume.STEP) }, onLongClick = { set(vol + AppVolume.FINE_STEP) }),
            contentAlignment = Alignment.Center,
        ) { Ic(R.drawable.ic_plus, size = 18.dp) }
        Text(
            AppVolume.label(vol), color = if (muted) p.text2 else p.text, fontSize = 13.sp, fontWeight = FontWeight.SemiBold,
            textAlign = TextAlign.End,
            modifier = Modifier.width(58.dp).clip(RoundedCornerShape(8.dp)).clickable { input = true }.padding(vertical = 8.dp),
        )
    }

    if (input) VolumeInputDialog(vol, onDismiss = { input = false }) { set(it); input = false }
}

@Composable
private fun FineSlider(value: Float, dimmed: Boolean, onChange: (Float) -> Unit, onDone: () -> Unit, modifier: Modifier = Modifier) {
    val p = LocalPalette.current
    var widthPx by remember { mutableFloatStateOf(1f) }
    val density = LocalDensity.current
    Box(
        modifier
            .height(40.dp)
            .padding(horizontal = 8.dp)
            .pointerInput(Unit) {
                detectTapGestures { o -> onChange((o.x / size.width).coerceIn(0f, 1f)); onDone() }
            }
            .pointerInput(Unit) {
                detectHorizontalDragGestures(onDragEnd = onDone) { change, _ ->
                    onChange((change.position.x / size.width).coerceIn(0f, 1f))
                }
            },
        contentAlignment = Alignment.CenterStart,
    ) {
        Box(
            Modifier.fillMaxWidth().height(4.dp).clip(RoundedCornerShape(2.dp)).background(p.track),
        )
        Box(
            Modifier.fillMaxWidth(value.coerceIn(0f, 1f)).height(4.dp).clip(RoundedCornerShape(2.dp))
                .background(if (dimmed) Brush.horizontalGradient(listOf(p.text2, p.text2)) else p.fill),
        )
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            widthPx = with(density) { maxWidth.toPx() }
            val x = maxWidth * value.coerceIn(0f, 1f) - 8.dp
            Box(Modifier.offset(x = x).size(16.dp).clip(CircleShape).background(if (dimmed) p.text2 else p.btn))
        }
    }
}

@Composable
private fun VolumeInputDialog(current: Double, onDismiss: () -> Unit, onOk: (Double) -> Unit) {
    val p = LocalPalette.current
    var text by remember { mutableStateOf(AppVolume.label(current).removeSuffix(" %").replace(',', '.')) }
    val parsed = text.replace(',', '.').trim().toDoubleOrNull()?.takeIf { it in 0.0..100.0 }
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = p.sheet,
        title = { Text(stringResource(R.string.volume_input_title), color = p.text) },
        text = {
            Column {
                Text(stringResource(R.string.volume_input_hint), color = p.text2, style = MaterialTheme.typography.bodySmall)
                Spacer(Modifier.height(10.dp))
                OutlinedTextField(
                    text, { text = it }, singleLine = true, suffix = { Text("%", color = p.text2) },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                    isError = parsed == null,
                    colors = OutlinedTextFieldDefaults.colors(focusedTextColor = p.text, unfocusedTextColor = p.text, focusedBorderColor = p.text2, unfocusedBorderColor = p.track, cursorColor = p.text),
                )
            }
        },
        confirmButton = { TextButton({ parsed?.let(onOk) }, enabled = parsed != null) { Text(stringResource(R.string.ok), color = p.text) } },
        dismissButton = { TextButton(onDismiss) { Text(stringResource(R.string.cancel), color = p.text2) } },
    )
}
