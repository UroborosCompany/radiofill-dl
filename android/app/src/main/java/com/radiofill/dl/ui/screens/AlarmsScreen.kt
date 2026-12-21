package com.radiofill.dl.ui.screens

import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.lifecycle.repeatOnLifecycle
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.radiofill.dl.Graph
import com.radiofill.dl.R
import com.radiofill.dl.core.data.AlarmRow
import com.radiofill.dl.core.player.PlaybackState
import com.radiofill.dl.core.sched.AlarmService
import com.radiofill.dl.core.sched.AlarmSource
import com.radiofill.dl.core.sched.Alarms
import com.radiofill.dl.core.sched.ExactAlarms
import com.radiofill.dl.core.sched.Timing
import com.radiofill.dl.ui.AppActions
import com.radiofill.dl.ui.Chip
import com.radiofill.dl.ui.EmptyState
import com.radiofill.dl.ui.IconBtn
import com.radiofill.dl.ui.PillButton
import com.radiofill.dl.ui.ScreenHeader
import com.radiofill.dl.ui.rfSwitchColors
import com.radiofill.dl.ui.theme.LocalPalette
import kotlinx.coroutines.delay
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId

/** «Будильники» (ТЗ §9.3): список, следующий звонок, «Отложено до …». */
@Composable
fun AlarmsScreen(a: AppActions) {
    val p = LocalPalette.current
    val ctx = LocalContext.current
    val alarms by Graph.alarms.list.collectAsStateWithLifecycle()
    val values by Graph.settings.values.collectAsStateWithLifecycle()
    var edit by remember { mutableStateOf<AlarmRow?>(null) }
    var confirmDelete by remember { mutableStateOf<AlarmRow?>(null) }
    var tick by remember { mutableLongStateOf(0L) }
    LaunchedEffect(Unit) { while (true) { delay(30_000); tick++ } }
    val snoozeAt = remember(values, tick) { Graph.alarms.snoozeAtMs.takeIf { it > System.currentTimeMillis() } }

    LazyColumn(contentPadding = PaddingValues(bottom = 16.dp), modifier = Modifier.testTag("alarms")) {
        item {
            ScreenHeader(stringResource(R.string.alarms), onBack = a.back) {
                IconBtn(R.drawable.ic_plus, { edit = newAlarm() }, modifier = Modifier.testTag("alarm-add"))
            }
        }
        item {
            val next = remember(alarms, values, tick) { Graph.alarms.nextAt(alarms) }
            if (next != null) {
                val w = LocalDateTime.ofInstant(Instant.ofEpochMilli(next), ZoneId.systemDefault())
                val now = LocalDateTime.now()
                Text(
                    stringResource(R.string.alarm_next, Alarms.whenText(ctx, w, now)) + " · " + Alarms.untilText(ctx, w, now),
                    color = p.text2, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
                )
            }
        }
        if (snoozeAt != null) item {
            Row(
                Modifier.padding(horizontal = 12.dp, vertical = 6.dp).fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(p.card).padding(12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    stringResource(R.string.alarm_snoozed_until, java.text.DateFormat.getTimeInstance(java.text.DateFormat.SHORT).format(java.util.Date(snoozeAt))),
                    color = p.text, modifier = Modifier.weight(1f),
                )
                TextButton({ Graph.alarms.cancelSnooze() }) { Text(stringResource(R.string.cancel), color = p.text) }
            }
        }
        item { LockScreenHint() }
        if (alarms.isEmpty()) item { EmptyState(R.drawable.ic_alarm, stringResource(R.string.alarms_empty), stringResource(R.string.alarms_empty_hint)) }
        items(alarms, key = { it.id }) { al -> AlarmCard(al, onLongClick = { confirmDelete = al }) { edit = al } }
    }
    edit?.let { al -> AlarmSheet(al, onDismiss = { edit = null }) }
    confirmDelete?.let { al ->
        AlertDialog(
            onDismissRequest = { confirmDelete = null }, containerColor = p.sheet,
            title = { Text(stringResource(R.string.alarm_delete_q, Timing.hhmm(al.timeMin)), color = p.text) },
            text = {
                Text(
                    listOf(al.label, com.radiofill.dl.feature.recorder.RecSchedules.daysText(ctx, al.days, al.onceDate)).filter { it.isNotBlank() }.joinToString(" · "),
                    color = p.text2,
                )
            },
            confirmButton = {
                TextButton({ Graph.alarms.delete(al.id); confirmDelete = null }, modifier = Modifier.testTag("alarm-delete-ok")) {
                    Text(stringResource(R.string.delete), color = p.red)
                }
            },
            dismissButton = { TextButton({ confirmDelete = null }) { Text(stringResource(R.string.cancel), color = p.text2) } },
        )
    }
}

private fun newAlarm(): AlarmRow {
    val st = PlaybackState.now.value.station ?: Graph.library.favorites.value.firstNotNullOfOrNull { it.station }
    val src = if (st != null) AlarmSource(AlarmSource.STATION, st, name = st.name) else AlarmSource(AlarmSource.STATION)
    return AlarmRow(timeMin = 7 * 60, days = Timing.WEEKDAYS, source = src.toJson())
}

@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
private fun AlarmCard(al: AlarmRow, onLongClick: () -> Unit, onClick: () -> Unit) {
    val p = LocalPalette.current
    val ctx = LocalContext.current
    val src = remember(al.source) { AlarmSource.parse(al.source) }
    Row(
        Modifier.padding(horizontal = 12.dp, vertical = 4.dp).fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(p.card)
            .combinedClickable(onClick = onClick, onLongClick = onLongClick).padding(horizontal = 14.dp, vertical = 10.dp).testTag("alarm-card"),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(Timing.hhmm(al.timeMin), color = if (al.enabled) p.text else p.text2, fontSize = 30.sp, fontWeight = FontWeight.Light)
            Text(
                listOf(al.label, com.radiofill.dl.feature.recorder.RecSchedules.daysText(ctx, al.days, al.onceDate), AlarmService.sourceName(ctx, src))
                    .filter { it.isNotBlank() }.joinToString(" · "),
                color = p.text2, fontSize = 12.5.sp, maxLines = 2, overflow = TextOverflow.Ellipsis,
            )
        }
        Switch(al.enabled, { Graph.alarms.setEnabled(al, it) }, colors = rfSwitchColors())
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun AlarmSheet(initial: AlarmRow, onDismiss: () -> Unit) {
    val p = LocalPalette.current
    val ctx = LocalContext.current
    var timeMin by remember { mutableIntStateOf(initial.timeMin) }
    var days by remember { mutableIntStateOf(initial.days) }
    var src by remember { mutableStateOf(AlarmSource.parse(initial.source)) }
    var fade by remember { mutableIntStateOf(initial.fadeMin) }
    var volume by remember { mutableFloatStateOf(initial.volume.toFloat()) }
    var shuffle by remember { mutableStateOf(initial.shuffle) }
    var label by remember { mutableStateOf(initial.label) }
    var pickTime by remember { mutableStateOf(false) }
    var pickStation by remember { mutableStateOf(false) }
    var pickPlaylist by remember { mutableStateOf(false) }
    fun current() = initial.copy(timeMin = timeMin, days = days, source = src.toJson(), fadeMin = fade, volume = volume.toDouble(), shuffle = shuffle, label = label.trim(), enabled = true,
        onceDate = if (days == 0) Timing.defaultOnceDate(timeMin, LocalDateTime.now()) else null)

    ModalBottomSheet(onDismissRequest = onDismiss, containerColor = p.sheet) {
        Column(Modifier.verticalScroll(rememberScrollState()).padding(horizontal = 16.dp).padding(bottom = 20.dp).testTag("alarm-sheet")) {
            Text(stringResource(if (initial.id == 0L) R.string.alarm_new else R.string.alarm_edit), color = p.text, style = MaterialTheme.typography.titleMedium)
            Spacer(Modifier.height(8.dp))
            Text(
                Timing.hhmm(timeMin), color = p.text, fontSize = 52.sp, fontWeight = FontWeight.Light,
                modifier = Modifier.clip(RoundedCornerShape(12.dp)).clickable { pickTime = true }.padding(horizontal = 8.dp).testTag("alarm-time"),
            )
            DaysPicker(days) { days = it }
            Spacer(Modifier.height(14.dp))
            Text(stringResource(R.string.alarm_source), color = p.text2, fontSize = 12.sp)
            Row(Modifier.horizontalScroll(rememberScrollState()).padding(top = 6.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Chip(
                    if (src.kind == AlarmSource.STATION && src.station != null) src.station!!.name else stringResource(R.string.station_word),
                    src.kind == AlarmSource.STATION, { pickStation = true }, icon = R.drawable.ic_radio,
                )
                Chip(
                    if (src.kind == AlarmSource.PLAYLIST) src.name else stringResource(R.string.playlist_word),
                    src.kind == AlarmSource.PLAYLIST, { pickPlaylist = true }, icon = R.drawable.ic_list,
                )
                Chip(stringResource(R.string.liked_tracks), src.kind == AlarmSource.LIKED, { src = AlarmSource(AlarmSource.LIKED, name = ctx.getString(R.string.liked_tracks)) }, icon = R.drawable.ic_heart)
            }
            if (src.kind != AlarmSource.STATION) {
                Row(Modifier.fillMaxWidth().clickable { shuffle = !shuffle }.padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(stringResource(R.string.shuffle_word), color = p.text, modifier = Modifier.weight(1f))
                    Switch(shuffle, { shuffle = it }, colors = rfSwitchColors())
                }
            }
            Spacer(Modifier.height(12.dp))
            Text(stringResource(R.string.alarm_fade), color = p.text2, fontSize = 12.sp)
            Row(Modifier.horizontalScroll(rememberScrollState()).padding(top = 6.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf(0, 1, 3, 5, 10).forEach { m -> Chip(if (m == 0) stringResource(R.string.fade_off) else stringResource(R.string.n_min, m), fade == m, { fade = m }) }
            }
            Spacer(Modifier.height(12.dp))
            Text(stringResource(R.string.alarm_volume, volume.toInt()), color = p.text2, fontSize = 12.sp)
            Slider(
                volume, { volume = it }, valueRange = 5f..100f,
                colors = SliderDefaults.colors(thumbColor = p.text, activeTrackColor = p.fill2, inactiveTrackColor = p.track),
            )
            OutlinedTextField(label, { label = it }, singleLine = true, label = { Text(stringResource(R.string.alarm_label)) }, modifier = Modifier.fillMaxWidth())
            ExactAlarmHint()
            if (!ExactAlarms.canFullScreen(ctx)) {
                Column(Modifier.fillMaxWidth().padding(vertical = 6.dp).clip(RoundedCornerShape(12.dp)).background(p.red.copy(alpha = 0.12f)).padding(12.dp)) {
                    Text(stringResource(R.string.fullscreen_need), color = p.text, fontSize = 13.sp)
                    Spacer(Modifier.height(6.dp))
                    PillButton(stringResource(R.string.allow), { ExactAlarms.fullScreenIntent(ctx)?.let { runCatching { ctx.startActivity(it) } } })
                }
            }
            Spacer(Modifier.height(14.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                PillButton(stringResource(R.string.save), {
                    val al = current()
                    Graph.alarms.save(al)
                    val at = Timing.nextRing(al.timeMin, al.days, al.onceDate, true, LocalDateTime.now())
                    if (at != null) Toast.makeText(ctx, ctx.getString(R.string.alarm_set_in, Alarms.untilText(ctx, at, LocalDateTime.now())), Toast.LENGTH_SHORT).show()
                    onDismiss()
                }, modifier = Modifier.testTag("alarm-save"))
                PillButton(stringResource(R.string.alarm_try), { Graph.alarms.test(current()) }, primary = false)
                if (initial.id != 0L) PillButton(stringResource(R.string.delete), { Graph.alarms.delete(initial.id); onDismiss() }, primary = false)
            }
        }
    }
    if (pickTime) TimePickDialog(timeMin, { pickTime = false }) { timeMin = it; pickTime = false }
    if (pickStation) StationPickerDialog({ pickStation = false }) { st -> src = AlarmSource(AlarmSource.STATION, st, name = st.name); pickStation = false }
    if (pickPlaylist) PlaylistPickerDialog({ pickPlaylist = false }) { id, name -> src = AlarmSource(AlarmSource.PLAYLIST, id = id, name = name); pickPlaylist = false }
}

@Composable
private fun PlaylistPickerDialog(onDismiss: () -> Unit, onPick: (Long, String) -> Unit) {
    val p = LocalPalette.current
    val lists by Graph.ytLibrary.playlists.collectAsStateWithLifecycle()
    AlertDialog(
        onDismissRequest = onDismiss, containerColor = p.sheet,
        title = { Text(stringResource(R.string.playlist_word), color = p.text) },
        text = {
            if (lists.isEmpty()) Text(stringResource(R.string.no_playlists), color = p.text2)
            else LazyColumn(Modifier.heightIn(max = 420.dp)) {
                items(lists, key = { it.id }) { pl ->
                    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)).clickable { onPick(pl.id, pl.name) }.padding(10.dp)) {
                        Text(pl.name, color = p.text, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Spacer(Modifier.width(8.dp))
                        Text(pl.count.toString(), color = p.text2)
                    }
                }
            }
        },
        confirmButton = { TextButton(onDismiss) { Text(stringResource(R.string.cancel), color = p.text2) } },
    )
}

/**
 * Окно будильника поверх экрана блокировки: на Android 14+ нужно разрешение «Полноэкранные уведомления»,
 * у Xiaomi, Huawei, OPPO, vivo — ещё и своё «Показывать на экране блокировки».
 */
@Composable
private fun LockScreenHint() {
    val p = LocalPalette.current
    val ctx = LocalContext.current
    val values by Graph.settings.values.collectAsStateWithLifecycle()
    var tick by remember { mutableIntStateOf(0) }
    val lifecycle = androidx.lifecycle.compose.LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(Unit) { lifecycle.repeatOnLifecycle(androidx.lifecycle.Lifecycle.State.RESUMED) { tick++ } }
    val fullScreenOk = remember(tick) { ExactAlarms.canFullScreen(ctx) }
    val brand = remember { lockHintRes() }
    val brandSeen = values[LOCK_HINT_SEEN] as? Boolean ?: false
    if (fullScreenOk && (brand == null || brandSeen)) return
    Column(
        Modifier.padding(horizontal = 12.dp, vertical = 6.dp).fillMaxWidth().clip(RoundedCornerShape(14.dp))
            .background(p.red.copy(alpha = 0.12f)).padding(12.dp).testTag("lock-hint"),
    ) {
        Text(stringResource(R.string.alarm_lock_title), color = p.text, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
        Spacer(Modifier.height(4.dp))
        Text(
            if (!fullScreenOk) stringResource(R.string.fullscreen_need) else stringResource(brand!!),
            color = p.text2, fontSize = 13.sp,
        )
        Spacer(Modifier.height(8.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (!fullScreenOk) PillButton(stringResource(R.string.allow), { ExactAlarms.fullScreenIntent(ctx)?.let { runCatching { ctx.startActivity(it) } } })
            else {
                PillButton(stringResource(R.string.open_settings), { openAppPermissions(ctx) })
                PillButton(stringResource(R.string.got_it), { Graph.settings.set(LOCK_HINT_SEEN, true) }, primary = false)
            }
        }
    }
}

private const val LOCK_HINT_SEEN = "s.alarmLockHintSeen"

/** Подсказка производителя: где разрешить показ поверх экрана блокировки. null — на «чистом» Android не нужно. */
fun lockHintRes(manufacturer: String = android.os.Build.MANUFACTURER): Int? {
    val m = manufacturer.lowercase(java.util.Locale.ROOT)
    return when {
        "xiaomi" in m || "redmi" in m || "poco" in m -> R.string.lock_xiaomi
        "huawei" in m || "honor" in m -> R.string.lock_huawei
        "oppo" in m || "realme" in m || "oneplus" in m -> R.string.lock_oppo
        "vivo" in m -> R.string.lock_vivo
        else -> null
    }
}

/** Xiaomi: сразу экран «Другие разрешения»; у остальных — страница приложения в настройках. */
private fun openAppPermissions(ctx: android.content.Context) {
    val pkg = ctx.packageName
    val miui = android.content.Intent("miui.intent.action.APP_PERM_EDITOR")
        .setClassName("com.miui.securitycenter", "com.miui.permcenter.permissions.PermissionsEditorActivity")
        .putExtra("extra_pkgname", pkg)
    val details = android.content.Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS, android.net.Uri.parse("package:$pkg"))
    if (lockHintRes() == R.string.lock_xiaomi && runCatching { ctx.startActivity(miui) }.isSuccess) return
    runCatching { ctx.startActivity(details) }
}
