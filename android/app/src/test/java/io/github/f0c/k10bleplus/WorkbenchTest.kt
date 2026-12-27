// SPDX-License-Identifier: MIT
package io.github.f0c.k10bleplus

import io.github.f0c.k10bleplus.ble.CdcPort
import io.github.f0c.k10bleplus.ble.InstallerPort
import io.github.f0c.k10bleplus.sat.SatelliteEngine
import java.io.IOException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class WorkbenchTest {
    @Test fun spaceStationTrackMatchesIndependentPropagation() {
        val css=SatelliteEngine.defaultCatalog.single{it.noradId==48274}.copy(
            tle1="1 48274U 21035A   26361.07512919  .00008030  00000-0  10248-3 0  9997",
            tle2="2 48274  41.4678 229.7858 0005837 146.5480 213.5728 15.59473346323293")
        assertTrue(css.orbitOnly)
        assertTrue(css.isReceiveOnly)
        assertTrue(SatelliteEngine.defaultCatalog.filter{it.id.startsWith("iss-")}.all{!it.orbitOnly})
        val epoch=1798383600000L
        // satellite.js ECI -> WGS84, 2026-12-27 15:00 UTC.
        val point=checkNotNull(SatelliteEngine.subpoint(css,epoch))
        assertEquals(-20.243269,point.lat,0.001)
        assertEquals(109.852693,point.lon,0.001)
        assertEquals(391.54774,point.heightKm,0.05)
        val track=SatelliteEngine.groundTrack(css,epoch,epoch+7200000L)
        assertTrue(track.size>1)
        assertEquals(241,track.sumOf{it.size})
        assertTrue(track.all { seg->seg.zipWithNext().all{(a,b)->kotlin.math.abs(a.lon-b.lon)<=180}})
        val overhead=checkNotNull(SatelliteEngine.lookAngle(css,epoch,point.lat,point.lon,0.0))
        assertTrue(overhead.elevationDeg>89.9)
        assertNull(SatelliteEngine.subpoint(css.copy(tle2=""),epoch))
    }

    private class Usb : CdcPort {
        val written=mutableListOf<ByteArray>()
        var short=false
        override fun read(data:ByteArray,timeout:Int):Int {
            data[0]=42
            return 1
        }
        override fun write(data:ByteArray):Int {
            written.add(data)
            return if(short)data.size-1 else data.size
        }
        override fun close()=Unit
    }
    @Test fun bootAndApplicationCdcUseDifferentPacketRules()=runBlocking {
        val bus=Usb()
        val boot=InstallerPort(1,bus,true)
        val packet=ByteArray(280){it.toByte()}
        boot.write(ByteArray(28))
        boot.write(packet)
        assertEquals(listOf(28,64,64,64,64,24),bus.written.map{it.size})
        assertArrayEquals(packet,bus.written.drop(1).reduce{a,b->a+b})
        assertArrayEquals(byteArrayOf(42),boot.read())
        assertTrue(runCatching{boot.write(ByteArray(64))}.isFailure)
        val app=InstallerPort(2,bus,false)
        assertTrue(runCatching{app.write(packet)}.isFailure)
        bus.short=true
        assertTrue(runCatching{app.write(ByteArray(64))}.exceptionOrNull() is IOException)
        assertEquals(7,bus.written.size)
        app.stopped=true
        assertTrue(runCatching{app.read()}.isFailure)
        assertTrue(runCatching{app.write(ByteArray(1))}.isFailure)
        assertEquals(7,bus.written.size)
    }
}
