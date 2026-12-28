// SPDX-License-Identifier: MIT
package io.github.f0c.k10bleplus

import io.github.f0c.k10bleplus.ble.BleAudioDelivery
import io.github.f0c.k10bleplus.protocol.K10Protocol
import io.github.f0c.k10bleplus.protocol.Stock53
import org.junit.Assert.*
import org.junit.Test

class BleAudioDeliveryTest {
    @Test fun truncatedAudioCannotHideShorterControlReply() {
        val long = K10Protocol.packFrame(K10Protocol.IND_ADPCM, ByteArray(229))
        for (next in listOf(
            K10Protocol.packFrame(Stock53.CMD_STATUS+1,ByteArray(96)),
            K10Protocol.packFrame(Stock53.CMD_FREQUENCIES+1,ByteArray(8)),
            K10Protocol.packFrame(Stock53.CMD_PANEL+1,ByteArray(20).apply { this[1]=8;this[3]=2 }),
            K10Protocol.packFrame(Stock53.CMD_PANEL+1,ByteArray(132).apply { this[3]=1 }),
            K10Protocol.packFrame(Stock53.CMD_PANEL+1,ByteArray(36).apply { this[3]=3 }),
            K10Protocol.packFrame(K10Protocol.REP_AUDIO,ByteArray(12)),
            K10Protocol.packFrame(K10Protocol.IND_ADPCM,ByteArray(165))
        )) {
            for (end in 1 until long.size) {
                val parser = K10Protocol.StreamParser(bleAudio = true)
                assertTrue(parser.append(long.copyOf(end)).isEmpty())
                val frames = parser.append(next.copyOf(9)) + parser.append(next.copyOfRange(9,next.size))
                assertArrayEquals(next.copyOfRange(4,next.size-4),frames.single().rawPayload)
            }
        }
        val invalid = long.copyOf()
        invalid[237] = -1
        invalid[238] = -1
        assertTrue(K10Protocol.StreamParser(bleAudio = true).append(invalid).isEmpty())
        assertEquals(1,K10Protocol.StreamParser().append(invalid).size) // stock USB placeholder
    }

    @Test fun retireOnlyPartialControlReplies() {
        val off = K10Protocol.packFrame(K10Protocol.REP_AUDIO,ByteArray(12))
        for ((id,n) in listOf(Stock53.CMD_STATUS+1 to 96, Stock53.CMD_PANEL+1 to 132)) {
            val full = K10Protocol.packFrame(id,ByteArray(n))
            for (end in 1 until full.size) {
                val parser = K10Protocol.StreamParser(bleAudio=true)
                assertTrue(parser.append(full.copyOf(end)).isEmpty())
                parser.expireReply(id)
                assertEquals(K10Protocol.REP_AUDIO,parser.append(off).single().cmd)
            }
        }
        val parser = K10Protocol.StreamParser(bleAudio=true)
        val audio = K10Protocol.packFrame(K10Protocol.IND_ADPCM,ByteArray(229))
        parser.append(audio.copyOf(18))
        parser.expireReply(Stock53.CMD_PANEL+1)
        assertEquals(K10Protocol.IND_ADPCM,parser.append(audio.copyOfRange(18,audio.size)).single().cmd)
    }

    @Test fun quietCarrierAndCounterWrap() {
        val rx = BleAudioDelivery()
        assertFalse(rx.missing(Stock53.BleAudio(false,241,65532)))
        assertFalse(rx.missing(Stock53.BleAudio(true,241,65533)))
        assertTrue(rx.missing(Stock53.BleAudio(true,241,2)))
        rx.useShortFrames()
        rx.start()
        assertFalse(rx.missing(Stock53.BleAudio(true,241,42)))
        rx.resetLink()
        assertFalse(rx.missing(Stock53.BleAudio(true,177,42)))
        assertTrue(rx.missing(Stock53.BleAudio(true,241,53)))
    }

    @Test fun onlyCompleteDecodableFramesConfirmDelivery() {
        val rx = BleAudioDelivery()
        assertFalse(rx.accept(ByteArray(164)))
        assertFalse(rx.accept(ByteArray(229).apply { this[4] = 89 }))
        assertFalse(rx.received)
        assertTrue(rx.accept(ByteArray(229)))
        assertTrue(rx.opened)
        assertTrue(rx.received)
        assertFalse(rx.missing(Stock53.BleAudio(true,241,360)))
        rx.carrier(false)
        assertFalse(rx.opened)
        assertFalse(rx.missing(Stock53.BleAudio(false,241,400)))
        rx.start()
        assertFalse(rx.received)
        assertTrue(rx.accept(ByteArray(165)))
    }

    @Test fun controlsRequireExplicitOptIn() {
        fun args(op: Int, compact: Boolean, pause: Boolean) =
            K10Protocol.makeAudioCommand(op,compact,pause).copyOfRange(8,10)
        assertArrayEquals(byteArrayOf(1,0),args(1,false,false))
        assertArrayEquals(byteArrayOf(1,64),args(1,true,false))
        assertArrayEquals(byteArrayOf(1,-64),args(1,true,true))
        assertArrayEquals(byteArrayOf(1,-128),args(1,false,true))
        assertArrayEquals(byteArrayOf(0,0),args(0,true,true))
        assertArrayEquals(byteArrayOf(2,0),args(2,true,true))
    }
}
