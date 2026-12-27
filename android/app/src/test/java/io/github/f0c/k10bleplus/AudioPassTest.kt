// SPDX-License-Identifier: MIT
package io.github.f0c.k10bleplus

import io.github.f0c.k10bleplus.audio.K10AudioEngine
import io.github.f0c.k10bleplus.audio.RadioPcm
import io.github.f0c.k10bleplus.audio.SstvDecoder
import io.github.f0c.k10bleplus.audio.SstvImage
import io.github.f0c.k10bleplus.audio.SstvMode
import io.github.f0c.k10bleplus.protocol.K10Protocol
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.util.concurrent.TimeUnit

class AudioPassTest {
    @Test(timeout=150000) fun robot36ThroughDmaAndAdpcm() = replay(false)

    @Test(timeout=180000) fun pd120ThroughDmaAndAdpcm() = replay(true)

    private fun replay(pd: Boolean) {
        val python = System.getenv("K10_ARM_PY")
        val archive = System.getenv("K10_ARM_ARCHIVE")
        assumeTrue(python != null && archive != null)
        val script = File("../../../firmware/test_audio_irq.py").canonicalFile
        val signal=if (pd) "pd120" else "robot36"
        for (variant in listOf("main","mainDirect")) for (compact in listOf(false,true)) {
            if (pd && !compact) continue
            val mode = if (compact) "ble" else "classic"
            val wire = File("build/$signal-$variant-$mode.bin").absoluteFile
            val args = mutableListOf(python,script.path,archive,variant,wire.path)
            if (compact) args.add("--compact")
            if (pd) args.add("--pd120")
            val proc = ProcessBuilder(args)
                .redirectErrorStream(true).start()
            try {
                assertTrue(proc.waitFor(60,TimeUnit.SECONDS))
                val log = proc.inputStream.bufferedReader().readText()
                println(log)
                assertEquals(log,0,proc.exitValue())
            } finally { proc.destroyForcibly() }
            checkImage(wire,"$signal-$variant-$mode",compact,pd)
        }
    }

    private fun checkImage(wire: File, name: String, compact: Boolean, pd: Boolean) {
        val images = mutableListOf<SstvImage>()
        val decoder = SstvDecoder(K10AudioEngine.SAMPLE_RATE,SstvMode.satellite)
        decoder.onFinish = { images.add(it) }
        val parser = K10Protocol.StreamParser(bleAudio = true)
        val audio = RadioPcm()
        var count = 0
        val stream = wire.readBytes()
        var cursor = 0
        val chunks = intArrayOf(20,244,1,79,18,97,201,13)
        var part = 0
        while (cursor < stream.size) {
            val end = minOf(stream.size,cursor + chunks[part++ % chunks.size])
            for (frame in parser.append(stream.copyOfRange(cursor,end))) {
                assertEquals(K10Protocol.IND_ADPCM, frame.cmd)
                val (seq,gap,pcm) = checkNotNull(audio.decode(frame.body))
                assertEquals(if(compact) 560 else 320,pcm.size)
                assertEquals(count and 255,seq)
                assertEquals(count==0,gap)
                decoder.feed(pcm)
                count++
            }
            cursor = end
        }
        decoder.finish()
        assertEquals(if(pd) 1823 else if(compact) 532 else 930,count)
        assertEquals(1,images.size)
        val image=images.single()
        val info="$name ${image.mode.name} ${image.lines} rows, received ${image.received}, VIS ${image.fromVis}"
        println(info)
        File("build/$name.rgba").writeBytes(image.rgba)
        assertEquals(if(pd) "PD 120" else "Robot 36",image.mode.name)
        assertTrue(info,image.fromVis)
        assertEquals(if(pd) 496 else 240,image.lines)
        assertTrue(info,image.received >= image.lines-2)
        fun level(x: Int, y: Int) = (image.rgba[(y * image.mode.width + x)*4].toInt() and 255)
        for (y in listOf(25,95,image.lines-85,image.lines-25)) {
            val bars = listOf(1,3,5,7).map { it*image.mode.width/8 }.map { x -> (x-8..x+8).map { level(it,y) }.average() }
            println("row $y $bars")
            val levels = if (y<image.lines/2) bars else bars.reversed()
            assertTrue(levels.toString(),levels.zipWithNext().all { (a,b) -> b-a>28 })
        }
    }
}
