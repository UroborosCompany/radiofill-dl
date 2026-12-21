package com.radiofill.dl.ui.screens

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TimePicker
import androidx.compose.material3.rememberTimePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.radiofill.dl.Graph
import com.radiofill.dl.R
import com.radiofill.dl.core.data.RecordScheduleRow
import com.radiofill.dl.core.data.RecordingRow
import com.radiofill.dl.core.data.Station
import com.radiofill.dl.core.player.PlaybackState
import com.radiofill.dl.core.player.RecMedia
import com.radiofill.dl.core.sched.ExactAlarms
import com.radiofill.dl.core.sched.Timing
import com.radiofill.dl.feature.recorder.RecInfo
import com.radiofill.dl.feature.recorder.RecMode
import com.radiofill.dl.feature.recorder.RecSchedules
import com.radiofill.dl.feature.recorder.Recorder
import com.radiofill.dl.feature.recorder.RecorderService
import com.radiofill.dl.ui.AppActions
import com.radiofill.dl.ui.Chip
import com.radiofill.dl.ui.EmptyState
import com.radiofill.dl.ui.Ic
import com.radiofill.dl.ui.IconBtn
import com.radiofill.dl.ui.MenuRow
import com.radiofill.dl.ui.PillButton
import com.radiofill.dl.ui.ScreenHeader
import com.radiofill.dl.ui.StationCover
import com.radiofill.dl.ui.rfSwitchColors
import com.radiofill.dl.ui.theme.LocalPalette
import com.radiofill.dl.ui.yt.Cover
import kotlinx.coroutines.launch
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale

// ------------------------------------------------------------------ запуск записи с разрешениями

/**
 * Начать запись: на Android 9 нужен доступ к памяти (папка «Музыка»), на Android 13+ — уведомления
 * (иначе не видно идущей записи). Разрешения спрашиваются при первой записи.
 */
@Composable
fun rememberRecStarter(): (Station, String, Long) -> Unit {
    val ctx = LocalContext.current
    var pending by remember { mutableStateOf<Triple<Station, String, Long>?>(null) }
    fun go(t: Triple<Station, String, Long>) {
        Graph.recorder.start(t.first, t.second, t.third)
    }
    val notif = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { pending?.let { go(it) }; pending = null }
    val storage = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        val t = pending
        if (!ok) { Toast.makeText(ctx, R.string.rec_need_storage, Toast.LENGTH_LONG).show(); pending = null; return@rememberLauncherForActivityResult }
        if (t != null && Build.VERSION.SDK_INT >= 33 && ContextCompat.checkSelfPermission(ctx, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            notif.launch(Manifest.permission.POST_NOTIFICATIONS)
        } else { t?.let { go(it) }; pending = null }
    }
    return { st, mode, stopAt ->
        val t = Triple(st, mode, stopAt)
        pending = t
        when {
            Build.VERSION.SDK_INT <= 28 && !Graph.recorder.storage.isSaf &&
                ContextCompat.checkSelfPermission(ctx, Manifest.permission.WRITE_EXTERNAL_STORAGE) != PackageManager.PERMISSION_GRANTED ->
                storage.launch(Manifest.permission.WRITE_EXTERNAL_STORAGE)
            Build.VERSION.SDK_INT >= 33 && ContextCompat.checkSelfPermission(ctx, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED ->
                notif.launch(Manifest.permission.POST_NOTIFICATIONS)
            else -> { go(t); pending = null }
        }
    }
}

// ------------------------------------------------------------------ ⏺ в плеере

/** ⏺ в плеере радио: красная мигающая точка и «REC 00:12:34 · 18 МБ» под ней, пока идёт запись. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun RecButton(st: Station, a: AppActions, modifier: Modifier = Modifier) {
    val p = LocalPalette.current
    val ctx = LocalContext.current
    val active by Graph.recorder.active.collectAsStateWithLifecycle()
    val rec = active.firstOrNull { (it.station.uuid.ifEmpty { it.station.url }) == st.uuid.ifEmpty { st.url } }
    val start = rememberRecStarter()
    var modeMenu by remember { mutableStateOf(false) }
    val blink = rememberInfiniteTransition(label = "rec")
    val alpha by blink.animateFloat(1f, 0.25f, infiniteRepeatable(tween(700), RepeatMode.Reverse), label = "rec-alpha")
    Column(modifier, horizontalAlignment = Alignment.CenterHorizontally) {
        Box {
            Box(
                Modifier.size(52.dp).clip(CircleShape)
                    .combinedClickable(onClick = { if (rec != null) Graph.recorder.stop(rec.sid) else start(st, "", 0L) }, onLongClick = { modeMenu = true })
                    .testTag("rec-button"),
                contentAlignment = Alignment.Center,
            ) {
                if (rec != null) Box(Modifier.size(22.dp).alpha(alpha).clip(CircleShape).background(p.red))
                else Ic(R.drawable.ic_rec, tint = p.text, size = 26.dp)
            }
            DropdownMenu(modeMenu, { modeMenu = false }) {
                listOf(RecMode.SONGS, RecMode.FULL, RecMode.STARRED).forEach { m ->
                    DropdownMenuItem({ Text(Graph.recorder.modeText(m)) }, onClick = { modeMenu = false; if (rec == null) start(st, m, 0L) })
                }
            }
        }
        if (rec != null) {
            Text(
                "REC " + Recorder.fmtDur(rec.elapsedSec) + " · " + RecorderService.sizeText(ctx, rec.bytes),
                color = p.red, fontSize = 10.5.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, modifier = Modifier.testTag("rec-time"),
            )
        }
    }
}

// ------------------------------------------------------------------ «Таймер записи»

/** «Таймер записи» из ⋮ плеера: записать N минут или остановить идущую запись через N минут. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun RecTimerSheet(st: Station, onDismiss: () -> Unit) {
    val p = LocalPalette.current
    val ctx = LocalContext.current
    val active by Graph.recorder.active.collectAsStateWithLifecycle()
    val rec = active.firstOrNull { (it.station.uuid.ifEmpty { it.station.url }) == st.uuid.ifEmpty { st.url } }
    val start = rememberRecStarter()
    var schedule by remember { mutableStateOf(false) }
    ModalBottomSheet(onDismissRequest = onDismiss, containerColor = p.sheet) {
        Column(Modifier.padding(horizontal = 16.dp).padding(bottom = 20.dp).testTag("rec-timer")) {
            Text(stringResource(R.string.rec_timer), color = p.text, style = MaterialTheme.typography.titleMedium)
            Text(
                if (rec != null) stringResource(R.string.rec_timer_running, st.name) + (if (rec.stopAtMs > 0) " · " + stringResource(R.string.rec_until, hm(rec.stopAtMs)) else "")
                else stringResource(R.string.rec_timer_hint, st.name),
                color = p.text2, style = MaterialTheme.typography.bodySmall,
            )
            Spacer(Modifier.height(12.dp))
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf(15, 30, 60, 90, 120, 180).forEach { m ->
                    Chip(stringResource(R.string.n_min, m), false, {
                        val at = System.currentTimeMillis() + m * 60_000L
                        if (rec != null) Graph.recorder.setStopAt(rec.sid, at) else start(st, "", at)
                        Toast.makeText(ctx, ctx.getString(R.string.rec_until_toast, hm(at)), Toast.LENGTH_SHORT).show()
                        onDismiss()
                    })
                }
                if (rec != null && rec.stopAtMs > 0) Chip(stringResource(R.string.no_limit), false, { Graph.recorder.setStopAt(rec.sid, 0); onDismiss() })
            }
            Spacer(Modifier.height(12.dp))
            MenuRow(R.drawable.ic_cal, stringResource(R.string.rec_schedule_add), subtitle = stringResource(R.string.rec_schedule_add_hint), onClick = { schedule = true }, trailing = {})
        }
    }
    if (schedule) ScheduleSheet(RecordScheduleRow(station = st.toJson().toString(), stationName = st.name, startMin = 20 * 60, endMin = 22 * 60), onDismiss = { schedule = false; onDismiss() })
}

private fun hm(ms: Long): String = java.text.DateFormat.getTimeInstance(java.text.DateFormat.SHORT).format(java.util.Date(ms))

// ------------------------------------------------------------------ экран «Записи»

@Composable
fun RecordingsScreen(a: AppActions) {
    val p = LocalPalette.current
    val ctx = LocalContext.current
    val active by Graph.recorder.active.collectAsStateWithLifecycle()
    val recs by Graph.recorder.recordings.collectAsStateWithLifecycle()
    val schedules by Graph.recSchedules.list.collectAsStateWithLifecycle()
    val now by PlaybackState.now.collectAsStateWithLifecycle()
    var menuFor by remember { mutableStateOf<RecordingRow?>(null) }
    var editSchedule by remember { mutableStateOf<RecordScheduleRow?>(null) }
    var deleteSchedule by remember { mutableStateOf<RecordScheduleRow?>(null) }
    var pickStation by remember { mutableStateOf(false) }
    val start = rememberRecStarter()
    val values by Graph.settings.values.collectAsStateWithLifecycle()
    val mode = values[com.radiofill.dl.core.data.Settings.RECORD_MODE] as? String ?: RecMode.SONGS
    val groups = remember(recs) { recs.filter { it.state == "done" || it.kind == "full" }.groupBy { LocalDate.ofEpochDay(Math.floorDiv((it.startedAt * 1000).toLong() + offsetMs(), 86_400_000L)) } }

    LazyColumn(contentPadding = PaddingValues(bottom = 16.dp), modifier = Modifier.testTag("recordings")) {
        item {
            ScreenHeader(stringResource(R.string.recordings), onBack = a.back) {
                IconBtn(R.drawable.ic_plus, { pickStation = true }, modifier = Modifier.testTag("rec-new"))
            }
        }
        // ---------- идущие записи ----------
        items(active, key = { "a" + it.sid }) { r -> ActiveRecCard(r, a, mode) }
        if (active.isEmpty()) item {
            Text(
                stringResource(R.string.rec_empty_hint), color = p.text2, style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
            )
        }
        // ---------- по расписанию ----------
        item {
            Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 8.dp, top = 14.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(R.string.rec_by_schedule), color = p.text2, style = MaterialTheme.typography.labelMedium, modifier = Modifier.weight(1f))
                Text(
                    stringResource(R.string.add), color = p.text, fontSize = 13.sp, fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.clip(RoundedCornerShape(14.dp)).clickable {
                        val st = now.station ?: Graph.library.favorites.value.firstNotNullOfOrNull { it.station }
                        editSchedule = RecordScheduleRow(station = st?.toJson()?.toString().orEmpty(), stationName = st?.name.orEmpty(), startMin = 20 * 60, endMin = 22 * 60)
                    }.padding(horizontal = 10.dp, vertical = 6.dp).testTag("sched-add"),
                )
            }
        }
        items(schedules, key = { "s" + it.id }) { s -> ScheduleCard(s, onLongClick = { deleteSchedule = s }) { editSchedule = s } }
        if (schedules.isEmpty()) item {
            Text(stringResource(R.string.rec_schedule_empty), color = p.text2, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp))
        }
        // ---------- файлы по дням ----------
        if (recs.isEmpty()) item { EmptyState(R.drawable.ic_recdisk, stringResource(R.string.rec_files_empty), stringResource(R.string.rec_files_hint, Graph.recorder.storage.baseLabel())) }
        groups.forEach { (day, rows) ->
            item(key = "d$day") {
                Text(dayTitle(ctx, day), color = p.text2, style = MaterialTheme.typography.labelMedium, modifier = Modifier.padding(start = 16.dp, top = 16.dp, bottom = 2.dp))
            }
            items(rows, key = { "r" + it.id }) { r ->
                RecRow(r, playing = now.recording?.id == r.id, onClick = { playRec(a, r) }, onMenu = { menuFor = r })
            }
        }
    }
    menuFor?.let { r -> RecMenuSheet(r, a, onDismiss = { menuFor = null }) }
    editSchedule?.let { s -> ScheduleSheet(s, onDismiss = { editSchedule = null }) }
    deleteSchedule?.let { s ->
        AlertDialog(
            onDismissRequest = { deleteSchedule = null }, containerColor = p.sheet,
            title = { Text(stringResource(R.string.rec_schedule_delete_q), color = p.text) },
            text = { Text("${s.stationName} · ${Timing.hhmm(s.startMin)}–${Timing.hhmm(s.endMin)}", color = p.text2) },
            confirmButton = { TextButton({ Graph.recSchedules.delete(s.id); deleteSchedule = null }) { Text(stringResource(R.string.delete), color = p.red) } },
            dismissButton = { TextButton({ deleteSchedule = null }) { Text(stringResource(R.string.cancel), color = p.text2) } },
        )
    }
    if (pickStation) StationPickerDialog(onDismiss = { pickStation = false }) { st -> pickStation = false; start(st, "", 0L) }
}

private fun offsetMs(): Long = java.util.TimeZone.getDefault().getOffset(System.currentTimeMillis()).toLong()

private fun dayTitle(ctx: android.content.Context, d: LocalDate): String {
    val today = LocalDate.now()
    return when (d) {
        today -> ctx.getString(R.string.today_cap)
        today.minusDays(1) -> ctx.getString(R.string.yesterday_cap)
        else -> d.format(DateTimeFormatter.ofPattern("d MMMM yyyy", Locale.getDefault()))
    }
}

fun playRec(a: AppActions, r: RecordingRow, startMs: Long = 0) {
    val st = Graph.recorder.storage
    if (!st.exists(r.path)) {
        Toast.makeText(Graph.app, R.string.rec_missing, Toast.LENGTH_SHORT).show()
        return
    }
    val title = recTitle(r)
    a.player.playRecording(RecMedia.Ref(r.id, title, if (r.kind == "song") r.artist else "", r.stationName, r.thumb, r.duration), st.playUri(r.path), startMs)
}

fun recTitle(r: RecordingRow): String =
    if (r.kind == "song") r.title.ifBlank { Graph.app.getString(R.string.untitled) }
    else Graph.app.getString(R.string.rec_full_title, java.text.DateFormat.getTimeInstance(java.text.DateFormat.SHORT).format(java.util.Date((r.startedAt * 1000).toLong())))

@Composable
private fun ActiveRecCard(r: RecInfo, a: AppActions, mode: String) {
    val p = LocalPalette.current
    val ctx = LocalContext.current
    var modeMenu by remember { mutableStateOf(false) }
    val blink = rememberInfiniteTransition(label = "recbox")
    val alpha by blink.animateFloat(1f, 0.25f, infiniteRepeatable(tween(700), RepeatMode.Reverse), label = "recbox-alpha")
    Column(
        Modifier.padding(horizontal = 12.dp, vertical = 6.dp).fillMaxWidth().clip(RoundedCornerShape(16.dp))
            .background(p.red.copy(alpha = 0.13f)).padding(14.dp).testTag("rec-active"),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(9.dp).alpha(alpha).clip(CircleShape).background(p.red))
            Spacer(Modifier.width(8.dp))
            Text(
                (stringResource(if (r.state == "reconnecting") R.string.rec_reconnecting_cap else R.string.rec_running_cap) + " · " + Graph.recorder.modeText(r.mode)).uppercase(),
                color = p.red, fontSize = 11.5.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f),
            )
            if (r.stopAtMs > 0) Text(stringResource(R.string.rec_until, hm(r.stopAtMs)), color = p.text2, fontSize = 11.5.sp)
        }
        Text(Recorder.fmtDur(r.elapsedSec), color = p.text, fontSize = 34.sp, fontWeight = FontWeight.Light, modifier = Modifier.padding(vertical = 2.dp))
        val parts = mutableListOf(r.station.name, RecorderService.sizeText(ctx, r.bytes))
        if (r.mode != RecMode.FULL) parts += stringResource(R.string.rec_saved_n, r.saved)
        Text(parts.joinToString(" · "), color = p.text2, fontSize = 13.sp, maxLines = 2)
        if (r.title.isNotBlank()) Text(
            listOf(r.artist, r.title).filter { it.isNotBlank() }.joinToString(" — "), color = p.text, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(top = 2.dp),
        )
        if (r.state == "reconnecting" && r.error.isNotBlank()) Text(r.error, color = p.red, fontSize = 12.sp, maxLines = 1)
        Spacer(Modifier.height(10.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            PillButton(stringResource(R.string.rec_stop), { Graph.recorder.stop(r.sid) }, icon = R.drawable.ic_stop, modifier = Modifier.testTag("rec-stop"))
            Box {
                PillButton(stringResource(R.string.rec_mode_btn), { modeMenu = true }, primary = false)
                DropdownMenu(modeMenu, { modeMenu = false }) {
                    Text(stringResource(R.string.rec_mode_next_hint), color = p.text2, fontSize = 12.sp, modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp))
                    listOf(RecMode.SONGS, RecMode.FULL, RecMode.STARRED).forEach { m ->
                        DropdownMenuItem(
                            { Text((if (m == mode) "✓ " else "") + Graph.recorder.modeText(m)) },
                            onClick = { modeMenu = false; Graph.settings.set(com.radiofill.dl.core.data.Settings.RECORD_MODE, m) },
                        )
                    }
                }
            }
            if (PlaybackState.now.value.station?.uuid != r.station.uuid) {
                IconBtn(R.drawable.ic_play, { a.play(r.station) })
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun ScheduleCard(s: RecordScheduleRow, onLongClick: () -> Unit, onClick: () -> Unit) {
    val p = LocalPalette.current
    val st = remember(s.station) { s.stationObj }
    Row(
        Modifier.padding(horizontal = 12.dp, vertical = 4.dp).fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(p.card)
            .combinedClickable(onClick = onClick, onLongClick = onLongClick).padding(horizontal = 12.dp, vertical = 10.dp).testTag("sched-card"),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        StationCover(st, 40.dp, shape = RoundedCornerShape(8.dp))
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(
                "${s.stationName} · ${Timing.hhmm(s.startMin)}–${Timing.hhmm(s.endMin)}", color = if (s.enabled) p.text else p.text2,
                fontSize = 14.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
            Text(
                RecSchedules.daysText(LocalContext.current, s.days, s.onceDate) + " · " + Graph.recorder.modeText(s.mode).lowercase(),
                color = p.text2, fontSize = 12.sp, maxLines = 1,
            )
        }
        Switch(s.enabled, { Graph.recSchedules.setEnabled(s, it) }, colors = rfSwitchColors())
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun RecRow(r: RecordingRow, playing: Boolean, onClick: () -> Unit, onMenu: () -> Unit) {
    val p = LocalPalette.current
    val ctx = LocalContext.current
    Row(
        Modifier.fillMaxWidth().combinedClickable(onClick = onClick, onLongClick = onMenu).padding(start = 16.dp, end = 4.dp, top = 6.dp, bottom = 6.dp)
            .testTag("rec-row"),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Cover(r.thumb, 46.dp, "rec${r.id}", shape = RoundedCornerShape(8.dp), icon = if (r.kind == "full") R.drawable.ic_radio else R.drawable.ic_note)
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(
                if (r.kind == "song") listOf(r.artist, r.title).filter { it.isNotBlank() }.joinToString(" — ") else "${r.stationName} — ${recTitle(r)}",
                color = if (playing) p.red else p.text, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
            val parts = mutableListOf<String>()
            if (r.kind == "song") parts += r.stationName
            parts += if (r.state == "recording") stringResource(R.string.rec_in_progress) else durText(ctx, r.duration)
            parts += RecorderService.sizeText(ctx, r.size)
            if (r.incomplete) parts += stringResource(R.string.rec_incomplete_word)
            Text(parts.filter { it.isNotBlank() }.joinToString(" · "), color = p.text2, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        IconBtn(R.drawable.ic_more, onMenu, tint = p.text2)
    }
}

fun durText(ctx: android.content.Context, sec: Double): String {
    val s = sec.toLong()
    return if (s >= 3600) ctx.getString(R.string.dur_h_m, s / 3600, s % 3600 / 60) else "%d:%02d".format(s / 60, s % 60)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun RecMenuSheet(r: RecordingRow, a: AppActions, onDismiss: () -> Unit) {
    val p = LocalPalette.current
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var rename by remember { mutableStateOf(false) }
    var confirmDelete by remember { mutableStateOf(false) }
    var showSongs by remember { mutableStateOf(false) }
    val timeline = remember(r.songs) { Recorder.parseTimeline(r.songs).filter { it.title.isNotBlank() } }
    ModalBottomSheet(onDismissRequest = onDismiss, containerColor = p.sheet) {
        Column(Modifier.verticalScroll(rememberScrollState()).padding(bottom = 16.dp).testTag("rec-menu")) {
            Column(Modifier.padding(horizontal = 16.dp, vertical = 4.dp)) {
                Text(if (r.kind == "song") r.title else "${r.stationName} — ${recTitle(r)}", color = p.text, style = MaterialTheme.typography.titleMedium, maxLines = 2)
                Text(Graph.recorder.fileName(r), color = p.text2, style = MaterialTheme.typography.bodySmall, maxLines = 2)
            }
            Spacer(Modifier.height(8.dp))
            MenuRow(R.drawable.ic_play, stringResource(R.string.play), onClick = { onDismiss(); playRec(a, r) }, trailing = {})
            if (timeline.isNotEmpty()) {
                MenuRow(R.drawable.ic_list, stringResource(R.string.rec_songs_in, timeline.size), onClick = { showSongs = !showSongs }, trailing = {})
                if (showSongs) timeline.forEach { e ->
                    Row(
                        Modifier.fillMaxWidth().clickable { onDismiss(); playRec(a, r, (e.t * 1000).toLong()) }.padding(start = 52.dp, end = 16.dp, top = 6.dp, bottom = 6.dp),
                    ) {
                        Text(Recorder.fmtDur(e.t.toLong()), color = p.text2, fontSize = 12.sp, modifier = Modifier.width(64.dp))
                        Text(listOf(e.artist, e.title).filter { it.isNotBlank() }.joinToString(" — "), color = p.text, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
            if (r.kind == "song" && r.title.isNotBlank()) {
                MenuRow(R.drawable.ic_ytplay, stringResource(R.string.play_on_yt), onClick = { onDismiss(); a.playOnYt(r.artist, r.title) }, trailing = {})
                MenuRow(R.drawable.ic_search, stringResource(R.string.find_on_yt), onClick = { onDismiss(); a.search(listOf(r.artist, r.title).filter { it.isNotBlank() }.joinToString(" ")) }, trailing = {})
            }
            MenuRow(R.drawable.ic_share, stringResource(R.string.share), onClick = {
                runCatching {
                    val uri = Graph.recorder.storage.shareUri(r.path)
                    val mime = ctx.contentResolver.getType(uri) ?: "audio/*"
                    ctx.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType(mime).putExtra(Intent.EXTRA_STREAM, uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION), null))
                }.onFailure { Toast.makeText(ctx, R.string.rec_missing, Toast.LENGTH_SHORT).show() }
                onDismiss()
            }, trailing = {})
            MenuRow(R.drawable.ic_save, stringResource(R.string.rename), onClick = { rename = true }, trailing = {})
            r.stationObj?.takeIf { it.url.isNotBlank() }?.let { st ->
                MenuRow(R.drawable.ic_radio, stringResource(R.string.listen_station), subtitle = st.name, onClick = { onDismiss(); a.play(st) }, trailing = {})
            }
            MenuRow(R.drawable.ic_x, stringResource(R.string.delete), onClick = { confirmDelete = true }, trailing = {})
        }
    }
    if (rename) {
        val current = remember { Graph.recorder.fileName(r).substringBeforeLast('.') }
        TextInputDialog(stringResource(R.string.rename), current, onDismiss = { rename = false }) { name ->
            rename = false
            scope.launch {
                val ok = Graph.recorder.rename(r.id, name)
                Toast.makeText(ctx, if (ok) R.string.renamed else R.string.rename_failed, Toast.LENGTH_SHORT).show()
                onDismiss()
            }
        }
    }
    if (confirmDelete) {
        AlertDialog(
            onDismissRequest = { confirmDelete = false }, containerColor = p.sheet,
            title = { Text(stringResource(R.string.rec_delete_q), color = p.text) },
            text = { Text(Graph.recorder.fileName(r), color = p.text2) },
            confirmButton = {
                TextButton({
                    confirmDelete = false
                    if (PlaybackState.now.value.recording?.id == r.id) a.player.stop()
                    scope.launch { Graph.recorder.delete(r.id) }
                    onDismiss()
                }) { Text(stringResource(R.string.delete), color = p.red) }
            },
            dismissButton = { TextButton({ confirmDelete = false }) { Text(stringResource(R.string.cancel), color = p.text2) } },
        )
    }
}

// ------------------------------------------------------------------ выбор станции

/** Станция для записи / расписания / будильника: «Мои станции», затем недавние. */
@Composable
fun StationPickerDialog(onDismiss: () -> Unit, onPick: (Station) -> Unit) {
    val p = LocalPalette.current
    val favs by Graph.library.favorites.collectAsStateWithLifecycle()
    val history by Graph.library.historyStations.collectAsStateWithLifecycle(emptyList())
    val stations = remember(favs, history) {
        (favs.mapNotNull { it.station } + history.mapNotNull { it.station }).distinctBy { it.uuid.ifEmpty { it.url } }.filter { it.url.isNotBlank() }
    }
    AlertDialog(
        onDismissRequest = onDismiss, containerColor = p.sheet,
        title = { Text(stringResource(R.string.pick_station), color = p.text) },
        text = {
            if (stations.isEmpty()) Text(stringResource(R.string.pick_station_empty), color = p.text2)
            else LazyColumn(Modifier.heightIn(max = 440.dp).testTag("station-picker")) {
                items(stations, key = { it.uuid.ifEmpty { it.url } }) { st ->
                    Row(
                        Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)).clickable { onPick(st) }.padding(vertical = 8.dp, horizontal = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        StationCover(st, 36.dp, shape = RoundedCornerShape(8.dp))
                        Spacer(Modifier.width(10.dp))
                        Text(st.name, color = p.text, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
        },
        confirmButton = { TextButton(onDismiss) { Text(stringResource(R.string.cancel), color = p.text2) } },
    )
}

// ------------------------------------------------------------------ время

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TimePickDialog(initialMin: Int, onDismiss: () -> Unit, onPick: (Int) -> Unit) {
    val p = LocalPalette.current
    val state = rememberTimePickerState(initialMin / 60, initialMin % 60, is24Hour = android.text.format.DateFormat.is24HourFormat(LocalContext.current))
    AlertDialog(
        onDismissRequest = onDismiss, containerColor = p.sheet,
        text = { TimePicker(state) },
        confirmButton = { TextButton({ onPick(state.hour * 60 + state.minute) }) { Text(stringResource(R.string.ok), color = p.text) } },
        dismissButton = { TextButton(onDismiss) { Text(stringResource(R.string.cancel), color = p.text2) } },
    )
}

/** Дни недели: «Однократно», «Каждый день», «По будням» и отдельные дни. */
@Composable
fun DaysPicker(days: Int, onChange: (Int) -> Unit) {
    val ctx = LocalContext.current
    Column {
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Chip(stringResource(R.string.once), days == 0, { onChange(0) })
            Chip(stringResource(R.string.every_day), days == Timing.ALL_DAYS, { onChange(Timing.ALL_DAYS) })
            Chip(stringResource(R.string.weekdays), days == Timing.WEEKDAYS, { onChange(Timing.WEEKDAYS) })
            Chip(stringResource(R.string.weekend), days == Timing.WEEKEND, { onChange(Timing.WEEKEND) })
        }
        Spacer(Modifier.height(8.dp))
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            (0..6).forEach { i ->
                val on = days and (1 shl i) != 0
                Chip(ctx.getString(RecSchedules.DAY_SHORT[i]), on, { onChange(days xor (1 shl i)) })
            }
        }
    }
}

/** Точные будильники: без разрешения Android может сдвинуть срабатывание на минуты. Спрашиваем при первом расписании/будильнике. */
@Composable
fun ExactAlarmHint() {
    val p = LocalPalette.current
    val ctx = LocalContext.current
    if (ExactAlarms.canExact(ctx)) return
    Column(Modifier.fillMaxWidth().padding(vertical = 6.dp).clip(RoundedCornerShape(12.dp)).background(p.red.copy(alpha = 0.12f)).padding(12.dp)) {
        Text(stringResource(R.string.exact_alarm_need), color = p.text, fontSize = 13.sp)
        Spacer(Modifier.height(6.dp))
        PillButton(stringResource(R.string.allow), { ExactAlarms.requestIntent(ctx)?.let { runCatching { ctx.startActivity(it) } } })
    }
}

// ------------------------------------------------------------------ расписание

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ScheduleSheet(initial: RecordScheduleRow, onDismiss: () -> Unit) {
    val p = LocalPalette.current
    val ctx = LocalContext.current
    var st by remember { mutableStateOf(initial.stationObj) }
    var startMin by remember { mutableIntStateOf(initial.startMin) }
    var endMin by remember { mutableIntStateOf(initial.endMin) }
    var days by remember { mutableIntStateOf(if (initial.id == 0L) Timing.ALL_DAYS else initial.days) }
    var mode by remember { mutableStateOf(if (initial.id == 0L) RecMode.FULL else initial.mode) }
    var pickStart by remember { mutableStateOf(false) }
    var pickEnd by remember { mutableStateOf(false) }
    var pickStation by remember { mutableStateOf(false) }
    ModalBottomSheet(onDismissRequest = onDismiss, containerColor = p.sheet) {
        Column(Modifier.verticalScroll(rememberScrollState()).padding(horizontal = 16.dp).padding(bottom = 20.dp).testTag("sched-sheet")) {
            Text(stringResource(if (initial.id == 0L) R.string.rec_schedule_new else R.string.rec_schedule_edit), color = p.text, style = MaterialTheme.typography.titleMedium)
            Spacer(Modifier.height(10.dp))
            Row(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(p.card).clickable { pickStation = true }.padding(10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                StationCover(st, 36.dp, shape = RoundedCornerShape(8.dp))
                Spacer(Modifier.width(10.dp))
                Text(st?.name ?: stringResource(R.string.pick_station), color = p.text, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                Ic(R.drawable.ic_chev, tint = p.text2, size = 18.dp)
            }
            Spacer(Modifier.height(12.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                TimeBox(stringResource(R.string.from_time), startMin) { pickStart = true }
                TimeBox(stringResource(R.string.to_time), endMin) { pickEnd = true }
            }
            Spacer(Modifier.height(12.dp))
            DaysPicker(days) { days = it }
            Spacer(Modifier.height(12.dp))
            Text(stringResource(R.string.s_rec_mode), color = p.text2, fontSize = 12.sp)
            Row(Modifier.horizontalScroll(rememberScrollState()).padding(top = 6.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf(RecMode.FULL, RecMode.SONGS, RecMode.STARRED).forEach { m -> Chip(Graph.recorder.modeText(m), m == mode, { mode = m }) }
            }
            ExactAlarmHint()
            Spacer(Modifier.height(14.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                PillButton(stringResource(R.string.save), {
                    val s = st
                    if (s == null) { Toast.makeText(ctx, R.string.pick_station, Toast.LENGTH_SHORT).show(); return@PillButton }
                    if (startMin == endMin) { Toast.makeText(ctx, R.string.rec_schedule_same_time, Toast.LENGTH_SHORT).show(); return@PillButton }
                    val once = if (days == 0) {
                        val now = LocalDateTime.now()
                        val today = now.toLocalDate().atStartOfDay().plusMinutes(startMin.toLong())
                        // уже идущее сегодня окно тоже считается — запись начнётся сразу
                        val endToday = today.plusMinutes((((endMin - startMin) % 1440 + 1440) % 1440).toLong().let { if (it == 0L) 1440 else it })
                        (if (endToday > now) now.toLocalDate() else now.toLocalDate().plusDays(1)).toString()
                    } else null
                    Graph.recSchedules.save(
                        initial.copy(station = s.toJson().toString(), stationName = s.name, startMin = startMin, endMin = endMin, days = days, onceDate = once, mode = mode, enabled = true, lastRun = if (initial.id == 0L) null else initial.lastRun),
                    )
                    onDismiss()
                }, modifier = Modifier.testTag("sched-save"))
                if (initial.id != 0L) PillButton(stringResource(R.string.delete), { Graph.recSchedules.delete(initial.id); onDismiss() }, primary = false)
            }
        }
    }
    if (pickStart) TimePickDialog(startMin, { pickStart = false }) { startMin = it; pickStart = false }
    if (pickEnd) TimePickDialog(endMin, { pickEnd = false }) { endMin = it; pickEnd = false }
    if (pickStation) StationPickerDialog({ pickStation = false }) { st = it; pickStation = false }
}

@Composable
fun TimeBox(label: String, min: Int, onClick: () -> Unit) {
    val p = LocalPalette.current
    Column(Modifier.clip(RoundedCornerShape(12.dp)).background(p.card).clickable(onClick = onClick).padding(horizontal = 16.dp, vertical = 8.dp)) {
        Text(label, color = p.text2, fontSize = 11.sp)
        Text(Timing.hhmm(min), color = p.text, fontSize = 24.sp, fontWeight = FontWeight.SemiBold)
    }
}
