// SPDX-License-Identifier: MIT
package io.github.f0c.k10bleplus

import io.github.f0c.k10bleplus.audio.*
import io.github.f0c.k10bleplus.sat.*
import io.github.f0c.k10bleplus.protocol.*
import java.io.File
import java.nio.file.Files
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test

class RadioPassTest {
    @Test fun longCacheSurvivesPersistent56ByteLimitAndProbeLoss() = runBlocking {
        val dir=Files.createTempDirectory("cache-56").toFile()
        try {
            val count=5600
            val id=773
            var digest=0x811c9dc5.toInt()
            val pages=Array(count) { i ->
                val p=RadioPass.bytes(208).putInt(id).putInt(i).putInt(0)
                repeat(192){p.put((i+it).toByte())}
                val hash=RadioPass.hash(p.array(),0,204)
                digest=(digest xor hash)*16777619
                p.putInt(hash).array()
            }
            val meta=RadioPass.bytes(32).putInt(0x31564353).putInt(id).putInt(14580000)
            meta.putInt(RadioPass.hash(meta.array(),0,12)).putInt(count).putInt(digest).putInt(0)
            meta.putInt(RadioPass.hash(meta.array(),16,28))
            var bad=0
            val seen=mutableSetOf<Int>()
            var cleared=0
            var firstPage=false
            val client=RadioPass.Client(true,false) { _,q ->
                assertTrue(seen.add(q.readU32LE(0).toInt()))
                val i=q.readU32LE(8).toInt()
                val reply=q.copyOf(16).also{it.fill(0,12)}
                if(q[0].toInt()==3) {
                    assertTrue(dir.listFiles()!!.any {it.extension=="wav" && it.length()==44+480L*count})
                    cleared++
                    reply
                } else {
                    val block=if(q[0].toInt()==0)meta.array() else pages[i]
                    val off=if(q.size==16)q[12].toInt() and 255 else 0
                    val n=if(q.size==16)q[13].toInt() and 255 else block.size
                    if(n+28>56 || (i==2559 && bad==1)){
                        bad++
                        throw io.github.f0c.k10bleplus.ble.GattReplyTimeout(0x7bd)
                    }
                    if (i==0 && q[0].toInt()==2) firstPage=true
                    reply+block.copyOfRange(off,off+n)
                }
            }
            val (wav,lost)=client.download(dir){}
            assertTrue(firstPage)
            assertEquals(2,bad)
            assertEquals(351,cleared)
            assertEquals(0,lost)
            assertArrayEquals(RadioPass.makeWav(pages.fold(java.io.ByteArrayOutputStream()){out,p->out.apply{write(p)}}.toByteArray()),wav.readBytes())
        } finally {dir.deleteRecursively()}
    }

    @Test fun unsupportedSlicesOnOldFirmwareKeepCacheAndSuggestUsb() = runBlocking {
        val dir=Files.createTempDirectory("cache-old").toFile()
        try {
            var reads=0
            val client=RadioPass.Client { _,q ->
                assertEquals(12,q.size)
                assertEquals(0,q[0].toInt())
                reads++
                throw io.github.f0c.k10bleplus.ble.GattReplyTimeout(0x7bd)
            }
            val err=runCatching{client.download(dir){}}.exceptionOrNull()
            assertEquals(3,reads)
            assertTrue(err?.message?.contains("有线 USB")==true)
            assertTrue(dir.listFiles()!!.isEmpty())
        } finally {dir.deleteRecursively()}
    }
    @Test fun missingTaskRepliesOnlyRetryStatus() = runBlocking {
        for ((op,mode) in listOf(1 to 1,1 to 2,1 to 3,2 to 3)) {
            val ops=mutableListOf<Int>()
            val tokens=mutableSetOf<Int>()
            val link=RadioPass.Client { cmd,q ->
                assertEquals(RadioPass.CONTROL,cmd)
                val token=q.readU32LE(0).toInt()
                assertTrue(tokens.add(token))
                ops+=token and 255
                if (ops.size==1) throw io.github.f0c.k10bleplus.ble.GattReplyTimeout(cmd+1)
                assertTrue(q.drop(4).all{it.toInt()==0})
                if (ops.size==2) throw io.github.f0c.k10bleplus.ble.UsbReplyTimeout(cmd+1)
                val phase=if (op==2) 3 else if(mode==3) 2 else 1
                RadioPass.bytes(24).putInt(token).putInt(0).putInt(112)
                    .putInt((mode shl 8) or phase).array()
            }
            link.control(op,112,168,if(mode==3 && op==1) 3 else 0,mode)
            assertEquals(listOf(op,0,0),ops)
        }
    }

    @Test fun staleTaskCannotConfirmStartOrStop() = runBlocking {
        for ((op,id,state) in listOf(Triple(1,113,0x302),Triple(1,112,0x102),
                                    Triple(1,112,0x303),Triple(2,112,0x302))) {
            var count=0
            val link=RadioPass.Client { cmd,q ->
                if (++count==1) throw io.github.f0c.k10bleplus.ble.UsbReplyTimeout(cmd+1)
                RadioPass.bytes(24).put(q,0,4).putInt(0).putInt(id).putInt(state).array()
            }
            val failure=runCatching{link.control(op,112,168,3)}.exceptionOrNull()
            assertTrue(failure is IllegalStateException)
            assertEquals(2,count)
        }
    }

    @Test fun rejectedTaskIsNeverRetriedOrReportedAsRunning() = runBlocking {
        var attempts=0
        val link=RadioPass.Client { _,q ->
            attempts++
            RadioPass.bytes(24).put(q,0,4).putInt(2).putInt(112).putInt(0x302).array()
        }
        val error=runCatching{link.control(1,112,168,3)}.exceptionOrNull()
        assertTrue(error?.message?.contains("手台忙")==true)
        assertEquals(1,attempts)
    }
    @Test fun lostEraseAckRequiresFreshEmptyMetadata() = runBlocking {
        val dir=Files.createTempDirectory("radioPass-ack").toFile()
        try {
            val meta=RadioPass.bytes(32).putInt(0x31564353).putInt(57).putInt(14580000)
            meta.putInt(RadioPass.hash(meta.array(),0,12)).putInt(0).putInt(0x811c9dc5.toInt()).putInt(0)
            meta.putInt(RadioPass.hash(meta.array(),16,28))
            var erased=false
            var checked=false
            var reads=0
            val client=RadioPass.Client { _,q ->
                val reply=q.copyOf(16).also{it.fill(0,12)}
                when {
                    erased -> {
                        if(q[0].toInt()==0) checked=true
                        reply.also{it[12]=6}
                    }
                    q[0].toInt()==0 -> {
                        if(++reads==1) throw io.github.f0c.k10bleplus.ble.UsbReplyTimeout(0x07bd)
                        reply+meta.array()
                    }
                    else -> { erased=true; throw io.github.f0c.k10bleplus.ble.GattReplyTimeout(0x7bd) }
                }
            }
            client.download(dir){}
            assertTrue(checked)
            assertEquals(2,reads)
            assertTrue(dir.listFiles()!!.isEmpty())
        } finally {dir.deleteRecursively()}
    }

    @Test fun uplinkAndDownlinkHaveOppositeShift() {
        val peak=1798414610000L
        val sat=SatelliteEngine.defaultCatalog.first { it.id=="iss-fm" }.copy(
            tle1="1 25544U 98067A   26360.60520992  .00005465  00000-0  10364-3 0  9997",
            tle2="2 25544  51.6323  67.7086 0006613 170.2665 189.8454 15.50006571601588")
        val pass=SatellitePass(sat,peak-300000,peak,peak+300000,85.7,300.0,120.0,emptyList())
        val site=Observer(31.2304,121.4737,50.0,false)
        val plan=RadioPass.build(sat,pass,site,peak-350000)
        val data=plan.data
        assertEquals(plan.id,RadioPass.hash(data,8))
        assertEquals(670,data.readU16LE(18))
        assertEquals(43780000L,data.readU32LE(8))
        assertEquals(14599000L,data.readU32LE(12))
        assertTrue(data.readS16LE(24)>0 && data.readS16LE(26)<0)
        assertTrue(data.readS16LE(data.size-4)<0 && data.readS16LE(data.size-2)>0)
        val sstv=RadioPass.build(sat.copy(mode="SSTV",uplinkMHz=0.0,toneHz=null),pass,site,peak-310000)
        assertEquals(168,sstv.data.readU16LE(16))
        assertEquals(0,sstv.data.readU32LE(12).toInt())
    }

    @Test(timeout=140000) fun cachedImagesSurviveLossAndResume() {
        val python=System.getenv("K10_ARM_PY")
        val archive=System.getenv("K10_ARM_ARCHIVE")
        assumeTrue(python!=null && archive!=null)
        val script=File("../../../firmware/test_cache_irq.py").canonicalFile
        val dir=Files.createTempDirectory("radioPass").toFile()
        try {
            for (pd in listOf(false,true)) {
                val raw=File(dir,"cache")
                val args=listOf(python,script.path,archive,if(pd)"mainDirect" else "main",raw.path)
                val cpu=ProcessBuilder(if(pd) args+"--pd" else args).inheritIO().start()
                try { assertEquals(0,cpu.waitFor()) } finally { cpu.destroyForcibly() }
                val pages=raw.readBytes()
                val n=pages.size/208
                val header=RadioPass.bytes(32).putInt(0x31564353).putInt(1109).putInt(14580000)
                var hash=0x811c9dc5.toInt()
                repeat(n){ hash=(hash xor pages.readU32LE(it*208+204).toInt())*16777619 }
                header.putInt(RadioPass.hash(header.array(),0,12)).putInt(n).putInt(hash).putInt(0)
                header.putInt(RadioPass.hash(header.array(),16,28))
                val reads=IntArray(n)
                val erased=mutableListOf<Int>()
                var broken=true
                val client=RadioPass.Client { cmd,q ->
                    assertEquals(0x7bc,cmd)
                    val reply=q.copyOf(16).also{it.fill(0,12)}
                    val i=q.readU32LE(8).toInt()
                    when(q[0].toInt()) {
                        0->reply+header.array()
                        2->{
                            if(i==17 && broken) error("simulated disconnect")
                            if(++reads[i]==1 && i==30)throw io.github.f0c.k10bleplus.ble.GattReplyTimeout(0x7bd)
                            val p=pages.copyOfRange(i*208,(i+1)*208)
                            if(i==42 && reads[i]<=2)p[24]=p[24].inc()
                            reply+p
                        }
                        3->{
                            assertTrue(dir.listFiles()!!.any{it.extension=="wav" && it.length()==44+n*480L})
                            assertEquals(n,q.readU32LE(12).toInt())
                            assertEquals(hash,q.readU32LE(16).toInt())
                            erased.add(i)
                            reply
                        }
                        else->error("invalid request")
                    }
                }
                fun run()=runBlocking {client.download(dir){}}
                assertThrows(IllegalStateException::class.java){run()}
                broken=false
                assertThrows(IllegalStateException::class.java){run()}
                assertTrue(erased.isEmpty())
                val (file,lost)=run()
                assertEquals(0,lost)
                assertEquals(1,reads[0])
                assertEquals(2,reads[30])
                assertEquals(3,reads[42])
                assertEquals(((n-1)/16*16 downTo 0 step 16).toList()+5632,erased)
                val (rate,samples)=checkNotNull(K10AudioEngine.readWavPcm(file.readBytes()))
                val images=mutableListOf<SstvImage>()
                val decoder=SstvDecoder(rate.toDouble(),SstvMode.satellite)
                decoder.onFinish={images.add(it)}
                for (i in samples.indices step 4096) decoder.feed(samples.copyOfRange(i,minOf(i+4096,samples.size)))
                decoder.finish()
                val image=images.single()
                println("Cache replay: ${image.mode.name} ${image.lines} lines, VIS ${image.fromVis}, $n pages")
                assertTrue(image.fromVis)
                assertEquals(if(pd)"PD 120" else "Robot 36",image.mode.name)
                assertEquals(if(pd)496 else 240,image.lines)
            }
        } finally {dir.deleteRecursively()}
    }
}
