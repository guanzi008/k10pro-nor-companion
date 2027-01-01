// SPDX-License-Identifier: MIT
package io.github.f0c.k10bleplus.protocol

/** Framing for the stock CDC interface. Keep BLE request builders unchanged. */
internal object UsbCps {
    const val VID = 0x36B7
    const val PID = 0x0001
    const val PACKET = 64
    private val mask = intArrayOf(0x16,0x6c,0x14,0xe6,0x2e,0x91,0x0d,0x40,
        0x21,0x35,0xd5,0x40,0x13,0x03,0xe9,0x80)

    private fun transform(data: ByteArray) {
        for (i in 4 until data.size - 2)
            data[i] = (data[i].toInt() xor mask[(i - 4) and 15]).toByte()
    }

    fun encode(frame: ByteArray): ByteArray {
        val data = frame.copyOf()
        require(data.size >= 12 && data.readU16LE(2) == data.size - 8)
        // CPS 0.56 declares only the header on HELLO and padded writes.
        when (data.readU16LE(4)) {
            K10Protocol.CMD_HANDSHAKE -> data[6] = 4
            K10Protocol.CMD_WRITE_FLASH -> data[6] = 12
        }
        val crc = K10Protocol.crc16_8408(data.copyOfRange(4, data.size - 4))
        data[data.size - 4] = crc.toByte()
        data[data.size - 3] = (crc ushr 8).toByte()
        transform(data)
        return data
    }

    fun installerRequest(raw:ByteArray):ByteArray {
        val frame=raw.copyOf()
        require(frame.size in 16..384 && frame.readU16LE(0)==0xcdab && frame.readU16LE(2)==frame.size-8 &&
            frame.readU16LE(frame.size-2)==0xbadc)
        transform(frame)
        require(frame.readU16LE(4)==0x4b80 && frame.readU16LE(6)==frame.size-12 &&
            frame.readU16LE(frame.size-4)==K10Protocol.crc16_8408(frame.copyOfRange(4,frame.size-4)))
        return frame
    }

    fun installerReply(body:ByteArray):ByteArray {
        val wire=K10Protocol.packFrame(0x4b81,body)
        wire[wire.size-4]=(-1).toByte()
        wire[wire.size-3]=(-1).toByte()
        transform(wire)
        return wire
    }

    fun chunks(frame: ByteArray): List<ByteArray> {
        val bytes = encode(frame)
        val result = mutableListOf<ByteArray>()
        var at = 0
        while (at < bytes.size) {
            val left = bytes.size - at
            val count = if (left == PACKET) PACKET - 1 else minOf(left, PACKET)
            result.add(bytes.copyOfRange(at, at + count))
            at += count
        }
        return result
    }

    class Parser {
        private var buffer = byteArrayOf()
        fun reset() { buffer = byteArrayOf() }
        fun append(data: ByteArray): List<K10Protocol.DecodedFrame> {
            buffer += data
            val result = mutableListOf<K10Protocol.DecodedFrame>()
            var at = 0
            while (at + 4 <= buffer.size) {
                if (buffer.readU16LE(at) != 0xcdab) { at++; continue }
                val size = buffer.readU16LE(at + 2) + 8
                if (size !in 12..252) { at++; continue }
                if (at + size > buffer.size) break
                if (buffer.readU16LE(at + size - 2) != 0xbadc) { at++; continue }
                val frame = buffer.copyOfRange(at, at + size)
                transform(frame)
                if (frame.readU16LE(size - 4) == 0xffff)
                    result.addAll(K10Protocol.StreamParser().append(frame))
                at += size
            }
            buffer = buffer.copyOfRange(at, buffer.size)
            return result
        }
    }
}

/** Each transaction owns its reply. No unsolicited USB data is interpreted
 * as BLE audio, and a delayed reply cannot confirm a different address. */
internal fun matchesReply(request: ByteArray, expected: Int, reply: K10Protocol.DecodedFrame): Boolean {
    if (reply.cmd != expected) return false
    val data = reply.body
    return when (expected) {
        0x07bd -> request.size>=24 && data.size>=16 && data.copyOfRange(0,12).contentEquals(request.copyOfRange(8,20))
        0x07d5 -> request.size==28 && data.size==24 && data.readU32LE(0)==request.readU32LE(8)
        0x4b81 -> data.size>=8 && request.size>=16 && data.copyOfRange(0,4).contentEquals(request.copyOfRange(8,12))
        K10Protocol.REP_READ_FLASH -> data.size >= 8 && data.readU32LE(0) == request.readU32LE(8) &&
            data.readU16LE(4) == request.readU16LE(12) && data.size == 8 + data.readU16LE(4)
        K10Protocol.REP_WRITE_FLASH -> data.size == 4 && data.readU32LE(0) == request.readU32LE(8)
        Stock53.CMD_STATUS + 1 -> data.size == 96 && when(request.size) {
            12 -> data[3].toInt() and Stock53.STATUS_TAGS == 0 || data[19].toInt() == 0
            13 -> data[3].toInt() and Stock53.STATUS_TAGS != 0 && request[8] == data[19]
            else -> false
        }
        Stock53.CMD_PANEL + 1 -> data.size >= 4 && data[0] == request[12] && data[1] == request[13]
        else -> true
    }
}
