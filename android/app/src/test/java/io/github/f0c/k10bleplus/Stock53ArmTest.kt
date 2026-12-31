// SPDX-License-Identifier: MIT
package io.github.f0c.k10bleplus

import io.github.f0c.k10bleplus.audio.K10AudioEngine
import io.github.f0c.k10bleplus.audio.K10AudioStatus
import io.github.f0c.k10bleplus.protocol.K10AudioReply
import io.github.f0c.k10bleplus.protocol.K10Protocol
import io.github.f0c.k10bleplus.protocol.Stock53
import io.github.f0c.k10bleplus.store.LiveTuner
import io.github.f0c.k10bleplus.protocol.readCString
import io.github.f0c.k10bleplus.protocol.readU16LE
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.TimeUnit

class Stock53ArmTest {
    @Test(timeout = 180000)
    fun nativeFramesMatchBothWorkbenchVariants() {
        val python = System.getenv("K10_ARM_PY")
        val archive = System.getenv("K10_ARM_ARCHIVE")
        assumeTrue("Requires the local ARM firmware fixture", !python.isNullOrBlank() && !archive.isNullOrBlank())
        val executable: String = python ?: return
        val archivePath = checkNotNull(archive)
        val appDirectory = File(".").canonicalFile
        val fixture = appDirectory.resolve("../../tests/arm-ble.py").canonicalFile
        assertTrue(fixture.exists())
        val install = System.getenv("K10_ARM_INSTALL") == "1"
        for (variant in listOf("main", "mainDirect")) {
            val args = listOf(executable, fixture.path, archivePath, variant, "--turnaround")
            val cpu = ProcessBuilder(if (install) args + "--install" else args)
                .redirectError(ProcessBuilder.Redirect.INHERIT).start()
            try {
                cpu.outputStream.bufferedWriter().use { toRadio ->
                    cpu.inputStream.bufferedReader().use { fromRadio ->
                        val parser = K10Protocol.StreamParser()
                        if (install) assertEquals("# ready", fromRadio.readLine())
                        fun exchange(line: String): List<K10Protocol.DecodedFrame> {
                            toRadio.write(line)
                            toRadio.newLine()
                            toRadio.flush()
                            val reply = checkNotNull(fromRadio.readLine()) { "$variant firmware fixture exited" }
                            if (reply == "-") return emptyList()
                            return reply.chunked(2).map { it.toInt(16).toByte() }.chunked(17)
                                .flatMap { parser.append(it.toByteArray(), allowPlaceholder = true) }
                        }
                        fun command(wire: ByteArray, expected: Int): ByteArray {
                            val reply = K10Protocol.bleChunks(wire, 20).flatMap { chunk ->
                                exchange(chunk.joinToString("") { "%02x".format(it.toInt() and 255) })
                            }.single()
                            assertEquals(variant, expected, reply.cmd)
                            return reply.body
                        }
                        fun status() = Stock53.liveStatus(
                            command(K10Protocol.packFrame(Stock53.CMD_STATUS), Stock53.CMD_STATUS + 1)
                        )!!
                        fun readChannel() = command(K10Protocol.makeReadFlash(0, 64), K10Protocol.REP_READ_FLASH)
                            .copyOfRange(8, 72)

                        val identity = command(K10Protocol.makeHandshake(), K10Protocol.REP_HANDSHAKE)
                        assertEquals(52, identity.size)
                        assertEquals("8.01.53", identity.readCString(0, 16))
                        val initial = status()
                        fun compact(): Stock53.FrequencyPair {
                            val token = ByteArray(4) { (K10Protocol.DEFAULT_SESSION_ID ushr (8 * it)).toByte() }
                            val request = K10Protocol.packFrame(Stock53.CMD_FREQUENCIES, token)
                            return Stock53.frequencies(command(request, Stock53.CMD_FREQUENCIES + 1))!!
                        }
                        assertEquals(initial.sides.map { it.rxFreq10Hz }, compact().sides.map { it.rxFreq10Hz })
                        assertEquals("本地中继", initial.sides[0].name)
                        assertEquals(listOf(43500000L, 14537500L), initial.sides.map { it.rxFreq10Hz })
                        fun readSaved(address: Long, size: Int) =
                            command(K10Protocol.makeReadFlash(address, size), K10Protocol.REP_READ_FLASH)
                                .copyOfRange(8, 8 + size)
                        val indices = readSaved(Stock53.DISPLAY_BASE, 4)
                        for (side in 0..1) {
                            val index = indices.readU16LE(2 * side)
                            val attr = readSaved(Stock53.ATTRIBUTE_BASE + index, 1).single().toInt() and 255
                            val raw = readSaved(Stock53.displayAddress(index, side)!!, 64)
                            assertEquals(initial.sides[side].rxFreq10Hz, Stock53.savedDisplayChannel(index, raw, attr)!!.rxFreq10Hz)
                        }
                        assertEquals(31.205555, initial.gps!!.latitude, 0.00001)
                        assertEquals(19, initial.gps.altitude)
                        assertEquals(0, command(K10Protocol.makeLiveTune(145525000, vfo = 1),
                            K10Protocol.REP_LIVE_TUNE)[0].toInt())
                        assertEquals(0, command(K10Protocol.packFrame(Stock53.CMD_KEEP_TUNE),
                            Stock53.CMD_KEEP_TUNE + 1)[0].toInt())
                        assertEquals(14552500L, status().sides[1].rxFreq10Hz)
                        assertEquals(14552500L, compact().sides[1].rxFreq10Hz)
                        assertEquals(0, command(K10Protocol.makeReloadConfig(), K10Protocol.REP_RELOAD_CFG)[0].toInt())
                        assertEquals(initial.sides[1].rxFreq10Hz, status().sides[1].rxFreq10Hz)

                        // Drop the first Tune ACK in the Android client after delivery.
                        // The Kotlin coordinator must confirm against the actual ARM VFO.
                        kotlinx.coroutines.runBlocking {
                            val ticks = kotlinx.coroutines.channels.Channel<Unit>(8)
                            var commands = 0
                            var beats = 0
                            val tuner = LiveTuner(this, { t, allowed ->
                                assertTrue(allowed())
                                val reply = command(K10Protocol.makeLiveTune(t.hz, vfo=t.side), K10Protocol.REP_LIVE_TUNE)
                                assertEquals(0,reply[0].toInt())
                                if (++commands == 1) error("lost ACK")
                            }, {
                                val tag=Stock53.statusRequest(commands+1,true)
                                val refreshed=command(tag,Stock53.CMD_STATUS+1)
                                assertEquals(tag[8],refreshed[19])
                                Stock53.liveStatus(refreshed)!!
                            }, {
                                val keep = K10Protocol.packFrame(Stock53.CMD_KEEP_TUNE, byteArrayOf(1))
                                assertTrue(exchange(keep.joinToString("") { "%02x".format(it) }).isEmpty())
                                beats++
                                true
                            }, {}, { fail("unexpected release") }, {}, { if (it == 1000L) ticks.receive() })
                            for (hz in listOf(145_805_000L,145_804_730L,145_804_450L)) {
                                val done = kotlinx.coroutines.CompletableDeferred<Boolean>()
                                val target = LiveTuner.Target(hz, 1, satellite = true)
                                tuner.request(target) { done.complete(it) }
                                assertTrue(done.await())
                                assertTrue(target.matches(status()))
                                exchange("ticks 35")
                                ticks.send(Unit)
                                kotlinx.coroutines.yield()
                            }
                            assertEquals(3,commands)
                            assertEquals(3,beats)
                            tuner.restore { command(K10Protocol.makeReloadConfig(), K10Protocol.REP_RELOAD_CFG) }
                            assertFalse(tuner.active)
                            assertEquals(initial.sides[1].rxFreq10Hz, status().sides[1].rxFreq10Hz)
                        }

                        val row = Stock53.ChannelRecord(readChannel(), 2)
                        val radioChannel = row.decode(0)
                        assertEquals("本地中继", radioChannel.name)
                        val updated = row.patch(radioChannel.copy(name = "八字中文频道测试", aprs = true), 2)
                        assertTrue(Stock53.canWrite(0, updated.raw.size))
                        assertArrayEquals(ByteArray(4), command(K10Protocol.makeWriteFlash(0, updated.raw),
                            K10Protocol.REP_WRITE_FLASH))
                        assertArrayEquals(updated.raw, readChannel())
                        assertEquals("八字中文频道测试", Stock53.ChannelRecord(readChannel(), 2).decode(0).name)
                        assertTrue(exchange("settle").isEmpty())

                        fun shortwave(body: ByteArray) = Stock53.shortwave(
                            command(K10Protocol.packFrame(Stock53.CMD_SHORTWAVE, body), Stock53.CMD_SHORTWAVE + 1)
                        )
                        assertTrue(shortwave(byteArrayOf(0)).present)
                        val sw = ByteBuffer.allocate(12).order(ByteOrder.LITTLE_ENDIAN)
                            .put(1).put(2).putInt(7100140).putShort(40).put(1).put(0).put(25).put(0).array()
                        assertEquals(7100140L, shortwave(sw).hz)
                        assertFalse(shortwave(byteArrayOf(2)).active)

                        fun audio(op: Int) = K10AudioReply.decode(command(K10Protocol.makeAudioCommand(op),
                            K10Protocol.REP_AUDIO))!!
                        assertTrue(audio(1).on)
                        val events = exchange("audio")
                        val blocks = events.filter { it.cmd == K10Protocol.IND_ADPCM }
                        assertEquals(3, blocks.size)
                        val samples = blocks.flatMap { K10AudioEngine.decodeAdpcm(it.body)!!.third.toList() }
                        assertEquals(960, samples.size)
                        assertTrue(samples.any { it > 4000 })
                        val statusEvents = events.filter { it.cmd == K10Protocol.IND_AUDIO_STATUS }
                        assertEquals(true, K10AudioStatus.decode(statusEvents.first().body)?.open)
                        assertEquals(false, K10AudioStatus.decode(statusEvents.last().body)?.open)
                        assertFalse(audio(0).on)
                        assertTrue(exchange("disconnect").isEmpty())
                        assertTrue(exchange("reconnect").isEmpty())
                        assertEquals("8.01.53", command(K10Protocol.makeHandshake(),
                            K10Protocol.REP_HANDSHAKE).readCString(0, 16))
                        assertEquals("八字中文频道测试", Stock53.ChannelRecord(readChannel(), 2).decode(0).name)
                    }
                }
                assertTrue(cpu.waitFor(5, TimeUnit.SECONDS))
                assertEquals(0, cpu.exitValue())
            } finally {
                if (cpu.isAlive) cpu.destroyForcibly()
            }
        }
    }
}
