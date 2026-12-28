// SPDX-License-Identifier: MIT
package io.github.f0c.k10bleplus.ble

import java.io.IOException
import java.io.ByteArrayOutputStream
import io.github.f0c.k10bleplus.protocol.UsbCps
import io.github.f0c.k10bleplus.protocol.readU16LE
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** K10 USB CDC packets for the existing installer. Firmware mode uses
 * 28/280-byte requests. The slot client already splits its own writes. */
internal class InstallerPort(val id: Int, val port: CdcPort?, val boot: Boolean,
    private val exchange: (suspend (ByteArray) -> ByteArray)? = null) {
    val shared get() = exchange!=null
    private val packet=ByteArrayOutputStream()
    private var response:ByteArray?=null
    private val reader = Mutex()
    private val writer = Mutex()
    @Volatile var stopped = false

    suspend fun read(): ByteArray = reader.withLock {
        if(shared){
            val result=checkNotNull(response){"槽位回执已失效"}
            response=null
            return@withLock result
        }
        val port=checkNotNull(port)
        withContext(Dispatchers.IO) {
            val block = ByteArray(64)
            var errors = 0
            while (true) {
                ensureActive()
                if (stopped) throw IOException("USB 已断开")
                val begin = System.nanoTime()
                val count = port.read(block,180)
                if (count > 0) return@withContext block.copyOf(count)
                if (count < 0 && System.nanoTime() - begin < 80_000_000L) {
                    if (++errors == 2) port.recover(false)
                    if (errors >= 6) throw IOException("USB 读取中断")
                    delay(30)
                } else errors=0
            }
            @Suppress("UNREACHABLE_CODE") byteArrayOf()
        }
    }

    suspend fun write(data: ByteArray) = writer.withLock {
        require(if (boot) data.size==28 || data.size==280 else data.size in 1..64)
        if(exchange!=null){
            check(!stopped && !boot && packet.size()+data.size<=384)
            packet.write(data)
            val raw=packet.toByteArray()
            if(raw.size>=4 && raw.size>=raw.readU16LE(2)+8){
                packet.reset()
                response=UsbCps.installerReply(exchange(UsbCps.installerRequest(raw)))
            }
            return@withLock
        }
        val port=checkNotNull(port)
        withContext(Dispatchers.IO) {
            var at=0
            while(at<data.size) {
                ensureActive()
                if(stopped) throw IOException("USB 已断开")
                val end=minOf(data.size,at+64)
                val n=port.write(data.copyOfRange(at,end))
                if(n!=end-at) throw IOException("USB 写入中断，已停止发送")
                at=end
            }
        }
    }
}
