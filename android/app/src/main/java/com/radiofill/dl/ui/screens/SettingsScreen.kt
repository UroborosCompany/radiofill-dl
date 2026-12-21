package com.radiofill.dl.ui.screens

import com.radiofill.dl.ui.player.EqSheet
import com.radiofill.dl.ui.player.LabeledSlider
import com.radiofill.dl.ui.player.PresetPickerMenu
import com.radiofill.dl.ui.player.presetTitle
import androidx.compose.ui.platform.testTag
import android.widget.Toast
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.Box
import kotlin.math.roundToInt
import android.annotation.SuppressLint
import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.PowerManager
import android.provider.Settings as AndroidSettings
import androidx.appcompat.app.AppCompatDelegate
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.toClipEntry
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.net.toUri
import androidx.core.os.LocaleListCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import com.radiofill.dl.BuildConfig
import com.radiofill.dl.Graph
import com.radiofill.dl.R
import com.radiofill.dl.core.CrashLog
import com.radiofill.dl.core.data.Settings
import com.radiofill.dl.core.player.AppVolume
import com.radiofill.dl.ui.AppActions
import com.radiofill.dl.ui.Chip
import com.radiofill.dl.ui.Ic
import com.radiofill.dl.ui.PillButton
import com.radiofill.dl.ui.ScreenHeader
import com.radiofill.dl.ui.theme.LocalPalette
import kotlinx.coroutines.launch
import androidx.compose.foundation.Image
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import com.radiofill.dl.feature.update.AppUpdater
import java.util.Locale

@Composable
fun SettingsScreen(a: AppActions) {
    val p = LocalPalette.current
    val ctx = LocalContext.current
    val values by Graph.settings.values.collectAsStateWithLifecycle()
    val s = Graph.settings
    var countryPicker by remember { mutableStateOf(false) }
    var crashText by remember { mutableStateOf(CrashLog.read()) }
    var showCrash by remember { mutableStateOf(false) }
    var eqOpen by remember { mutableStateOf(false) }
    var radioPresetMenu by remember { mutableStateOf(false) }
    val eqUi by Graph.eq.ui.collectAsStateWithLifecycle()
    var batteryOk by remember { mutableStateOf(isIgnoringBattery(ctx)) }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(Unit) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) { batteryOk = isIgnoringBattery(ctx) }
    }
    // значения читаем из values, чтобы экран обновлялся сразу после переключения
    val theme = values[Settings.THEME] as? String ?: "dark"
    val language = values[Settings.LANGUAGE] as? String ?: "system"
    val curve = values[Settings.VOLUME_CURVE] as? String ?: "natural"
    val fade = values[Settings.FADE] as? Boolean ?: true
    val volKeys = values[Settings.VOLUME_KEYS] as? Boolean ?: false
    val reconnect = values[Settings.RECONNECT] as? Boolean ?: true
    val startLast = values[Settings.START_LAST] as? Boolean ?: false
    val countryOverride = values[Settings.COUNTRY] as? String ?: ""
    val country = countryOverride.ifBlank { Settings.systemCountry() }

    LazyColumn(contentPadding = PaddingValues(bottom = 24.dp)) {
        item { ScreenHeader(stringResource(R.string.settings), onBack = a.back) }

        // ---------- Оформление ----------
        item { Group(R.drawable.ic_palette, stringResource(R.string.s_appearance)) }
        item {
            Choice(
                stringResource(R.string.s_theme),
                listOf("dark" to stringResource(R.string.theme_graphite), "light" to stringResource(R.string.theme_platinum), "system" to stringResource(R.string.as_system)),
                theme,
            ) { s.set(Settings.THEME, it) }
        }
        item {
            Choice(
                stringResource(R.string.s_language),
                listOf("system" to stringResource(R.string.as_system), "ru" to "Русский", "en" to "English"),
                language,
            ) {
                s.set(Settings.LANGUAGE, it)
                AppCompatDelegate.setApplicationLocales(
                    if (it == "system") LocaleListCompat.getEmptyLocaleList() else LocaleListCompat.forLanguageTags(it),
                )
            }
        }

        // ---------- Громкость ----------
        item { Group(R.drawable.ic_vol2, stringResource(R.string.s_volume)) }
        item {
            Choice(
                stringResource(R.string.s_volume_curve),
                listOf("natural" to stringResource(R.string.curve_natural), "linear" to stringResource(R.string.curve_linear)),
                curve,
                hint = stringResource(R.string.s_volume_curve_hint),
            ) { s.set(Settings.VOLUME_CURVE, it); AppVolume.curve.value = it }
        }
        item {
            Toggle(stringResource(R.string.s_fade), stringResource(R.string.s_fade_hint), fade) {
                s.set(Settings.FADE, it); AppVolume.fadeEnabled.value = it
            }
        }
        item {
            Toggle(stringResource(R.string.s_volume_keys), stringResource(R.string.s_volume_keys_hint), volKeys) { s.set(Settings.VOLUME_KEYS, it) }
        }
        playbackA5Items(values)

        // ---------- Звук ----------
        item { Group(R.drawable.ic_eqbars, stringResource(R.string.s_sound)) }
        item {
            Row(
                Modifier.fillMaxWidth().clickable { eqOpen = true }.padding(horizontal = 16.dp, vertical = 10.dp).testTag("s_eq"),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Text(stringResource(R.string.eq_title), color = p.text, style = MaterialTheme.typography.bodyLarge)
                    Text(
                        if (!eqUi.enabled) stringResource(R.string.off_word) else presetTitle(eqUi.presetId),
                        color = p.text2, style = MaterialTheme.typography.bodySmall,
                    )
                }
                Ic(R.drawable.ic_eq, tint = if (eqUi.isActive) p.text else p.text2, size = 20.dp)
            }
        }
        item {
            Choice(
                stringResource(R.string.s_normalizer),
                listOf("off" to stringResource(R.string.off_word), "dynaudnorm" to stringResource(R.string.norm_dyn), "loudnorm" to stringResource(R.string.norm_loud)),
                eqUi.normalizer,
                hint = stringResource(R.string.s_normalizer_hint),
            ) { Graph.eq.setNormalizer(it) }
        }
        item {
            Column(Modifier.padding(horizontal = 16.dp, vertical = 4.dp)) {
                LabeledSlider(
                    stringResource(R.string.s_balance), eqUi.balance, -1.0, 1.0, false,
                    value = balanceLabel(eqUi.balance), onChange = { Graph.eq.setBalance(it) }, tag = "s_balance", step = 0.05,
                )
                LabeledSlider(
                    stringResource(R.string.s_width), eqUi.width, 0.0, 1.0, eqUi.mono,
                    value = "${(eqUi.width * 100).roundToInt()} %", onChange = { Graph.eq.setWidth(it) }, tag = "s_width", step = 0.05,
                )
            }
        }
        item { Toggle(stringResource(R.string.s_mono), stringResource(R.string.s_mono_hint), eqUi.mono) { Graph.eq.setMono(it) } }
        item {
            Row(
                Modifier.fillMaxWidth().clickable { radioPresetMenu = true }.padding(horizontal = 16.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Text(stringResource(R.string.s_radio_preset), color = p.text, style = MaterialTheme.typography.bodyLarge)
                    Text(stringResource(R.string.s_radio_preset_hint), color = p.text2, style = MaterialTheme.typography.bodySmall)
                }
                Box {
                    Text(
                        if (eqUi.radioPreset.isEmpty()) stringResource(R.string.eq_none) else presetTitle(eqUi.radioPreset),
                        color = p.text, style = MaterialTheme.typography.bodyMedium,
                    )
                    PresetPickerMenu(radioPresetMenu, eqUi, onDismiss = { radioPresetMenu = false }) { Graph.eq.setRadioPreset(it); radioPresetMenu = false }
                }
            }
        }

        // ---------- Радио ----------
        item { Group(R.drawable.ic_radio, stringResource(R.string.tab_radio)) }
        item {
            Row(
                Modifier.fillMaxWidth().clickable { countryPicker = true }.padding(horizontal = 16.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Text(stringResource(R.string.s_my_country), color = p.text, style = MaterialTheme.typography.bodyLarge)
                    Text(
                        countryName(country) + if (countryOverride.isBlank()) " · " + stringResource(R.string.as_system_lower) else "",
                        color = p.text2, style = MaterialTheme.typography.bodySmall,
                    )
                }
                Ic(R.drawable.ic_chev, tint = p.text2, size = 18.dp)
            }
        }
        item { Toggle(stringResource(R.string.s_reconnect), stringResource(R.string.s_reconnect_hint), reconnect) { s.set(Settings.RECONNECT, it) } }
        item { Toggle(stringResource(R.string.s_start_last), "", startLast) { s.set(Settings.START_LAST, it) } }

        // ---------- YouTube ----------
        ytSettingsItems(values)

        // ---------- Запись, уведомления, будильник ----------
        recordSettingsItems(values)
        notifySettingsItems(values)
        alarmSettingsItems(values)

        // ---------- Текст песни ----------
        lyricsSettingsItems(values)

        // ---------- Батарея и фон ----------
        item { Group(R.drawable.ic_batt2, stringResource(R.string.s_battery)) }
        item {
            Column(Modifier.padding(horizontal = 16.dp, vertical = 6.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        stringResource(if (batteryOk) R.string.battery_ok else R.string.battery_restricted),
                        color = if (batteryOk) p.text else p.red, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f),
                    )
                }
                Spacer(Modifier.height(4.dp))
                Text(stringResource(R.string.battery_hint, Build.MANUFACTURER.replaceFirstChar { it.uppercase() }), color = p.text2, style = MaterialTheme.typography.bodySmall)
                brandHintRes()?.let { Spacer(Modifier.height(6.dp)); Text(stringResource(it), color = p.text, style = MaterialTheme.typography.bodySmall) }
                Spacer(Modifier.height(10.dp))
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (!batteryOk) PillButton(stringResource(R.string.battery_allow), { requestIgnoreBattery(ctx) })
                    PillButton(stringResource(R.string.app_settings), {
                        ctx.startActivity(Intent(AndroidSettings.ACTION_APPLICATION_DETAILS_SETTINGS, "package:${ctx.packageName}".toUri()))
                    }, primary = batteryOk)
                    PillButton(stringResource(R.string.battery_guide), {
                        val brand = Build.MANUFACTURER.lowercase(Locale.ROOT).replace(" ", "-")
                        runCatching { ctx.startActivity(Intent(Intent.ACTION_VIEW, "https://dontkillmyapp.com/$brand".toUri())) }
                    }, primary = false)
                }
            }
        }

        // ---------- Помощь ----------
        item { Group(R.drawable.ic_help, stringResource(R.string.s_help)) }
        item {
            Row(
                Modifier.fillMaxWidth().clickable { a.open(com.radiofill.dl.ui.Page.Help) }.padding(horizontal = 16.dp, vertical = 10.dp).testTag("s_help"),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Text(stringResource(R.string.help_open), color = p.text, style = MaterialTheme.typography.bodyLarge)
                    Text(stringResource(R.string.help_open_hint), color = p.text2, style = MaterialTheme.typography.bodySmall)
                }
                Ic(R.drawable.ic_chev, tint = p.text2, size = 18.dp)
            }
        }

        // ---------- О программе ----------
        item { Group(R.drawable.ic_info, stringResource(R.string.s_about)) }
        item {
            Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                Image(
                    painterResource(R.drawable.logo_uroboros), contentDescription = "Uroboros Company",
                    modifier = Modifier.size(150.dp).clip(RoundedCornerShape(12.dp))
                        .clickable { openUrl(ctx, AppUpdater.COMPANY_URL) }.testTag("about_logo"),
                )
                Spacer(Modifier.height(8.dp))
                Text("RadioFill DL ${BuildConfig.VERSION_NAME}", color = p.text, style = MaterialTheme.typography.bodyLarge)
                Text(stringResource(R.string.about_text), color = p.text2, style = MaterialTheme.typography.bodySmall, textAlign = TextAlign.Center)
                Spacer(Modifier.height(6.dp))
                Text(stringResource(R.string.about_company), color = p.text2, style = MaterialTheme.typography.bodySmall)
                Text(
                    stringResource(R.string.about_github), color = p.text, style = MaterialTheme.typography.bodyMedium,
                    textDecoration = TextDecoration.Underline,
                    modifier = Modifier.clip(RoundedCornerShape(6.dp)).clickable { openUrl(ctx, AppUpdater.COMPANY_URL) }
                        .padding(horizontal = 6.dp, vertical = 4.dp).testTag("about_github"),
                )
            }
        }
        item {
            Toggle(stringResource(R.string.app_update_auto), stringResource(R.string.app_update_auto_hint), values[Settings.APP_AUTO_UPDATE] as? Boolean ?: true) {
                s.set(Settings.APP_AUTO_UPDATE, it)
            }
        }
        item { AppUpdateRow() }
        if (crashText != null) item {
            Column(Modifier.padding(horizontal = 16.dp, vertical = 6.dp)) {
                PillButton(stringResource(R.string.crash_report), { showCrash = true }, icon = R.drawable.ic_info, primary = false)
            }
        }
    }

    if (eqOpen) EqSheet(onDismiss = { eqOpen = false })
    if (countryPicker) CountryPicker(onDismiss = { countryPicker = false }) { s.set(Settings.COUNTRY, it); countryPicker = false }
    if (showCrash) {
        val clipboard = LocalClipboard.current
        val scope = rememberCoroutineScope()
        AlertDialog(
            onDismissRequest = { showCrash = false },
            containerColor = p.sheet,
            title = { Text(stringResource(R.string.crash_report), color = p.text) },
            text = {
                Column(Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState())) {
                    Text(stringResource(R.string.crash_hint), color = p.text2, style = MaterialTheme.typography.bodySmall)
                    Spacer(Modifier.height(8.dp))
                    Text(crashText.orEmpty(), color = p.text, fontFamily = FontFamily.Monospace, fontSize = 10.sp)
                }
            },
            confirmButton = {
                TextButton({ scope.launch { clipboard.setClipEntry(ClipData.newPlainText("crash", crashText).toClipEntry()) } }) {
                    Text(stringResource(R.string.copy), color = p.text)
                }
            },
            dismissButton = {
                TextButton({ CrashLog.clear(); crashText = null; showCrash = false }) { Text(stringResource(R.string.delete), color = p.text2) }
            },
        )
    }
}

@Composable
private fun balanceLabel(b: Double): String {
    val pct = (kotlin.math.abs(b) * 100).roundToInt()
    return when {
        pct == 0 -> stringResource(R.string.balance_center)
        b < 0 -> stringResource(R.string.balance_left, pct)
        else -> stringResource(R.string.balance_right, pct)
    }
}

@Composable
internal fun Group(icon: Int, title: String) {
    val p = LocalPalette.current
    Row(Modifier.padding(start = 16.dp, end = 16.dp, top = 18.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Ic(icon, tint = p.text2, size = 18.dp)
        Spacer(Modifier.width(10.dp))
        Text(title, color = p.text2, style = MaterialTheme.typography.labelMedium)
    }
}

@Composable
internal fun Choice(title: String, options: List<Pair<String, String>>, current: String, hint: String = "", onPick: (String) -> Unit) {
    val p = LocalPalette.current
    Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
        Text(title, color = p.text, style = MaterialTheme.typography.bodyLarge)
        if (hint.isNotBlank()) Text(hint, color = p.text2, style = MaterialTheme.typography.bodySmall)
        Spacer(Modifier.height(8.dp))
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            options.forEach { (v, label) -> Chip(label, v == current, { onPick(v) }) }
        }
    }
}

@Composable
internal fun Toggle(title: String, hint: String, value: Boolean, onChange: (Boolean) -> Unit) {
    val p = LocalPalette.current
    Row(
        Modifier.fillMaxWidth().clickable { onChange(!value) }.padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, color = p.text, style = MaterialTheme.typography.bodyLarge)
            if (hint.isNotBlank()) Text(hint, color = p.text2, style = MaterialTheme.typography.bodySmall)
        }
        Spacer(Modifier.width(12.dp))
        Switch(
            checked = value, onCheckedChange = onChange,
            colors = com.radiofill.dl.ui.rfSwitchColors(),
        )
    }
}

@Composable
private fun CountryPicker(onDismiss: () -> Unit, onPick: (String) -> Unit) {
    val p = LocalPalette.current
    val all = remember {
        Locale.getISOCountries().map { it to countryName(it) }.sortedBy { it.second }
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = p.sheet,
        title = { Text(stringResource(R.string.s_my_country), color = p.text) },
        text = {
            LazyColumn(Modifier.heightIn(max = 460.dp)) {
                item {
                    Text(
                        stringResource(R.string.as_system), color = p.text,
                        modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)).clickable { onPick("") }.padding(10.dp),
                    )
                }
                items(all, key = { it.first }) { (code, name) ->
                    Text(
                        name, color = p.text,
                        modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)).clickable { onPick(code) }
                            .background(androidx.compose.ui.graphics.Color.Transparent).padding(10.dp),
                    )
                }
            }
        },
        confirmButton = { TextButton(onDismiss) { Text(stringResource(R.string.cancel), color = p.text2) } },
    )
}

fun isIgnoringBattery(ctx: Context): Boolean =
    (ctx.getSystemService(Context.POWER_SERVICE) as PowerManager).isIgnoringBatteryOptimizations(ctx.packageName)

@SuppressLint("BatteryLife")
fun requestIgnoreBattery(ctx: Context) {
    runCatching {
        ctx.startActivity(Intent(AndroidSettings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, "package:${ctx.packageName}".toUri()))
    }.onFailure {
        runCatching { ctx.startActivity(Intent(AndroidSettings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)) }
    }
}

// ------------------------------------------------------------------ YouTube

private fun androidx.compose.foundation.lazy.LazyListScope.ytSettingsItems(values: Map<String, Any?>) {
    val s = Graph.settings
    item { Group(R.drawable.ic_yt, stringResource(R.string.s_youtube)) }
    item {
        val q = listOf("high" to stringResource(R.string.q_high), "normal" to stringResource(R.string.q_normal), "low" to stringResource(R.string.q_low))
        Column {
            Choice(stringResource(R.string.s_quality_wifi), q, values[Settings.YT_QUALITY_WIFI] as? String ?: "high") { s.set(Settings.YT_QUALITY_WIFI, it) }
            Choice(stringResource(R.string.s_quality_mobile), q, values[Settings.YT_QUALITY_MOBILE] as? String ?: "normal", hint = stringResource(R.string.q_hint)) {
                s.set(Settings.YT_QUALITY_MOBILE, it)
            }
        }
    }
    item {
        Choice(
            stringResource(R.string.s_extractor),
            listOf("newpipe" to stringResource(R.string.ex_newpipe), "ytdlp" to stringResource(R.string.ex_ytdlp)),
            values[Settings.YT_EXTRACTOR] as? String ?: "newpipe", hint = stringResource(R.string.s_extractor_hint),
        ) { s.set(Settings.YT_EXTRACTOR, it) }
    }
    item { Toggle(stringResource(R.string.s_mix), stringResource(R.string.s_mix_hint), values[Settings.YT_MIX] as? Boolean ?: true) { s.set(Settings.YT_MIX, it) } }
    item {
        Toggle(stringResource(R.string.s_remember_pos), stringResource(R.string.s_remember_pos_hint), values[Settings.YT_REMEMBER_POS] as? Boolean ?: true) {
            s.set(Settings.YT_REMEMBER_POS, it)
        }
    }
    item { YtCacheSetting((values[Settings.YT_CACHE_MB] as? Number)?.toInt() ?: 500) }
    item {
        Toggle(stringResource(R.string.s_auto_update), stringResource(R.string.s_auto_update_hint), values[Settings.YT_AUTO_UPDATE] as? Boolean ?: true) {
            s.set(Settings.YT_AUTO_UPDATE, it)
        }
    }
    item { YtComponentsRow() }
    item { Group(R.drawable.ic_ytplay, stringResource(R.string.s_radio_to_yt)) }
    item {
        Toggle(stringResource(R.string.s_return_to_radio), stringResource(R.string.s_return_to_radio_hint), values[Settings.RETURN_TO_RADIO] as? Boolean ?: true) {
            s.set(Settings.RETURN_TO_RADIO, it)
        }
    }
}

// ------------------------------------------------------------------ текст песни

private fun androidx.compose.foundation.lazy.LazyListScope.lyricsSettingsItems(values: Map<String, Any?>) {
    val s = Graph.settings
    item { Group(R.drawable.ic_mic, stringResource(R.string.s_lyrics)) }
    item {
        Choice(
            stringResource(R.string.s_ly_mode),
            listOf("words" to stringResource(R.string.ly_mode_words), "lines" to stringResource(R.string.ly_mode_lines), "vocals" to stringResource(R.string.ly_mode_vocals)),
            values[Settings.LYRICS_MODE] as? String ?: "words", hint = stringResource(R.string.s_ly_mode_hint),
        ) { s.set(Settings.LYRICS_MODE, it) }
    }
    item {
        val cur = ((values[Settings.LYRICS_FONT] as? Number)?.toInt() ?: 24).coerceIn(16, 40)
        Choice(
            stringResource(R.string.s_ly_font),
            listOf(18, 22, 24, 28, 32, 36).map { it.toString() to it.toString() } + if (cur !in setOf(18, 22, 24, 28, 32, 36)) listOf(cur.toString() to cur.toString()) else emptyList(),
            cur.toString(),
        ) { s.set(Settings.LYRICS_FONT, it.toInt()) }
    }
    item { Toggle(stringResource(R.string.s_ly_blur), "", values[Settings.LYRICS_BLUR] as? Boolean ?: true) { s.set(Settings.LYRICS_BLUR, it) } }
    item {
        val cur = (values[Settings.LYRICS_RADIO_DELAY] as? Number)?.toDouble() ?: 0.0
        val opts = listOf(0.0, 2.0, 4.0, 6.0, 10.0, 15.0)
        Choice(
            stringResource(R.string.s_ly_radio_delay),
            opts.map { it.toString() to stringResource(R.string.sec_short, it.toInt().toString()) },
            opts.firstOrNull { kotlin.math.abs(it - cur) < 0.01 }?.toString() ?: "", hint = stringResource(R.string.s_ly_radio_delay_hint),
        ) { s.set(Settings.LYRICS_RADIO_DELAY, it.toDouble()); Graph.lyrics.onRadioDelayChanged() }
    }
    item {
        val p = LocalPalette.current
        val ctx = LocalContext.current
        Text(
            stringResource(R.string.s_ly_clear), color = p.text, style = MaterialTheme.typography.bodyMedium,
            modifier = Modifier.padding(start = 8.dp).clip(androidx.compose.foundation.shape.RoundedCornerShape(8.dp)).clickable {
                Graph.lyrics.clearCache { Toast.makeText(ctx, R.string.s_ly_cleared, Toast.LENGTH_SHORT).show() }
            }.padding(8.dp),
        )
    }
}

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
@Composable
private fun YtCacheSetting(mb: Int) {
    val p = LocalPalette.current
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var used by remember { mutableStateOf(-1L) }
    var tick by remember { mutableStateOf(0) }
    LaunchedEffect(tick) {
        used = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { runCatching { Graph.audioCache?.cacheSpace ?: 0L }.getOrDefault(0L) }
    }
    val usedText = if (used < 0) "…" else android.text.format.Formatter.formatShortFileSize(ctx, used)
    Column {
        Choice(
            stringResource(R.string.s_cache),
            listOf(250, 500, 1000, 2000).map { it.toString() to if (it >= 1000) stringResource(R.string.size_gb, (it / 1000).toString()) else stringResource(R.string.size_mb, it.toString()) },
            mb.toString(), hint = stringResource(R.string.s_cache_hint, usedText),
        ) { Graph.settings.set(Settings.YT_CACHE_MB, it.toInt()) }
        Text(
            stringResource(R.string.clear_cache), color = p.text, style = MaterialTheme.typography.bodyMedium,
            modifier = Modifier.padding(start = 8.dp).clip(androidx.compose.foundation.shape.RoundedCornerShape(8.dp)).clickable {
                scope.launch {
                    kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                        runCatching { Graph.audioCache?.let { c -> c.keys.toList().forEach { k -> runCatching { c.removeResource(k) } } } }
                    }
                    Toast.makeText(ctx, R.string.cache_cleared, Toast.LENGTH_SHORT).show()
                    tick++
                }
            }.padding(8.dp),
        )
    }
}

@Composable
private fun YtComponentsRow() {
    val p = LocalPalette.current
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var version by remember { mutableStateOf(com.radiofill.dl.feature.youtube.YtDlp.BUNDLED) }
    var busy by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        version = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { com.radiofill.dl.feature.youtube.YtDlp.version(ctx) }
    }
    Row(
        Modifier.fillMaxWidth().clickable(enabled = !busy) {
            busy = true
            scope.launch {
                val r = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                    runCatching { com.radiofill.dl.feature.youtube.YtDlp.update(ctx) to com.radiofill.dl.feature.youtube.YtDlp.version(ctx) }
                }
                busy = false
                r.onSuccess { (updated, v) ->
                    version = v
                    Graph.settings.set(Settings.YT_LAST_UPDATE, com.radiofill.dl.core.data.nowSec())
                    Toast.makeText(ctx, if (updated) ctx.getString(R.string.update_done, v) else ctx.getString(R.string.update_latest), Toast.LENGTH_SHORT).show()
                }.onFailure { e ->
                    Toast.makeText(ctx, ctx.getString(R.string.update_failed, e.message ?: e.javaClass.simpleName), Toast.LENGTH_LONG).show()
                }
            }
        }.padding(horizontal = 16.dp, vertical = 12.dp).testTag("update-components"),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(stringResource(if (busy) R.string.updating else R.string.update_components), color = p.text, style = MaterialTheme.typography.bodyLarge)
            Text(stringResource(R.string.components, NEWPIPE_VERSION, version), color = p.text2, style = MaterialTheme.typography.bodySmall)
        }
        if (busy) androidx.compose.material3.CircularProgressIndicator(Modifier.size(20.dp), color = p.text, strokeWidth = 2.dp)
    }
}

private const val NEWPIPE_VERSION = "0.27.1"

private fun openUrl(ctx: Context, url: String) {
    runCatching { ctx.startActivity(Intent(Intent.ACTION_VIEW, url.toUri()).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
}

@Composable
private fun AppUpdateRow() {
    val p = LocalPalette.current
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val st by AppUpdater.state.collectAsStateWithLifecycle()
    var canInstall by remember { mutableStateOf(AppUpdater.canInstall(ctx)) }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(Unit) { lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) { canInstall = AppUpdater.canInstall(ctx) } }
    val busy = st is AppUpdater.State.Checking || st is AppUpdater.State.Downloading || st is AppUpdater.State.Installing
    val status = when (val x = st) {
        AppUpdater.State.Idle -> null
        AppUpdater.State.Checking -> stringResource(R.string.app_update_checking)
        AppUpdater.State.UpToDate -> stringResource(R.string.app_update_latest)
        is AppUpdater.State.Downloading -> stringResource(R.string.app_update_downloading, x.version, x.percent)
        is AppUpdater.State.Waiting -> stringResource(R.string.app_update_waiting, x.version)
        is AppUpdater.State.Installing -> stringResource(R.string.app_update_installing, x.version)
        is AppUpdater.State.NeedsConfirm -> stringResource(R.string.app_update_confirm, x.version)
        is AppUpdater.State.Failed -> stringResource(R.string.app_update_failed, x.message)
    }
    Column(Modifier.padding(horizontal = 16.dp, vertical = 6.dp)) {
        PillButton(
            stringResource(R.string.app_update_check),
            { if (!busy) scope.launch { AppUpdater.checkNow(ctx.applicationContext, Graph.http) } },
            icon = R.drawable.ic_down, primary = false, modifier = Modifier.testTag("app_update_check"),
        )
        if (status != null) {
            Spacer(Modifier.height(6.dp))
            Text(status, color = p.text2, style = MaterialTheme.typography.bodySmall, modifier = Modifier.testTag("app_update_status"))
        }
        if (!canInstall) {
            Spacer(Modifier.height(8.dp))
            Text(stringResource(R.string.app_update_permission), color = p.text2, style = MaterialTheme.typography.bodySmall)
            Spacer(Modifier.height(6.dp))
            PillButton(stringResource(R.string.app_update_allow), {
                runCatching {
                    ctx.startActivity(Intent(AndroidSettings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, "package:${ctx.packageName}".toUri()))
                }
            }, primary = false)
        }
    }
}
