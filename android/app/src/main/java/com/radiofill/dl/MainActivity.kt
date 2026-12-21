package com.radiofill.dl

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.widget.Toast
import com.radiofill.dl.feature.youtube.YtLink.Type
import android.view.KeyEvent
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.appcompat.app.AppCompatActivity
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import com.radiofill.dl.core.data.Settings
import com.radiofill.dl.core.data.Station
import com.radiofill.dl.core.player.AppVolume
import com.radiofill.dl.core.player.PlaybackState
import com.radiofill.dl.core.player.PlayerConnection
import com.radiofill.dl.ui.MainScreen
import com.radiofill.dl.ui.MainViewModel
import com.radiofill.dl.ui.theme.RadioFillTheme
import com.radiofill.dl.ui.theme.isDarkTheme
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import org.json.JSONObject

class MainActivity : AppCompatActivity() {
    private lateinit var player: PlayerConnection
    private val vm: MainViewModel by viewModels()
    private val ytVm: com.radiofill.dl.ui.yt.YtViewModel by viewModels()
    private val openPlayer = mutableIntStateOf(0)

    private val askNotifications = registerForActivityResult(ActivityResultContracts.RequestPermission()) { }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        player = PlayerConnection(applicationContext)
        player.connect()
        val shared = handleIntent(intent)

        setContent {
            val values by Graph.settings.values.collectAsStateWithLifecycle()
            val dark = isDarkTheme(values[Settings.THEME] as? String ?: "dark")
            LaunchedEffect(dark) {
                val style = if (dark) SystemBarStyle.dark(android.graphics.Color.TRANSPARENT)
                else SystemBarStyle.light(android.graphics.Color.TRANSPARENT, android.graphics.Color.TRANSPARENT)
                enableEdgeToEdge(statusBarStyle = style, navigationBarStyle = style)
            }
            RadioFillTheme(dark) {
                MainScreen(
                    player = player,
                    vm = vm,
                    openPlayerRequest = openPlayer.intValue,
                    isDark = dark,
                    onToggleTheme = { Graph.settings.set(Settings.THEME, if (dark) "light" else "dark") },
                    ytVm = ytVm,
                )
            }
        }

        // разрешение на уведомления (Android 13+) — при первом запуске воспроизведения
        lifecycleScope.launch {
            PlaybackState.now.map { it.playWhenReady }.distinctUntilChanged().filter { it }.collect { askNotificationsOnce() }
        }

        if (savedInstanceState == null && !shared && Graph.settings.startLastStation && !PlaybackState.now.value.active) {
            val lastTrack = (Graph.settings.raw(Settings.LAST_TRACK) as? JSONObject)?.let { com.radiofill.dl.feature.youtube.Track.fromJson(it) }
            if (Graph.settings.string(Settings.LAST_KIND, "radio") == "yt" && lastTrack != null) player.startMix(lastTrack)
            else (Graph.settings.raw(Settings.LAST_STATION) as? JSONObject)?.let { Station.fromJson(it) }?.let { player.playStation(it) }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleIntent(intent)
    }

    /** true — пришла ссылка YouTube (её и играем вместо «последней станции»). */
    private fun handleIntent(intent: Intent?): Boolean {
        intent ?: return false
        if (intent.action == ACTION_OPEN_PLAYER) { openPlayer.intValue++; return false }
        if (intent.action == ACTION_PLAY_ON_YT) {
            val artist = intent.getStringExtra(com.radiofill.dl.feature.notify.SongNotifier.EXTRA_ARTIST).orEmpty()
            val title = intent.getStringExtra(com.radiofill.dl.feature.notify.SongNotifier.EXTRA_TITLE).orEmpty()
            setIntent(Intent(this, MainActivity::class.java))
            com.radiofill.dl.feature.notify.SongNotifier.cancelSong()
            com.radiofill.dl.feature.youtube.RadioToYt.play(player, artist, title) { }
            openPlayer.intValue++
            return true
        }
        if (intent.action == ACTION_OPEN_RECORDINGS) { ytVm.openRequest.value = com.radiofill.dl.ui.Page.Recordings; setIntent(Intent(this, MainActivity::class.java)); return true }
        if (intent.action == ACTION_OPEN_ALARMS) { ytVm.openRequest.value = com.radiofill.dl.ui.Page.Alarms; setIntent(Intent(this, MainActivity::class.java)); return true }
        val text = when (intent.action) {
            Intent.ACTION_SEND -> intent.getStringExtra(Intent.EXTRA_TEXT)
            Intent.ACTION_VIEW -> intent.dataString
            else -> null
        } ?: return false
        val link = com.radiofill.dl.feature.youtube.YtParser.parseLink(text)
        if (link == null) {
            if (intent.action == Intent.ACTION_SEND) Toast.makeText(this, R.string.share_not_yt, Toast.LENGTH_LONG).show()
            return false
        }
        setIntent(Intent(this, MainActivity::class.java))   // поворот экрана не запускает ссылку повторно
        openShared(link)
        return true
    }

    private fun openShared(link: com.radiofill.dl.feature.youtube.YtLink) {
        when (link.type) {
            Type.VIDEO -> lifecycleScope.launch {
                Toast.makeText(this@MainActivity, R.string.share_loading, Toast.LENGTH_SHORT).show()
                val t = runCatching { Graph.yt.track(link.id) }.getOrNull() ?: com.radiofill.dl.feature.youtube.Track(link.id, "YouTube")
                val pl = link.playlistId
                if (pl.isNotBlank() && !pl.startsWith("RD")) {
                    // трек из плейлиста: играем его, плейлист открываем
                    player.playTracks(listOf(t))
                    ytVm.openRequest.value = com.radiofill.dl.ui.Page.YtPlaylist(pl)
                } else {
                    player.startMix(t)
                    openPlayer.intValue++
                }
            }
            Type.PLAYLIST -> ytVm.openRequest.value = com.radiofill.dl.ui.Page.YtPlaylist(link.id)
            Type.ALBUM -> ytVm.openRequest.value = com.radiofill.dl.ui.Page.YtAlbum(link.id)
            Type.ARTIST -> ytVm.openRequest.value = com.radiofill.dl.ui.Page.YtArtist(link.id)
        }
    }

    private fun askNotificationsOnce() {
        if (Build.VERSION.SDK_INT < 33) return
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED) return
        if (Graph.settings.bool(ASKED_NOTIF, false)) return
        Graph.settings.set(ASKED_NOTIF, true)
        askNotifications.launch(Manifest.permission.POST_NOTIFICATIONS)
    }

    /** Опция «Кнопки громкости меняют громкость приложения»: пока приложение на экране и что-то играет. */
    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        val code = event.keyCode
        if ((code == KeyEvent.KEYCODE_VOLUME_UP || code == KeyEvent.KEYCODE_VOLUME_DOWN) &&
            Graph.settings.volumeKeysApp && PlaybackState.now.value.active
        ) {
            if (event.action == KeyEvent.ACTION_DOWN) {
                val step = if (code == KeyEvent.KEYCODE_VOLUME_UP) AppVolume.STEP else -AppVolume.STEP
                AppVolume.volume.value = AppVolume.round(AppVolume.volume.value + step)
                if (AppVolume.muted.value) { AppVolume.muted.value = false; Graph.settings.set(Settings.MUTED, false) }
            } else if (event.action == KeyEvent.ACTION_UP) {
                Graph.settings.set(Settings.VOLUME, AppVolume.volume.value)
            }
            return true
        }
        return super.dispatchKeyEvent(event)
    }

    override fun onDestroy() {
        player.release()
        super.onDestroy()
    }

    companion object {
        const val ACTION_OPEN_PLAYER = "com.radiofill.dl.OPEN_PLAYER"
        const val ACTION_OPEN_RECORDINGS = "com.radiofill.dl.OPEN_RECORDINGS"
        const val ACTION_OPEN_ALARMS = "com.radiofill.dl.OPEN_ALARMS"
        const val ACTION_PLAY_ON_YT = "com.radiofill.dl.PLAY_ON_YT"
        private const val ASKED_NOTIF = "asked_notifications"
    }
}
