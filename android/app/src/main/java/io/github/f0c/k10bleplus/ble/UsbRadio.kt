// SPDX-License-Identifier: MIT
package io.github.f0c.k10bleplus.ble

import android.hardware.usb.UsbConstants
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbDeviceConnection
import android.hardware.usb.UsbEndpoint
import android.hardware.usb.UsbInterface
import android.hardware.usb.UsbManager
import io.github.f0c.k10bleplus.protocol.K10Protocol
import io.github.f0c.k10bleplus.protocol.Mirror
import io.github.f0c.k10bleplus.protocol.Stock53
import io.github.f0c.k10bleplus.protocol.readU16LE
import io.github.f0c.k10bleplus.protocol.UsbCps
import io.github.f0c.k10bleplus.protocol.matchesReply
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.Closeable
import java.io.IOException
import java.util.concurrent.atomic.AtomicBoolean

internal interface CdcPort : Closeable {
    fun write(data: ByteArray): Int
    fun read(data: ByteArray, timeout: Int): Int
    fun recover(output: Boolean) {}
}

internal class UsbRadio(val deviceId: Int, private val port: CdcPort) : Closeable {
    private val closed = AtomicBoolean()
    private val writer = Mutex()
    private data class Request(val data: ByteArray, val expected: Int,
        val reply: CompletableDeferred<K10Protocol.DecodedFrame> = CompletableDeferred())
    @Volatile private var pending: Request? = null
    private var reader: Job? = null
    private val discardPartial = AtomicBoolean()
    private var missedWrites = 0

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        pending?.reply?.completeExceptionally(IOException("USB 已断开"))
        reader?.cancel()
        port.close()
    }

    // A single reader owns the stream for the whole connection. Audio can
    // precede, follow, or share a bulk transfer with a command response.
    fun start(scope: CoroutineScope, received: (Int) -> Unit,
              event: (K10Protocol.DecodedFrame) -> Unit, failure: (Exception) -> Unit) {
        check(reader == null && !closed.get())
        reader = scope.launch(Dispatchers.IO) {
            val parser = UsbCps.Parser()
            val data = ByteArray(UsbCps.PACKET)
            var fastErrors = 0
            try {
                while (isActive && !closed.get()) {
                    val start = System.nanoTime()
                    val n = port.read(data, 150)
                    if (closed.get()) break
                    if (n <= 0) {
                        // bulkTransfer also returns a negative result on idle timeout.
                        // Repeated immediate failures indicate a broken pipe instead.
                        if (n < 0 && System.nanoTime()-start < 80_000_000L) {
                            discardPartial.set(true)
                            if (++fastErrors == 2) port.recover(output=false)
                            if (fastErrors >= 8) throw IOException("USB 读取持续失败（EP81，返回 $n）")
                            delay(15L * fastErrors)
                        } else {
                            fastErrors = 0
                            delay(4)
                        }
                        continue
                    }
                    fastErrors = 0
                    if (discardPartial.getAndSet(false)) parser.reset()
                    received(n)
                    for (frame in parser.append(data.copyOf(n))) {
                        val query = pending
                        if (query != null && matchesReply(query.data, query.expected, frame)) {
                            query.reply.complete(frame)
                        } else if (frame.cmd == K10Protocol.IND_AUDIO_STATUS ||
                            frame.cmd == K10Protocol.IND_ADPCM || frame.cmd == K10Protocol.IND_APRS_RX) {
                            event(frame)
                        }
                    }
                }
            } catch (e: Exception) {
                if (isActive && !closed.get()) failure(e)
            }
        }
    }

    suspend fun exchange(
        frame: ByteArray, expected: Int, timeoutMs: Long,
        traffic: (Int, Int) -> Unit
    ): K10Protocol.DecodedFrame = writer.withLock {
        check(reader != null && !closed.get()) { "USB 已断开" }
        val cmd = frame.readU16LE(4)
        val panel = cmd == Stock53.CMD_PANEL && frame.size == 20
        val release = panel && frame[13].toInt() == Mirror.DIRECTORY &&
            frame[14].toInt() == Mirror.PTT && frame[15].toInt() == Mirror.UP
        val hello = cmd == K10Protocol.CMD_HANDSHAKE
        val attempts = if (hello) 3 else if (release) 2 else 1
        for (attempt in 0 until attempts) {
            currentCoroutineContext().ensureActive()
            val request = Request(frame, expected)
            pending = request
            try {
                try {
                    writeFrame(frame, traffic)
                    missedWrites = 0
                } catch (e: UsbWriteError) {
                    // Positive short writes leave an unknown prefix in the radio.
                    // Never resend configuration, key DOWN or KEEP.
                    if (e.actual > 0 || (!hello && !panel)) throw e
                    if (closed.get() || ++missedWrites > 4) throw e
                    if (attempt+1 == attempts && !panel) throw e
                    withContext(Dispatchers.IO) {
                        if (!closed.get()) port.recover(output=true)
                    }
                    if (attempt+1 == attempts) {
                        if (request.reply.isCompleted) return@withLock request.reply.await()
                        discardPartial.set(true)
                        throw UsbReplyTimeout(expected, e.message)
                    }
                    delay(if (release) 25L else 240L*(attempt+1))
                    if (request.reply.isCompleted) return@withLock request.reply.await()
                    continue
                }
                val response = withTimeoutOrNull(timeoutMs) { request.reply.await() }
                if (response != null) return@withLock response
                discardPartial.set(true)
                if (attempt+1 == attempts) throw UsbReplyTimeout(expected)
                withContext(Dispatchers.IO) {
                    if (!closed.get()) port.recover(output=false)
                }
                if (hello) delay(180)
            } finally {
                pending = null
            }
        }
        throw UsbReplyTimeout(expected)
    }

    suspend fun renew(frame: ByteArray, traffic: (Int, Int) -> Unit) =
        writer.withLock { writeFrame(frame, traffic) }

    private suspend fun writeFrame(frame: ByteArray, traffic: (Int, Int) -> Unit) =
        withContext(Dispatchers.IO) {
            for ((i, part) in UsbCps.chunks(frame).withIndex()) {
                if (i != 0) delay(5)
                currentCoroutineContext().ensureActive()
                check(!closed.get()) { "USB 已断开" }
                val count = port.write(part)
                if (count != part.size) throw UsbWriteError(count,part.size,frame.readU16LE(4))
                traffic(part.size, 0)
            }
        }
}

internal class UsbReplyTimeout(cmd: Int, detail: String? = null) :
    IOException(detail ?: "USB 回执超时（0x${cmd.toString(16)}）")

private class UsbWriteError(val actual: Int, expected: Int, cmd: Int) :
    IOException("USB 写入失败（EP02，0x${cmd.toString(16)}，返回 $actual，预期 $expected 字节）")

internal class StockCdcPort private constructor(
    private val connection: UsbDeviceConnection,
    private val control: UsbInterface,
    private val serial: UsbInterface,
    private val tx: UsbEndpoint, private val rx: UsbEndpoint
) : CdcPort {
    override fun write(data: ByteArray) = connection.bulkTransfer(tx, data, data.size, 900)
    override fun read(data: ByteArray, timeout: Int) = connection.bulkTransfer(rx, data, data.size, timeout)

    // GET_STATUS first. CLEAR_FEATURE(ENDPOINT_HALT) resets data toggles,
    // so never clear a healthy endpoint on a normal read timeout.
    @Synchronized override fun recover(output: Boolean) {
        val address = if (output) tx.address else rx.address
        val status = ByteArray(2)
        if (connection.controlTransfer(0x82,0,0,address,status,2,120)==2 &&
            status[0].toInt() and 1 != 0) {
            connection.controlTransfer(0x02,1,0,address,null,0,120)
        }
    }
    override fun close() {
        try {
            connection.releaseInterface(serial)
            connection.releaseInterface(control)
        } finally { connection.close() }
    }

    companion object {
        fun matches(device: UsbDevice) =
            device.vendorId == UsbCps.VID && device.productId == UsbCps.PID &&
                (0 until device.interfaceCount).any { device.getInterface(it).interfaceClass == UsbConstants.USB_CLASS_CDC_DATA }

        fun open(manager: UsbManager, device: UsbDevice): UsbRadio =
            UsbRadio(device.deviceId,openPort(manager,device))

        fun openPort(manager: UsbManager, device: UsbDevice): CdcPort {
            require(matches(device))
            val interfaces = (0 until device.interfaceCount).map(device::getInterface)
            val control = interfaces.single { it.interfaceClass == UsbConstants.USB_CLASS_COMM }
            val serial = interfaces.single { it.interfaceClass == UsbConstants.USB_CLASS_CDC_DATA }
            val endpoints = (0 until serial.endpointCount).map(serial::getEndpoint)
            fun bulk(address: Int) = endpoints.single {
                it.type == UsbConstants.USB_ENDPOINT_XFER_BULK && it.address == address &&
                    it.maxPacketSize == UsbCps.PACKET
            }
            val tx = bulk(0x02)
            val rx = bulk(0x81)
            val connection = checkNotNull(manager.openDevice(device)) { "无法打开 USB 设备，请检查授权" }
            try {
                check(connection.claimInterface(control, true) && connection.claimInterface(serial, true)) {
                    "USB 接口正被占用，请关闭其他串口应用"
                }
                // CDC ACM 38400 8N1, DTR on and RTS off, as in Web Serial.
                val line = byteArrayOf(0, 0x96.toByte(), 0, 0, 0, 0, 8)
                // The built-in endpoints are fixed-speed. Some revisions
                // ignore the virtual line coding, so verify by HELLO instead.
                connection.controlTransfer(0x21, 0x20, 0, control.id, line, line.size, 1000)
                connection.controlTransfer(0x21, 0x22, 1, control.id, null, 0, 500)
                return StockCdcPort(connection, control, serial, tx, rx)
            } catch (e: Exception) {
                connection.close()
                throw e
            }
        }
    }
}
