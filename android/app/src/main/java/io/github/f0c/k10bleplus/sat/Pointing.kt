// SPDX-License-Identifier: MIT
package io.github.f0c.k10bleplus.sat

import kotlin.math.*

data class Observer(val lat: Double, val lon: Double, val altitude: Double, val radio: Boolean)
internal data class Aim(val turn: Double, val tilt: Double, val error: Double) {
    val aligned get() = error <= 5.0
}

internal enum class Mount { SCREEN_TOP, REAR }
internal enum class PassPhase { RISE, LIVE, ENDED }

internal fun passPhase(pass: SatellitePass, now: Long, elevation: Double?): PassPhase = when {
    now < pass.aosMs -> PassPhase.RISE
    now > pass.losMs || elevation == null || elevation < 0 -> PassPhase.ENDED
    else -> PassPhase.LIVE
}

internal fun bearing(deg: Double) = (deg % 360 + 360) % 360
internal fun turnAngle(from: Double, to: Double) = bearing(to-from+180) - 180

internal fun aim(phone: SkyPoint, goal: SkyPoint): Aim {
    val turn = turnAngle(phone.azDeg,goal.azDeg)
    val a = Math.toRadians(phone.elDeg)
    val b = Math.toRadians(goal.elDeg)
    val dot = sin(a)*sin(b) + cos(a)*cos(b)*cos(Math.toRadians(turn))
    return Aim(turn, goal.elDeg-phone.elDeg, Math.toDegrees(acos(dot.coerceIn(-1.0,1.0))))
}

/** Matrix columns are the device axes expressed in local east, magnetic
 * north and up. Use the displayed screen's top edge, including landscape.
 * A rear-facing sightline is always -Z, regardless of screen rotation. */
internal class DirectionFilter {
    private var lastTime = 0L
    private var east = 0.0
    private var north = 0.0
    private var up = 0.0
    private var lastAzimuth = 0.0
    private var lastAxis = 0

    fun sample(matrix: FloatArray, rotation: Int, mount: Mount, declination: Double, timeNs: Long): SkyPoint? {
        val axis = if (mount == Mount.REAR) -3 else when (rotation) {
            1 -> 1
            2 -> -2
            3 -> -1
            else -> 2
        }
        val col = abs(axis)-1
        val sign = if (axis < 0) -1.0 else 1.0
        val x = matrix[col]*sign
        val y = matrix[3+col]*sign
        val z = matrix[6+col]*sign
        if (x*x+y*y+z*z !in 0.8..1.2 || !declination.isFinite()) return null
        val dt = timeNs-lastTime
        val alpha = if (axis != lastAxis || dt !in 1L..500_000_000L) 1.0
            else 1.0-exp(-dt/95_000_000.0)
        lastTime = timeNs
        lastAxis = axis
        east += alpha*(x-east)
        north += alpha*(y-north)
        up += alpha*(z-up)
        val horizontal = hypot(east,north)
        if (hypot(horizontal,up) < 0.2) return null
        // Azimuth is undefined when pointing straight up. Hold the last
        // compass heading while the sightline crosses the pole.
        if (horizontal > 0.035) lastAzimuth = bearing(Math.toDegrees(atan2(east,north)) + declination)
        return SkyPoint(lastAzimuth,Math.toDegrees(atan2(up,horizontal)))
    }
}
