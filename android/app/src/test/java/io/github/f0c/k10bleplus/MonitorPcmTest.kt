// SPDX-License-Identifier: MIT
package io.github.f0c.k10bleplus

import io.github.f0c.k10bleplus.audio.K10AudioEngine
import io.github.f0c.k10bleplus.audio.MonitorPcm
import io.github.f0c.k10bleplus.audio.writePcm
import io.github.f0c.k10bleplus.protocol.K10Protocol
import io.github.f0c.k10bleplus.protocol.Stock53
import org.junit.Assert.*
import org.junit.Test

class MonitorPcmTest {
    @Test fun writeEverySampleEvenWithShortAudioTrackWrites() {
        val samples = ShortArray(320) { it.toShort() }
        val out = mutableListOf<Short>()
        assertTrue(writePcm(samples) { data, at, remaining ->
            val n = minOf(37, remaining)
            repeat(n) { out += data[at+it] }
            n
        })
        assertArrayEquals(samples, out.toShortArray())
        assertFalse(writePcm(samples) { _, _, _ -> 0 })
        assertFalse(writePcm(samples) { _, _, _ -> -6 })
    }

    @Test fun monitorFadesOnlyAtEdgesAndBoundsMissingAudio() {
        val smoother = MonitorPcm()
        val a = ShortArray(320) { 12000 }
        val b = ShortArray(320) { -12000 }
        val first = smoother.frame(a, true, 0)
        assertTrue(first.first() in 1..500)
        assertEquals(12000, first[39].toInt())
        assertEquals(12000, a[0].toInt())
        assertSame(a, smoother.frame(a, false, 0))
        val afterGap = smoother.frame(b, true, 1)
        assertEquals(640, afterGap.size)
        assertEquals(12000, afterGap.first().toInt())
        assertEquals(0, afterGap[120].toInt())
        assertEquals(-12000, afterGap.last().toInt())
        assertEquals(320, smoother.frame(a, true, 5000).size)
        assertNull(K10AudioEngine.decodeAdpcm(ByteArray(165).apply { this[4] = 89 }))
    }

    @Test fun batteryIsAnOemLevelAndCalibratedVoltage() {
        val body = ByteArray(96)
        assertNull(Stock53.gauge(body))
        body[90] = 0xb7.toByte()
        body[92] = 0xf8.toByte()
        body[93] = 2
        for (level in 0..6) {
            body[91] = level.toByte()
            val gauge = Stock53.gauge(body)!!
            assertEquals(minOf(level,5),gauge.bars)
            assertEquals(760, gauge.centivolts)
        }
        body[91] = 7
        assertNull(Stock53.gauge(body))
    }

    @Test fun targetSideEncodingIsExplicit() {
        for (side in 0..1) {
            val req = Stock53.sideRequest(0x12345678, side, 253)
            val packet = K10Protocol.StreamParser().append(req, false).single()
            assertEquals(Stock53.CMD_PANEL, packet.cmd)
            assertArrayEquals(byteArrayOf(0x78,0x56,0x34,0x12,-3,8,10,(0x40+side).toByte()),packet.body)
        }
    }
}
