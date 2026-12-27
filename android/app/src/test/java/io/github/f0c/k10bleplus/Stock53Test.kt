// SPDX-License-Identifier: MIT
package io.github.f0c.k10bleplus

import io.github.f0c.k10bleplus.protocol.K10Protocol
import io.github.f0c.k10bleplus.protocol.Ax25Aprs
import io.github.f0c.k10bleplus.protocol.Stock53
import io.github.f0c.k10bleplus.protocol.StockReports
import org.junit.Assert.*
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder

class Stock53Test {
    @Test fun sixteenByteNamesDoNotBorrowToneOrLiveTelemetry() {
        for (name in listOf("八字中文频道测试","ABCDEFGHIJKLMNOP","A一二三四五六七B")) {
            val raw = ByteArray(64)
            raw[0] = 1
            raw[40] = 0x56
            raw[44] = 0x66
            val old = Stock53.ChannelRecord(raw,5)
            val full = old.patch(old.decode(0).copy(name=name),5)
            assertEquals(name,full.decode(0).name)
            assertEquals(name,Stock53.savedDisplayChannel(0,full.raw.apply {
                ByteBuffer.wrap(this).order(ByteOrder.LITTLE_ENDIAN).putInt(0,43500000)
            },5)!!.name)
            assertArrayEquals(raw.copyOfRange(40,64),full.raw.copyOfRange(40,64))
            val status = ByteArray(96)
            status[0] = 1
            for (side in 0..1) {
                val offset = 48 + side*32
                full.raw.copyInto(status,offset,24,34)
                status.fill(0x41,offset+10,offset+16)
                assertArrayEquals(full.raw.copyOfRange(24,34),Stock53.namePrefix(status,side))
                val preview = Stock53.liveStatus(status)!!.sides[side].name
                assertTrue(name.startsWith(preview))
                assertFalse(preview.contains('�'))
            }
            val short = full.patch(full.decode(0).copy(name="短"),5)
            assertTrue(short.raw.copyOfRange(26,40).all { it.toInt()==0 })
        }
        assertThrows(IllegalArgumentException::class.java) { Stock53.nameBytes("八字中文频道测试X",16) }
    }

    @Test fun stockAprsHistoryKeepsTimestampAndDeduplicatesByRadioRecord() {
        val raw = ByteArray(512) { 0xFF.toByte() }
        val record = ByteBuffer.wrap(raw).order(ByteOrder.LITTLE_ENDIAN)
        record.putInt(0, 0)
        record.putInt(4, 1798228800)
        val frame = Ax25Aprs.encodeAX25("AA1ABC", "APTEST", "", ":AA2BCD   :") + "中文到达".toByteArray(charset("GB2312"))
        frame.copyInto(raw, 24)
        raw[24 + frame.size] = 0
        val packet = Stock53.aprsHistory(raw, "test-radio").single()
        assertEquals(1798228800000L, packet.timestampMs)
        assertEquals("中文到达", packet.messageText)
        assertEquals(packet.id, Stock53.aprsHistory(raw, "test-radio").single().id)
        assertNotEquals(packet.id, Stock53.aprsHistory(raw, "other-radio").single().id)
    }

    @Test fun writeBoundariesAndStockPayload() {
        for ((address, count) in listOf(0L to 64, 63872L to 64, 0x11000L to 1, 0x13010L to 1, 0x13108L to 16))
            assertTrue(Stock53.canWrite(address, count))
        for ((address, count) in listOf(-64L to 64, 63936L to 64, 0x11000L to 2, 0x20000L to 1, 0x17000L to 4, 0x0c0000L to 64))
            assertFalse(Stock53.canWrite(address, count))
        val data = ByteArray(64) { 19 }
        val parser = K10Protocol.StreamParser()
        val command = K10Protocol.makeWriteFlash(0, data)
        val parsed = parser.append(command, allowPlaceholder = false).single()
        assertEquals(140, parsed.body.size)
        assertArrayEquals(data, parsed.body.copyOfRange(12, 76))
        assertTrue(parsed.body.copyOfRange(76, 140).all { it.toInt() == 0 })
        command[28] = (command[28].toInt() xor 2).toByte()
        assertTrue(parser.append(command, allowPlaceholder = false).isEmpty())
    }

    @Test fun settingsWritesPreserveOtherBytes() {
        val settings = ByteArray(Stock53.SETTINGS_BYTES)
        settings[27] = 1
        settings[0x2d] = 12
        val fresh = Stock53.readGeneral(settings)
        assertTrue(fresh.tailEliminate)
        assertArrayEquals(settings, Stock53.patchGeneral(settings, fresh))
        val modified = Stock53.patchGeneral(settings, fresh.copy(keyBeep = true, bootMsgLine1 = "泉盛", gpsEnable = true))
        assertEquals(1, modified[16].toInt())
        assertEquals(1, modified[39].toInt())
        assertEquals("泉盛", Stock53.readGeneral(modified).bootMsgLine1)
        assertTrue(settings.indices.filter { it != 16 && it != 39 && it !in 0xf8..0x107 }
            .all { modified[it] == settings[it] })
    }

    @Test fun savedDisplayUsesTheTwoSidesAndHandlesReverseAndEmptyChannels() {
        assertEquals(15L * 64, Stock53.displayAddress(15, 1))
        assertEquals(0x10000L, Stock53.displayAddress(999, 0))
        assertEquals(0x10340L, Stock53.displayAddress(1005, 1))
        assertNull(Stock53.displayAddress(1006, 0))
        assertNull(Stock53.displayAddress(65535, 1))
        val record = ByteBuffer.allocate(64).order(ByteOrder.LITTLE_ENDIAN)
        record.putInt(0, 43500000)
        record.putInt(4, 500000)
        record.put(12, 2)
        record.put(18, 1)
        assertEquals(43000000L, Stock53.savedDisplayChannel(0, record.array(), 5)!!.rxFreq10Hz)
        assertNull(Stock53.savedDisplayChannel(0, record.array(), 255))
        assertNull(Stock53.savedDisplayChannel(0, ByteArray(64), 5))
    }

    @Test fun compactFrequenciesNeedOneActiveSideAndValidUnits() {
        val data = ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN)
        data.putInt(0, 43500000)
        data.putInt(4, 14537500 or 0xC0000000.toInt())
        val result = Stock53.frequencies(data.array())!!
        assertTrue(result.mainB)
        assertEquals(listOf(43500000L, 14537500L), result.sides.map { it.rxFreq10Hz })
        assertEquals(999, result.sides[1].index)
        assertEquals(-1, result.sides[0].index)
        assertNull(Stock53.frequencies(data.array().copyOf(7)))
        data.putInt(0, 43500000 or Int.MIN_VALUE)
        assertNull(Stock53.frequencies(data.array()))
        data.putInt(0, 0x12345678)
        assertNull(Stock53.frequencies(data.array()))
    }

    @Test fun liveStatusParsesBothVfosAndStockCoordinates() {
        val data = ByteBuffer.allocate(96).order(ByteOrder.LITTLE_ENDIAN)
        data.put(0, 1); data.put(1, 1); data.put(2, 7); data.put(3, 15)
        data.putShort(4, 2500); data.putShort(6, 154); data.put(10, 1)
        data.put(16, 'N'.code.toByte()); data.put(17, 'W'.code.toByte())
        data.putInt(20, 31120000); data.putInt(24, 121300000); data.putInt(28, 128)
        data.putInt(32, 14500000); data.putInt(36, 14560000); data.put(47, 2)
        data.putInt(64, 43850000); data.putInt(68, 43850000); data.put(79, 1)
        val status = Stock53.liveStatus(data.array())!!
        assertEquals(1, status.activeSide)
        assertEquals(14560000L, status.sides[0].rxFreq10Hz)
        assertEquals(Stock53.CHANNEL_COUNT, status.sides[1].index)
        assertEquals(31.2, status.gps!!.latitude, 0.001)
        assertEquals(-121.5, status.gps.longitude, 0.001)
        assertEquals(128, status.gps.altitude)
    }

    @Test fun fragmentedReportsRejectBadFramesAndKeepAltitude() {
        val reports = StockReports()
        val output = mutableListOf<ByteArray>()
        val ax25 = ByteArray(18) { it.toByte() }
        ax25[4] = 0xC0.toByte()
        val out = arrayListOf(0xc0, 0)
        ax25.forEach { if (it.toInt() and 255 == 0xc0) out.addAll(listOf(0xdb, 0xdc)) else out.add(it.toInt() and 255) }
        out.add(0xc0)
        reports.receiveKiss(byteArrayOf(0xc0.toByte(), 0, 0xdb.toByte(), 0x45, 0xc0.toByte()), output::add)
        out.forEach { reports.receiveKiss(byteArrayOf(it.toByte()), output::add) }
        assertArrayEquals(ax25, output.single())
        val positions = mutableListOf<Stock53.Gps>()
        fun receive(body: String) {
            val checksum = body.fold(0) { value, c -> value xor c.code }
            val sentence = "$" + body + "*" + checksum.toString(16).padStart(2, '0') + "\r\n"
            sentence.toByteArray().forEach { reports.receiveNmea(byteArrayOf(it), positions::add) }
        }
        receive("GNGGA,082030,3112.0000,N,12130.0000,E,1,09,1.0,30,M,0.0,M,,")
        receive("GNRMC,082030,A,3112.0000,N,12130.0000,E,0.1,0.0,251226,,")
        assertEquals(2, positions.size)
        assertEquals(30, positions.last().altitude)
        assertEquals(121.5, positions.last().longitude, 0.001)
    }
}
