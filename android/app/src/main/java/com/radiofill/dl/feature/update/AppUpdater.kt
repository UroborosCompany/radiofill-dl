package com.radiofill.dl.feature.update

import android.Manifest
import android.app.Activity
import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageInstaller
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.os.Build
import android.os.Bundle
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import androidx.core.content.IntentCompat
import com.radiofill.dl.BuildConfig
import com.radiofill.dl.Graph
import com.radiofill.dl.R
import com.radiofill.dl.core.data.Settings
import com.radiofill.dl.core.data.nowSec
import com.radiofill.dl.core.player.PlaybackState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import java.io.File
import java.io.IOException
import java.security.MessageDigest

object AppUpdater {
    const val REPO = "UroborosCompany/radiofill-dl"
    const val REPO_URL = "https://github.com/$REPO"
    const val COMPANY_URL = "https://github.com/UroborosCompany"
    private const val API = "https://api.github.com/repos/$REPO/releases?per_page=30"
    private val APK = Regex("""RadioFill_DL_(\d+(?:\.\d+){1,3})_android\.apk""")
    private const val TAG = "AppUpdater"
    private const val CHANNEL = "app_updates"
    private const val NOTIFY_ID = 7301
    const val ACTION_STATUS = "com.radiofill.dl.UPDATE_STATUS"

    data class Release(val version: String, val url: String, val size: Long, val sha256: String?, val page: String)

    sealed interface State {
        data object Idle : State
        data object Checking : State
        data object UpToDate : State
        data class Downloading(val version: String, val percent: Int) : State
        data class Waiting(val version: String) : State
        data class Installing(val version: String) : State
        data class NeedsConfirm(val version: String) : State
        data class Failed(val message: String) : State
    }

    private val _state = MutableStateFlow<State>(State.Idle)
    val state: StateFlow<State> = _state.asStateFlow()
    private val lock = Mutex()
    private var started = 0
    private var pendingConfirm: Intent? = null
    @Volatile private var installingVersion: String? = null

    val isForeground get() = started > 0

    fun compare(a: String, b: String): Int {
        val x = a.split('.').map { it.toIntOrNull() ?: 0 }
        val y = b.split('.').map { it.toIntOrNull() ?: 0 }
        for (i in 0 until maxOf(x.size, y.size)) {
            val d = x.getOrElse(i) { 0 }.compareTo(y.getOrElse(i) { 0 })
            if (d != 0) return d
        }
        return 0
    }

    fun parse(json: String): Release? {
        val arr = JSONArray(json)
        var best: Release? = null
        for (i in 0 until arr.length()) {
            val r = arr.getJSONObject(i)
            if (r.optBoolean("draft") || r.optBoolean("prerelease")) continue
            val assets = r.optJSONArray("assets") ?: continue
            for (j in 0 until assets.length()) {
                val a = assets.getJSONObject(j)
                val m = APK.matchEntire(a.optString("name")) ?: continue
                val v = m.groupValues[1]
                if (best == null || compare(v, best.version) > 0) {
                    val digest = a.optString("digest").takeIf { it.startsWith("sha256:") }?.removePrefix("sha256:")?.lowercase()
                    best = Release(v, a.getString("browser_download_url"), a.optLong("size"), digest, r.optString("html_url"))
                }
            }
        }
        return best
    }

    fun isNewer(r: Release?, current: String = BuildConfig.VERSION_NAME) = r != null && compare(r.version, current) > 0

    fun install(app: Application) {
        app.registerActivityLifecycleCallbacks(object : Application.ActivityLifecycleCallbacks {
            override fun onActivityStarted(a: Activity) { started++ }
            override fun onActivityStopped(a: Activity) { started = (started - 1).coerceAtLeast(0) }
            override fun onActivityResumed(a: Activity) {
                val i = pendingConfirm ?: return
                pendingConfirm = null
                runCatching { a.startActivity(i) }.onFailure { Log.w(TAG, "confirm", it) }
            }
            override fun onActivityCreated(a: Activity, b: Bundle?) {}
            override fun onActivityPaused(a: Activity) {}
            override fun onActivitySaveInstanceState(a: Activity, b: Bundle) {}
            override fun onActivityDestroyed(a: Activity) {}
        })
    }

    fun scheduleAuto(ctx: Context, settings: Settings, http: OkHttpClient, scope: CoroutineScope) {
        scope.launch(Dispatchers.IO) {
            cleanup(ctx)
            delay(45_000)
            while (true) {
                val last = settings.double(Settings.APP_LAST_CHECK, 0.0)
                if (settings.appAutoUpdate && nowSec() - last >= 24 * 3600 && !isMetered(ctx)) {
                    runCatching { run(ctx, http, manual = false) }
                        .onSuccess { settings.set(Settings.APP_LAST_CHECK, nowSec()) }
                        .onFailure { Log.w(TAG, "auto: ${it.message}") }
                }
                delay(3 * 3600_000L)
            }
        }
    }

    suspend fun checkNow(ctx: Context, http: OkHttpClient) {
        runCatching { run(ctx, http, manual = true) }
            .onSuccess { Graph.settings.set(Settings.APP_LAST_CHECK, nowSec()) }
    }

    private suspend fun run(ctx: Context, http: OkHttpClient, manual: Boolean) = lock.withLock {
        if (installingVersion != null && !manual) return@withLock
        try {
            _state.value = State.Checking
            val r = fetchLatest(http)
            if (r == null || !isNewer(r)) { _state.value = State.UpToDate; return@withLock }
            val apk = download(ctx, http, r)
            verify(ctx, apk, r)
            if (!manual) {
                _state.value = State.Waiting(r.version)
                while (!isIdle()) delay(60_000)
            }
            commit(ctx, apk, r.version)
        } catch (e: Exception) {
            Log.w(TAG, "update", e)
            _state.value = State.Failed(e.message ?: e.javaClass.simpleName)
            throw e
        }
    }

    suspend fun fetchLatest(http: OkHttpClient): Release? = withContext(Dispatchers.IO) {
        val req = Request.Builder().url(API).header("Accept", "application/vnd.github+json")
            .header("User-Agent", "RadioFillDL/${BuildConfig.VERSION_NAME}").build()
        http.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) throw IOException("GitHub HTTP ${resp.code}")
            parse(resp.body.string())
        }
    }

    private suspend fun download(ctx: Context, http: OkHttpClient, r: Release): File = withContext(Dispatchers.IO) {
        val dir = File(ctx.cacheDir, "update").apply { mkdirs() }
        val out = File(dir, "RadioFill_DL_${r.version}_android.apk")
        if (out.exists() && (r.size <= 0 || out.length() == r.size) && (r.sha256 == null || sha256(out) == r.sha256)) return@withContext out
        val part = File(dir, out.name + ".part")
        _state.value = State.Downloading(r.version, 0)
        val req = Request.Builder().url(r.url).header("User-Agent", "RadioFillDL/${BuildConfig.VERSION_NAME}").build()
        http.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) throw IOException("HTTP ${resp.code}")
            val total = resp.body.contentLength().takeIf { it > 0 } ?: r.size
            resp.body.byteStream().use { input ->
                part.outputStream().use { o ->
                    val buf = ByteArray(64 * 1024)
                    var done = 0L
                    var shown = -1
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        o.write(buf, 0, n)
                        done += n
                        val pct = if (total > 0) (done * 100 / total).toInt() else 0
                        if (pct != shown) { shown = pct; _state.value = State.Downloading(r.version, pct) }
                    }
                }
            }
        }
        if (r.size > 0 && part.length() != r.size) { part.delete(); throw IOException(ctx.getString(R.string.app_update_bad_file)) }
        if (r.sha256 != null && sha256(part) != r.sha256) { part.delete(); throw IOException(ctx.getString(R.string.app_update_bad_file)) }
        out.delete()
        if (!part.renameTo(out)) throw IOException("rename")
        out
    }

    private fun verify(ctx: Context, apk: File, r: Release) {
        val pm = ctx.packageManager
        @Suppress("DEPRECATION")
        val info: PackageInfo = pm.getPackageArchiveInfo(apk.path, PackageManager.GET_SIGNING_CERTIFICATES)
            ?: run { apk.delete(); throw IOException(ctx.getString(R.string.app_update_bad_file)) }
        val code = info.longVersionCode
        if (info.packageName != ctx.packageName || code <= BuildConfig.VERSION_CODE) {
            apk.delete(); throw IOException(ctx.getString(R.string.app_update_bad_file))
        }
        val newCerts = info.signingInfo?.apkContentsSigners?.map { it.toByteArray().contentHashCode() }
        val mine = runCatching {
            pm.getPackageInfo(ctx.packageName, PackageManager.GET_SIGNING_CERTIFICATES).signingInfo?.apkContentsSigners?.map { it.toByteArray().contentHashCode() }
        }.getOrNull()
        if (newCerts != null && mine != null && newCerts.toSet() != mine.toSet()) {
            apk.delete(); throw IOException(ctx.getString(R.string.app_update_bad_sign))
        }
        Log.i(TAG, "verified ${r.version} ($code)")
    }

    private fun isIdle(): Boolean =
        !PlaybackState.now.value.isPlaying && runCatching { Graph.recorder.active.value.isEmpty() }.getOrDefault(true)

    private fun isMetered(ctx: Context): Boolean =
        ctx.getSystemService(ConnectivityManager::class.java)?.isActiveNetworkMetered ?: true

    private fun commit(ctx: Context, apk: File, version: String) {
        _state.value = State.Installing(version)
        installingVersion = version
        val installer = ctx.packageManager.packageInstaller
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply {
            setAppPackageName(ctx.packageName)
            setSize(apk.length())
            setInstallReason(PackageManager.INSTALL_REASON_USER)
            if (Build.VERSION.SDK_INT >= 31) setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
        }
        val id = installer.createSession(params)
        installer.openSession(id).use { s ->
            s.openWrite("base.apk", 0, apk.length()).use { out ->
                apk.inputStream().use { it.copyTo(out) }
                s.fsync(out)
            }
            val i = Intent(ctx, UpdateReceiver::class.java).setAction(ACTION_STATUS).putExtra("version", version)
            val flags = PendingIntent.FLAG_UPDATE_CURRENT or (if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0)
            s.commit(PendingIntent.getBroadcast(ctx, 50, i, flags).intentSender)
        }
    }

    internal fun onStatus(ctx: Context, intent: Intent) {
        val version = intent.getStringExtra("version").orEmpty()
        when (val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)) {
            PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                val confirm = IntentCompat.getParcelableExtra(intent, Intent.EXTRA_INTENT, Intent::class.java) ?: return
                confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                _state.value = State.NeedsConfirm(version)
                if (isForeground) {
                    runCatching { ctx.startActivity(confirm) }.onFailure { pendingConfirm = confirm; notifyConfirm(ctx, confirm, version) }
                } else {
                    pendingConfirm = confirm
                    notifyConfirm(ctx, confirm, version)
                }
            }
            PackageInstaller.STATUS_SUCCESS -> { installingVersion = null; _state.value = State.UpToDate }
            else -> {
                installingVersion = null
                val msg = intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE) ?: "status $status"
                _state.value = if (status == PackageInstaller.STATUS_FAILURE_ABORTED) State.Idle else State.Failed(msg)
                Log.w(TAG, "install failed: $status $msg")
            }
        }
    }

    private fun notifyConfirm(ctx: Context, confirm: Intent, version: String) {
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(ctx, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) return
        val nm = ctx.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CHANNEL, ctx.getString(R.string.ch_updates), NotificationManager.IMPORTANCE_DEFAULT))
        val pi = PendingIntent.getActivity(ctx, 51, confirm, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val n = NotificationCompat.Builder(ctx, CHANNEL)
            .setSmallIcon(R.drawable.ic_down)
            .setContentTitle(ctx.getString(R.string.app_update_notif_title, version))
            .setContentText(ctx.getString(R.string.app_update_notif_text))
            .setContentIntent(pi)
            .setAutoCancel(true)
            .build()
        nm.notify(NOTIFY_ID, n)
    }

    private fun cleanup(ctx: Context) {
        File(ctx.cacheDir, "update").listFiles()?.forEach { f ->
            val v = APK.find(f.name)?.groupValues?.get(1)
            if (v == null || compare(v, BuildConfig.VERSION_NAME) <= 0) f.delete()
        }
    }

    private fun sha256(f: File): String {
        val md = MessageDigest.getInstance("SHA-256")
        f.inputStream().use { i -> val b = ByteArray(64 * 1024); while (true) { val n = i.read(b); if (n < 0) break; md.update(b, 0, n) } }
        return md.digest().joinToString("") { "%02x".format(it) }
    }

    fun canInstall(ctx: Context) = ctx.packageManager.canRequestPackageInstalls()
}

class UpdateReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == AppUpdater.ACTION_STATUS) AppUpdater.onStatus(context.applicationContext, intent)
    }
}
