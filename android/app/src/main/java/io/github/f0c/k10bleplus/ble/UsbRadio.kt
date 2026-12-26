// SPDX-License-Identifier: MIT
package io.github.f0c.k10bleplus.ble

import android.hardware.usb.UsbConstants
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbDeviceConnection
import android.hardware.usb.UsbEndpoint
import android.hardware.usb.UsbInterface
import android.hardware.usb.UsbManager
import io.github.f0c.k10bleplus.protocol.K10Protocol
import io.github.f0c.k10bleplus.protocol.UsbCps
import io.github.f0c.k10bleplus.protocol.matchesReply
import kotlinx.coroutines.Dispatchers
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
}

internal class UsbRadio(val deviceId: Int, private val port: CdcPort) : Closeable {
    private val closed = AtomicBoolean()
    override fun close() {
        if (closed.compareAndSet(false, true)) port.close()
    }

    // The manager serializes requests on both transports. USB transfers are
    // blocking and must never run on the UI or Bluetooth callback thread.
    suspend fun exchange(
        frame: ByteArray, expected: Int, timeoutMs: Long,
        traffic: (Int, Int) -> Unit
    ): K10Protocol.DecodedFrame = withContext(Dispatchers.IO) {
        val parser = UsbCps.Parser()
        for ((i, part) in UsbCps.chunks(frame).withIndex()) {
            if (i != 0) delay(5)
            currentCoroutineContext().ensureActive()
            check(!closed.get()) { "USB 已断开" }
            if (port.write(part) != part.size) throw IOException("USB 写入不完整，已停止发送")
            traffic(part.size, 0)
        }
        val started = System.nanoTime()
        val data = ByteArray(UsbCps.PACKET)
        var reply: K10Protocol.DecodedFrame? = null
        while (reply == null) {
            currentCoroutineContext().ensureActive()
            check(!closed.get()) { "USB 已断开" }
            val left = timeoutMs - (System.nanoTime() - started) / 1_000_000L
            if (left <= 0) throw IOException("USB 回执超时，请确认手台已正常开机")
            val count = port.read(data, minOf(200L, left).toInt())
            if (count <= 0) { delay(5); continue }
            traffic(0, count)
            reply = parser.append(data.copyOf(count)).firstOrNull { matchesReply(frame, expected, it) }
        }
        reply
    }
}

internal class StockCdcPort private constructor(
    private val connection: UsbDeviceConnection,
    private val control: UsbInterface,
    private val serial: UsbInterface,
    private val tx: UsbEndpoint, private val rx: UsbEndpoint
) : CdcPort {
    override fun write(data: ByteArray) = connection.bulkTransfer(tx, data, data.size, 900)
    override fun read(data: ByteArray, timeout: Int) = connection.bulkTransfer(rx, data, data.size, timeout)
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

        fun open(manager: UsbManager, device: UsbDevice): UsbRadio {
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
                return UsbRadio(device.deviceId, StockCdcPort(connection, control, serial, tx, rx))
            } catch (e: Exception) {
                connection.close()
                throw e
            }
        }
    }
}
