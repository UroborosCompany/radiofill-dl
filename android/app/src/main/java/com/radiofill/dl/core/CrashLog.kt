package com.radiofill.dl.core

import android.content.Context
import android.os.Build
import com.radiofill.dl.BuildConfig
import java.io.File
import java.io.PrintWriter
import java.io.StringWriter
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Журнал ошибок: если приложение упало, текст ошибки сохраняется в файл и показывается
 * при следующем запуске (Настройки → О программе → «Отчёт об ошибке»), чтобы его можно было скопировать и прислать.
 */
object CrashLog {
    private lateinit var file: File

    fun install(context: Context) {
        file = File(context.filesDir, "crash.txt")
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, e ->
            runCatching { write(thread.name, e) }
            previous?.uncaughtException(thread, e)
        }
    }

    private fun write(thread: String, e: Throwable) {
        val sw = StringWriter()
        e.printStackTrace(PrintWriter(sw))
        val head = buildString {
            appendLine("RadioFill DL ${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})")
            appendLine("Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT}), ${Build.MANUFACTURER} ${Build.MODEL}")
            appendLine(SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date()) + ", поток: $thread")
            appendLine()
        }
        file.writeText(head + sw.toString().take(20_000))
    }

    fun read(): String? = if (::file.isInitialized && file.exists()) file.readText() else null

    fun clear() {
        if (::file.isInitialized) file.delete()
    }
}
