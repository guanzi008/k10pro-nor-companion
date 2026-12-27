package io.github.f0c.k10bleplus

import io.github.f0c.k10bleplus.sat.*
import org.junit.Assert.*
import org.junit.Test

class SatellitePointingTest {
    // Cross-check against web/core/orbit.mjs (satellite.js), at the same WGS84 observer.
    @Test fun sgp4HighPasses() {
        fun check(id: Int, l1: String, l2: String, time: Long, az: Double, el: Double, hz: Int) {
            val sat = SatelliteEngine.defaultCatalog.first { it.noradId == id }.copy(tle1=l1, tle2=l2)
            val pos = checkNotNull(SatelliteEngine.lookAngle(sat,time,31.2304,121.4737))
            assertEquals(az, pos.azimuthDeg, 0.001)
            assertEquals(el, pos.elevationDeg, 0.001)
            assertEquals(hz.toDouble(),pos.dopplerDownlinkMHz(437.8)*1e6,110.0)
        }
        check(25544,"1 25544U 98067A   26360.60520992  .00005465  00000-0  10364-3 0  9997",
            "2 25544  51.6323  67.7086 0006613 170.2665 189.8454 15.50006571601588",
            1798414610000,342.327641,85.704974,437800690)
        check(43017,"1 43017U 17073E   26360.60041341  .00003997  00000-0  16623-3 0  9998",
            "2 43017  97.4411 223.8881 0144185  23.1719 337.5927 15.15309091494503",
            1798329800000,68.388547,64.588063,437799260)
        check(27607,"1 27607U 02058C   26360.31397326  .00000267  00000-0  49732-4 0  9992",
            "2 27607  64.5520 254.3899 0064285 226.6295 132.9446 14.83413155292954",
            1798377560000,243.056543,62.409375,437799950)
    }
}
