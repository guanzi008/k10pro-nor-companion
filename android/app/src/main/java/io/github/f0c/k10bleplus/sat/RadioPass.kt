// SPDX-License-Identifier: MIT
package io.github.f0c.k10bleplus.sat

import io.github.f0c.k10bleplus.audio.RadioPcm
import io.github.f0c.k10bleplus.ble.GattReplyTimeout
import io.github.f0c.k10bleplus.ble.UsbReplyTimeout
import io.github.f0c.k10bleplus.protocol.readU32LE
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt

/** The handset stores a signed offset in 10 Hz units every two seconds.
 * Its monotonic clock drives the uplink and downlink after disconnect. */
internal object RadioPass {
    const val CONTROL = 0x7d4
    const val FILE = 0x7bc
    const val LIMIT = 5632
    const val PAGE = 208
    fun bytes(n: Int): ByteBuffer = ByteBuffer.allocate(n).order(ByteOrder.LITTLE_ENDIAN)
    fun hash(data: ByteArray, from: Int=0, end: Int=data.size): Int {
        var h=0x811c9dc5.toInt()
        for(i in from until end) h=(h xor (data[i].toInt() and 255))*16777619
        return h
    }
    data class Plan(val id:Int, val start:Long, val data:ByteArray)
    fun build(sat:AmateurSatellite, pass:SatellitePass, site:Observer, now:Long):Plan {
        require(sat.noradId==pass.satellite.noradId && (sat.isFm || sat.isSstv))
        require(SatelliteEngine.isCurrent(sat,now) && SatelliteEngine.isCurrent(sat,pass.losMs)){"请先更新轨道"}
        require(pass.losMs>now && pass.aosMs-now<=86400000L){"请选择 24 小时内的过境"}
        val start=if(sat.isSstv) maxOf(pass.aosMs,pass.tcaMs-84000,now) else pass.aosMs
        val end=if(sat.isSstv) minOf(pass.losMs,start+168000) else pass.losMs
        val duration=((end-start)/1000).toInt()
        require(duration in 1..2000){"过境时长超出范围"}
        val rx=(sat.downlinkMHz*100000).roundToInt()
        val tx=if(sat.isFm)(sat.uplinkMHz*100000).roundToInt() else 0
        val points=(duration+1)/2+1
        val out=bytes(24+4*points)
        out.putInt(0x31504453).putInt(0).putInt(rx).putInt(tx)
        out.putShort(duration.toShort()).putShort(((sat.toneHz?:0.0)*10).roundToInt().toShort())
        out.putInt(if(sat.isFm)1 else 2)
        repeat(points) { i ->
            val angle=checkNotNull(SatelliteEngine.lookAngle(sat,start+i*2000L,site.lat,site.lon,site.altitude/1000))
            val down=(angle.dopplerDownlinkMHz(sat.downlinkMHz)*100000).roundToInt()-rx
            val up=if(tx==0)0 else (angle.dopplerUplinkMHz(sat.uplinkMHz)*100000).roundToInt()-tx
            require(down in -1600..1600 && up in -1600..1600)
            out.putShort(down.toShort()).putShort(up.toShort())
        }
        val id=hash(out.array(),8)
        out.putInt(4,id)
        return Plan(id,start,out.array())
    }

    /** Link replies already passed the BLE/USB parser and matched our nonce. */
    class Client(private val slices:Boolean=false, private val usb:Boolean=false, private val exchange:suspend (Int,ByteArray)->ByteArray) {
        private var seq=kotlin.random.Random.nextInt()
        // A lost acknowledgement does not tell us whether the radio started
        // or stopped. Only repeat status reads, each with a fresh token.
        suspend fun control(op:Int=0,id:Int=0,delay:Int=0,mode:Int=0,expectedMode:Int=mode):ByteArray {
            require(op in 0..2 && (op==0 || id!=0))
            for (attempt in 0..2) {
                val action=if(attempt==0) op else 0
                val token=(++seq shl 8) or action
                val request=bytes(16).putInt(token)
                if (action!=0) request.putInt(id).putInt(delay).putInt(mode)
                val reply=try { exchange(CONTROL,request.array()) }
                catch(e:Exception) {
                    if(attempt==2 || (e !is GattReplyTimeout && e !is UsbReplyTimeout)) throw e
                    continue
                }
                check(reply.size==24 && reply.readU32LE(0).toInt()==token)
                checked(reply.readU32LE(4).toInt())
                if (op!=0) {
                    val phase=reply[12].toInt()
                    check(reply.readU32LE(8).toInt()==id) { "手台任务已变化，请刷新状态" }
                    if(op==1) check(phase in 1..2 && reply[13].toInt()==expectedMode) {
                        "未确认手台已启动当前任务，请检查任务状态"
                    }
                    if(op==2 && action==0) check(phase==3) { "未确认任务停止，请松开 PTT 后再试" }
                }
                return reply
            }
            error("手台未响应")
        }
        private class EmptyCache : IllegalStateException("当前没有缓存录音")
        private fun checked(code:Int) {
            if(code!=0) error(when(code) {
                2->"手台忙，请先结束跟踪、收音或短波"
                3->"NOR 已有数据，请先取回录音或检查占用"
                4->"手台存储校验失败，数据已保留"
                5->"跟频计划无效或已过期"
                6->throw EmptyCache()
                else->"手台未接受请求（$code）"
            })
        }
        private suspend fun file(op:Int,id:Int=0,index:Int=0,extra:ByteArray=byteArrayOf(),attempts:Int=3):ByteArray {
            repeat(attempts) { attempt ->
                // Each request (including retries) has its own token, since two
                // fragments of the same page echo the very same ID and page.
                val buf=bytes(12+extra.size).putInt((++seq shl 8) or op).putInt(id).putInt(index).put(extra).array()
                val r=try {exchange(FILE,buf)} catch(e:Exception) {
                    if(attempt+1==attempts || (e !is UsbReplyTimeout && e !is GattReplyTimeout)) throw e
                    return@repeat
                }
                check(r.size>=16 && r.copyOfRange(0,12).contentEquals(buf.copyOfRange(0,12))){"取回回执与请求不符"}
                checked(r.readU32LE(12).toInt())
                return r.copyOfRange(16,r.size)
            }
            error("传输中断")
        }

        // BLE bridges may forward only the last 56 B of a 236 B reply.
        // Fallback is sticky within a download. A 26 B slice fits a 54 B frame.
        private var stride = if(slices && !usb) 104 else PAGE
        private suspend fun readRecord(op:Int,id:Int=0,index:Int=0,progress:(String)->Unit):ByteArray {
            val length=if(op==0)32 else PAGE
            val label=if(op==0)"录音目录" else "第 ${index+1} 页"
            val data=ByteArray(length)
            var off=0
            var failures=0
            while(off<length) {
                val size=minOf(stride,length-off)
                val slice=if(size==length)byteArrayOf() else bytes(4).putInt((size shl 8) or off).array()
                try {
                    val block=file(op,id,index,slice,1)
                    if(block.size!=size) throw ShortReply()
                    block.copyInto(data,off)
                    off+=size
                    failures=0
                } catch(e:Exception) {
                    if (e !is GattReplyTimeout && e !is UsbReplyTimeout && e !is ShortReply) throw e
                    if (slices && size>26) {
                        stride=if(size>104)104 else 26
                        progress("$label · 已切换到 ${stride} B 分段取回")
                    } else {
                        if(++failures>=3) {
                            val hint=if(!slices && !usb)"请改用有线 USB，或更新工作台固件和资源包 15" else "已保留进度，重连后可继续取回"
                            error("$label 取回超时，$hint")
                        }
                        progress("$label · 正在重试 $failures/2")
                        kotlinx.coroutines.delay(120L*failures)
                    }
                }
            }
            return data
        }
        private class ShortReply:Exception()
        suspend fun sync(plan:Plan,progress:(String)->Unit,now:()->Long=System::currentTimeMillis) {
            val count=(plan.data.size+127)/128
            repeat(count) { i ->
                val chunk=ByteArray(128){-1}
                plan.data.copyInto(chunk,0,i*128,minOf((i+1)*128,plan.data.size))
                file(1,plan.id,i,chunk)
                progress("同步跟频计划 · ${i+1} / $count")
            }
            val offset=(plan.start-now())/10
            require(offset in -200000L..8640000L)
            control(1,plan.id,offset.toInt(),expectedMode=plan.data[20].toInt())
        }

        // Persist validated pages across disconnects and process restarts.
        // A complete WAV is committed and read back before the first erase.
        suspend fun download(dir:File,progress:(String)->Unit): Pair<File,Int> {
            val meta=readRecord(0,progress=progress)
            require(meta.size==32 && meta.readU32LE(0)==0x31564353L &&
                hash(meta,0,12)==meta.readU32LE(12).toInt()){"缓存头校验失败"}
            val id=meta.readU32LE(4).toInt()
            val pages=meta.readU32LE(16).toInt()
            val digest=meta.readU32LE(20).toInt()
            val lost=meta.readU32LE(24).toInt()
            require(pages in 0..LIMIT && hash(meta,16,28)==meta.readU32LE(28).toInt()){"缓存尚未封存，保留手台数据"}
            val key="${id.toUInt()}-${digest.toUInt()}"
            val partial=File(dir,".nor-$key.part")
            val dest=File(dir,"NOR_${key}.wav")
            fun valid(data:ByteArray,i:Int)=data.size==PAGE && data.readU32LE(0).toInt()==id &&
                data.readU32LE(4)==i.toLong() && hash(data,0,204)==data.readU32LE(204).toInt()
            var h=0x811c9dc5.toInt()
            RandomAccessFile(partial,"rw").use { cache ->
                repeat(pages) { i ->
                    if(i%10==0 || i==pages-1)progress("取回录音 · ${i+1} / $pages")
                    val offset=i*PAGE.toLong()
                    val saved=ByteArray(PAGE)
                    cache.seek(offset)
                    val block=if(cache.read(saved)==PAGE && valid(saved,i)) saved else {
                        var page=readRecord(2,id,i,progress)
                        if (!valid(page,i)) {
                            progress("第 ${i+1} 页校验失败，正在重读")
                            page=readRecord(2,id,i,progress)
                        }
                        check(valid(page,i)){"第 ${i+1} 页校验失败，已保留进度"}
                        cache.seek(offset)
                        cache.write(page)
                        page
                    }
                    h=(h xor block.readU32LE(204).toInt())*16777619
                }
                cache.setLength(pages*PAGE.toLong())
                cache.fd.sync()
            }
            check(h==digest){"整段校验失败，手台录音已保留"}
            if(pages>0) withContext(Dispatchers.IO) {
                val wav=makeWav(partial.readBytes())
                val temp=File(dir,".nor-$key.wav.tmp")
                temp.outputStream().use{it.write(wav);it.fd.sync()}
                check(temp.renameTo(dest) && dest.readBytes().contentEquals(wav)){"保存录音失败，手台录音已保留"}
            }
            val confirm=bytes(8).putInt(pages).putInt(h).array()
            progress("录音已核对，正在清理手台缓存")
            if(pages>0)for(i in ((pages-1)/16*16) downTo 0 step 16) {
                progress("录音已保存，清理缓存 · ${(pages+15)/16-i/16} / ${(pages+15)/16}")
                file(3,id,i,confirm)
            }
            // If the last acknowledgement was lost, only a fresh empty
            // metadata read confirms that the final erase already succeeded.
            try { file(3,id,LIMIT,confirm) }
            catch(e:EmptyCache) {
                val absent = try { readRecord(0,progress=progress); false } catch (_:EmptyCache) { true }
                if (!absent) throw e
            }
            partial.delete()
            return dest to lost
        }
    }
    fun makeWav(pages:ByteArray):ByteArray {
        val pcm=RadioPcm()
        val size=pages.size/PAGE*480
        val data=bytes(size+44)
        data.put("RIFF".toByteArray()).putInt(size+36).put("WAVEfmt ".toByteArray()).putInt(16)
            .putShort(1).putShort(1).putInt(8000).putInt(16000).putShort(2).putShort(16)
            .put("data".toByteArray()).putInt(size)
        for(i in 0 until pages.size step PAGE) {
            val samples=ShortArray(192){(((pages[i+12+it].toInt() and 255)-128)*256).toShort()}
            pcm.resample(samples).forEach{data.putShort(it)}
        }
        return data.array()
    }
}
