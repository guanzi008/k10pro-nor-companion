// SPDX-License-Identifier: MIT
package io.github.f0c.k10bleplus

import io.github.f0c.k10bleplus.ble.InstallerPort
import io.github.f0c.k10bleplus.protocol.RadioAprs
import io.github.f0c.k10bleplus.ble.CdcPort
import io.github.f0c.k10bleplus.ble.GattWriteFailure
import io.github.f0c.k10bleplus.ble.UsbRadio
import io.github.f0c.k10bleplus.ble.writeGattPart
import io.github.f0c.k10bleplus.protocol.K10Protocol
import io.github.f0c.k10bleplus.protocol.Mirror
import io.github.f0c.k10bleplus.protocol.Stock53
import io.github.f0c.k10bleplus.protocol.UsbCps
import io.github.f0c.k10bleplus.protocol.matchesReply
import io.github.f0c.k10bleplus.protocol.readU16LE
import io.github.f0c.k10bleplus.protocol.readU32LE
import io.github.f0c.k10bleplus.protocol.readCString
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.channels.Channel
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
            override fun read(data: ByteArray, timeout: Int): Int = 0
            override fun close() { closes++ }
        })
        radio.start(this, {}, {}, { throw it })
        val failed = runCatching {
            radio.exchange(K10Protocol.makeWriteFlash(0, ByteArray(64)), 0x02c6, 100) { _,_ -> }
        }
        assertTrue(failed.exceptionOrNull() is IOException)
        radio.close()
        radio.close()
        assertEquals(1, writes)
        assertEquals(1, closes)
    }

    @Test(timeout = 240000) fun androidUsbThroughStockCdcAndBothArmImages() {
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
                var rejected = 2
                var acceptedButFailed = false
                var attempts = 0
                var recovered = 0
                override fun recover(output: Boolean) { if(output) recovered++ }
                @Synchronized fun inject(item: String) { pending += exchange(item) }
                @Synchronized override fun write(data: ByteArray): Int {
                    assertTrue(data.size in 1..64)
                    attempts++
                    if (rejected > 0) { rejected--; return -1 }
                    pending += exchange(data.joinToString("") { "%02x".format(it) })
                    if (acceptedButFailed) {
                        acceptedButFailed = false
                        pending = byteArrayOf()
                        return -1
                    }
                    return data.size
                }
                @Synchronized override fun read(data: ByteArray, timeout: Int): Int {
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
                    try {
                        val events = Channel<K10Protocol.DecodedFrame>(Channel.UNLIMITED)
                        radio.start(this, {}, { events.trySend(it) }, { throw it })
                        suspend fun event(cmd: Int): ByteArray {
                            val frame = withTimeout(2500L) { events.receive() }
                            assertEquals(cmd, frame.cmd)
                            return frame.body
                        }
                        suspend fun request(frame: ByteArray) =
                            radio.exchange(frame, frame.readU16LE(4)+1, 2000L) { _,_ -> }.body
                        val session = 0x12345678L
                        val hello = request(K10Protocol.makeHandshake(session, 1798248300L))
                        assertEquals("8.01.53", hello.readCString(0, 16))
                        assertEquals(3,port.attempts)
                        assertEquals(2,port.recovered)
                        val info = request(K10Protocol.packFrame(0x4b80, byteArrayOf(-1,0,1,0)))
                        assertEquals(16, info.size)
                        assertEquals(21, info[5].toInt())
                        val slots=InstallerPort(1,null,false){request(it)}
                        for(index in 0 until 16){
                            val tag=byteArrayOf(0,index.toByte(),(index+2).toByte(),0)
                            UsbCps.chunks(K10Protocol.packFrame(0x4b80,tag)).forEach {slots.write(it)}
                            val reply=UsbCps.Parser().append(slots.read()).single()
                            assertEquals(0x4b81,reply.cmd)
                            assertArrayEquals(tag,reply.body.copyOfRange(0,4))
                            assertEquals(0,reply.body[4].toInt())
                        }
                        slots.stopped=true
                        val cfg=RadioAprs.read(request(K10Protocol.makeReadFlash(0x1e000,104,session)).copyOfRange(8,112))
                        val tx=K10Protocol.makeSendAprs(cfg.message("N1ABC","测试","15"))
                        port.inject("settle")
                        assertEquals(0,request(tx)[0].toInt())
                        port.inject("tx-check "+tx.copyOfRange(12,12+tx.readU16LE(8)).joinToString(""){"%02x".format(it)})
                        println("$variant: 16 shared slots and stock APRS transmit input OK")
                        suspend fun mirror(seq: Int, page: Int, key: Int = Mirror.READ, flags: Int = 0): ByteArray {
                            val reply = request(Mirror.request(session, seq, page, key, flags))
                            return Mirror.reply(reply, seq, page, key, flags)
                        }
                        var table = mirror(1,8,flags=Mirror.PROBE)
                        assertEquals(2,table[3].toInt())
                        val lcd = ByteArray(1024)
                        for (page in 0..7) {
                            val bytes = mirror(2+page,page).copyOfRange(4,132)
                            if(!Mirror.merge(lcd,page,bytes,table.readU16LE(4+page*2))){
                                // The stock screen changes after a CPS read. Just as in
                                // the viewer, reread the digest before accepting pixels.
                                table=mirror(61+page*2,8)
                                val fresh=mirror(62+page*2,page).copyOfRange(4,132)
                                assertTrue("LCD page $page",Mirror.merge(lcd,page,fresh,table.readU16LE(4+page*2)))
                            }
                        }
                        assertTrue(lcd.take(128).any { it.toInt()!=0 })
                        // A failed OUT may already have reached the transceiver.
                        // Do not repeat DOWN or KEEP. Retry only the release.
                        val first = port.attempts
                        port.acceptedButFailed = true
                        assertTrue(runCatching { mirror(10,8,Mirror.PTT,Mirror.DOWN) }.isFailure)
                        assertEquals(first+1,port.attempts)
                        port.inject("ticks 12")
                        port.inject("ptt-started")
                        port.rejected=1
                        assertEquals(0,mirror(11,8,Mirror.PTT,Mirror.UP)[2].toInt())
                        assertEquals(first+3,port.attempts)
                        port.inject("ptt-released")
                        port.inject("ticks 40")
                        assertEquals(0,mirror(12,8,Mirror.PTT,Mirror.DOWN)[2].toInt())
                        port.inject("ticks 10")
                        assertEquals(3,mirror(13,8,Mirror.PTT,Mirror.KEEP)[2].toInt())
                        for(part in 0..3) assertEquals(36,mirror(14+part,1,flags=0x80+part).size)
                        port.rejected=1
                        val beforeKeep=port.attempts
                        assertTrue(runCatching { mirror(18,8,Mirror.PTT,Mirror.KEEP) }.isFailure)
                        assertEquals(beforeKeep+1,port.attempts)
                        mirror(19,8,Mirror.PTT,Mirror.UP)
                        port.inject("ptt-released")
                        port.inject("ticks 60")
                        assertEquals(20,mirror(20,8).size)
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
                        assertEquals("本地中继",Stock53.decodeName(expected,24,16))
                        Stock53.nameBytes("八字中文频道测试",16).copyInto(expected,24)
                        assertEquals(0L, request(K10Protocol.makeWriteFlash(0,expected,0,session)).readU32LE(0))
                        assertArrayEquals(expected,channel())
                        exchange("settle")
                        fun cmd(op: Int, vararg data: Byte) = K10Protocol.packFrame(op, data)
                        val status = request(cmd(0x07b0))
                        assertEquals(0x38, status[95].toInt())
                        assertEquals(32, status[3].toInt() and 32)
                        assertEquals(129, request(Stock53.statusRequest(1,true))[19].toInt() and 255)
                        assertNotNull(Stock53.liveStatus(status)?.gauge)
                        assertNotNull(Stock53.liveStatus(status)?.gps)
                        port.inject("aprs-rx")
                        val ax25 = event(0x02e1)
                        assertEquals(ax25.size - 4, ax25.readU16LE(0))
                        assertTrue(ax25.decodeToString().endsWith(">TEST"))
                        val sw = java.nio.ByteBuffer.allocate(12).order(java.nio.ByteOrder.LITTLE_ENDIAN)
                            .put(1).put(1).putInt(7100000).putShort(0).put(2).put(4).put(24).put(0).array()
                        assertEquals(0,request(K10Protocol.packFrame(0x07d6,sw))[0].toInt())
                        assertEquals(7100000L,request(cmd(0x07d6)).readU32LE(4))
                        assertEquals(0,request(cmd(0x07d6,2))[1].toInt())
                        assertEquals(Mirror.PHONE, request(K10Protocol.makeAudioCommand(2))[11].toInt())
                        val phone = request(cmd(K10Protocol.CMD_AUDIO,1,Mirror.PHONE.toByte()))
                        assertEquals(Mirror.PHONE, phone[9].toInt())
                        port.inject("audio-open")
                        assertEquals(1,event(0x07e2)[0].toInt())
                        port.inject("phone-muted")
                        port.inject("audio-next")
                        assertEquals(165,event(0x07e6).size)
                        assertEquals(20,mirror(40,8).size)
                        port.inject("audio-close")
                        assertEquals(0,event(0x07e2)[0].toInt())
                        assertEquals(0,request(K10Protocol.makeAudioCommand(0))[1].toInt())
                        assertEquals(1,request(K10Protocol.makeAudioCommand(1))[1].toInt())
                        port.inject("audio-open")
                        assertEquals(1,event(0x07e2)[0].toInt())
                        for (index in 0 until 300) {
                            port.inject("audio-next")
                            if (index % 40 == 20) radio.renew(cmd(0x07b4,1)) { _,_ -> }
                            if (index == 149) {
                                val tuned = request(K10Protocol.makeLiveTune(435012500L, vfo = 0))
                                assertEquals(0,tuned[0].toInt())
                            }
                            val data = event(0x07e6)
                            assertEquals(165,data.size)
                            assertEquals(index and 255,data[0].toInt() and 255)
                            if (index == 149) {
                                port.inject("ticks 5")
                                assertEquals(0,event(0x07e2)[0].toInt())
                                assertEquals(43501250L,pair().sides[0].rxFreq10Hz)
                                port.inject("audio-open")
                                assertEquals(1,event(0x07e2)[0].toInt())
                            }
                        }
                        port.inject("audio-close")
                        assertEquals(0,event(0x07e2)[0].toInt())
                        val audio = request(K10Protocol.makeAudioCommand(0))
                        assertEquals(0,audio.readU16LE(5))
                        assertEquals(300,audio.readU16LE(7))
                        println("$variant USB CDC: meters, A/B, channel write/read, GPS, APRS, SW, tune and 300 audio frames OK")
                    } finally { radio.close() }
                }
            } finally {
                radio.close()
                if (!proc.waitFor(5,TimeUnit.SECONDS)) proc.destroyForcibly()
            }
        }
    }
}
