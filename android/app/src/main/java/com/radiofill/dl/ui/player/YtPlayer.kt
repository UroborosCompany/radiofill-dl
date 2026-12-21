package com.radiofill.dl.ui.player

import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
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
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SwipeToDismissBox
import androidx.compose.material3.SwipeToDismissBoxValue
import androidx.compose.material3.Text
import androidx.compose.material3.rememberSwipeToDismissBoxState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.media3.common.Player
import com.radiofill.dl.Graph
import com.radiofill.dl.R
import com.radiofill.dl.core.player.PlaybackState
import com.radiofill.dl.feature.youtube.Track
import com.radiofill.dl.ui.AppActions
import com.radiofill.dl.ui.EmptyState
import com.radiofill.dl.ui.Ic
import com.radiofill.dl.ui.IconBtn
import com.radiofill.dl.ui.Page
import com.radiofill.dl.ui.PillButton
import com.radiofill.dl.ui.PlayPause
import com.radiofill.dl.ui.theme.LocalPalette
import com.radiofill.dl.ui.theme.tintFor
import com.radiofill.dl.ui.yt.Cover
import com.radiofill.dl.ui.yt.TrackCtx
import com.radiofill.dl.ui.yt.TrackRow
import com.radiofill.dl.ui.yt.toast
import kotlinx.coroutines.delay
import sh.calvin.reorderable.ReorderableItem
import sh.calvin.reorderable.rememberReorderableLazyListState
import kotlin.math.roundToInt

/** «3:07», «1:02:03». */
fun fmtMs(ms: Long): String = Track.fmtDuration((ms / 1000).toInt()).ifEmpty { "0:00" }

/** Позиция / длительность / буфер — опрос контроллера, пока экран виден. */
@Composable
fun rememberProgress(a: AppActions, periodMs: Long = 250): Triple<Long, Long, Long> {
    var pos by remember { mutableLongStateOf(0L) }
    var dur by remember { mutableLongStateOf(0L) }
    var buf by remember { mutableLongStateOf(0L) }
    LaunchedEffect(Unit) {
        while (true) {
            a.player.progress()?.let { (p, d) -> pos = p; dur = d }
            buf = a.player.bufferedPosition()
            delay(periodMs)
        }
    }
    return Triple(pos, dur, buf)
}

/**
 * Полоса перемотки: тап — сразу туда, перетаскивание — с подсказкой времени над пальцем.
 */
@Composable
fun SeekBar(position: Long, duration: Long, buffered: Long, onSeek: (Long) -> Unit, modifier: Modifier = Modifier) {
    val p = LocalPalette.current
    var widthPx by remember { mutableFloatStateOf(1f) }
    var dragging by remember { mutableStateOf(false) }
    var dragFrac by remember { mutableFloatStateOf(0f) }
    val density = LocalDensity.current
    val frac = if (dragging) dragFrac else if (duration > 0) (position.toFloat() / duration).coerceIn(0f, 1f) else 0f
    val bufFrac = if (duration > 0) (buffered.toFloat() / duration).coerceIn(0f, 1f) else 0f

    Column(modifier.fillMaxWidth()) {
        Box(Modifier.fillMaxWidth().height(22.dp)) {
            if (dragging && duration > 0) {
                val x = with(density) { (dragFrac * widthPx).toDp() }
                Text(
                    fmtMs((dragFrac * duration).toLong()), color = p.btnIcon, fontSize = 12.sp, fontWeight = FontWeight.Bold,
                    modifier = Modifier.offset(x = (x - 22.dp).coerceAtLeast(0.dp)).clip(RoundedCornerShape(6.dp)).background(p.btn).padding(horizontal = 6.dp, vertical = 1.dp),
                )
            }
        }
        Box(
            Modifier.fillMaxWidth().height(28.dp).testTag("seekbar")
                .pointerInput(duration) {
                    widthPx = size.width.toFloat().coerceAtLeast(1f)
                    detectTapGestures { o -> if (duration > 0) onSeek(((o.x / widthPx).coerceIn(0f, 1f) * duration).toLong()) }
                }
                .pointerInput(duration) {
                    widthPx = size.width.toFloat().coerceAtLeast(1f)
                    detectHorizontalDragGestures(
                        onDragStart = { o -> dragging = true; dragFrac = (o.x / widthPx).coerceIn(0f, 1f) },
                        onDragEnd = { if (duration > 0) onSeek((dragFrac * duration).toLong()); dragging = false },
                        onDragCancel = { dragging = false },
                    ) { change, _ -> dragFrac = (change.position.x / widthPx).coerceIn(0f, 1f) }
                },
            contentAlignment = Alignment.Center,
        ) {
            Canvas(Modifier.fillMaxWidth().height(16.dp)) {
                val h = if (dragging) 6.dp.toPx() else 4.dp.toPx()
                val y = (size.height - h) / 2
                val r = CornerRadius(h / 2)
                drawRoundRect(p.track, Offset(0f, y), Size(size.width, h), r)
                drawRoundRect(p.dim, Offset(0f, y), Size(size.width * bufFrac, h), r)
                drawRoundRect(p.fill2, Offset(0f, y), Size(size.width * frac, h), r)
                drawCircle(p.fill2, radius = if (dragging) 8.dp.toPx() else 6.dp.toPx(), center = Offset(size.width * frac, size.height / 2))
            }
        }
        Row(Modifier.fillMaxWidth()) {
            Text(fmtMs(if (dragging) (dragFrac * duration).toLong() else position), color = p.text2, fontSize = 12.sp)
            Spacer(Modifier.weight(1f))
            Text(if (duration > 0) fmtMs(duration) else "", color = p.text2, fontSize = 12.sp)
        }
    }
}

@Composable
fun YtFullPlayer(a: AppActions, onClose: () -> Unit, openEq: () -> Unit) {
    val p = LocalPalette.current
    val ctx = LocalContext.current
    val now by PlaybackState.now.collectAsStateWithLifecycle()
    val queue by PlaybackState.queue.collectAsStateWithLifecycle()
    val liked by Graph.ytLibrary.likedIds.collectAsStateWithLifecycle()
    val eqUi by Graph.eq.ui.collectAsStateWithLifecycle()
    val t = now.track ?: return
    var view by remember { mutableIntStateOf(0) }   // 0 обложка, 1 текст, 2 очередь
    var dragY by remember { mutableFloatStateOf(0f) }
    var seekHint by remember { mutableIntStateOf(0) }     // −1 / +1 — подсказка двойного тапа
    var hintTick by remember { mutableIntStateOf(0) }
    val (pos, dur0, buf) = rememberProgress(a)
    val dur = if (dur0 > 0) dur0 else t.durationSec * 1000L
    val tint = tintFor(t.videoId)
    val isLiked = t.videoId in liked
    LaunchedEffect(hintTick) { if (hintTick > 0) { delay(650); seekHint = 0 } }
    val settingsValues by Graph.settings.values.collectAsStateWithLifecycle()
    androidx.compose.runtime.DisposableEffect(Unit) {
        Graph.lyrics.playerOpen = true
        onDispose { Graph.lyrics.playerOpen = false }
    }

    Box(
        Modifier.fillMaxSize()
            .offset { IntOffset(0, dragY.coerceAtLeast(0f).roundToInt()) }
            .background(Brush.verticalGradient(listOf(tint.copy(alpha = 0.35f).compositeOver(p.bg1), p.bg2)))
            .pointerInput(Unit) { detectTapGestures { } }
            .statusBarsPadding().navigationBarsPadding()
            .testTag("yt-player"),
    ) {
        if (view == 1 && settingsValues[com.radiofill.dl.core.data.Settings.LYRICS_BLUR] as? Boolean != false) BlurredCover(t.coverOrDefault)
        Column(Modifier.fillMaxSize()) {
            // ---------- шапка ----------
            Row(
                Modifier.fillMaxWidth().height(56.dp).padding(horizontal = 4.dp)
                    .pointerInput(Unit) {
                        detectVerticalDragGestures(onDragEnd = { if (dragY > 160f) onClose(); dragY = 0f }, onDragCancel = { dragY = 0f }) { _, d -> dragY += d }
                    },
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconBtn(R.drawable.ic_down, onClose)
                Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(stringResource(R.string.now_playing_yt), color = p.text2, fontSize = 11.5.sp, maxLines = 1)
                    Text(
                        t.album.ifBlank { "YouTube Music" }, color = p.text, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis,
                        modifier = if (t.albumId.isNotBlank()) Modifier.clip(RoundedCornerShape(6.dp)).clickable { a.open(Page.YtAlbum(t.albumId, t.album)) } else Modifier,
                    )
                }
                IconBtn(R.drawable.ic_more, { a.trackMenu(t, TrackCtx(inQueue = true)) })
            }

            // ---------- содержимое ----------
            Box(Modifier.weight(1f).fillMaxWidth()) {
                when (view) {
                    0 -> BoxWithConstraints(Modifier.fillMaxSize().padding(horizontal = 24.dp, vertical = 8.dp), contentAlignment = Alignment.Center) {
                        val side = minOf(maxWidth, maxHeight)
                        Box(
                            Modifier.size(side).testTag("yt-cover").pointerInput(Unit) {
                                detectTapGestures(onDoubleTap = { o ->
                                    val back = o.x < size.width / 2
                                    a.player.seekBy(if (back) -10_000 else 10_000)
                                    seekHint = if (back) -1 else 1; hintTick++
                                })
                            },
                        ) {
                            Cover(t.coverOrDefault, side, t.videoId, shape = RoundedCornerShape(18.dp))
                            androidx.compose.animation.AnimatedVisibility(seekHint != 0, enter = fadeIn(), exit = fadeOut(), modifier = Modifier.align(if (seekHint < 0) Alignment.CenterStart else Alignment.CenterEnd)) {
                                Box(
                                    Modifier.padding(16.dp).clip(RoundedCornerShape(24.dp)).background(Color.Black.copy(alpha = 0.55f)).padding(horizontal = 14.dp, vertical = 8.dp),
                                ) { Text(stringResource(if (seekHint < 0) R.string.seek_back10 else R.string.seek_fwd10), color = Color.White, fontWeight = FontWeight.Bold) }
                            }
                        }
                    }
                    1 -> LyricsPane(a)
                    else -> QueueView(a)
                }
            }

            // ---------- трек ----------
            Row(Modifier.fillMaxWidth().padding(start = 24.dp, end = 12.dp, top = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(t.title, color = p.text, fontSize = 21.sp, fontWeight = FontWeight.Bold, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    Text(
                        if (now.error != null) now.error.orEmpty() else t.artist,
                        color = if (now.error != null) p.red else p.text2, fontSize = 14.sp, maxLines = 2, overflow = TextOverflow.Ellipsis,
                        modifier = if (now.error == null && t.artistId.isNotBlank()) Modifier.clickable { a.open(Page.YtArtist(t.artistId, t.artist)) } else Modifier,
                    )
                }
                IconBtn(if (isLiked) R.drawable.ic_heartf else R.drawable.ic_heart, { Graph.ytLibrary.toggleLike(t) }, size = 24.dp, modifier = Modifier.testTag("like"))
            }

            // ---------- из эфира: вернуться на станцию ----------
            now.returnStation?.let { back ->
                val auto = settingsValues[com.radiofill.dl.core.data.Settings.RETURN_TO_RADIO] as? Boolean != false
                Row(Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 2.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        stringResource(R.string.from_radio, back.name), color = p.text2, fontSize = 12.sp, maxLines = 1,
                        overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f),
                    )
                    if (now.ended || !auto) {
                        PillButton(
                            stringResource(R.string.return_to_station, back.name), { a.player.playStation(back) }, icon = R.drawable.ic_radio,
                            modifier = Modifier.testTag("return-radio"),
                        )
                    } else {
                        Text(
                            stringResource(R.string.back_to_radio), color = p.text, fontSize = 12.5.sp, fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.clip(RoundedCornerShape(14.dp)).clickable { a.player.playStation(back) }.padding(horizontal = 10.dp, vertical = 6.dp)
                                .testTag("return-radio"),
                        )
                    }
                }
            }

            // ---------- перемотка ----------
            SeekBar(pos, dur, buf, onSeek = { a.player.seekTo(it) }, modifier = Modifier.padding(horizontal = 24.dp))

            // ---------- кнопки ----------
            Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp), horizontalArrangement = Arrangement.SpaceEvenly, verticalAlignment = Alignment.CenterVertically) {
                IconBtn(R.drawable.ic_shuf, { a.player.toggleShuffle() }, tint = if (queue.shuffle) p.text else p.text2.copy(alpha = 0.6f), modifier = Modifier.testTag("shuffle"))
                IconBtn(R.drawable.ic_prev, { a.player.previous() }, size = 28.dp, box = 52.dp)
                if (now.error != null && now.reconnectAttempt == 0) {
                    PillButton(stringResource(R.string.retry), { a.player.retry() }, icon = R.drawable.ic_rep)
                } else {
                    PlayPause(now.playWhenReady, now.isBuffering && now.playWhenReady, size = 68.dp, filled = true) { a.player.toggle() }
                }
                IconBtn(R.drawable.ic_next, { a.player.next() }, size = 28.dp, box = 52.dp)
                Box(contentAlignment = Alignment.Center) {
                    IconBtn(R.drawable.ic_rep, { a.player.cycleRepeat() }, tint = if (queue.repeat != Player.REPEAT_MODE_OFF) p.text else p.text2.copy(alpha = 0.6f), modifier = Modifier.testTag("repeat"))
                    if (queue.repeat == Player.REPEAT_MODE_ONE) Text(
                        "1", color = p.btnIcon, fontSize = 9.sp, fontWeight = FontWeight.Bold, lineHeight = 10.sp,
                        textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                        modifier = Modifier.align(Alignment.TopEnd).offset(x = (-6).dp, y = 6.dp).size(13.dp)
                            .clip(androidx.compose.foundation.shape.CircleShape).background(p.btn).testTag("repeat-one"),
                    )
                }
            }

            // ---------- нижний ряд ----------
            Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp), horizontalArrangement = Arrangement.SpaceEvenly) {
                IconBtn(R.drawable.ic_mic, { view = if (view == 1) 0 else 1 }, tint = if (view == 1) p.text else p.text2, modifier = Modifier.testTag("view-lyrics"))
                IconBtn(R.drawable.ic_queue, { view = if (view == 2) 0 else 2 }, tint = if (view == 2) p.text else p.text2, modifier = Modifier.testTag("view-queue"))
                IconBtn(if (eqUi.isActive) R.drawable.ic_eqbars else R.drawable.ic_eq, openEq, tint = if (eqUi.isActive) p.text else p.text2)
                RecognizeButton()
                IconBtn(R.drawable.ic_more, { a.trackMenu(t, TrackCtx(inQueue = true)) }, tint = p.text2)
            }
            VolumeRow(Modifier.padding(start = 12.dp, end = 16.dp, top = 0.dp, bottom = 12.dp))
        }
    }
    RecognizeSheet(a, onLyrics = { view = 1 })
}

/** Очередь: тап — играть, перетаскивание за ручку, свайп — убрать. */
@OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
@Composable
fun QueueView(a: AppActions) {
    val p = LocalPalette.current
    val queue by PlaybackState.queue.collectAsStateWithLifecycle()
    val liked by Graph.ytLibrary.likedIds.collectAsStateWithLifecycle()
    // локальная копия на время перетаскивания: (позиция в очереди службы, трек)
    var order by remember { mutableStateOf(queue.items.withIndex().toList()) }
    var dragFrom by remember { mutableIntStateOf(-1) }
    LaunchedEffect(queue.items) { if (dragFrom < 0) order = queue.items.withIndex().toList() }
    val listState = rememberLazyListState(initialFirstVisibleItemIndex = (queue.index).coerceAtLeast(0))
    val reorder = rememberReorderableLazyListState(listState) { from, to ->
        val i = order.indexOfFirst { qKey(it) == from.key }; val j = order.indexOfFirst { qKey(it) == to.key }
        if (i >= 0 && j >= 0) order = order.toMutableList().apply { add(j, removeAt(i)) }
    }
    if (queue.items.isEmpty()) { EmptyState(R.drawable.ic_queue, stringResource(R.string.queue_empty)); return }

    Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth().padding(start = 20.dp, end = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(stringResource(R.string.queue_title) + " · " + pluralStringResource(R.plurals.n_tracks, queue.items.size, queue.items.size),
                color = p.text, style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
            if (queue.index < queue.items.lastIndex) {
                Text(stringResource(R.string.queue_clear), color = p.text2, fontSize = 12.5.sp,
                    modifier = Modifier.clip(RoundedCornerShape(8.dp)).clickable { a.player.clearQueueAfterCurrent() }.padding(8.dp))
            }
        }
        LazyColumn(state = listState, modifier = Modifier.fillMaxSize().testTag("queue"), contentPadding = PaddingValues(bottom = 8.dp)) {
            itemsIndexed(order, key = { _, e -> qKey(e) }) { _, e ->
                ReorderableItem(reorder, key = qKey(e)) { dragging ->
                    val current = e.index == queue.index
                    val swipe = rememberSwipeToDismissBoxState()
                    LaunchedEffect(swipe.currentValue) {
                        if (swipe.currentValue != SwipeToDismissBoxValue.Settled) a.player.removeQueueItem(e.index)
                    }
                    SwipeToDismissBox(
                        swipe, enableDismissFromStartToEnd = !current, enableDismissFromEndToStart = !current,
                        backgroundContent = {
                            if (swipe.dismissDirection != SwipeToDismissBoxValue.Settled) Box(Modifier.fillMaxSize().background(p.red.copy(alpha = 0.35f)))
                        },
                    ) {
                        TrackRow(
                            e.value, current, e.value.videoId in liked,
                            onClick = { a.player.playQueueItem(e.index) },
                            onMenu = { a.trackMenu(e.value, TrackCtx(R.string.remove_from_queue, { a.player.removeQueueItem(e.index) }.takeIf { !current }, inQueue = true)) },
                            modifier = Modifier.background(if (dragging) p.cardHover else Color.Transparent),
                            trailing = {
                                Box(
                                    Modifier.draggableHandle(
                                        onDragStarted = { dragFrom = e.index },
                                        onDragStopped = {
                                            val to = order.indexOfFirst { it.index == e.index }
                                            if (dragFrom >= 0 && to >= 0 && to != dragFrom) a.player.moveQueueItem(dragFrom, to)
                                            dragFrom = -1
                                        },
                                    ).padding(12.dp),
                                ) { Ic(R.drawable.ic_drag, tint = p.text2, size = 20.dp) }
                            },
                        )
                    }
                }
            }
            item(key = "mix") {
                if (Graph.settings.ytInfiniteMix && queue.repeat == Player.REPEAT_MODE_OFF) {
                    Row(Modifier.fillMaxWidth().padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                        Ic(R.drawable.ic_infinity, tint = p.text2, size = 18.dp)
                        Spacer(Modifier.width(10.dp))
                        Text(stringResource(if (queue.loadingMore) R.string.queue_mix_loading else R.string.queue_mix_hint), color = p.text2, style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
        }
    }
}

/** Ключ строки очереди: позиция + трек (после удаления у соседей ключи меняются — состояние свайпа не переезжает). */
private fun qKey(e: IndexedValue<Track>) = "q${e.index}:${e.value.videoId}"

/** Мини-плеер для трека YouTube: обложка, название, ♡, ⏯, ⏭ и тонкая полоса прогресса. */
@Composable
fun YtMiniContent(a: AppActions, t: Track) {
    val p = LocalPalette.current
    val now by PlaybackState.now.collectAsStateWithLifecycle()
    val (pos, dur0, _) = rememberProgress(a, 500)
    val dur = if (dur0 > 0) dur0 else t.durationSec * 1000L
    Column(Modifier.fillMaxWidth()) {
        Row(Modifier.fillMaxWidth().height(57.dp).padding(start = 8.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Cover(t.thumbOrDefault, 44.dp, t.videoId, shape = RoundedCornerShape(8.dp))
            Spacer(Modifier.width(10.dp))
            Column(Modifier.weight(1f)) {
                Text(t.title, color = p.text, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(now.error ?: t.artist, color = if (now.error != null) p.red else p.text2, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            PlayPause(now.playWhenReady, now.isBuffering && now.playWhenReady, size = 44.dp, filled = false) { a.player.toggle() }
            IconBtn(R.drawable.ic_next, { a.player.next() })
        }
        Box(Modifier.fillMaxWidth().height(3.dp).padding(horizontal = 10.dp).background(p.track)) {
            Box(Modifier.fillMaxHeight().fillMaxWidth(if (dur > 0) (pos.toFloat() / dur).coerceIn(0f, 1f) else 0f).background(p.fill2))
        }
    }
}
