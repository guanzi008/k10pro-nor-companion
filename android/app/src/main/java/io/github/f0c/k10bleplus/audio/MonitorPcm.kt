// SPDX-License-Identifier: MIT
package io.github.f0c.k10bleplus.audio

/** A short positive return from AudioTrack is not a whole frame. */
internal fun writePcm(samples: ShortArray, write: (ShortArray, Int, Int) -> Int): Boolean {
    var at = 0
    while (at < samples.size) {
        val n = write(samples, at, samples.size - at)
        if (n !in 1..samples.size - at) return false
        at += n
    }
    return true
}

/** Only the monitor is smoothed. Keep the recording and SSTV input unmodified. */
internal class MonitorPcm {
    private var last = 0
    private var first = true

    fun frame(samples: ShortArray, gap: Boolean, missing: Int): ShortArray {
        val lead = if (!first && missing in 1..2) missing * samples.size else 0
        if (!gap && lead == 0 && !first) {
            last = samples.last().toInt()
            return samples
        }
        val result = ShortArray(lead + samples.size)
        val fade = minOf(40, samples.size)
        if (lead != 0) {
            for (i in 0 until fade) result[i] = (last * (fade - i) / fade).toShort()
        }
        samples.copyInto(result, lead)
        for (i in 0 until fade) {
            val from = if (first || lead > 0) 0 else last
            result[lead + i] = ((from * (fade - 1 - i) + samples[i] * (i + 1)) / fade).toShort()
        }
        last = samples.last().toInt()
        first = false
        return result
    }
}
