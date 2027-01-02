// SPDX-License-Identifier: MIT
package io.github.f0c.k10bleplus.protocol

import java.nio.CharBuffer
import java.nio.charset.CodingErrorAction

/** NOR records and live status of the Chinese 8.01.53 workbench firmware. */
object Stock53 {
    const val CHANNEL_COUNT = 999
    const val CHANNEL_BYTES = 64
    const val NAME_OFFSET = 24
    const val NAME_BYTES = 16
    private const val STATUS_NAME_BYTES = 10
    const val ATTRIBUTE_BASE = 0x11000L
    const val DISPLAY_BASE = 0x15000L
    const val SETTINGS_BASE = 0x13000L
    const val SETTINGS_BYTES = 0x128
    const val BAND_HEADER = 0x19000L
    const val CMD_PANEL = 0x07D8
    const val CMD_STATUS = 0x07B0
    const val STATUS_TAGS = 0x20
    fun statusRequest(sequence: Int, renew: Boolean): ByteArray {
        val id = (sequence and 0x7f) or (if (renew) 0x80 else 0)
        require(id != 0)
        return K10Protocol.packFrame(CMD_STATUS,byteArrayOf(id.toByte()))
    }
    const val CMD_FREQUENCIES = 0x07DA
    const val CMD_KEEP_TUNE = 0x07B4
    const val CMD_SHORTWAVE = 0x07D6

    private val gb2312 = charset("GB2312")
    private val bandRanges = listOf(
        2500000L..7600000L, 10800000L..13599990L, 13600000L..17399990L,
        17400000L..34999990L, 35000000L..39999990L,
        40000000L..46999990L, 47000000L..58000000L
    )

    fun channelAddress(index: Int): Long {
        require(index in 0 until CHANNEL_COUNT)
        return index * CHANNEL_BYTES.toLong()
    }

    internal fun ByteArray.u8(at: Int): Int = this[at].toInt() and 255

    fun decodeName(raw: ByteArray, at: Int, bytes: Int): String {
        val end = (at until at + bytes).firstOrNull { raw.u8(it) == 0 || raw.u8(it) == 255 } ?: (at + bytes)
        // A ten-byte status prefix can end halfway through a Chinese glyph.
        var i = at
        while (i < end) {
            if (raw.u8(i) in 0xa1..0xf7) {
                if (i+1 == end) break
                if (raw.u8(i+1) in 0xa1..0xfe) i++
            }
            i++
        }
        return raw.copyOfRange(at, i).toString(gb2312).trimEnd()
    }

    fun nameBytes(value: String, limit: Int): ByteArray {
        require(value.none { it.isISOControl() }) { "名称包含控制字符" }
        val encoded = try {
            gb2312.newEncoder().onUnmappableCharacter(CodingErrorAction.REPORT)
                .onMalformedInput(CodingErrorAction.REPORT).encode(CharBuffer.wrap(value))
        } catch (_: java.nio.charset.CharacterCodingException) {
            throw IllegalArgumentException("名称须使用 GB2312 中文、英文或数字")
        }
        require(encoded.remaining() <= limit) { "名称最多 $limit 字节" }
        return ByteArray(limit).also { encoded.get(it, 0, encoded.remaining()) }
    }

    data class ChannelRecord(val raw: ByteArray, val attribute: Int) {
        init { require(raw.size == CHANNEL_BYTES) }

        fun decode(index: Int): K10Channel {
            val frequency = raw.readU32LE(0)
            if (attribute == 255 || frequency == 0L || frequency == 0xFFFFFFFFL)
                return K10Channel.empty(index)
            val rxType = raw.u8(10)
            val txType = raw.u8(11)
            val rxCode = raw.readU32LE(0x28).toInt()
            val txCode = raw.readU32LE(0x2c).toInt()
            return K10Channel(
                index = index, rxFreq10Hz = frequency, txOffset10Hz = raw.readU32LE(4),
                offsetDir = K10OffsetDirection.fromCode(raw.u8(12)),
                txPower = K10TxPower.fromFirmwareCode(raw.u8(16)),
                bandwidth = K10Bandwidth.fromCode(raw.u8(13)),
                modulation = K10Modulation.fromCode(raw.u8(21)),
                stepIndex = raw.u8(14), busyLock = raw.u8(17) == 1,
                freqReverse = raw.u8(18) == 1,
                rxCtcssTenths = if (rxType == 1) rxCode else 0,
                txCtcssTenths = if (txType == 1) txCode else 0,
                rxDcsType = rxType.takeIf { it in 2..3 } ?: 0,
                rxDcsCode = if (rxType in 2..3) rxCode else 0,
                txDcsType = txType.takeIf { it in 2..3 } ?: 0,
                txDcsCode = if (txType in 2..3) txCode else 0,
                scanlistMask = raw.u8(22), pttId = raw.u8(20), squelch = raw.u8(23).coerceIn(0, 9),
                aprs = raw.u8(61) == 1, name = decodeName(raw, NAME_OFFSET, NAME_BYTES)
            )
        }

        fun patch(edited: K10Channel, band: Int): ChannelRecord {
            val previous = decode(edited.index)
            if (edited.isEmpty) return ChannelRecord(raw, 255)
            val new = previous.isEmpty
            val output = if (new) ByteArray(CHANNEL_BYTES) else raw.copyOf()
            if (new || previous.rxFreq10Hz != edited.rxFreq10Hz) output.u32(0, edited.rxFreq10Hz)
            if (new || previous.txOffset10Hz != edited.txOffset10Hz ||
                previous.offsetDir != edited.offsetDir || previous.rxFreq10Hz != edited.rxFreq10Hz) {
                require(edited.txOffset10Hz in 0..99999999L) { "频差超出原厂范围" }
                val tx = edited.rxFreq10Hz + when (edited.offsetDir) {
                    K10OffsetDirection.NONE -> 0L
                    K10OffsetDirection.PLUS -> edited.txOffset10Hz
                    K10OffsetDirection.MINUS -> -edited.txOffset10Hz
                }
                require(bandRanges.any { tx in it }) { "收发频率组合超出原厂范围" }
                output.u32(4, edited.txOffset10Hz)
                output[12] = edited.offsetDir.code.toByte()
            }
            if (new || previous.name != edited.name) nameBytes(edited.name, NAME_BYTES).copyInto(output, NAME_OFFSET)
            if (new || previous.bandwidth != edited.bandwidth) output[13] = edited.bandwidth.code.toByte()
            if (new || previous.stepIndex != edited.stepIndex) output[14] = edited.stepIndex.coerceIn(0, 12).toByte()
            if (new || previous.txPower != edited.txPower) output[16] = edited.txPower.firmwareCode.toByte()
            if (new || previous.busyLock != edited.busyLock) output[17] = edited.busyLock.byte()
            if (new || previous.freqReverse != edited.freqReverse) output[18] = edited.freqReverse.byte()
            if (new || previous.modulation != edited.modulation) output[21] = edited.modulation.code.toByte()
            if (new) output[22] = 0xFF.toByte()
            if (new || previous.squelch != edited.squelch) output[23] = edited.squelch.coerceIn(0, 9).toByte()
            if (new || previous.aprs != edited.aprs) output[61] = edited.aprs.byte()
            if (new || previous.rxCtcssTenths != edited.rxCtcssTenths ||
                previous.rxDcsType != edited.rxDcsType || previous.rxDcsCode != edited.rxDcsCode)
                writeTone(output, true, edited.rxCtcssTenths, edited.rxDcsType, edited.rxDcsCode)
            if (new || previous.txCtcssTenths != edited.txCtcssTenths ||
                previous.txDcsType != edited.txDcsType || previous.txDcsCode != edited.txDcsCode)
                writeTone(output, false, edited.txCtcssTenths, edited.txDcsType, edited.txDcsCode)
            return ChannelRecord(output, (if (new) 0 else attribute and 0xF0) or band)
        }

        private fun writeTone(raw: ByteArray, rx: Boolean, ctcss: Int, dcsType: Int, dcs: Int) {
            require(ctcss == 0 || ctcss in 670..2541) { "模拟亚音须在 67.0–254.1 Hz" }
            val kind = if (ctcss > 0) 1 else dcsType.takeIf { it in 2..3 } ?: 0
            raw[if (rx) 10 else 11] = kind.toByte()
            raw.u32(if (rx) 0x28 else 0x2c, when (kind) { 1 -> ctcss; 2, 3 -> dcs; else -> 0 }.toLong())
        }
    }

    fun canWrite(address: Long, size: Int): Boolean =
        (size == CHANNEL_BYTES && address >= 0 && address % CHANNEL_BYTES == 0L &&
            address <= channelAddress(CHANNEL_COUNT - 1)) ||
            (size == 1 && (address in ATTRIBUTE_BASE until ATTRIBUTE_BASE + CHANNEL_COUNT ||
                address in listOf(0x1300CL, 0x13010L, 0x1301BL, 0x13027L))) ||
            (size == 16 && address in listOf(0x130F8L, 0x13108L))

    private fun Boolean.byte(): Byte = if (this) 1 else 0
    private fun ByteArray.u32(at: Int, value: Long) {
        for (byte in 0..3) this[at + byte] = (value ushr (byte * 8)).toByte()
    }

    /** Match existing RX limits, including a selected stock custom group. */
    fun bandIndex(frequency: Long, custom: ByteArray?): Int {
        if (custom == null) return bandRanges.indexOfFirst { frequency in it }.also {
            require(it >= 0) { "接收频率超出原厂范围" }
        }
        require(custom.size >= 0x4c)
        val fallback = if ((0..6).all { custom.u8(it) == 0 }) 5 else -1
        for ((band, stock) in bandRanges.withIndex()) {
            val start = custom.readU32LE(0x10 + band * 4).takeIf { it in stock } ?: stock.first
            val end = custom.readU32LE(0x30 + band * 4).takeIf { it in stock } ?: stock.last
            val range = if (start < end) start..end else stock
            if (frequency in range) {
                require(custom.u8(band) != 0 || band == fallback) { "手台未启用该频段的接收" }
                return band
            }
        }
        throw IllegalArgumentException("接收频率超出手台当前频段范围")
    }

    data class Gps(val latitude: Double, val longitude: Double, val altitude: Int?)

    // CPS bookmarks describe the last saved MR/VFO selection, not live RAM.
    fun displayAddress(index: Int, side: Int): Long? {
        require(side in 0..1)
        return when (index) {
            in 0 until CHANNEL_COUNT -> channelAddress(index)
            in CHANNEL_COUNT until CHANNEL_COUNT + 7 ->
                0x10000L + ((index - CHANNEL_COUNT) * 2 + side) * CHANNEL_BYTES
            else -> null // Weather and unused slots are not VFO records.
        }
    }

    fun savedDisplayChannel(index: Int, record: ByteArray, attribute: Int): K10Channel? {
        val ch = ChannelRecord(record, attribute).decode(index)
        if (ch.isEmpty) return null
        val frequency = ch.rxFreq10Hz + if (!ch.freqReverse) 0L else when (ch.offsetDir) {
            K10OffsetDirection.PLUS -> ch.txOffset10Hz
            K10OffsetDirection.MINUS -> -ch.txOffset10Hz
            else -> 0L
        }
        if (frequency !in 2_500_000L..58_000_000L) return null
        return ch.copy(rxFreq10Hz = frequency, name = if (index < CHANNEL_COUNT) ch.name else "")
    }

    data class FrequencyPair(val mainB: Boolean, val sides: List<K10Channel>)

    fun frequencies(body: ByteArray): FrequencyPair? {
        if (body.size != 8) return null
        val words = listOf(body.readU32LE(0), body.readU32LE(4))
        if ((words[0] xor words[1]) and 0x80000000L == 0L) return null
        val sides = words.map { word ->
            val frequency = word and 0x3fffffffL
            if (frequency != 0L && frequency !in 2_500_000L..58_000_000L) return null
            K10Channel(index = if (word and 0x40000000L != 0L) CHANNEL_COUNT else -1,
                rxFreq10Hz = frequency)
        }
        return if (sides.all { it.isEmpty }) null else FrequencyPair(words[1] and 0x80000000L != 0L, sides)
    }

    data class Gauge(val level: Int, val centivolts: Int?, val dualWatch: Boolean) {
        val bars: Int get() = level.coerceAtMost(5)
    }

    fun gauge(body: ByteArray): Gauge? {
        if (body.size != 96 || body.u8(90) != 0xb7 || body.u8(91) > 6) return null
        return Gauge(body.u8(91), body.readU16LE(92).takeIf { it in 400..1000 }, body.u8(94) in 1..2)
    }

    fun sideRequest(session: Long, side: Int, sequence: Int): ByteArray {
        require(side in 0..1)
        val data = ByteArray(8)
        data.u32(0, session)
        data[4] = sequence.toByte()
        data[5] = 8
        data[6] = 10
        data[7] = (0x40 + side).toByte()
        return K10Protocol.packFrame(CMD_PANEL, data)
    }

    data class LiveStatus(
        val activeSide: Int, val receiveSide: Int, val reportMode: Int, val control: Int,
        val battery: Int, val rssi: Int, val noise: Int, val glitch: Int,
        val audio: Boolean, val gpsEnabled: Boolean, val gps: Gps?, val sides: List<K10Channel>, val gauge: Gauge? = null,
        val bleAudio: BleAudio? = null, val passCapable: Boolean = false, val cacheSlices: Boolean = false
    )

    data class BleAudio(val capturing: Boolean, val frameBytes: Int, val attempted: Int)

    fun liveStatus(body: ByteArray): LiveStatus? {
        if (body.size != 96 || body.u8(0) != 1 || body.u8(1) > 1 || body.u8(10) > 1) return null
        val flags = body.u8(3)
        val dimension = (flags ushr 2) and 3
        val lat = coordinate(body.readU32LE(20), body.u8(16), false)
        val lon = coordinate(body.readU32LE(24), body.u8(17), true)
        val gps = if ((flags and 3) == 3 && dimension >= 2 && lat != null && lon != null)
            Gps(lat, lon, body.readU32LE(28).toInt().takeIf { dimension == 3 }) else null
        return LiveStatus(
            body.u8(1), body.u8(10), body.u8(2), body.u8(11),
            body.readU16LE(4), body.readU16LE(6), body.u8(8), body.u8(9),
            (flags and 16) != 0, (flags and 1) != 0, gps,
            listOf(32, 64).map { at ->
                val mode = body.u8(at + 15)
                val reverse = (mode and 2) != 0
                val rx = body.readU32LE(at + if (reverse) 4 else 0)
                val tx = body.readU32LE(at + if (reverse) 0 else 4)
                K10Channel(
                    index = if ((mode and 1) != 0) CHANNEL_COUNT else body.readU16LE(at + 8),
                    rxFreq10Hz = rx, txOffset10Hz = kotlin.math.abs(tx - rx),
                    offsetDir = when { tx > rx -> K10OffsetDirection.PLUS; tx < rx -> K10OffsetDirection.MINUS; else -> K10OffsetDirection.NONE },
                    modulation = K10Modulation.fromCode(body.u8(at + 10)),
                    bandwidth = K10Bandwidth.fromCode(body.u8(at + 11)),
                    txPower = K10TxPower.fromFirmwareCode(body.u8(at + 12)),
                    squelch = body.u8(at + 13), aprs = body.u8(at + 14) == 1,
                    freqReverse = reverse, name = decodeName(body, at + 16, STATUS_NAME_BYTES)
                )
            }, gauge(body),
            if (body.u8(95) == 0x38 && body.u8(59) == 0x80)
                BleAudio(body.u8(60) == 1, body.u8(61), body.readU16LE(62)) else null, (flags and 64)!=0, (flags and 0xc0)==0xc0
        )
    }

    // 07B1's remaining six bytes contain audio and battery telemetry. Only
    // request the full NOR field for memory channels with an unterminated prefix.
    fun namePrefix(body: ByteArray, side: Int): ByteArray? {
        require(body.size == 96 && side in 0..1)
        val at = 32 + side*32
        if (body.u8(at+15) and 1 != 0 || body.readU16LE(at+8) >= CHANNEL_COUNT) return null
        val prefix = body.copyOfRange(at+16, at+16+STATUS_NAME_BYTES)
        return prefix.takeIf { bytes -> bytes.none { it.toInt() == 0 || it.toInt() == -1 } }
    }

    private fun coordinate(packed: Long, direction: Int, lon: Boolean): Double? {
        val degrees = packed / 1000000
        val minutes = packed % 1000000
        val limit = if (lon) 180L else 90L
        if (degrees > limit || (degrees == limit && minutes > 0) || minutes >= 600000) return null
        val sign = when (direction) {
            if (lon) 'E'.code else 'N'.code -> 1
            if (lon) 'W'.code else 'S'.code -> -1
            else -> return null
        }
        return sign * (degrees + minutes / 600000.0)
    }

    fun aprsHistory(nor: ByteArray, device: String): List<AprsPacket> {
        val slotSize = K10MemoryMap.APRS_LOG_SLOT_SIZE
        val entries = mutableListOf<Pair<Long, AprsPacket>>()
        for (at in 0 until nor.size - slotSize + 1 step slotSize) {
            val sequence = nor.readU32LE(at)
            if (sequence == 0xFFFFFFFFL) continue
            val clock = nor.readU32LE(at + 4)
            val start = at + 24
            val end = (start + 16 until at + slotSize).firstOrNull { nor[it].toInt() == 0 }
                ?: (at + slotSize)
            val frame = nor.copyOfRange(start, end)
            val packet = Ax25Aprs.decodeAX25(frame, AprsDirection.RX) ?: continue
            // The stock CPS time sync writes UTC seconds to the RTC.
            val timestamp = clock.takeUnless { it == 0xFFFFFFFFL } ?: 0L
            val id = "$device:$sequence:$clock:${frame.contentHashCode()}"
            entries.add(sequence to packet.copy(id = id, timestampMs = 1000L * timestamp))
        }
        return entries.sortedByDescending { it.first }.map { it.second }
    }

    fun readGeneral(raw: ByteArray): K10StockSettings {
        require(raw.size == SETTINGS_BYTES)
        return K10StockSettings(
            mainVfoB = raw.u8(0) == 1, channelDisplayMode = raw.u8(9).coerceIn(0, 3),
            dualWatch = raw.u8(12) in 1..2, keyBeep = raw.u8(16) == 1,
            tailEliminate = raw.u8(27) == 1, gpsEnable = raw.u8(39) == 1,
            bleEnable = raw.u8(28) == 1, backlightSec = raw.u8(13),
            bootMsgLine1 = decodeName(raw, 0xf8, 16), bootMsgLine2 = decodeName(raw, 0x108, 16),
            rawBytes = raw.copyOf()
        )
    }

    fun patchGeneral(current: ByteArray, edited: K10StockSettings): ByteArray {
        val base = readGeneral(current)
        return current.copyOf().apply {
            if (edited.dualWatch != base.dualWatch) this[12] = edited.dualWatch.byte()
            if (edited.keyBeep != base.keyBeep) this[16] = edited.keyBeep.byte()
            if (edited.tailEliminate != base.tailEliminate) this[27] = edited.tailEliminate.byte()
            if (edited.gpsEnable != base.gpsEnable) this[39] = edited.gpsEnable.byte()
            if (edited.bootMsgLine1 != base.bootMsgLine1) nameBytes(edited.bootMsgLine1, 16).copyInto(this, 0xf8)
            if (edited.bootMsgLine2 != base.bootMsgLine2) nameBytes(edited.bootMsgLine2, 16).copyInto(this, 0x108)
        }
    }

    data class ShortwaveState(val present: Boolean, val active: Boolean, val mode: Int, val hz: Long,
                              val bfo: Int, val bandwidth: Int, val agc: Int, val volume: Int,
                              val rssi: Int, val snr: Int)

    fun shortwave(body: ByteArray): ShortwaveState {
        require(body.size == 16) { "短波回复长度不符" }
        check(body.u8(0)<=1){when(body.u8(0)){
            2 -> "频段或参数无效。边带模式请使用短波频段"
            3 -> "手台忙，请退出菜单、扫描或机身收音，待接收结束后重试"
            else -> commandError(body.u8(0))
        }}
        return ShortwaveState(body.u8(14) == 1, body.u8(1) == 1, body.u8(2), body.readU32LE(4),
            body.readS16LE(8), body.u8(3), body.u8(10), body.u8(11), body.u8(12), body.u8(13))
    }

    fun commandError(code: Int): String = when (code) {
        1 -> "手台拒绝参数或频率不在接收范围"
        2, 3 -> "请在手台退出发射、扫描、双守候或插件后重试"
        4 -> "短波芯片读回失败"
        5 -> "手台当前短波硬件或固件不支持此选项"
        else -> "手台返回错误 $code"
    }
}

/** Explicit negative Tune reply. Link errors never qualify for a retry. */
internal class TuneRejected(val status: Int, message: String) : IllegalStateException(message)
