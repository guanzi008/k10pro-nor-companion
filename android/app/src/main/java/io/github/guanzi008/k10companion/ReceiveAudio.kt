// SPDX-License-Identifier: MIT
package io.github.guanzi008.k10companion

import android.graphics.Bitmap
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.os.Handler
import android.os.Looper
import android.util.Base64
import io.github.f0c.k10bleplus.audio.SstvDecoder
import io.github.f0c.k10bleplus.audio.SstvImage
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.ArrayBlockingQueue

private const val RATE = 8000
private const val FRAME_BYTES = 640

/** Consume the PCM stream on one worker, with bounded latency if the phone stalls. */
internal class ReceiveAudio(private val emit: (JSONObject) -> Unit) {
    private class Frame(val pcm: ByteArray, val gap: Boolean)
    private val frames = ArrayBlockingQueue<Frame>(7)
    private val main = Handler(Looper.getMainLooper())
    @Volatile private var on = true
    @Volatile private var play = false
    @Volatile private var sstv = false
    private val version = java.util.concurrent.atomic.AtomicInteger()
    private val worker = Thread(::run, "K10 receive audio").apply { start() }

    fun configure(play: Boolean, sstv: Boolean) {
        this.play = play
        this.sstv = sstv
        if (!play && !sstv) clear()
    }

    fun enqueue(data: ByteArray, gap: Boolean) {
        if (!on || (!play && !sstv) || data.size != FRAME_BYTES) return
        val frame = Frame(data, gap)
        if (gap) clear()
        if (!frames.offer(frame)) {
            clear()
            frames.offer(Frame(data, true))
        }
    }

    fun clear(finish: Boolean = true) {
        frames.clear()
        frames.offer(Frame(ByteArray(0), finish))
        if (!finish) version.incrementAndGet()
    }

    fun close() {
        on = false
        clear(finish = false)
        worker.interrupt()
    }

    private fun run() {
        var output: AudioTrack? = null
        var decoder: SstvDecoder? = null
        var seenVersion = version.get()
        var lastPreview = 0L
        try {
            while (on) {
                val frame = frames.poll(80, java.util.concurrent.TimeUnit.MILLISECONDS)
                if (seenVersion != version.get()) {
                    seenVersion = version.get()
                    output?.pause()
                    output?.flush()
                    decoder = null
                }
                if (!play && output != null) {
                    output.release()
                    output = null
                }
                if (!sstv) decoder = null
                if (frame == null) continue
                if (frame.pcm.isEmpty()) {
                    output?.pause()
                    output?.flush()
                    if (frame.gap) decoder?.finish()
                    decoder = null
                    continue
                }
                if (play) {
                    if (output == null) output = track()
                    output?.let { track ->
                        if (track.playState != AudioTrack.PLAYSTATE_PLAYING) track.play()
                        track.write(frame.pcm, 0, frame.pcm.size, AudioTrack.WRITE_NON_BLOCKING)
                    }
                }
                if (sstv) {
                    if (decoder == null || frame.gap) {
                        decoder = SstvDecoder(RATE.toDouble()).apply {
                            onUpdate = listener@{ image ->
                                val now = android.os.SystemClock.elapsedRealtime()
                                if (now - lastPreview < 700) return@listener
                                lastPreview = now
                                preview(png(image))
                            }
                            onFinish = { preview(png(it)) }
                        }
                    }
                    decoder.feed(shorts(frame.pcm))
                }
            }
        } catch (_: InterruptedException) {
            // The activity or BLE session closed.
        } catch (_: RuntimeException) {
            preview(JSONObject().put("error", "手机音频处理失败，请关闭后重新开启"))
        } finally {
            output?.release()
        }
    }

    private fun preview(data: JSONObject) {
        main.post { if (on) emit(data) }
    }

    private fun track(): AudioTrack? = runCatching {
        val minimum = AudioTrack.getMinBufferSize(RATE, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT)
        check(minimum > 0)
        AudioTrack.Builder()
            .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
            .setAudioFormat(AudioFormat.Builder().setSampleRate(RATE).setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                .setEncoding(AudioFormat.ENCODING_PCM_16BIT).build())
            .setBufferSizeInBytes(maxOf(minimum, FRAME_BYTES * 5))
            .setTransferMode(AudioTrack.MODE_STREAM)
            .build()
            .also { if (it.state != AudioTrack.STATE_INITIALIZED) { it.release(); error("AudioTrack") } }
    }.getOrElse {
        play = false
        preview(JSONObject().put("error", "手机无法播放接收音频"))
        null
    }

    companion object {
        private fun shorts(pcm: ByteArray): ShortArray {
            val values = ShortArray(pcm.size / 2)
            ByteBuffer.wrap(pcm).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer().get(values)
            return values
        }

        private fun png(image: SstvImage): JSONObject {
            val mode = image.mode
            val pixels = IntArray(mode.width * mode.height) { i ->
                val at = 4 * i
                (0xff shl 24) or ((image.rgba[at].toInt() and 255) shl 16) or
                    ((image.rgba[at + 1].toInt() and 255) shl 8) or (image.rgba[at + 2].toInt() and 255)
            }
            val bitmap = Bitmap.createBitmap(pixels, mode.width, mode.height, Bitmap.Config.ARGB_8888)
            val bytes = ByteArrayOutputStream()
            try { bitmap.compress(Bitmap.CompressFormat.PNG, 100, bytes) } finally { bitmap.recycle() }
            return JSONObject().put("image", Base64.encodeToString(bytes.toByteArray(), Base64.NO_WRAP))
                .put("mode", mode.name).put("width", mode.width).put("height", mode.height)
        }

        fun decodeRecording(file: File): JSONObject {
            val data = file.readBytes()
            check(data.size >= 44 && data.decodeToString(0, 4) == "RIFF" && data.decodeToString(8, 12) == "WAVE") {
                "录音格式不符"
            }
            val header = ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN)
            var rate = 0
            var offset = 12
            var audioStart = 0
            var audioSize = 0
            while (offset <= data.size - 8) {
                val tag = data.decodeToString(offset, offset + 4)
                val count = header.getInt(offset + 4)
                val body = offset + 8
                check(count >= 0 && count <= data.size - body) { "WAV 数据块长度错误" }
                if (tag == "fmt ") {
                    check(count >= 16 && header.getShort(body).toInt() == 1 &&
                        header.getShort(body + 2).toInt() == 1 && header.getShort(body + 14).toInt() == 16) {
                        "SSTV 解码支持 16 位单声道 PCM"
                    }
                    rate = header.getInt(body + 4)
                } else if (tag == "data") {
                    audioStart = body
                    audioSize = count
                    if (rate > 0) break
                }
                offset = body + count + (count and 1)
            }
            check(rate in 8000..48000 && audioSize > 0 && audioSize % 2 == 0) {
                "需要 8–48 kHz 的 PCM 录音"
            }
            val decoder = SstvDecoder(rate.toDouble())
            var image: SstvImage? = null
            decoder.onFinish = { image = it }
            val end = audioStart + audioSize
            for (start in audioStart until end step 4096) {
                if (Thread.currentThread().isInterrupted) throw InterruptedException()
                decoder.feed(shorts(data.copyOfRange(start, minOf(start + 4096, end))))
            }
            decoder.finish()
            return png(checkNotNull(image) { "此录音没有解码出完整 SSTV 图像" })
        }
    }
}
