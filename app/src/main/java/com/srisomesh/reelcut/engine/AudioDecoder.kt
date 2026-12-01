package com.srisomesh.reelcut.engine

import android.content.Context
import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import java.io.File
import java.nio.ByteOrder

/** Growable float list without boxing. */
class FloatList(capacity: Int = 1 shl 16) {
    var data = FloatArray(capacity); private set
    var size = 0; private set
    fun add(v: Float) {
        if (size == data.size) data = data.copyOf(data.size * 2)
        data[size++] = v
    }
    fun toArray(): FloatArray = data.copyOf(size)
}

/** Decodes any song file the phone can play into mono samples at [targetRate]. */
object AudioDecoder {

    fun decodeMono(context: Context, uri: Uri, targetRate: Int, maxSeconds: Double): FloatArray {
        val extractor = MediaExtractor()
        extractor.setDataSource(context, uri, null)
        var track = -1
        var format: MediaFormat? = null
        for (i in 0 until extractor.trackCount) {
            val f = extractor.getTrackFormat(i)
            if (f.getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true) { track = i; format = f; break }
        }
        if (track < 0 || format == null) { extractor.release(); throw IllegalArgumentException("This song file has no sound track") }
        extractor.selectTrack(track)

        val codec = MediaCodec.createDecoderByType(format.getString(MediaFormat.KEY_MIME)!!)
        codec.configure(format, null, null, 0)
        codec.start()

        var srcRate = format.getInteger(MediaFormat.KEY_SAMPLE_RATE)
        var channels = format.getInteger(MediaFormat.KEY_CHANNEL_COUNT).coerceAtLeast(1)
        var isFloat = false
        val out = FloatList()
        val maxOut = (maxSeconds * targetRate).toInt()

        // streaming box-filter resampler
        var acc = 0.0
        var count = 0
        var srcIndex = 0L
        var step = srcRate.toDouble() / targetRate
        var nextEmit = step
        fun push(s: Float) {
            acc += s; count++; srcIndex++
            while (srcIndex >= nextEmit) {
                out.add(if (count > 0) (acc / count).toFloat() else 0f)
                acc = 0.0; count = 0; nextEmit += step
            }
        }

        val info = MediaCodec.BufferInfo()
        var inputDone = false
        var outputDone = false
        try {
            while (!outputDone && out.size < maxOut) {
                if (!inputDone) {
                    val ii = codec.dequeueInputBuffer(10_000)
                    if (ii >= 0) {
                        val buf = codec.getInputBuffer(ii)!!
                        val n = extractor.readSampleData(buf, 0)
                        if (n < 0) {
                            codec.queueInputBuffer(ii, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            inputDone = true
                        } else {
                            codec.queueInputBuffer(ii, 0, n, extractor.sampleTime, 0)
                            extractor.advance()
                        }
                    }
                }
                val oi = codec.dequeueOutputBuffer(info, 10_000)
                if (oi == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    val of = codec.outputFormat
                    srcRate = of.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                    channels = of.getInteger(MediaFormat.KEY_CHANNEL_COUNT).coerceAtLeast(1)
                    isFloat = of.containsKey(MediaFormat.KEY_PCM_ENCODING) &&
                        of.getInteger(MediaFormat.KEY_PCM_ENCODING) == AudioFormat.ENCODING_PCM_FLOAT
                    step = srcRate.toDouble() / targetRate
                    nextEmit = srcIndex + step
                } else if (oi >= 0) {
                    val buf = codec.getOutputBuffer(oi)
                    if (buf != null && info.size > 0) {
                        buf.position(info.offset)
                        buf.limit(info.offset + info.size)
                        buf.order(ByteOrder.LITTLE_ENDIAN)
                        if (isFloat) {
                            val fb = buf.asFloatBuffer()
                            val frames = fb.remaining() / channels
                            for (f in 0 until frames) {
                                var s = 0f
                                for (c in 0 until channels) s += fb.get()
                                push(s / channels)
                            }
                        } else {
                            val sb = buf.asShortBuffer()
                            val frames = sb.remaining() / channels
                            for (f in 0 until frames) {
                                var s = 0f
                                for (c in 0 until channels) s += sb.get() / 32768f
                                push(s / channels)
                            }
                        }
                    }
                    codec.releaseOutputBuffer(oi, false)
                    if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) outputDone = true
                }
            }
        } finally {
            try { codec.stop() } catch (_: Exception) {}
            codec.release()
            extractor.release()
        }
        return out.toArray()
    }

    /**
     * Writes [startSec]..+[lenSec] of the song as a 16-bit stereo WAV, decoded from the start of the file and counted
     * sample by sample - exactly the timing the beat analysis used (owner, 1 Dec: cuts were off the beat). Letting the
     * video library jump into the song (MP3 seeking) can land tenths of a second away, which moves every cut off the beat.
     */
    fun writeWavSegment(context: Context, uri: Uri, startSec: Double, lenSec: Double, out: File) {
        val extractor = MediaExtractor()
        extractor.setDataSource(context, uri, null)
        var track = -1
        var format: MediaFormat? = null
        for (i in 0 until extractor.trackCount) {
            val f = extractor.getTrackFormat(i)
            if (f.getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true) { track = i; format = f; break }
        }
        if (track < 0 || format == null) { extractor.release(); throw IllegalArgumentException("This song file has no sound track") }
        extractor.selectTrack(track)
        val codec = MediaCodec.createDecoderByType(format.getString(MediaFormat.KEY_MIME)!!)
        codec.configure(format, null, null, 0)
        codec.start()

        var rate = format.getInteger(MediaFormat.KEY_SAMPLE_RATE)
        var channels = format.getInteger(MediaFormat.KEY_CHANNEL_COUNT).coerceAtLeast(1)
        var isFloat = false
        var frameIndex = 0L                       // frames decoded since the start of the song
        var firstFrame = (startSec * rate).toLong()
        var endFrame = firstFrame + (lenSec * rate).toLong()
        val tmp = File(out.path + ".pcm")
        val os = java.io.BufferedOutputStream(tmp.outputStream(), 1 shl 16)
        var written = 0L
        fun put(l: Float, r: Float) {
            if (frameIndex >= firstFrame && frameIndex < endFrame) {
                val a = (l.coerceIn(-1f, 1f) * 32767).toInt()
                val b = (r.coerceIn(-1f, 1f) * 32767).toInt()
                os.write(a and 0xFF); os.write((a shr 8) and 0xFF)
                os.write(b and 0xFF); os.write((b shr 8) and 0xFF)
                written++
            }
            frameIndex++
        }
        val info = MediaCodec.BufferInfo()
        var inputDone = false
        var outputDone = false
        try {
            while (!outputDone && frameIndex < endFrame) {
                if (!inputDone) {
                    val ii = codec.dequeueInputBuffer(10_000)
                    if (ii >= 0) {
                        val buf = codec.getInputBuffer(ii)!!
                        val n = extractor.readSampleData(buf, 0)
                        if (n < 0) {
                            codec.queueInputBuffer(ii, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            inputDone = true
                        } else {
                            codec.queueInputBuffer(ii, 0, n, extractor.sampleTime, 0)
                            extractor.advance()
                        }
                    }
                }
                val oi = codec.dequeueOutputBuffer(info, 10_000)
                if (oi == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    val of = codec.outputFormat
                    val newRate = of.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                    if (newRate != rate && frameIndex == 0L) {
                        rate = newRate
                        firstFrame = (startSec * rate).toLong()
                        endFrame = firstFrame + (lenSec * rate).toLong()
                    }
                    channels = of.getInteger(MediaFormat.KEY_CHANNEL_COUNT).coerceAtLeast(1)
                    isFloat = of.containsKey(MediaFormat.KEY_PCM_ENCODING) &&
                        of.getInteger(MediaFormat.KEY_PCM_ENCODING) == AudioFormat.ENCODING_PCM_FLOAT
                } else if (oi >= 0) {
                    val buf = codec.getOutputBuffer(oi)
                    if (buf != null && info.size > 0) {
                        buf.position(info.offset)
                        buf.limit(info.offset + info.size)
                        buf.order(ByteOrder.LITTLE_ENDIAN)
                        if (isFloat) {
                            val fb = buf.asFloatBuffer()
                            val frames = fb.remaining() / channels
                            for (f in 0 until frames) {
                                val l = fb.get()
                                val r = if (channels > 1) fb.get() else l
                                for (c in 2 until channels) fb.get()
                                put(l, r)
                            }
                        } else {
                            val sb = buf.asShortBuffer()
                            val frames = sb.remaining() / channels
                            for (f in 0 until frames) {
                                val l = sb.get() / 32768f
                                val r = if (channels > 1) sb.get() / 32768f else l
                                for (c in 2 until channels) sb.get()
                                put(l, r)
                            }
                        }
                    }
                    codec.releaseOutputBuffer(oi, false)
                    if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) outputDone = true
                }
            }
        } finally {
            os.close()
            try { codec.stop() } catch (_: Exception) {}
            codec.release()
            extractor.release()
        }
        // WAV header + the samples
        val dataLen = written * 4
        java.io.BufferedOutputStream(out.outputStream(), 1 shl 16).use { w ->
            val h = java.nio.ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN)
            h.put("RIFF".toByteArray()); h.putInt((36 + dataLen).toInt()); h.put("WAVE".toByteArray())
            h.put("fmt ".toByteArray()); h.putInt(16); h.putShort(1); h.putShort(2); h.putInt(rate); h.putInt(rate * 4)
            h.putShort(4); h.putShort(16)
            h.put("data".toByteArray()); h.putInt(dataLen.toInt())
            w.write(h.array())
            tmp.inputStream().use { it.copyTo(w) }
        }
        tmp.delete()
    }
}
