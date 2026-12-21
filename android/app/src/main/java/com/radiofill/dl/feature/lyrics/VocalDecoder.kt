package com.radiofill.dl.feature.lyrics

import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import androidx.annotation.OptIn
import androidx.core.net.toUri
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import com.radiofill.dl.core.audio.Resampler
import com.radiofill.dl.core.player.YtMedia
import java.io.File
import java.nio.ByteOrder

/**
 * Звук для «За голосом»: файл трека → системный декодер Android → стерео 16 кГц → [Vocals.Stft].
 * Трек YouTube сначала скачивается через тот же источник, что у плеера (кэш звука → ссылка → HTTP):
 * то, что уже играло, берётся из кэша без сети.
 */
object VocalDecoder {

    /** Скачать звук трека YouTube в [dest] кусками по 1 МБ. [progress] — доля 0…1. */
    @OptIn(UnstableApi::class)
    fun download(factory: DataSource.Factory, videoId: String, dest: File, progress: (Double) -> Unit, cancelled: () -> Boolean) {
        val uri = "${YtMedia.SCHEME}://$videoId".toUri()
        val key = YtMedia.PREFIX + videoId
        val buf = ByteArray(64 * 1024)
        var pos = 0L
        var total = C.LENGTH_UNSET.toLong()
        dest.parentFile?.mkdirs()
        dest.outputStream().buffered().use { out ->
            while (true) {
                if (cancelled()) throw InterruptedException()
                val len = if (total > 0) minOf(CHUNK, total - pos) else CHUNK
                if (len <= 0) break
                val ds = factory.createDataSource()
                var got = 0L
                try {
                    val opened = try {
                        ds.open(DataSpec.Builder().setUri(uri).setKey(key).setPosition(pos).setLength(len).build())
                    } catch (e: java.io.IOException) {
                        // размер был неизвестен, а файл кончился ровно на границе куска — сервер отвечает «нет такого места»
                        if (pos > 0 && total <= 0) break else throw e
                    }
                    if (total <= 0) {
                        // полный размер: из ответа сервера (Content-Range) или по признаку «кусок короче запрошенного»
                        total = contentLength(ds) ?: if (opened != C.LENGTH_UNSET.toLong() && opened < len) pos + opened else C.LENGTH_UNSET.toLong()
                    }
                    while (true) {
                        if (cancelled()) throw InterruptedException()
                        val n = ds.read(buf, 0, buf.size)
                        if (n == C.RESULT_END_OF_INPUT) break
                        out.write(buf, 0, n)
                        got += n
                    }
                } finally {
                    runCatching { ds.close() }
                }
                pos += got
                if (total > 0) progress((pos.toDouble() / total).coerceIn(0.0, 1.0))
                if (got < len || (total > 0 && pos >= total)) break
                if (pos > MAX_BYTES) throw IllegalStateException("too big")
            }
        }
        if (pos <= 0) throw IllegalStateException("empty")
    }

    @OptIn(UnstableApi::class)
    private fun contentLength(ds: DataSource): Long? {
        val h = ds.responseHeaders.entries.firstOrNull { it.key.equals("Content-Range", true) }?.value?.firstOrNull() ?: return null
        return h.substringAfterLast('/').trim().toLongOrNull()
    }

    /**
     * Декодировать файл и посчитать спектр. Длиннее [maxSec] — исключение (миксы, концерты).
     * [progress] — доля 0…1 по времени трека.
     */
    fun analyzeFile(file: File, maxSec: Int, progress: (Double) -> Unit, cancelled: () -> Boolean): Vocals.Stft {
        val ex = MediaExtractor()
        try {
            ex.setDataSource(file.path)
            val track = (0 until ex.trackCount).firstOrNull { ex.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true }
                ?: throw IllegalStateException("no audio")
            ex.selectTrack(track)
            val fmt = ex.getTrackFormat(track)
            val durUs = if (fmt.containsKey(MediaFormat.KEY_DURATION)) fmt.getLong(MediaFormat.KEY_DURATION) else 0L
            if (durUs > maxSec * 1_000_000L) throw TooLongException()
            val codec = MediaCodec.createDecoderByType(fmt.getString(MediaFormat.KEY_MIME)!!)
            val stft = Vocals.Stft()
            try {
                codec.configure(fmt, null, null, 0)
                codec.start()
                decodeLoop(ex, codec, fmt, durUs, stft, progress, cancelled)
            } finally {
                runCatching { codec.stop() }
                codec.release()
            }
            stft.finish()
            return stft
        } finally {
            ex.release()
        }
    }

    class TooLongException : Exception("too long")

    private fun decodeLoop(
        ex: MediaExtractor, codec: MediaCodec, fmt0: MediaFormat, durUs: Long, stft: Vocals.Stft,
        progress: (Double) -> Unit, cancelled: () -> Boolean,
    ) {
        val info = MediaCodec.BufferInfo()
        var inputDone = false
        var rate = fmt0.getInteger(MediaFormat.KEY_SAMPLE_RATE)
        var channels = fmt0.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
        var float = false
        var resampler: Resampler? = null
        var chans = Array(2) { FloatArray(4096) }
        val sink: (FloatArray) -> Unit = { f -> stft.push(f[0], f[1]) }
        var lastProgress = 0L
        while (true) {
            if (cancelled()) throw InterruptedException()
            if (!inputDone) {
                val i = codec.dequeueInputBuffer(10_000)
                if (i >= 0) {
                    val buf = codec.getInputBuffer(i)!!
                    val n = ex.readSampleData(buf, 0)
                    if (n < 0) {
                        codec.queueInputBuffer(i, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                        inputDone = true
                    } else {
                        codec.queueInputBuffer(i, 0, n, ex.sampleTime, 0)
                        ex.advance()
                    }
                }
            }
            val o = codec.dequeueOutputBuffer(info, 10_000)
            when {
                o == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                    val f = codec.outputFormat
                    rate = f.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                    channels = f.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                    float = f.containsKey(MediaFormat.KEY_PCM_ENCODING) && f.getInteger(MediaFormat.KEY_PCM_ENCODING) == android.media.AudioFormat.ENCODING_PCM_FLOAT
                    resampler = null
                }
                o >= 0 -> {
                    val buf = codec.getOutputBuffer(o)
                    if (buf != null && info.size > 0) {
                        buf.position(info.offset); buf.limit(info.offset + info.size)
                        buf.order(ByteOrder.nativeOrder())
                        val ch = channels.coerceAtLeast(1)
                        val frames = info.size / ((if (float) 4 else 2) * ch)
                        if (chans[0].size < frames) chans = Array(2) { FloatArray(frames) }
                        for (k in 0 until frames) {
                            var l = 0f; var r = 0f
                            for (c in 0 until ch) {
                                val x = if (float) buf.getFloat() else buf.getShort() / 32768f
                                if (c == 0) l = x else if (c == 1) r = x
                            }
                            if (ch == 1) r = l
                            chans[0][k] = l; chans[1][k] = r
                        }
                        val rs = resampler ?: Resampler(rate, Vocals.SR, 2).also { resampler = it }
                        rs.push(chans, frames, sink)
                        if (durUs > 0 && info.presentationTimeUs - lastProgress > 2_000_000) {
                            lastProgress = info.presentationTimeUs
                            progress((info.presentationTimeUs.toDouble() / durUs).coerceIn(0.0, 1.0))
                        }
                        if (stft.samples > Vocals.MAX_TRACK_SEC * Vocals.SR.toLong() + Vocals.SR * 30L) throw TooLongException()
                    }
                    codec.releaseOutputBuffer(o, false)
                    if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) {
                        resampler?.finish(sink)
                        return
                    }
                }
            }
        }
    }

    private const val CHUNK = 1L shl 20
    private const val MAX_BYTES = 120L shl 20
}
