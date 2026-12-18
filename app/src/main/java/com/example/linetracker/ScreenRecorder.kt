package com.example.linetracker

import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.MediaMuxer
import android.util.Log
import java.io.File
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.TimeUnit

/** Encodes screen frames off the vision thread. Queue overflow drops frames. */
class ScreenRecorder(private val file: File, private val width: Int, private val height: Int) {
    private data class Frame(val bytes: ByteArray, val timeUs: Long)
    private val queue = ArrayBlockingQueue<Frame>(4)
    @Volatile private var accepting = true
    @Volatile private var failed = false
    private val worker = Thread({ encode() }, "ScreenEncoder").apply { start() }
    private var firstNs = 0L

    fun offer(i420: ByteArray, timestampNs: Long) {
        if (!accepting || failed) return
        if (firstNs == 0L) firstNs = timestampNs
        queue.offer(Frame(i420, (timestampNs - firstNs) / 1000))
    }

    fun finish() {
        accepting = false
        worker.join(5000)
    }

    private fun encode() {
        var codec: MediaCodec? = null
        var muxer: MediaMuxer? = null
        var muxStarted = false
        try {
            val encoder = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
            codec = encoder
            val formats = encoder.codecInfo.getCapabilitiesForType(MediaFormat.MIMETYPE_VIDEO_AVC).colorFormats
            val planar = MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Planar
            val semi = MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420SemiPlanar
            val color = when {
                formats.contains(planar) -> planar
                formats.contains(semi) -> semi
                else -> throw IllegalStateException("지원하는 YUV 입력 형식 없음")
            }
            val format = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, width, height).apply {
                setInteger(MediaFormat.KEY_COLOR_FORMAT, color)
                setInteger(MediaFormat.KEY_BIT_RATE, 8_000_000)
                setInteger(MediaFormat.KEY_FRAME_RATE, 40)
                setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
            }
            encoder.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            encoder.start()
            file.parentFile?.mkdirs()
            val output = MediaMuxer(file.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            muxer = output
            val info = MediaCodec.BufferInfo()
            var track = -1
            var eosSent = false
            var lastTime = 0L
            var eosDeadline = Long.MAX_VALUE
            while (true) {
                if (!eosSent) {
                    val frame = queue.poll(2, TimeUnit.MILLISECONDS)
                    if (frame != null) {
                        var index = encoder.dequeueInputBuffer(10000)
                        while (index < 0 && accepting) {
                            // Drain output below before retrying the next frame.
                            break
                        }
                        if (index >= 0) {
                            val input = encoder.getInputBuffer(index)!!
                            input.clear()
                            if (color == planar) input.put(frame.bytes) else {
                                val y = width * height
                                input.put(frame.bytes, 0, y)
                                val chroma = y / 4
                                for (i in 0 until chroma) {
                                    input.put(frame.bytes[y + i])
                                    input.put(frame.bytes[y + chroma + i])
                                }
                            }
                            lastTime = maxOf(lastTime + 1, frame.timeUs)
                            encoder.queueInputBuffer(index, 0, frame.bytes.size, lastTime, 0)
                        }
                    } else if (!accepting && queue.isEmpty()) {
                        val index = encoder.dequeueInputBuffer(10000)
                        if (index >= 0) {
                            encoder.queueInputBuffer(index, 0, 0, lastTime + 1, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            eosSent = true
                            eosDeadline = android.os.SystemClock.elapsedRealtime() + 3000
                        }
                    }
                }
                var out = encoder.dequeueOutputBuffer(info, 1000)
                while (out != MediaCodec.INFO_TRY_AGAIN_LATER) {
                    if (out == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                        track = output.addTrack(encoder.outputFormat)
                        output.start()
                        muxStarted = true
                    } else if (out >= 0) {
                        val buf = encoder.getOutputBuffer(out)
                        if (buf != null && muxStarted && info.size > 0 &&
                            info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0) {
                            buf.position(info.offset)
                            buf.limit(info.offset + info.size)
                            output.writeSampleData(track, buf, info)
                        }
                        val end = info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0
                        encoder.releaseOutputBuffer(out, false)
                        if (end) return
                    }
                    out = encoder.dequeueOutputBuffer(info, 0)
                }
                if (android.os.SystemClock.elapsedRealtime() > eosDeadline) break
            }
        } catch (e: Exception) {
            failed = true
            Log.e("ScreenRecorder", "녹화 인코딩 실패", e)
        } finally {
            accepting = false
            try { codec?.stop() } catch (_: Exception) {}
            codec?.release()
            if (muxStarted) try { muxer?.stop() } catch (_: Exception) { failed = true }
            muxer?.release()
            if (failed || !muxStarted) file.delete()
        }
    }
}
