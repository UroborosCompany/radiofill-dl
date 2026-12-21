package com.radiofill.dl.core.sched

import android.app.KeyguardManager
import android.os.Build
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.radiofill.dl.Graph
import com.radiofill.dl.R
import com.radiofill.dl.ui.Ic
import com.radiofill.dl.ui.StationCover
import com.radiofill.dl.ui.theme.LocalPalette
import com.radiofill.dl.ui.theme.RadioFillTheme
import kotlinx.coroutines.delay
import java.text.DateFormat
import java.util.Date

/** Окно будильника поверх экрана блокировки: часы, станция, «Отложить на N мин» / «Стоп». */
class AlarmActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (Build.VERSION.SDK_INT >= 27) {
            setShowWhenLocked(true)
            setTurnScreenOn(true)
        }
        @Suppress("DEPRECATION")
        window.addFlags(
            WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON or WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED or WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON,
        )
        setContent {
            RadioFillTheme(dark = true) {
                val ring by AlarmService.ring.collectAsStateWithLifecycle()
                LaunchedEffect(ring) { if (ring == null) { delay(300); if (AlarmService.ring.value == null) finish() } }
                ring?.let { r ->
                    AlarmScreen(
                        r,
                        onSnooze = { AlarmService.command(this, AlarmService.ACTION_SNOOZE); finish() },
                        onStop = { AlarmService.command(this, AlarmService.ACTION_DISMISS); finish() },
                    )
                }
            }
        }
    }

    /** «Стоп» снимает и блокировку экрана (если она без пароля) — сразу к телефону. */
    @Suppress("unused")
    private fun dismissKeyguard() {
        if (Build.VERSION.SDK_INT >= 26) getSystemService(KeyguardManager::class.java)?.requestDismissKeyguard(this, null)
    }
}

@Composable
fun AlarmScreen(r: Ring, onSnooze: () -> Unit, onStop: () -> Unit) {
    val p = LocalPalette.current
    var now by remember { mutableStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) { while (true) { delay(1000); now = System.currentTimeMillis() } }
    Box(
        Modifier.fillMaxSize().background(Brush.verticalGradient(listOf(Color(0xFF2A2340), p.bg2))).statusBarsPadding().navigationBarsPadding()
            .testTag("alarm-screen"),
    ) {
        Column(Modifier.fillMaxSize().padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Spacer(Modifier.height(40.dp))
            Text(DateFormat.getTimeInstance(DateFormat.SHORT).format(Date(now)), color = Color.White, fontSize = 72.sp, fontWeight = FontWeight.Light)
            Text(r.label.ifBlank { stringResource(R.string.alarm_word) }, color = Color.White.copy(alpha = 0.8f), fontSize = 18.sp)
            Spacer(Modifier.weight(1f))
            if (r.source.station != null) StationCover(r.source.station, 140.dp, shape = RoundedCornerShape(24.dp))
            else Box(Modifier.clip(RoundedCornerShape(24.dp)).background(Color(0x33FFFFFF)).padding(40.dp)) { Ic(R.drawable.ic_note, tint = Color.White, size = 60.dp) }
            Spacer(Modifier.height(16.dp))
            Text(AlarmService.sourceName(androidx.compose.ui.platform.LocalContext.current, r.source), color = Color.White, fontSize = 20.sp, fontWeight = FontWeight.SemiBold, textAlign = TextAlign.Center)
            if (r.fadeMin > 0 || r.test) Text(stringResource(R.string.alarm_fading), color = Color.White.copy(alpha = 0.65f), fontSize = 13.sp)
            Spacer(Modifier.weight(1f))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                Text(
                    stringResource(R.string.snooze_n, Graph.settings.alarmSnoozeMin), color = Color.White, fontSize = 17.sp, fontWeight = FontWeight.SemiBold,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.weight(1f).clip(RoundedCornerShape(30.dp)).background(Color(0x33FFFFFF)).clickable(onClick = onSnooze).padding(vertical = 18.dp)
                        .testTag("alarm-snooze"),
                )
                Text(
                    stringResource(R.string.alarm_stop), color = Color.Black, fontSize = 17.sp, fontWeight = FontWeight.Bold,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.weight(1f).clip(RoundedCornerShape(30.dp)).background(Color.White).clickable(onClick = onStop).padding(vertical = 18.dp)
                        .testTag("alarm-stop"),
                )
            }
            Spacer(Modifier.height(24.dp))
        }
    }
}
