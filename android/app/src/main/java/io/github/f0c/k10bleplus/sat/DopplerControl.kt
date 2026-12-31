// SPDX-License-Identifier: MIT
package io.github.f0c.k10bleplus.sat

/** Only a verified frequency sets the reference for the next Doppler step. */
internal class DopplerControl {
    class Attempt(val hz: Long)
    private var pending: Attempt? = null
    private var confirmed: Long? = null
    private var nextMs = 0L

    fun begin(hz: Long, threshold: Long, elapsedMs: Long): Attempt? {
        if (pending != null) return null
        if (threshold > 0 && (elapsedMs < nextMs ||
                confirmed?.let { kotlin.math.abs(hz - it) < threshold } == true)) return null
        nextMs = elapsedMs + 2000
        return Attempt(hz).also { pending = it }
    }

    fun finish(attempt: Attempt, ok: Boolean): Boolean {
        if (attempt !== pending) return false
        pending = null
        confirmed = if (ok) attempt.hz else null
        return true
    }

    fun reset() {
        confirmed = null
        pending = null
        nextMs = 0
    }
}
