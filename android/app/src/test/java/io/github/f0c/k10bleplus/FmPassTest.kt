// SPDX-License-Identifier: MIT
package io.github.f0c.k10bleplus

import io.github.f0c.k10bleplus.sat.*
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test

class FmPassTest {
    private class Pass {
        val peak = 1798414610000L
        var now = peak - 51000
        var connected = true
        var busy = false
        var stops = 0
        var restores = 0
        val tunes = mutableListOf<Pair<Long,Int?>>()
        val changes = mutableListOf<Triple<Boolean,Boolean,Boolean>>()
        val tags = mutableListOf<String?>()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val tracker = SatelliteTracker(
            scope, true, {}, stopPhoneAudio = { stops++ },
            isConnected = { connected }, isBusy = { busy },
            getObserver = { Observer(31.2304, 121.4737, 50.0, false) },
            getAudioPrefs = { Triple(false, false, false) },
            applyAudioPrefs = { a,r,s -> changes.add(Triple(a,r,s)) },
            setAudioSatellite = { name,_ -> tags.add(name) },
            onLiveTune = { hz,sq,done -> tunes.add(hz to sq); done(true) },
            onReloadConfig = { restores++ }, onRecomputePasses = {},
            clock = { now }, elapsed = { now - peak + 60000 }
        )
        fun satellite(id: String) = SatelliteEngine.defaultCatalog.first { it.id == id }.copy(
            tle1="1 25544U 98067A   26360.60520992  .00005465  00000-0  10364-3 0  9997",
            tle2="2 25544  51.6323  67.7086 0006613 170.2665 189.8454 15.50006571601588")
        fun arm(id: String) {
            val sat = satellite(id)
            tracker.arm(SatellitePass(sat, peak-20000,peak,peak+20000,85.7,300.0,120.0,emptyList()))
        }
        fun advance(seconds: Int) {
            repeat(seconds) { now += 1000; tracker.tick() }
        }
    }

    private fun replay(block: Pass.() -> Unit) {
        val p = Pass()
        try { p.block() } finally { p.tracker.close(); p.scope.cancel() }
    }

    @Test fun fmWatchTunesWhileLeavingSquelchAndRecordingAlone() = replay {
        arm("iss-fm")
        assertEquals(0,stops)
        advance(1)
        assertTrue(tracker.fmTracking.value)
        advance(99)
        assertTrue(tunes.map { it.first }.distinct().size > 10)
        assertTrue(tunes.all { it.second == null })
        advance(1)
        assertFalse(tracker.tracking.value)
        assertFalse(tracker.fmTracking.value)
        assertEquals(1,stops)
        assertEquals(1,restores)
        assertTrue(changes.isEmpty() && tags.isEmpty())
    }

    @Test fun fmWaitsForAudioStopAndStillTracksAfterReconnect() = replay {
        tracker.setTarget(satellite("iss-fm"))
        busy = true
        tracker.setTracking(true)
        assertEquals(1,stops)
        assertTrue(tunes.isEmpty())
        busy = false
        advance(3)
        val before = tunes.size
        assertTrue(before > 0)
        connected = false
        tracker.disconnected()
        advance(4)
        assertTrue(tracker.fmTracking.value)
        assertEquals(before,tunes.size)
        connected = true
        advance(5)
        assertTrue(tunes.size > before)
        tracker.radioReleased()
        val after = tunes.size
        advance(10)
        assertFalse(tracker.fmTracking.value)
        assertEquals(after,tunes.size)
        assertTrue(changes.isEmpty() && tags.isEmpty())
    }

    @Test fun sstvWatchOnSameSpacecraftStillRecordsAndRestores() = replay {
        tracker.setTarget(satellite("iss-fm"))
        arm("iss-sstv-v")
        advance(1)
        assertFalse(tracker.fmTracking.value)
        assertEquals(0,stops)
        assertEquals(Triple(true,true,true),changes.single())
        assertEquals(0,tunes.first().second)
        assertTrue(tunes.first().first in 145790000L..145810000L)
        tracker.disarm()
        assertEquals(Triple(false,false,false),changes.last())
        assertEquals(2,tags.size)
        assertNull(tags.last())
        assertEquals(1,restores)
    }

    @Test fun cancelBeforePassDoesNotTouchAudio() = replay {
        arm("iss-fm")
        tracker.disarm()
        advance(5)
        assertEquals(0,stops)
        assertTrue(changes.isEmpty() && tags.isEmpty() && tunes.isEmpty())
        for (sat in SatelliteEngine.defaultCatalog) {
            assertEquals(sat.id, sat.id in setOf("iss-fm","so50","ao91","po101","lilacsat2","io86"), sat.isFm)
        }
    }
}
