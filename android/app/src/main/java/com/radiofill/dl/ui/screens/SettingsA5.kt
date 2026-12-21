package com.radiofill.dl.ui.screens

import android.content.Intent
import android.net.Uri
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.radiofill.dl.Graph
import com.radiofill.dl.R
import com.radiofill.dl.core.data.Settings
import com.radiofill.dl.feature.recorder.Converter
import com.radiofill.dl.feature.recorder.RecMode
import com.radiofill.dl.ui.PillButton
import com.radiofill.dl.ui.theme.LocalPalette
import java.util.Locale

// ------------------------------------------------------------------ Запись (ТЗ §5.1)

internal fun LazyListScope.recordSettingsItems(values: Map<String, Any?>) {
    val s = Graph.settings
    item { Group(R.drawable.ic_rec, stringResource(R.string.s_recording)) }
    item { RecordFolderRow(values[Settings.RECORD_DIR] as? String ?: "") }
    item {
        Choice(
            stringResource(R.string.s_rec_mode),
            listOf(RecMode.SONGS, RecMode.FULL, RecMode.STARRED).map { it to Graph.recorder.modeText(it) },
            values[Settings.RECORD_MODE] as? String ?: RecMode.SONGS,
        ) { s.set(Settings.RECORD_MODE, it) }
    }
    item {
        val opts = mutableListOf("original" to stringResource(R.string.rec_fmt_original))
        if (Converter.available) opts += listOf("mp3" to "MP3 320", "flac" to "FLAC", "opus" to "Opus")
        Choice(
            stringResource(R.string.s_rec_format), opts, values[Settings.RECORD_FORMAT] as? String ?: "original",
            hint = stringResource(if (Converter.available) R.string.s_rec_format_hint else R.string.s_rec_format_na),
        ) { s.set(Settings.RECORD_FORMAT, it) }
    }
    item {
        Choice(
            stringResource(R.string.s_rec_min_song),
            listOf(0, 30, 60, 90, 120).map { it.toString() to if (it == 0) stringResource(R.string.off_word) else stringResource(R.string.n_sec, it) },
            ((values[Settings.RECORD_MIN_SONG] as? Number)?.toInt() ?: 60).toString(), hint = stringResource(R.string.s_rec_min_song_hint),
        ) { s.set(Settings.RECORD_MIN_SONG, it.toInt()) }
    }
    item {
        Choice(
            stringResource(R.string.s_rec_offset),
            listOf(-5.0, -3.0, -1.0, 0.0, 1.0, 3.0, 5.0, 10.0).map { v -> fmtOffset(v) to (if (v > 0) "+" else "") + stringResource(R.string.n_sec_d, fmtOffset(v)) },
            fmtOffset((values[Settings.RECORD_OFFSET] as? Number)?.toDouble() ?: 0.0), hint = stringResource(R.string.s_rec_offset_hint),
        ) { s.set(Settings.RECORD_OFFSET, it.toDouble()) }
    }
    item {
        Choice(
            stringResource(R.string.s_rec_incomplete),
            listOf("mark" to stringResource(R.string.rec_inc_mark), "keep" to stringResource(R.string.rec_inc_keep), "delete" to stringResource(R.string.rec_inc_delete)),
            values[Settings.RECORD_INCOMPLETE] as? String ?: "mark",
        ) { s.set(Settings.RECORD_INCOMPLETE, it) }
    }
    item {
        Choice(
            stringResource(R.string.s_rec_duplicates),
            listOf("skip" to stringResource(R.string.rec_dup_skip), "number" to stringResource(R.string.rec_dup_number)),
            values[Settings.RECORD_DUPLICATES] as? String ?: "skip",
        ) { s.set(Settings.RECORD_DUPLICATES, it) }
    }
    item {
        Choice(
            stringResource(R.string.s_rec_max_min),
            listOf(0, 30, 60, 120, 240, 480).map { it.toString() to if (it == 0) stringResource(R.string.no_limit) else stringResource(R.string.n_min, it) },
            ((values[Settings.RECORD_MAX_MINUTES] as? Number)?.toInt() ?: 0).toString(),
        ) { s.set(Settings.RECORD_MAX_MINUTES, it.toInt()) }
    }
    item {
        Choice(
            stringResource(R.string.s_rec_max_mb),
            listOf(0, 100, 250, 500, 1000, 2000).map { it.toString() to if (it == 0) stringResource(R.string.no_limit) else stringResource(R.string.n_mb, it) },
            ((values[Settings.RECORD_MAX_MB] as? Number)?.toInt() ?: 0).toString(), hint = stringResource(R.string.s_rec_max_hint),
        ) { s.set(Settings.RECORD_MAX_MB, it.toInt()) }
    }
    item {
        Choice(
            stringResource(R.string.s_rec_sessions), (1..5).map { it.toString() to it.toString() },
            ((values[Settings.RECORD_MAX_SESSIONS] as? Number)?.toInt() ?: 3).toString(), hint = stringResource(R.string.s_rec_sessions_hint),
        ) { s.set(Settings.RECORD_MAX_SESSIONS, it.toInt()) }
    }
}

private fun fmtOffset(v: Double) = if (v == v.toLong().toDouble()) v.toLong().toString() else String.format(Locale.ROOT, "%.1f", v)

@Composable
private fun RecordFolderRow(dir: String) {
    val p = LocalPalette.current
    val ctx = LocalContext.current
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri: Uri? ->
        if (uri != null) {
            runCatching {
                ctx.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
            }
            Graph.settings.set(Settings.RECORD_DIR, uri.toString())
        }
    }
    Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
        Text(stringResource(R.string.rec_folder), color = p.text, style = MaterialTheme.typography.bodyLarge)
        Text(Graph.recorder.storage.baseLabel(), color = p.text2, style = MaterialTheme.typography.bodySmall)
        Spacer(Modifier.height(8.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            PillButton(stringResource(R.string.change), { runCatching { pick.launch(null) } }, primary = false)
            if (dir.isNotBlank()) PillButton(stringResource(R.string.reset_default), { Graph.settings.set(Settings.RECORD_DIR, "") }, primary = false)
        }
    }
}

// ------------------------------------------------------------------ Уведомления о песнях (ТЗ §9.2)

internal fun LazyListScope.notifySettingsItems(values: Map<String, Any?>) {
    val s = Graph.settings
    val on = values[Settings.NOTIFY_ENABLED] as? Boolean ?: false
    item { Group(R.drawable.ic_bell, stringResource(R.string.s_notify)) }
    item { Toggle(stringResource(R.string.s_notify_songs), stringResource(R.string.s_notify_songs_hint), on) { s.set(Settings.NOTIFY_ENABLED, it) } }
    if (on) {
        item {
            Choice(
                stringResource(R.string.s_notify_when),
                listOf("hidden" to stringResource(R.string.notify_hidden), "always" to stringResource(R.string.notify_always)),
                values[Settings.NOTIFY_WHEN] as? String ?: "hidden",
            ) { s.set(Settings.NOTIFY_WHEN, it) }
        }
        item { Toggle(stringResource(R.string.s_notify_radio_only), "", values[Settings.NOTIFY_RADIO_ONLY] as? Boolean ?: false) { s.set(Settings.NOTIFY_RADIO_ONLY, it) } }
        item { Toggle(stringResource(R.string.s_notify_fav_only), "", values[Settings.NOTIFY_FAV_ONLY] as? Boolean ?: false) { s.set(Settings.NOTIFY_FAV_ONLY, it) } }
        item { Toggle(stringResource(R.string.s_notify_sound), "", values[Settings.NOTIFY_SOUND] as? Boolean ?: false) { s.set(Settings.NOTIFY_SOUND, it) } }
    }
    item { Toggle(stringResource(R.string.s_notify_record), "", values[Settings.NOTIFY_RECORD] as? Boolean ?: true) { s.set(Settings.NOTIFY_RECORD, it) } }
    item {
        val ctx = LocalContext.current
        Row(
            Modifier.fillMaxWidth().clickable {
                runCatching {
                    ctx.startActivity(Intent(android.provider.Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(android.provider.Settings.EXTRA_APP_PACKAGE, ctx.packageName))
                }
            }.padding(horizontal = 16.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(stringResource(R.string.s_notify_system), color = LocalPalette.current.text, style = MaterialTheme.typography.bodyLarge)
        }
    }
}

// ------------------------------------------------------------------ Воспроизведение (ТЗ §9.1) и будильник

internal fun LazyListScope.playbackA5Items(values: Map<String, Any?>) {
    val s = Graph.settings
    item {
        Choice(
            stringResource(R.string.s_duck),
            listOf("duck" to stringResource(R.string.duck_quiet), "pause" to stringResource(R.string.duck_pause)),
            values[Settings.DUCK_MODE] as? String ?: "duck", hint = stringResource(R.string.s_duck_hint),
        ) { s.set(Settings.DUCK_MODE, it) }
    }
    item {
        Toggle(stringResource(R.string.s_resume_headphones), stringResource(R.string.s_resume_headphones_hint), values[Settings.RESUME_HEADPHONES] as? Boolean ?: false) {
            s.set(Settings.RESUME_HEADPHONES, it)
        }
    }
}

internal fun LazyListScope.alarmSettingsItems(values: Map<String, Any?>) {
    val s = Graph.settings
    item { Group(R.drawable.ic_alarm, stringResource(R.string.alarms)) }
    item {
        Choice(
            stringResource(R.string.s_snooze), listOf(5, 10, 15, 20, 30).map { it.toString() to stringResource(R.string.n_min, it) },
            ((values[Settings.ALARM_SNOOZE] as? Number)?.toInt() ?: 10).toString(),
        ) { s.set(Settings.ALARM_SNOOZE, it.toInt()) }
    }
}

// ------------------------------------------------------------------ подсказки по брендам (ТЗ §9.4)

/** Где у производителя прячется «не убивать в фоне». null — для «чистого» Android хватает исключения из оптимизации. */
fun brandHintRes(manufacturer: String = Build.MANUFACTURER): Int? {
    val m = manufacturer.lowercase(Locale.ROOT)
    return when {
        "xiaomi" in m || "redmi" in m || "poco" in m -> R.string.hint_xiaomi
        "honor" in m -> R.string.hint_honor
        "huawei" in m -> R.string.hint_huawei
        "samsung" in m -> R.string.hint_samsung
        "oppo" in m || "realme" in m || "oneplus" in m -> R.string.hint_oppo
        "vivo" in m -> R.string.hint_vivo
        else -> null
    }
}
