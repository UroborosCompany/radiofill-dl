package com.radiofill.dl.feature.recorder

import android.content.Context
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Environment
import android.os.StatFs
import android.provider.DocumentsContract
import androidx.core.content.FileProvider
import androidx.core.net.toUri
import com.radiofill.dl.R
import java.io.File
import java.io.InputStream
import java.io.OutputStream

/**
 * Где лежат записи: по умолчанию `Музыка/RadioFill DL/Записи/<Станция>/<Дата>/` (обычные файлы), либо папка,
 * выбранная пользователем через системный диалог (content://, Storage Access Framework).
 * Путь в базе — абсолютный путь файла или content:// адрес документа.
 */
class RecStorage(private val ctx: Context, private val dirSetting: () -> String) {

    val isSaf get() = dirSetting().startsWith("content://")

    /** Папка по умолчанию. */
    fun defaultBase(): File =
        File(File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_MUSIC), "RadioFill DL"), ctx.getString(R.string.rec_folder))

    /** Подпись папки для настроек. */
    fun baseLabel(): String {
        val d = dirSetting()
        if (!d.startsWith("content://")) return defaultBase().absolutePath.removePrefix(Environment.getExternalStorageDirectory().absolutePath).trimStart('/')
        val id = runCatching { DocumentsContract.getTreeDocumentId(d.toUri()) }.getOrNull().orEmpty()
        return id.substringAfter(':', id).ifEmpty { d }
    }

    /** Временные части (пока песня не дописана) — в папке приложения. */
    fun tmpDir(): File = File(ctx.getExternalFilesDir(null) ?: ctx.filesDir, "rec-tmp").apply { mkdirs() }

    fun freeMb(): Double = runCatching {
        val base = if (isSaf) tmpDir() else defaultBase().let { var p: File? = it; while (p != null && !p.exists()) p = p.parentFile; p ?: tmpDir() }
        StatFs(base.absolutePath).availableBytes / (1024.0 * 1024.0)
    }.getOrDefault(1e9)

    data class Saved(val path: String, val size: Long)

    /**
     * Сохранить запись: [header] (теги ID3) + содержимое [src] → `<база>/<станция>/<день>/<name>.<ext>`.
     * Одноимённый файл не перезаписывается — добавляется « (2)». [src] удаляется.
     */
    fun save(src: File, station: String, day: String, name: String, ext: String, mime: String, header: ByteArray = ByteArray(0)): Saved {
        val folderName = RecNames.sanitize(station, ctx.getString(R.string.radio_word))
        return if (isSaf) saveSaf(src, folderName, day, name, ext, mime, header) else saveFile(src, folderName, day, name, ext, header)
    }

    private fun saveFile(src: File, station: String, day: String, name: String, ext: String, header: ByteArray): Saved {
        val dir = File(File(defaultBase(), station), day)
        dir.mkdirs()
        var dst = File(dir, "$name.$ext")
        var i = 2
        while (dst.exists() && i < 1000) { dst = File(dir, "$name ($i).$ext"); i++ }
        if (header.isEmpty() && src.renameTo(dst)) {
            // перенесли без копирования
        } else {
            dst.outputStream().use { out ->
                if (header.isNotEmpty()) out.write(header)
                src.inputStream().use { it.copyTo(out, 1 shl 20) }
            }
            src.delete()
        }
        MediaScannerConnection.scanFile(ctx, arrayOf(dst.absolutePath), null, null)
        return Saved(dst.absolutePath, dst.length())
    }

    // ---------- Storage Access Framework ----------
    private fun treeRoot(): Uri {
        val tree = dirSetting().toUri()
        return DocumentsContract.buildDocumentUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))
    }

    private fun children(dir: Uri): List<Triple<String, String, String>> {
        val tree = dirSetting().toUri()
        val q = DocumentsContract.buildChildDocumentsUriUsingTree(tree, DocumentsContract.getDocumentId(dir))
        val out = ArrayList<Triple<String, String, String>>()
        ctx.contentResolver.query(
            q, arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID, DocumentsContract.Document.COLUMN_DISPLAY_NAME, DocumentsContract.Document.COLUMN_MIME_TYPE),
            null, null, null,
        )?.use { c -> while (c.moveToNext()) out += Triple(c.getString(0), c.getString(1).orEmpty(), c.getString(2).orEmpty()) }
        return out
    }

    private fun childDir(parent: Uri, name: String): Uri {
        val tree = dirSetting().toUri()
        children(parent).firstOrNull { it.second == name && it.third == DocumentsContract.Document.MIME_TYPE_DIR }?.let {
            return DocumentsContract.buildDocumentUriUsingTree(tree, it.first)
        }
        return DocumentsContract.createDocument(ctx.contentResolver, parent, DocumentsContract.Document.MIME_TYPE_DIR, name)
            ?: throw java.io.IOException("mkdir $name")
    }

    private fun saveSaf(src: File, station: String, day: String, name: String, ext: String, mime: String, header: ByteArray): Saved {
        val dir = childDir(childDir(treeRoot(), station), day)
        val names = children(dir).map { it.second }.toSet()
        var file = "$name.$ext"
        var i = 2
        while (file in names && i < 1000) { file = "$name ($i).$ext"; i++ }
        // провайдер сам добавит расширение по MIME — передаём имя без него, если тип известен
        val display = if (mime != "application/octet-stream") file.removeSuffix(".$ext") else file
        val doc = DocumentsContract.createDocument(ctx.contentResolver, dir, mime, display) ?: throw java.io.IOException("create $file")
        ctx.contentResolver.openOutputStream(doc, "w")!!.use { out ->
            if (header.isNotEmpty()) out.write(header)
            src.inputStream().use { it.copyTo(out, 1 shl 20) }
        }
        val size = src.length() + header.size
        src.delete()
        return Saved(doc.toString(), size)
    }

    // ---------- операции с сохранёнными ----------
    fun exists(path: String): Boolean =
        if (path.startsWith("content://")) runCatching {
            ctx.contentResolver.query(path.toUri(), arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID), null, null, null)?.use { it.count > 0 } ?: false
        }.getOrDefault(false)
        else File(path).exists()

    fun delete(path: String): Boolean =
        if (path.startsWith("content://")) runCatching { DocumentsContract.deleteDocument(ctx.contentResolver, path.toUri()) }.getOrDefault(false)
        else File(path).let { f -> f.delete().also { if (it) MediaScannerConnection.scanFile(ctx, arrayOf(f.absolutePath), null, null) } }

    /** Переименовать (новое имя без расширения). Возвращает новый путь или null. */
    fun rename(path: String, newName: String): String? {
        val clean = RecNames.sanitize(newName, ctx.getString(R.string.untitled))
        if (path.startsWith("content://")) {
            val ext = displayName(path).substringAfterLast('.', "")
            return runCatching { DocumentsContract.renameDocument(ctx.contentResolver, path.toUri(), if (ext.isEmpty()) clean else "$clean.$ext")?.toString() }.getOrNull()
        }
        val f = File(path)
        val dst = File(f.parentFile, "$clean.${f.extension}")
        if (dst.exists() && dst != f) return null
        if (!f.renameTo(dst)) return null
        MediaScannerConnection.scanFile(ctx, arrayOf(f.absolutePath, dst.absolutePath), null, null)
        return dst.absolutePath
    }

    fun displayName(path: String): String =
        if (path.startsWith("content://")) runCatching {
            ctx.contentResolver.query(path.toUri(), arrayOf(DocumentsContract.Document.COLUMN_DISPLAY_NAME), null, null, null)?.use { c -> if (c.moveToFirst()) c.getString(0) else null }
        }.getOrNull() ?: path.toUri().lastPathSegment.orEmpty().substringAfterLast('/')
        else File(path).name

    /** Адрес для воспроизведения. */
    fun playUri(path: String): Uri = if (path.startsWith("content://")) path.toUri() else Uri.fromFile(File(path))

    /** Адрес, который можно отдать другому приложению (FileProvider для обычных файлов). */
    fun shareUri(path: String): Uri =
        if (path.startsWith("content://")) path.toUri()
        else FileProvider.getUriForFile(ctx, ctx.packageName + ".files", File(path))

    fun open(path: String): InputStream? =
        if (path.startsWith("content://")) ctx.contentResolver.openInputStream(path.toUri()) else File(path).inputStream()

    @Suppress("unused")
    fun openAppend(path: String): OutputStream? =
        if (path.startsWith("content://")) ctx.contentResolver.openOutputStream(path.toUri(), "wa") else java.io.FileOutputStream(path, true)
}
