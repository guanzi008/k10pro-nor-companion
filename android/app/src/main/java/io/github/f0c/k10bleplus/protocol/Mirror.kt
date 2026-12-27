// SPDX-License-Identifier: MIT
package io.github.f0c.k10bleplus.protocol

/** One panel transaction is either a read or exactly one physical key event. */
object Mirror {
    const val DIRECTORY = 8
    const val READ = 255
    const val PTT = 21
    const val DOWN = 0x51
    const val KEEP = 0x52
    const val UP = 0x53
    const val PROBE = 0xa5
    const val PHONE = 0x20

    fun request(token: Long, sequence: Int, page: Int, key: Int, action: Int): ByteArray {
        require(token in 1..0xffffffffL && page in 0..8)
        require(when (key) {
            READ -> action == 0 || (page == 8 && action == PROBE) || (page < 8 && action in 0x80..0x83)
            PTT -> page == 8 && action in DOWN..UP
            else -> page == 8 && (key in 0..18 || key in 23..25) && action in 0..1
        })
        val data = ByteArray(8) { (token ushr (it*8)).toByte() }
        data[4] = sequence.toByte()
        data[5] = page.toByte()
        data[6] = key.toByte()
        data[7] = action.toByte()
        return K10Protocol.packFrame(Stock53.CMD_PANEL,data)
    }

    fun reply(data: ByteArray, sequence: Int, page: Int, key: Int, action: Int): ByteArray {
        check(data.size >= 4 && data[0] == sequence.toByte() && data[1].toInt() == page) { "屏幕回执不匹配" }
        check(data[2].toInt() != 1) { "会话已变更，请重新连接手台" }
        val revision = data[3].toInt()
        val valid = when {
            page < 8 -> data[2].toInt() == 0 && ((revision == 1 && data.size == 132) ||
                (action in 0x80..0x83 && revision == 3 && data.size == 36))
            key == PTT -> revision == 2 && data.size == 20
            else -> data.size == 20 && (revision == 1 || (action == PROBE && revision == 2))
        }
        check(valid) { "屏幕数据不完整" }
        return data
    }

    /** Do not display a torn page when the LCD changes during a multipart read. */
    fun merge(screen: ByteArray, index: Int, page: ByteArray, digest: Int): Boolean {
        require(screen.size == 1024 && index in 0..7 && page.size == 128)
        if (K10Protocol.crc16_8408(page) != digest) return false
        page.copyInto(screen,index*128)
        return true
    }
}
