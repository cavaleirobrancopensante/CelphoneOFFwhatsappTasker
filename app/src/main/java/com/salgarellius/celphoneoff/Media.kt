package com.salgarellius.celphoneoff

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import android.os.Environment
import kotlinx.coroutines.delay
import java.io.File
import java.io.FileOutputStream
import kotlin.math.abs
import kotlin.math.max

/** Finds the voice note or photo WhatsApp saved for an incoming message. */
object MediaFinder {
    private val roots = listOf(
        "/storage/emulated/0/Android/media/com.whatsapp/WhatsApp/Media",
        "/storage/emulated/0/WhatsApp/Media",
    )
    private val used = LinkedHashSet<String>()

    fun hasAccess(): Boolean = Environment.isExternalStorageManager()

    suspend fun find(kind: Kind, messageTime: Long, timeoutMs: Long = 90_000): File? {
        if (!hasAccess()) {
            RelayLog.add("No 'All files access', so media can't be attached")
            return null
        }
        val folders = when (kind) {
            Kind.VOICE -> listOf("WhatsApp Voice Notes", "WhatsApp Audio")
            Kind.PHOTO -> listOf("WhatsApp Images")
            else -> return null
        }
        val dirs = roots.flatMap { r -> folders.map { File(r, it) } }.filter { it.isDirectory }
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            val candidate = dirs.asSequence()
                .flatMap { it.walkTopDown().maxDepth(2) }
                .filter { it.isFile && it.length() > 0 && !it.name.startsWith(".") }
                .filter { !it.path.contains("/Sent/") && !it.path.contains("/Private/") }
                .filter { it.lastModified() >= messageTime - 15_000 }
                .filter { synchronized(used) { it.path !in used } }
                .minByOrNull { abs(it.lastModified() - messageTime) }
            if (candidate != null) {
                // Give WhatsApp a moment to finish writing the file.
                if (System.currentTimeMillis() - candidate.lastModified() < 3000) delay(3000)
                synchronized(used) {
                    used.add(candidate.path)
                    while (used.size > 300) used.remove(used.first())
                }
                return candidate
            }
            delay(3000)
        }
        RelayLog.add("No $kind file found. Is WhatsApp media auto-download on?")
        return null
    }
}

object Media {
    private fun outDir(ctx: Context): File = File(ctx.cacheDir, "media").apply { mkdirs() }

    /** Voice notes arrive as Opus. Sends .ogg (Opus), .m4a (AAC), or both, per settings. */
    fun prepareVoice(ctx: Context, src: File, format: String): List<File> {
        val stamp = System.currentTimeMillis()
        val isOpus = src.extension.equals("opus", true) || src.extension.equals("ogg", true)
        if (!isOpus) {
            val copy = File(outDir(ctx), "audio_$stamp.${src.extension.ifBlank { "mp3" }}")
            src.copyTo(copy, overwrite = true)
            return listOf(copy)
        }
        val result = mutableListOf<File>()
        if (format == Prefs.VOICE_OGG || format == Prefs.VOICE_BOTH) {
            val ogg = File(outDir(ctx), "voice_$stamp.ogg")
            src.copyTo(ogg, overwrite = true)
            result += ogg
        }
        if (format == Prefs.VOICE_M4A || format == Prefs.VOICE_BOTH) {
            val m4a = File(outDir(ctx), "voice_$stamp.m4a")
            if (AudioTranscoder.toM4a(src, m4a)) result += m4a
            else RelayLog.add("Could not convert voice note to m4a")
        }
        if (result.isEmpty()) {
            val ogg = File(outDir(ctx), "voice_$stamp.ogg")
            src.copyTo(ogg, overwrite = true)
            result += ogg
        }
        return result
    }

    /** Shrinks a photo to at most 1024 px so it suits a small screen and a small email. */
    fun shrinkImage(ctx: Context, src: File, maxSide: Int = 1024): File? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(src.path, bounds)
        if (bounds.outWidth <= 0) return null
        var sample = 1
        while (max(bounds.outWidth, bounds.outHeight) / (sample * 2) >= maxSide) sample *= 2
        val bmp = BitmapFactory.decodeFile(src.path, BitmapFactory.Options().apply { inSampleSize = sample })
            ?: return null
        val scale = maxSide.toFloat() / max(bmp.width, bmp.height)
        val finalBmp = if (scale < 1f) {
            Bitmap.createScaledBitmap(bmp, (bmp.width * scale).toInt(), (bmp.height * scale).toInt(), true)
        } else bmp
        val out = File(outDir(ctx), "photo_${System.currentTimeMillis()}.jpg")
        FileOutputStream(out).use { finalBmp.compress(Bitmap.CompressFormat.JPEG, 80, it) }
        return out
    }
}

/** Converts an Opus voice note to AAC (.m4a), which older phones play more reliably. */
object AudioTranscoder {
    private const val TIMEOUT_US = 10_000L

    fun toM4a(input: File, output: File): Boolean = try {
        Job(input, output).run()
        output.exists() && output.length() > 0
    } catch (e: Exception) {
        RelayLog.add("Transcode error: ${e.javaClass.simpleName}: ${e.message}")
        false
    }

    private class Job(private val input: File, private val output: File) {
        private val extractor = MediaExtractor()
        private var decoder: MediaCodec? = null
        private var encoder: MediaCodec? = null
        private var muxer: MediaMuxer? = null
        private var muxTrack = -1
        private var muxStarted = false
        private var sampleRate = 48000
        private var channels = 1

        fun run() {
            try {
                extractor.setDataSource(input.path)
                var inFormat: MediaFormat? = null
                for (i in 0 until extractor.trackCount) {
                    val f = extractor.getTrackFormat(i)
                    if (f.getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true) {
                        extractor.selectTrack(i)
                        inFormat = f
                        break
                    }
                }
                val format = inFormat ?: throw IllegalStateException("no audio track")
                sampleRate = format.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                channels = format.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                val dec = MediaCodec.createDecoderByType(format.getString(MediaFormat.KEY_MIME)!!)
                decoder = dec
                dec.configure(format, null, null, 0)
                dec.start()
                muxer = MediaMuxer(output.path, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
                loop(dec)
            } finally {
                release()
            }
        }

        private fun ensureEncoder(): MediaCodec {
            encoder?.let { return it }
            val fmt = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, sampleRate, channels).apply {
                setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
                setInteger(MediaFormat.KEY_BIT_RATE, 64_000)
                setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 65_536)
            }
            val enc = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC)
            enc.configure(fmt, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            enc.start()
            encoder = enc
            return enc
        }

        private fun loop(dec: MediaCodec) {
            val decInfo = MediaCodec.BufferInfo()
            val encInfo = MediaCodec.BufferInfo()
            var extractorDone = false
            var decoderDone = false
            var encoderInputDone = false
            var encoderDone = false
            var pcm: ByteArray? = null
            var pcmOffset = 0
            var framesFed = 0L
            val started = System.currentTimeMillis()

            while (!encoderDone) {
                if (System.currentTimeMillis() - started > 120_000) throw IllegalStateException("timed out")

                // 1. Compressed audio into the decoder.
                if (!extractorDone) {
                    val idx = dec.dequeueInputBuffer(TIMEOUT_US)
                    if (idx >= 0) {
                        val buf = dec.getInputBuffer(idx)!!
                        val size = extractor.readSampleData(buf, 0)
                        if (size < 0) {
                            dec.queueInputBuffer(idx, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            extractorDone = true
                        } else {
                            dec.queueInputBuffer(idx, 0, size, extractor.sampleTime, 0)
                            extractor.advance()
                        }
                    }
                }

                // 2. Raw PCM out of the decoder.
                if (pcm == null && !decoderDone) {
                    val idx = dec.dequeueOutputBuffer(decInfo, TIMEOUT_US)
                    if (idx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                        val f = dec.outputFormat
                        if (encoder == null) {
                            sampleRate = f.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                            channels = f.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                        }
                    } else if (idx >= 0) {
                        if (decInfo.size > 0) {
                            val buf = dec.getOutputBuffer(idx)!!
                            val bytes = ByteArray(decInfo.size)
                            buf.position(decInfo.offset)
                            buf.get(bytes, 0, decInfo.size)
                            pcm = bytes
                            pcmOffset = 0
                        }
                        dec.releaseOutputBuffer(idx, false)
                        if (decInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) decoderDone = true
                    }
                }

                // 3. PCM into the AAC encoder.
                val chunk = pcm
                if (chunk != null || (decoderDone && !encoderInputDone)) {
                    val enc = ensureEncoder()
                    val idx = enc.dequeueInputBuffer(TIMEOUT_US)
                    if (idx >= 0) {
                        val buf = enc.getInputBuffer(idx)!!
                        buf.clear()
                        val pts = framesFed * 1_000_000L / sampleRate
                        if (chunk != null) {
                            val n = minOf(buf.remaining(), chunk.size - pcmOffset)
                            buf.put(chunk, pcmOffset, n)
                            enc.queueInputBuffer(idx, 0, n, pts, 0)
                            framesFed += n / (2 * channels)
                            pcmOffset += n
                            if (pcmOffset >= chunk.size) pcm = null
                        } else {
                            enc.queueInputBuffer(idx, 0, 0, pts, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            encoderInputDone = true
                        }
                    }
                }

                // 4. AAC out of the encoder, into the .m4a file.
                val enc = encoder ?: continue
                val mux = muxer!!
                val outIdx = enc.dequeueOutputBuffer(encInfo, TIMEOUT_US)
                if (outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    muxTrack = mux.addTrack(enc.outputFormat)
                    mux.start()
                    muxStarted = true
                } else if (outIdx >= 0) {
                    val buf = enc.getOutputBuffer(outIdx)!!
                    if (encInfo.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0) encInfo.size = 0
                    if (encInfo.size > 0 && muxStarted) {
                        buf.position(encInfo.offset)
                        buf.limit(encInfo.offset + encInfo.size)
                        mux.writeSampleData(muxTrack, buf, encInfo)
                    }
                    enc.releaseOutputBuffer(outIdx, false)
                    if (encInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) encoderDone = true
                }
            }
        }

        private fun release() {
            try { decoder?.stop() } catch (_: Exception) {}
            try { decoder?.release() } catch (_: Exception) {}
            try { encoder?.stop() } catch (_: Exception) {}
            try { encoder?.release() } catch (_: Exception) {}
            try { if (muxStarted) muxer?.stop() } catch (_: Exception) {}
            try { muxer?.release() } catch (_: Exception) {}
            try { extractor.release() } catch (_: Exception) {}
        }
    }
}
