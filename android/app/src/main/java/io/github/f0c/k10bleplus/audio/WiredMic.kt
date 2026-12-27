// SPDX-License-Identifier: MIT
package io.github.f0c.k10bleplus.audio

import android.annotation.SuppressLint
import android.content.Context
import android.media.*
import android.os.Handler
import android.os.Looper
import java.io.Closeable
import kotlin.concurrent.thread

/** Local microphone -> isolated, attenuated radio microphone adapter.
 * Never send to the phone's own speakers or record microphone audio to disk. */
class WiredMic(context: Context) : Closeable {
    private val manager = context.getSystemService(AudioManager::class.java)
    private val handler = Handler(Looper.getMainLooper())
    @Volatile private var live = false
    @Volatile private var gate = false
    @Volatile private var epoch = 0
    private val external = setOf(AudioDeviceInfo.TYPE_USB_DEVICE, AudioDeviceInfo.TYPE_USB_HEADSET,
        AudioDeviceInfo.TYPE_WIRED_HEADPHONES, AudioDeviceInfo.TYPE_WIRED_HEADSET, AudioDeviceInfo.TYPE_LINE_ANALOG)

    fun available() = manager.getDevices(AudioManager.GET_DEVICES_OUTPUTS).singleOrNull { it.type in external }

    @SuppressLint("MissingPermission") // Permission is checked when the switch is armed.
    fun start(ready: () -> Unit, failed: (String) -> Unit) {
        val output = checkNotNull(available()) { "请先接入一条外接麦克风音频适配线" }
        val input = checkNotNull(manager.getDevices(AudioManager.GET_DEVICES_INPUTS)
            .firstOrNull { it.type == AudioDeviceInfo.TYPE_BUILTIN_MIC }) { "手机麦克风不可用" }
        check(!live)
        live=true
        gate=false
        val token=++epoch
        thread(name="K10 wired voice") {
            var source: AudioRecord? = null
            var sink: AudioTrack? = null
            try {
                val sampleRate=48000
                val encoding=AudioFormat.ENCODING_PCM_16BIT
                val mono=AudioFormat.CHANNEL_IN_MONO
                val out=AudioFormat.CHANNEL_OUT_MONO
                val record = AudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION,sampleRate,mono,encoding,
                    maxOf(4800,AudioRecord.getMinBufferSize(sampleRate,mono,encoding)))
                source=record
                val track=AudioTrack.Builder()
                    .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
                    .setAudioFormat(AudioFormat.Builder().setSampleRate(sampleRate).setEncoding(encoding)
                        .setChannelMask(out).build())
                    .setBufferSizeInBytes(maxOf(3840,AudioTrack.getMinBufferSize(sampleRate,out,encoding))).build()
                sink=track
                check(record.setPreferredDevice(input) && track.setPreferredDevice(output))
                track.setVolume(.12f)
                if (!live || epoch!=token) return@thread
                record.startRecording()
                track.play()
                val samples = ShortArray(480)
                var warmup = 25
                var announced = false
                while (live && epoch==token) {
                    val n=record.read(samples,0,samples.size)
                    check(n>0)
                    if (!live || epoch!=token) break
                    val routed = track.routedDevice?.id == output.id &&
                        record.routedDevice?.type == AudioDeviceInfo.TYPE_BUILTIN_MIC
                    check(routed || (!announced && warmup-- > 0))
                    if (routed && !announced) {
                        announced = true
                        handler.post { if (live && epoch==token) ready() }
                    }
                    if (!gate || !routed) samples.fill(0)
                    check(track.write(samples,0,n)==n)
                }
            } catch (_: Exception) {
                handler.post { if (epoch==token && live) failed("麦克风或音频适配线不可用，已松开 PTT") }
            } finally {
                runCatching { source?.stop() }
                runCatching { sink?.pause(); sink?.flush() }
                source?.release()
                sink?.release()
            }
        }
    }

    fun transmit(value:Boolean) { gate=live && value }
    override fun close() { gate=false; live=false; epoch++ }
}
