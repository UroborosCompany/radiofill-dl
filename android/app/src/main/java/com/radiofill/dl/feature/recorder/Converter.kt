package com.radiofill.dl.feature.recorder

import android.os.Build
import android.util.Log
import java.io.File

/**
 * Перекодирование записей FFmpeg (MP3 320 / FLAC / Opus). Библиотека FFmpeg собрана только для 64-битных
 * процессоров (arm64-v8a, x86_64): на 32-битных телефонах пункт скрыт, записи сохраняются в исходном формате.
 */
object Converter {
    /** формат → (расширение, параметры кодека) — как на ПК. */
    val FORMATS = mapOf(
        "mp3" to ("mp3" to listOf("-c:a", "libmp3lame", "-b:a", "320k")),
        "flac" to ("flac" to listOf("-c:a", "flac", "-compression_level", "5")),
        "opus" to ("opus" to listOf("-c:a", "libopus", "-b:a", "160k")),
    )
    val MIME = mapOf("mp3" to "audio/mpeg", "flac" to "audio/flac", "opus" to "audio/ogg")

    @Volatile private var loaded: Boolean? = null

    /** Можно ли перекодировать на этом телефоне. */
    val available: Boolean
        get() {
            loaded?.let { return it }
            val ok = Build.SUPPORTED_ABIS.any { it == "arm64-v8a" || it == "x86_64" } && Build.FINGERPRINT != "robolectric" && runCatching {
                Class.forName("com.arthenica.ffmpegkit.FFmpegKitConfig")
                com.arthenica.ffmpegkit.FFmpegKitConfig.getFFmpegVersion()
                true
            }.getOrElse { Log.w("Converter", "FFmpeg недоступен: $it"); false }
            loaded = ok
            return ok
        }

    /** Аргументы FFmpeg (без самой программы) — отдельно, чтобы проверять тестами. */
    fun args(src: File, dst: File, fmt: String, tags: Map<String, String>, cover: File?): List<String> {
        val (_, codec) = FORMATS.getValue(fmt)
        val a = mutableListOf("-hide_banner", "-loglevel", "error", "-y", "-i", src.absolutePath)
        if (cover != null && (fmt == "mp3" || fmt == "flac")) {
            a += listOf("-i", cover.absolutePath, "-map", "0:a", "-map", "1:0", "-c:v", "mjpeg", "-disposition:v", "attached_pic", "-metadata:s:v", "comment=Cover (front)")
        } else {
            a += listOf("-map", "0:a")
        }
        a += codec
        if (fmt == "mp3") a += listOf("-id3v2_version", "3")
        for ((k, v) in listOf("title" to tags["title"], "artist" to tags["artist"], "album" to tags["album"], "date" to tags["year"], "comment" to tags["comment"], "genre" to tags["genre"])) {
            if (!v.isNullOrBlank()) a += listOf("-metadata", "$k=$v")
        }
        a += dst.absolutePath
        return a
    }

    /** src → новый файл рядом (src удаляется). Ошибка — исключение, src остаётся. */
    fun convert(src: File, fmt: String, tags: Map<String, String>, cover: ByteArray?): File {
        check(available) { "FFmpeg unavailable" }
        val (ext, _) = FORMATS.getValue(fmt)
        if (src.extension.equals(ext, true)) return src
        val dst = File(src.parentFile, src.nameWithoutExtension + ".conv." + ext)
        val coverFile = cover?.takeIf { it.isNotEmpty() }?.let { File(src.parentFile, src.nameWithoutExtension + ".cover.jpg").apply { writeBytes(it) } }
        try {
            val session = com.arthenica.ffmpegkit.FFmpegKit.executeWithArguments(args(src, dst, fmt, tags, coverFile).toTypedArray())
            if (!com.arthenica.ffmpegkit.ReturnCode.isSuccess(session.returnCode) || !dst.exists() || dst.length() == 0L) {
                dst.delete()
                throw RuntimeException(session.output?.trim()?.lines()?.lastOrNull()?.take(200) ?: "FFmpeg error")
            }
        } finally {
            coverFile?.delete()
        }
        src.delete()
        return dst
    }
}
