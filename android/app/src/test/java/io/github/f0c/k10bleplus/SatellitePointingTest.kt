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

    @Test fun northCrossingAndZenith() {
        assertEquals(2.0,turnAngle(359.0,1.0),1e-6)
        assertEquals(-2.0,turnAngle(1.0,359.0),1e-6)
        assertEquals(-90.0,turnAngle(135.0,45.0),1e-6)
        val pole = aim(SkyPoint(0.0,89.0),SkyPoint(180.0,89.0))
        assertEquals(2.0,pole.error,1e-6)
        assertTrue(pole.aligned)
        val down = aim(SkyPoint(350.0,35.0),SkyPoint(15.0,10.0))
        assertEquals(25.0,down.turn,1e-6)
        assertEquals(-25.0,down.tilt,1e-6)
        assertFalse(down.aligned)
        assertFalse(aim(SkyPoint(0.0,0.0),SkyPoint(4.0,4.0)).aligned)
    }

    @Test fun rotationAndMagneticCorrection() {
        val m = floatArrayOf(1f,0f,0f,0f,1f,0f,0f,0f,1f)
        val sensor = DirectionFilter()
        for (rotation in 0..3) {
            val phone = sensor.sample(m,rotation,Mount.SCREEN_TOP,-7.0,100L)!!
            assertEquals(bearing(rotation*90.0-7),phone.azDeg,1e-6)
            assertEquals(0.0,phone.elDeg,1e-6)
        }
        val tilted = floatArrayOf(1f,0f,0f,0f,0.8660254f,-0.5f,0f,0.5f,0.8660254f)
        assertEquals(30.0,sensor.sample(tilted,0,Mount.SCREEN_TOP,0.0,200L)!!.elDeg,0.0001)
        val rear = sensor.sample(tilted,1,Mount.REAR,2.0,300L)!!
        assertEquals(2.0,rear.azDeg,0.0001)
        assertEquals(-60.0,rear.elDeg,0.0001)
        assertNull(sensor.sample(FloatArray(9),0,Mount.SCREEN_TOP,0.0,400L))
    }

    @Test fun filteredHeadingCrossesNorthWithoutJump() {
        val sensor=DirectionFilter()
        fun matrix(east: Float) = floatArrayOf(1f,east,0f,0f,0.9998477f,0f,0f,0f,1f)
        sensor.sample(matrix(-0.01745f),0,Mount.SCREEN_TOP,0.0,1_000_000_000)
        val phone=sensor.sample(matrix(0.01745f),0,Mount.SCREEN_TOP,0.0,1_065_000_000)!!
        assertTrue(kotlin.math.abs(turnAngle(phone.azDeg,0.0))<0.1)
    }

    @Test fun selectedPassOnlyUsesLiveTargetInsideItsOwnWindow() {
        val pass=SatellitePass(SatelliteEngine.defaultCatalog.first(),1000,2000,3000,50.0,160.0,330.0,emptyList())
        assertEquals(PassPhase.RISE,passPhase(pass,900,12.0))
        assertEquals(PassPhase.LIVE,passPhase(pass,2000,50.0))
        assertEquals(PassPhase.ENDED,passPhase(pass,3100,42.0))
        assertEquals(PassPhase.ENDED,passPhase(pass,3000,-0.8))
        assertFalse(SatelliteEngine.isCurrent(pass.satellite,0))
    }
}
