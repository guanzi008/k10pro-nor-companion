// SPDX-License-Identifier: MIT
package io.github.f0c.k10bleplus.ble

import io.github.f0c.k10bleplus.protocol.Stock53

/** An ATT MTU is an upper bound. Only actual, decodable frames prove
 * delivery through the radio's UART bridge and the phone's BLE stack. */
internal class BleAudioDelivery {
    @Volatile var shortOnly = false
        private set
    @Volatile var opened = false
        private set
    @Volatile var received = false
        private set
    @Volatile private var previous: Int? = null

    fun start() {
        opened = false
        received = false
        previous = null
    }

    fun resetLink() {
        shortOnly = false
        start()
    }

    fun carrier(open: Boolean) { opened = open }

    fun accept(body: ByteArray): Boolean {
        if ((body.size != 165 && body.size != 229) || body[4].toInt() !in 0..88) return false
        received = true
        opened = true
        previous = null
        return true
    }

    // Called only between bursts, when the last good frame is over 2 s old.
    // A quiet receiver, old counters or a single late frame are inconclusive.
    fun missing(state: Stock53.BleAudio): Boolean {
        if (!state.capturing) {
            previous = state.attempted
            return false
        }
        val last = previous
        previous = state.attempted
        if (shortOnly || state.frameBytes != 241) return false
        if (last == null && received) return false
        return ((state.attempted - (last ?: 0)) and 0xffff) >= 4
    }

    fun useShortFrames() { shortOnly = true }
}
