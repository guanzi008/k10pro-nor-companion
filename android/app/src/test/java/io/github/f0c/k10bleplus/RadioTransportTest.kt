// SPDX-License-Identifier: MIT
package io.github.f0c.k10bleplus

import io.github.f0c.k10bleplus.ble.CdcPort
import io.github.f0c.k10bleplus.ble.GattWriteFailure
import io.github.f0c.k10bleplus.ble.UsbRadio
import io.github.f0c.k10bleplus.ble.writeGattPart
import io.github.f0c.k10bleplus.protocol.K10Protocol
import io.github.f0c.k10bleplus.protocol.Stock53
import io.github.f0c.k10bleplus.protocol.UsbCps
import io.github.f0c.k10bleplus.protocol.matchesReply
import io.github.f0c.k10bleplus.protocol.readU16LE
import io.github.f0c.k10bleplus.protocol.readU32LE
import io.github.f0c.k10bleplus.protocol.readCString
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.io.IOException
import java.util.concurrent.TimeUnit

class RadioTransportTest {
    @Test fun busySubmissionRetriesOnlyTheRejectedWrite() = runBlocking {
        var count = 0
        val ack = CompletableDeferred<Int>()
        writeGattPart(ack) {
            if (++count < 3) 201 else { ack.complete(0); 0 }
        }
        assertEquals(3, count)
        count = 0
        val failure = runCatching { writeGattPart(CompletableDeferred()) { count++; 201 } }
        assertTrue(failure.exceptionOrNull() is GattWriteFailure)
        assertEquals(4, count)
    }

    @Test fun lostOrFailedCallbackNeverReplaysAcceptedData() = runBlocking {
        val old = CompletableDeferred<Int>()
        var writes = 0
        val result = runCatching { writeGattPart(old, 20) { writes++; 0 } }
        assertTrue(result.exceptionOrNull() is GattWriteFailure)
        assertEquals(1, writes)
        old.complete(0)
        val failed = runCatching { writeGattPart(CompletableDeferred(133)) { writes++; 0 } }
        assertTrue(failed.exceptionOrNull() is GattWriteFailure)
        assertEquals(2, writes)
    }

    @Test fun wrongReadbackAddressNeverConfirmsAnotherCommand() {
        val write = K10Protocol.makeWriteFlash(0x11000, byteArrayOf(5))
        val wrong = K10Protocol.DecodedFrame(0x02c6, 4, byteArrayOf(1,16,1,0), byteArrayOf())
        assertFalse(matchesReply(write, 0x02c6, wrong))
        assertTrue(matchesReply(write, 0x02c6, wrong.copy(body = byteArrayOf(0,16,1,0))))
        assertEquals(listOf(64,64,24), UsbCps.chunks(write).map { it.size })
        assertEquals(listOf(63,1), UsbCps.chunks(K10Protocol.packFrame(0x07d8, ByteArray(52))).map { it.size })
    }

    @Test fun usbShortWriteIsTerminalAndCloseIsIdempotent() = runBlocking {
        var writes = 0
        var closes = 0
        val radio = UsbRadio(1, object : CdcPort {
            override fun write(data: ByteArray): Int { writes++; return data.size - 1 }
            override fun read(data: ByteArray, timeout: Int): Int = error("unexpected read")
            override fun close() { closes++ }
        })
        val failed = runCatching {
            radio.exchange(K10Protocol.makeWriteFlash(0, ByteArray(64)), 0x02c6, 100) { _,_ -> }
        }
        assertTrue(failed.exceptionOrNull() is IOException)
        radio.close()
        radio.close()
        assertEquals(1, writes)
        assertEquals(1, closes)
    }

    @Test(timeout = 120000) fun androidUsbThroughStockCdcAndBothArmImages() {
        val python = System.getenv("K10_ARM_PY")
        val archive = System.getenv("K10_ARM_ARCHIVE")
        assumeTrue(python != null && archive != null)
        val fixture = File("../../tests/arm-ble.py").canonicalFile
        for (variant in listOf("main", "mainDirect")) {
            val proc = ProcessBuilder(python, fixture.path, archive, variant, "--serial", "--panel")
                .redirectError(ProcessBuilder.Redirect.INHERIT).start()
            val input = proc.inputStream.bufferedReader()
            val output = proc.outputStream.bufferedWriter()
            fun exchange(line: String): ByteArray {
                output.write(line)
                output.newLine()
                output.flush()
                val response = checkNotNull(input.readLine()) { "ARM fixture exited" }
                return if (response == "-") byteArrayOf() else
                    response.chunked(2).map { it.toInt(16).toByte() }.toByteArray()
            }
            val port = object : CdcPort {
                var pending = byteArrayOf()
                override fun write(data: ByteArray): Int {
                    assertTrue(data.size in 1..64)
                    pending += exchange(data.joinToString("") { "%02x".format(it) })
                    return data.size
                }
                override fun read(data: ByteArray, timeout: Int): Int {
                    val n = minOf(pending.size, 17)
                    pending.copyInto(data, 0, 0, n)
                    pending = pending.copyOfRange(n, pending.size)
                    return n
                }
                override fun close() = output.close()
            }
            val radio = UsbRadio(0, port)
            try {
                runBlocking {
                    suspend fun request(frame: ByteArray) =
                        radio.exchange(frame, frame.readU16LE(4)+1, 2000L) { _,_ -> }.body
                    val session = 0x12345678L
                    val hello = request(K10Protocol.makeHandshake(session, 1798248300L))
                    assertEquals("8.01.53", hello.readCString(0, 16))
                    val info = request(K10Protocol.packFrame(0x4b80, byteArrayOf(-1,0,1,0)))
                    assertEquals(16, info.size)
                    assertEquals(15, info[5].toInt())
                    val token = byteArrayOf(0x78,0x56,0x34,0x12)
                    suspend fun pair() = checkNotNull(Stock53.frequencies(request(K10Protocol.packFrame(0x07da,token))))
                    assertEquals(43500000L, pair().sides[0].rxFreq10Hz)
                    assertEquals(14537500L, pair().sides[1].rxFreq10Hz)
                    val cal = request(K10Protocol.makeReadFlash(0x20118, 12, session))
                    assertEquals(2100,cal.readU16LE(14))
                    assertEquals(2100,request(K10Protocol.makeReadBattery()).readU16LE(0))
                    assertEquals(4,request(K10Protocol.makeReadRSSI()).size)
                    for (side in listOf(1,0)) {
                        assertEquals(0, request(Stock53.sideRequest(session, side, side + 3))[2].toInt())
                        exchange("wait-side")
                        assertEquals(side == 1, pair().mainB)
                    }
                    suspend fun channel() = request(K10Protocol.makeReadFlash(0,64,session)).copyOfRange(8,72)
                    val expected = channel()
                    assertEquals("本地中继",Stock53.decodeName(expected,24,10))
                    Stock53.nameBytes("USB测试",10).copyInto(expected,24)
                    assertEquals(0L, request(K10Protocol.makeWriteFlash(0,expected,0,session)).readU32LE(0))
                    assertArrayEquals(expected,channel())
                    println("$variant Android USB framing, handshake, A/B, meters, channel write and readback OK")
                }
            } finally {
                radio.close()
                if (!proc.waitFor(5,TimeUnit.SECONDS)) proc.destroyForcibly()
            }
        }
    }
}
