// SPDX-License-Identifier: MIT
package io.github.f0c.k10bleplus.audio

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

/** A 70 ms notification carries 448 samples at 6400 Hz. Convert to the same
 * 8 kHz timeline as USB using five FIR phases. History belongs to the stream,
 * not a notification. The 10-sample filter delay is constant. */
internal class RadioPcm {
    private val history = ShortArray(TAPS)
    private var cursor = 0

    fun reset() {
        cursor = 0
        history.fill(0)
    }

    fun decode(body: ByteArray): Triple<Int,Boolean,ShortArray>? {
        val (seq,gap,raw) = K10AudioEngine.decodeAdpcm(body) ?: return null
        if (raw.size == 320) return Triple(seq,gap,raw)
        if (gap || captureMisses(body)>0) reset()
        return Triple(seq,gap,resample(raw))
    }

    fun resample(raw: ShortArray): ShortArray {
        require(raw.size%4==0)
        val pcm = ShortArray(raw.size/4*5)
        var index = 0
        var output = 0
        // Four input samples for each five outputs, rational phase 0,4,3,2,1.
        repeat(raw.size/4) {
            for (k in 0..4) {
                if (k != 1) {
                    history[cursor] = raw[index++]
                    cursor = (cursor+1) % TAPS
                }
                val filter = phases[k]
                var sum = 0.0
                var at = cursor
                for (tap in filter) {
                    if (--at < 0) at = TAPS-1
                    sum += tap*history[at]
                }
                pcm[output++] = sum.roundToInt().coerceIn(-32768,32767).toShort()
            }
        }
        return pcm
    }

    companion object {
        private const val TAPS = 21
        private val phases = Array(5) { k ->
            val frac = (4*k % 5) / 5.0
            val f = DoubleArray(TAPS) { i ->
                val t = i - TAPS/2 + frac
                val x = 0.93*PI*t
                val window = 0.42 + 0.5*cos(PI*t/11) + 0.08*cos(2*PI*t/11)
                window * if (x==0.0) 1.0 else sin(x)/x
            }
            val gain = f.sum()
            DoubleArray(TAPS) { f[it]/gain }
        }
        fun captureMisses(body: ByteArray): Int {
            val flags = body[1].toInt() and 255
            return if (flags and 128 != 0) (flags ushr 4) and 7 else 0
        }
    }
}
