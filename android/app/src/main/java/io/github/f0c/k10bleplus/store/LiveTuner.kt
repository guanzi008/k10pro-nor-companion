// SPDX-License-Identifier: MIT
package io.github.f0c.k10bleplus.store

import io.github.f0c.k10bleplus.protocol.Stock53
import io.github.f0c.k10bleplus.protocol.TuneRejected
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
    // A write may already have taken effect when both status replies are
    // lost. Keep its step base distinct from the last observed frequency.
    private val _unverified = MutableStateFlow<Target?>(null)
    val unverified = _unverified.asStateFlow()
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
            if (!previous.matches(current)) {
                release()
                apply(current)
                return false
            }
        }
        var failure: String? = null
        for (attempt in 0..1) {
            if (token != revision) return false
            try {
                write(target) { token == revision }
                break
            } catch (e: CancellationException) { throw e }
            catch (e: TuneRejected) {
                // Only retry an explicit BUSY. Never repeat an ambiguous
                // write, nor reclaim control after a local release.
                if (e.status != 2 || attempt != 0 || token != revision) {
                    if (token == revision) report(e.message ?: "手台未接受调频")
                    return false
                }
                pause(160)
                if (token != revision) return false
                val state = try { read() }
                catch (cancel: CancellationException) { throw cancel }
                catch (_: Exception) { null }
                if (token != revision) return false
                if (state == null || (previous == null && state.control != 0) ||
                    (previous != null && !previous.matches(state))) {
                    if (state != null && previous != null && state.control != 1) {
                        release()
                        apply(state)
                    } else report("手台忙，未重复调频")
                    return false
                }
            } catch (e: Exception) {
                failure = e.message ?: "未收到调频回执"
                break
            }
        }
        if (token != revision) return false
        // A lost 07D1 does not mean 07D0 was ignored. Check RAM before
        // deciding what happened. Never retransmit a stale frequency.
        held = target
        _unverified.value = target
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
                confirm(target)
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
                confirm(previous)
            } else {
                clearLease()
                if (previous != null || failure == null) lost()
            }
            apply(status)
            report(failure ?: "手台未保持目标频率，已同步实际状态")
        }
        return false
    }

    private fun confirm(target: Target) {
        _confirmed.value = target
        _unverified.value = null
    }

    // An out-of-order old 07B1 must not kill the heartbeat. Older firmware
    // has no sequence field, so verify an unexpected release with a fresh read.
    suspend fun accept(status: Stock53.LiveStatus, token: Long): Boolean {
        fun current() = token == revision && pending.value == null && !restoring
        if (!current()) return false
        val target = held
        if (target != null && !target.matches(status)) {
            val fresh = try { read() }
            catch (e: CancellationException) { throw e }
            catch (_: Exception) { return false }
            if (!current() || held !== target) return false
            if (target.matches(fresh)) confirm(target) else release()
            apply(fresh)
            return false // the caller must not use stale audio flags
        }
        if (target != null) confirm(target)
        apply(status)
        return true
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
        _unverified.value = null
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
