// SPDX-License-Identifier: MIT
package io.github.f0c.k10bleplus

import io.github.f0c.k10bleplus.protocol.*
import io.github.f0c.k10bleplus.sat.DopplerControl
import io.github.f0c.k10bleplus.store.LiveTuner
import io.github.f0c.k10bleplus.store.LiveTuner.Target
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import org.junit.Assert.*
import org.junit.Test

class LiveTunerTest {
    private val initial = Target(435_000_000, 0)
    private val target = Target(145_802_500, 1, satellite = true)
    private fun snapshot(t: Target, held: Boolean = true): Stock53.LiveStatus {
        val bytes = ByteArray(96)
        bytes[0] = 1
        bytes[1] = t.side.toByte()
        bytes[10] = bytes[1]
        bytes[11] = if (held) 1 else 0
        repeat(4) { bytes[32+32*t.side+it] = (t.hz/10 shr (it*8)).toByte() }
        return checkNotNull(Stock53.liveStatus(bytes))
    }

    @Test(timeout = 5000) fun burstStalePollLostAckAndTakeover() = runBlocking {
        val ack = CompletableDeferred<Unit>()
        val first = CompletableDeferred<Unit>()
        val ticks = Channel<Unit>(Channel.UNLIMITED)
        val writes = mutableListOf<Target>()
        val displayed = mutableListOf<Stock53.LiveStatus>()
        var lost = 0
        var beats = 0
        var reads = 0
        var released = false
        val tuner = LiveTuner(this, { t, allowed ->
            assertTrue(allowed())
            writes.add(t)
            if (writes.size == 1) { first.complete(Unit); ack.await() }
            else error("07D1 lost")
        }, {
            if (++reads == 1 || released) snapshot(initial, false) else snapshot(writes.last())
        }, {
            if (++beats == 1) error("one timeout")
            true
        }, displayed::add, { lost++ }, {}, { if (it == 1000L) ticks.receive() })
        val stale = tuner.revision
        tuner.request(target)
        first.await()
        val done = CompletableDeferred<Boolean>()
        repeat(50) { index ->
            tuner.request(target.copy(hz = target.hz + 2500L * (index+1)), true) {
                if (index == 49) done.complete(it)
            }
        }
        tuner.accept(snapshot(initial, false), stale)
        ack.complete(Unit)
        assertTrue(done.await())
        assertEquals(2, writes.size)
        assertEquals(target.hz+125000, writes.last().hz)
        tuner.accept(snapshot(initial,false), stale)
        assertTrue(writes.last().matches(displayed.single()))
        repeat(8) { ticks.send(Unit); yield() }
        assertEquals(8, beats)
        assertEquals(writes.last(), tuner.confirmed.value)
        released = true
        tuner.accept(snapshot(initial,false), tuner.revision)
        assertEquals(1, lost)
        assertFalse(tuner.active)
        assertEquals(0, displayed.last().control)
        assertEquals(2, writes.size)
    }

    @Test(timeout = 5000) fun restoreInvalidatesQueuedStepsAndIgnoresLateReplies() = runBlocking {
        val writing = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        var displayed = 0
        var writes = 0
        val tuner = LiveTuner(this, { _, allowed ->
            writes++
            writing.complete(Unit)
            release.await()
            assertFalse(allowed())
        }, { snapshot(initial, false) }, { true }, { displayed++ }, {}, {})
        tuner.request(target)
        writing.await()
        tuner.request(target.copy(hz=145_805_000))
        tuner.restore { error("lost restore ACK") }
        release.complete(Unit)
        yield()
        assertEquals(1, writes)
        assertEquals(1, displayed)
        assertFalse(tuner.active)
        assertNull(tuner.confirmed.value)
    }

    @Test(timeout = 5000) fun mismatchIsNotSuccessAndTimeoutDoesNotKillConfirmedLease() = runBlocking {
        var read = 0
        val done = CompletableDeferred<Boolean>()
        val tuner = LiveTuner(this, { _, _ -> }, {
            if (++read <= 2) error("status unavailable")
            snapshot(target)
        }, { true }, {}, {}, {}, { if (it == 1000L) awaitCancellation() })
        tuner.request(target) { done.complete(it) }
        assertFalse(done.await())
        assertTrue(tuner.active)
        assertNull(tuner.confirmed.value)
        assertEquals(target,tuner.unverified.value)
        tuner.accept(snapshot(target), tuner.revision)
        assertEquals(target, tuner.confirmed.value)
        val mismatch = CompletableDeferred<Boolean>()
        tuner.request(target.copy(hz=target.hz+1000)) { mismatch.complete(it) }
        assertFalse(mismatch.await())
        assertEquals(target, tuner.confirmed.value)
        assertFalse(target.matches(snapshot(target).copy(receiveSide=0)))
        tuner.reset()
    }

    @Test(timeout = 5000) fun physicalTakeoverBetweenDopplerUpdatesCannotBeOverwritten() = runBlocking {
        var writes = 0
        var lost = 0
        var state = snapshot(target)
        val tuner = LiveTuner(this, { _, _ -> writes++ }, { state }, { true }, {}, { lost++ }, {})
        val first = CompletableDeferred<Boolean>()
        tuner.request(target) { first.complete(it) }
        assertTrue(first.await())
        state = snapshot(initial, false)
        val next = CompletableDeferred<Boolean>()
        tuner.request(target.copy(hz = target.hz + 500)) { next.complete(it) }
        assertFalse(next.await())
        assertFalse(tuner.active)
        assertEquals(1, lost)
        assertEquals(1, writes)
    }

    @Test fun failedStepRetryWithoutDriftAndNoOldPassCompletion() {
        val gate = DopplerControl()
        val first = gate.begin(target.hz, 250, 0)!!
        assertNull(gate.begin(target.hz + 5000, 250, 3000))
        assertTrue(gate.finish(first, false))
        assertNull(gate.begin(target.hz, 250, 1999))
        val retry = gate.begin(target.hz, 250, 2000)!!
        assertTrue(gate.finish(retry, true))
        assertNull(gate.begin(target.hz + 240, 250, 4000))
        val next = gate.begin(target.hz + 250, 250, 4100)!!
        gate.reset()
        assertFalse(gate.finish(next, true))
        assertNotNull(gate.begin(target.hz + 250, 250, 4101))
    }
    @Test fun lateRepliesDoNotMatchNextQuery() {
        val first=Stock53.statusRequest(1,true)
        val next=Stock53.statusRequest(2,true)
        val reply=ByteArray(96)
        reply[3]=0x20
        reply[19]=first[8]
        val cmd=Stock53.CMD_STATUS+1
        val decoded=K10Protocol.DecodedFrame(cmd,96,reply,reply)
        assertTrue(matchesReply(first,cmd,decoded))
        assertFalse(matchesReply(next,cmd,decoded))
        assertFalse(matchesReply(K10Protocol.packFrame(Stock53.CMD_STATUS),cmd,decoded))
        reply[3]=0
        assertTrue(matchesReply(K10Protocol.packFrame(Stock53.CMD_STATUS),cmd,decoded))
        assertFalse(matchesReply(first,cmd,decoded))
    }

    @Test fun audioTruncationDoesNotObscureShortAcks() {
        for (n in listOf(165,229)) {
            val audio=K10Protocol.packFrame(K10Protocol.IND_ADPCM,ByteArray(n){17})
            for(cmd in listOf(K10Protocol.REP_LIVE_TUNE, K10Protocol.REP_RELOAD_CFG, Stock53.CMD_KEEP_TUNE+1)){
                val ack=K10Protocol.packFrame(cmd,ByteArray(2))
                for(cut in 1 until audio.size) {
                    val parser=K10Protocol.StreamParser(true)
                    assertTrue(parser.append(audio.copyOf(cut)).isEmpty())
                    assertEquals("cut $cut of $n",cmd,parser.append(ack).singleOrNull()?.cmd)
                }
            }
        }
    }

    @Test(timeout = 5000) fun explicitBusyCanRetryOnceButStalePollCannotRelease() = runBlocking {
        var writes=0
        var lost=0
        var actual=snapshot(initial,false)
        val shown=mutableListOf<Stock53.LiveStatus>()
        val tuner=LiveTuner(this,{t,_->
            if (++writes==1) throw TuneRejected(2,"busy")
            actual=snapshot(t)
        },{actual},{true},shown::add,{lost++},{},{ if(it==1000L)awaitCancellation() })
        val ok=CompletableDeferred<Boolean>()
        tuner.request(target){ok.complete(it)}
        assertTrue(ok.await())
        assertEquals(2,writes)
        assertFalse(tuner.accept(snapshot(initial,false),tuner.revision))
        assertEquals(target,tuner.confirmed.value)
        assertTrue(shown.all{target.matches(it)})
        assertEquals(0,lost)
        actual=snapshot(initial,false)
        tuner.accept(actual,tuner.revision)
        assertFalse(tuner.active)
        assertEquals(1,lost)
    }

    @Test(timeout = 5000) fun noRetryAfterRestoreDuringBusy() = runBlocking {
        val retry=CompletableDeferred<Unit>()
        val continueWrite=CompletableDeferred<Unit>()
        var writes=0
        val tuner=LiveTuner(this,{_,_->writes++;throw TuneRejected(2,"busy")},
            {snapshot(initial,false)},{true},{},{},{},{retry.complete(Unit);continueWrite.await()})
        tuner.request(target)
        retry.await()
        tuner.restore {}
        continueWrite.complete(Unit)
        yield()
        assertEquals(1,writes)
        assertFalse(tuner.active)
    }
}
