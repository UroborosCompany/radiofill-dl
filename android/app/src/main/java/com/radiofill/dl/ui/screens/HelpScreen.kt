package com.radiofill.dl.ui.screens

import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.radiofill.dl.BuildConfig
import com.radiofill.dl.R
import com.radiofill.dl.ui.AppActions
import com.radiofill.dl.ui.Ic
import com.radiofill.dl.ui.ScreenHeader
import com.radiofill.dl.ui.theme.LocalPalette

/** Вопросы и ответы — то же, что в ИНСТРУКЦИЯ_ANDROID.txt, но про работу с приложением (A7). */
internal val HELP_TOPICS = listOf(
    R.string.help_q_update to R.string.help_a_update,
    R.string.help_q_radio to R.string.help_a_radio,
    R.string.help_q_yt to R.string.help_a_yt,
    R.string.help_q_lyrics to R.string.help_a_lyrics,
    R.string.help_q_recog to R.string.help_a_recog,
    R.string.help_q_rec to R.string.help_a_rec,
    R.string.help_q_alarm to R.string.help_a_alarm,
    R.string.help_q_battery to R.string.help_a_battery,
    R.string.help_q_sound to R.string.help_a_sound,
    R.string.help_q_widget to R.string.help_a_widget,
    R.string.help_q_privacy to R.string.help_a_privacy,
)

@Composable
fun HelpScreen(a: AppActions) {
    val p = LocalPalette.current
    var open by rememberSaveable { mutableIntStateOf(-1) }
    LazyColumn(contentPadding = PaddingValues(bottom = 24.dp), modifier = Modifier.testTag("help")) {
        item { ScreenHeader(stringResource(R.string.help_title), onBack = a.back) }
        item {
            Text(
                stringResource(R.string.help_intro), color = p.text2, style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
            )
            Spacer(Modifier.height(6.dp))
        }
        itemsIndexed(HELP_TOPICS) { i, (q, ans) ->
            val expanded = open == i
            Column(
                Modifier.padding(horizontal = 12.dp, vertical = 4.dp).fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(p.card)
                    .clickable { open = if (expanded) -1 else i }.animateContentSize().padding(horizontal = 14.dp, vertical = 12.dp)
                    .testTag("help-$i"),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        stringResource(q), color = p.text, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.weight(1f),
                    )
                    Ic(R.drawable.ic_chev, tint = p.text2, size = 18.dp, modifier = Modifier.rotate(if (expanded) 270f else 90f))
                }
                if (expanded) {
                    Spacer(Modifier.height(8.dp))
                    Text(stringResource(ans), color = p.text2, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.testTag("help-answer"))
                }
            }
        }
        item {
            Text(
                "RadioFill DL ${BuildConfig.VERSION_NAME} · GPL-3.0", color = p.dim, style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 16.dp),
            )
        }
    }
}
