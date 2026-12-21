package com.radiofill.dl.ui.player

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.radiofill.dl.Graph
import com.radiofill.dl.R
import com.radiofill.dl.core.player.PlaybackState
import com.radiofill.dl.core.player.RecMedia
import com.radiofill.dl.feature.recorder.Recorder
import com.radiofill.dl.feature.recorder.TimelineEntry
import com.radiofill.dl.ui.AppActions
import com.radiofill.dl.ui.IconBtn
import com.radiofill.dl.ui.PlayPause
import com.radiofill.dl.ui.Page
import com.radiofill.dl.ui.theme.LocalPalette
import com.radiofill.dl.ui.theme.tintFor
import com.radiofill.dl.ui.yt.Cover
import kotlin.math.roundToInt

/** Мини-плеер записи: обложка, название, ⏯ и полоса прогресса. */
@Composable
fun RecMiniContent(a: AppActions, r: RecMedia.Ref) {
    val p = LocalPalette.current
    val now by PlaybackState.now.collectAsStateWithLifecycle()
    val (pos, dur0, _) = rememberProgress(a, 500)
    val dur = if (dur0 > 0) dur0 else (r.durationSec * 1000).toLong()
    Column(Modifier.fillMaxWidth()) {
        Row(Modifier.fillMaxWidth().height(57.dp).padding(start = 8.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Cover(r.thumb, 44.dp, "rec${r.id}", shape = RoundedCornerShape(8.dp), icon = R.drawable.ic_recdisk)
            Spacer(Modifier.width(10.dp))
            Column(Modifier.weight(1f)) {
                Text(r.title, color = p.text, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(
                    now.error ?: listOf(r.artist, r.station).filter { it.isNotBlank() }.joinToString(" · "),
                    color = if (now.error != null) p.red else p.text2, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
            }
            PlayPause(now.playWhenReady, now.isBuffering && now.playWhenReady, size = 44.dp, filled = false) { a.player.toggle() }
            IconBtn(R.drawable.ic_x, { a.player.stop() })
        }
        Box(Modifier.fillMaxWidth().height(3.dp).padding(horizontal = 10.dp).background(p.track)) {
            Box(Modifier.fillMaxHeight().fillMaxWidth(if (dur > 0) (pos.toFloat() / dur).coerceIn(0f, 1f) else 0f).background(p.fill2))
        }
    }
}

/** Полноэкранный плеер записи: перемотка, ±10 с; у «Весь эфир» — список песен с переходом к ним. */
@Composable
fun RecFullPlayer(a: AppActions, onClose: () -> Unit) {
    val p = LocalPalette.current
    val now by PlaybackState.now.collectAsStateWithLifecycle()
    val r = now.recording ?: return
    val recs by Graph.recorder.recordings.collectAsStateWithLifecycle()
    val row = recs.firstOrNull { it.id == r.id }
    val timeline = remember(row?.songs) { row?.songs?.let { Recorder.parseTimeline(it) }.orEmpty().filter { it.title.isNotBlank() } }
    var dragY by remember { mutableFloatStateOf(0f) }
    var view by remember { mutableIntStateOf(0) }
    val (pos, dur0, buf) = rememberProgress(a)
    val dur = if (dur0 > 0) dur0 else (r.durationSec * 1000).toLong()
    val tint = tintFor("rec${r.id}")

    Box(
        Modifier.fillMaxSize()
            .offset { IntOffset(0, dragY.coerceAtLeast(0f).roundToInt()) }
            .background(Brush.verticalGradient(listOf(tint.copy(alpha = 0.35f).compositeOver(p.bg1), p.bg2)))
            .pointerInput(Unit) { detectTapGestures { } }
            .statusBarsPadding().navigationBarsPadding()
            .testTag("rec-player"),
    ) {
        Column(Modifier.fillMaxSize()) {
            Row(
                Modifier.fillMaxWidth().height(56.dp).padding(horizontal = 4.dp)
                    .pointerInput(Unit) {
                        detectVerticalDragGestures(onDragEnd = { if (dragY > 160f) onClose(); dragY = 0f }, onDragCancel = { dragY = 0f }) { _, d -> dragY += d }
                    },
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconBtn(R.drawable.ic_down, onClose)
                Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(stringResource(R.string.recording_word), color = p.text2, fontSize = 11.5.sp, maxLines = 1)
                    Text(r.station, color = p.text, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                RecognizeButton()
                IconBtn(R.drawable.ic_recdisk, { onClose(); a.open(Page.Recordings) })
            }

            Box(Modifier.weight(1f).fillMaxWidth()) {
                if (view == 1 && timeline.isNotEmpty()) {
                    LazyColumn(Modifier.fillMaxSize().padding(horizontal = 12.dp)) {
                        items(timeline) { e -> TimelineRow(e, (e.t * 1000).toLong() <= pos) { a.player.seekTo((e.t * 1000).toLong()) } }
                    }
                } else {
                    BoxWithConstraints(Modifier.fillMaxSize().padding(horizontal = 24.dp, vertical = 8.dp), contentAlignment = Alignment.Center) {
                        val side = minOf(maxWidth, maxHeight)
                        Cover(r.thumb, side, "rec${r.id}", shape = RoundedCornerShape(18.dp), icon = R.drawable.ic_recdisk)
                    }
                }
            }

            // песня, звучащая сейчас в записи «Весь эфир»
            val current = timeline.lastOrNull { (it.t * 1000).toLong() <= pos }
            Column(Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 6.dp)) {
                Text(r.title, color = p.text, fontSize = 21.sp, fontWeight = FontWeight.Bold, maxLines = 2, overflow = TextOverflow.Ellipsis)
                Text(
                    now.error ?: current?.let { listOf(it.artist, it.title).filter { s -> s.isNotBlank() }.joinToString(" — ") }
                        ?: listOf(r.artist, r.station).filter { it.isNotBlank() }.joinToString(" · "),
                    color = if (now.error != null) p.red else p.text2, fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
            }
            SeekBar(pos, dur, buf, onSeek = { a.player.seekTo(it) }, modifier = Modifier.padding(horizontal = 24.dp))
            Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp), horizontalArrangement = Arrangement.SpaceEvenly, verticalAlignment = Alignment.CenterVertically) {
                IconBtn(R.drawable.ic_list, { view = if (view == 1) 0 else 1 }, tint = if (view == 1) p.text else p.text2, enabled = timeline.isNotEmpty())
                Text(
                    stringResource(R.string.seek_back10), color = p.text, fontSize = 13.sp, fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.clip(RoundedCornerShape(20.dp)).clickable { a.player.seekBy(-10_000) }.padding(10.dp),
                )
                PlayPause(now.playWhenReady, now.isBuffering && now.playWhenReady, size = 68.dp, filled = true) { a.player.toggle() }
                Text(
                    stringResource(R.string.seek_fwd10), color = p.text, fontSize = 13.sp, fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.clip(RoundedCornerShape(20.dp)).clickable { a.player.seekBy(10_000) }.padding(10.dp),
                )
                IconBtn(
                    R.drawable.ic_ytplay,
                    {
                        val c = current
                        if (c != null) a.playOnYt(c.artist, c.title) else if (r.title.isNotBlank() && r.artist.isNotBlank()) a.playOnYt(r.artist, r.title)
                    },
                    tint = p.text2, enabled = current != null || r.artist.isNotBlank(),
                )
            }
            VolumeRow(Modifier.padding(start = 12.dp, end = 16.dp, top = 8.dp, bottom = 12.dp))
        }
    }
    RecognizeSheet(a, onLyrics = null)
}

@Composable
private fun TimelineRow(e: TimelineEntry, passed: Boolean, onClick: () -> Unit) {
    val p = LocalPalette.current
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)).clickable(onClick = onClick).padding(horizontal = 8.dp, vertical = 9.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(Recorder.fmtDur(e.t.toLong()), color = p.text2, fontSize = 12.sp, modifier = Modifier.width(64.dp))
        Column(Modifier.weight(1f)) {
            Text(e.title, color = if (passed) p.text else p.text2, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (e.artist.isNotBlank()) Text(e.artist, color = p.text2, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}
