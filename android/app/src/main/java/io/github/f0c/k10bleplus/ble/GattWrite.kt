// SPDX-License-Identifier: MIT
package io.github.f0c.k10bleplus.ble

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull

/** GATT write completed but the matching application reply never arrived. */
internal class GattReplyTimeout(cmd: Int) :
    IllegalStateException("等待手台回复超时（0x${cmd.toString(16)}）")

/** Only a synchronous rejection can be retried. After Android accepted a
 * write, a missing callback leaves the ATT queue in an unknown state. */
internal class GattWriteFailure(message: String) : IllegalStateException(message)

internal suspend fun writeGattPart(
    ack: CompletableDeferred<Int>?,
    timeoutMs: Long = 2500L,
    submit: () -> Int
) {
    // BluetoothStatusCodes.ERROR_GATT_WRITE_REQUEST_BUSY (API 33).
    val backoff = longArrayOf(60, 140, 300)
    var attempts = 0
    while (true) {
        val result = submit()
        if (result == 0) break
        if (result != 201 || attempts == backoff.size)
            throw GattWriteFailure("FFF2 写入提交失败（$result）")
        delay(backoff[attempts++])
    }
    if (ack != null) {
        val status = withTimeoutOrNull(timeoutMs) { ack.await() }
            ?: throw GattWriteFailure("FFF2 写入未获蓝牙回执")
        if (status != 0) throw GattWriteFailure("FFF2 写入失败（$status）")
    }
}
