// SPDX-License-Identifier: MIT
package io.github.f0c.k10bleplus.store

import io.github.f0c.k10bleplus.protocol.Stock53
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

/** All state belongs to the main dispatcher. The transport serializes individual
 * frames. Never cancel an accepted GATT write to make room for a newer target. */
internal class LiveTuner(
    private val scope: CoroutineScope,
    private val write: suspend (Target, () -> Boolean) -> Unit,
    private val read: suspend () -> Stock53.LiveStatus,
    private val keep: suspend () -> Boolean,
    private val apply: (Stock53.LiveStatus) -> Unit,
    private val lost: () -> Unit,
    private val report: (String) -> Unit,
    private val pause: suspend (Long) -> Unit = { delay(it) }
) {
    data class Target(val hz: Long, val side: Int, val tone: Int = 65535,
                      val mod: Int = 255, val bandwidth: Int = 255,
                      val squelch: Int? = null, val satellite: Boolean = false) {
        fun matches(status: Stock53.LiveStatus) = status.control == 1 &&
            status.activeSide == side && status.receiveSide == side &&
            status.sides[side].let {
                it.rxFreq10Hz * 10L == hz && (mod == 255 || mod == it.modulation.code) &&
                    (bandwidth == 255 || bandwidth == it.bandwidth.code) &&
                    (squelch == null || squelch == it.squelch)
            }
    }

    private data class Request(val target: Target, val step: Boolean, val result: (Boolean) -> Unit)
    private var queued: Request? = null
    private var worker: Job? = null
    private var heartbeat: Job? = null
    private var held: Target? = null
    private var missed = 0
    private val _pending = MutableStateFlow<Target?>(null)
    private val _confirmed = MutableStateFlow<Target?>(null)
    val pending = _pending.asStateFlow()
    val confirmed = _confirmed.asStateFlow()
    val active get() = pending.value != null || held != null || restoring
    val satellite get() = (pending.value ?: held)?.satellite == true
    var revision = 0L
        private set
    var restoring = false
        private set

    fun request(target: Target, step: Boolean = false, result: (Boolean) -> Unit = {}) {
        if (restoring) { result(false); return }
        revision++
        _pending.value = target
        queued?.result?.invoke(false)
        queued = Request(target, step, result)
        if (worker?.isActive != true) worker = scope.launch {
            while (queued != null) {
                if (queued?.step == true) pause(70)
                val req = queued ?: break
                queued = null
                val token = revision
                val ok = execute(req.target, token)
                if (revision == token) _pending.value = null
                req.result(ok && revision == token)
            }
        }
    }

    private fun startHeartbeat() {
        if (heartbeat?.isActive == true) return
        heartbeat = scope.launch {
            while (isActive) {
                pause(1000)
                val token = revision
                try {
                    // A negative reply is explicit. Silence alone proves nothing.
                    if (!keep() && isActive && token == revision && pending.value == null) {
                        release()
                        break
                    }
                    missed = 0
                } catch (e: CancellationException) { throw e }
                catch (_: Exception) {
                    if (++missed == 2) report("续期暂未确认，正在重试")
                }
            }
        }
    }

    private suspend fun execute(target: Target, token: Long): Boolean {
        val previous = held
        // A key or physical PTT can release the lease between two orbit
        // updates. Never reacquire it just because Doppler drifted again.
        if (target.satellite && previous?.satellite == true) {
            val current = try { read() }
            catch (e: CancellationException) { throw e }
            catch (_: Exception) { return false }
            if (token != revision) return false
            if (current.control != 1 || current.activeSide != previous.side ||
                current.receiveSide != previous.side) {
                release()
                apply(current)
                return false
            }
        }
        var failure: String? = null
        try {
            write(target) { token == revision }
        } catch (e: CancellationException) { throw e }
        catch (e: Exception) { failure = e.message ?: "未收到调频回执" }
        if (token != revision) return false
        // A lost 07D1 does not mean 07D0 was ignored. Check RAM before
        // deciding what happened. Never retransmit a stale frequency.
        held = target
        startHeartbeat()
        var status: Stock53.LiveStatus? = null
        for (attempt in 0..1) {
            if (attempt != 0) pause(150)
            if (token != revision) return false
            try { status = read() }
            catch (e: CancellationException) { throw e }
            catch (_: Exception) { status = null; continue }
            if (token != revision) return false
            if (target.matches(status)) {
                _confirmed.value = target
                apply(status)
                return true
            }
            // A delayed response to an earlier status query can arrive first.
            // Confirm any mismatch with another read, even after losing 07D1.
        }
        if (revision != token) return false
        if (status == null) {
            _confirmed.value = null
            report("调频尚未读回，正在核对手台状态")
        } else {
            if (previous?.matches(status) == true) {
                held = previous
                _confirmed.value = previous
            } else {
                clearLease()
                if (previous != null || failure == null) lost()
            }
            apply(status)
            report(failure ?: "手台未保持目标频率，已同步实际状态")
        }
        return false
    }

    fun accept(status: Stock53.LiveStatus, token: Long) {
        if (token != revision || pending.value != null || restoring) return
        held?.let {
            if (it.matches(status)) _confirmed.value = it else release()
        }
        apply(status)
    }

    private fun release() {
        clearLease()
        lost()
        report("手台已退出临时接收")
    }

    private fun clearLease() {
        heartbeat?.cancel()
        heartbeat = null
        held = null
        _confirmed.value = null
        missed = 0
    }

    fun reset() {
        revision++
        clearLease()
        restoring = false
        _pending.value = null
        val old = queued
        queued = null
        old?.result?.invoke(false)
    }

    suspend fun restore(reload: suspend () -> Unit) {
        if (restoring) return
        reset()
        val token = revision
        restoring = true
        try {
            try { reload() }
            catch (e: CancellationException) { throw e }
            catch (_: Exception) {
                // A missing reload ACK can be resolved by control == 0 below.
            }
            if (token != revision) return
            val status = read()
            if (token != revision) return
            apply(status)
            check(status.control == 0) { "手台尚未恢复原信道，请回主屏重试" }
        } finally {
            if (revision == token) restoring = false
        }
    }
}
