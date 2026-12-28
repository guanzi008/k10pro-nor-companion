// SPDX-License-Identifier: MIT
package io.github.f0c.k10bleplus.store

import android.os.SystemClock
import io.github.f0c.k10bleplus.audio.K10AudioEngine
import io.github.f0c.k10bleplus.ble.K10BleManager
import io.github.f0c.k10bleplus.protocol.Stock53
import io.github.f0c.k10bleplus.protocol.Mirror
import io.github.f0c.k10bleplus.protocol.readU16LE
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

data class MirrorState(
    val screen: ByteArray? = null,
    val note: String = "正在读取屏幕…",
    val canTalk: Boolean = false,
    val talking: Boolean = false,
    val listening: Boolean = false,
    val switching: Boolean = false,
    val failed: Boolean = false,
    val frameMs: Long = 0,
    val fps: Float = 0f,
    val meter: Stock53.LiveStatus? = null,
    val meterLate:Boolean=false,
    val sampledAt:Long=0,
    val carrier:Boolean=false,
    val releaseId: Int = 0
)

/** Main-thread, one command at a time. A finger release preempts the
 * next page. An interrupted DOWN is never sent a second time. */
class MirrorController(
    private val scope: CoroutineScope,
    private val radio: K10BleManager,
    private val audio: K10AudioEngine
) {
    private val state = MutableStateFlow(MirrorState())
    val display = state.asStateFlow()
    private var worker: Job? = null
    private var current: Session? = null
    val active get() = worker?.isActive == true
    val permitsRelay get() = !active || current?.let {
        !it.closed && it.ready && !it.held && !it.sent && !it.wantAudio && !it.listening &&
            it.keys.isEmpty() && it.now()>=it.keyAt && !state.value.switching
    }==true
    var sendingPacket=false
        set(value){field=value;current?.wake?.trySend(Unit)}

    private var resumeAddress:String?=null
    private var resumeUntil=0L
    fun disconnected(retrying:Boolean){
        val old=current
        if(!retrying)resumeAddress=null
        else if(old!=null && old.listening && old.wantAudio && !old.closed && !old.held && !old.sent){
            resumeAddress=radio.lastDeviceAddress.value
            resumeUntil=SystemClock.elapsedRealtime()+60000
        }
        old?.close()
    }
    fun enter(): () -> Unit {
        val previous = worker
        current?.close()
        val next = Session(radio.linkGeneration)
        next.recover=!radio.isUsb && resumeAddress==radio.lastDeviceAddress.value &&
            SystemClock.elapsedRealtime()<resumeUntil
        resumeAddress=null
        current = next
        state.value = MirrorState()
        worker = scope.launch {
            previous?.join()
            if (current === next && next.connected()) next.run()
        }
        return { next.close() }
    }

    var frameRate = 4
    var sampleMeters = true
        set(value){
            field=value
            current?.let { it.nextMeter=0;it.wake.trySend(Unit) }
        }
    var onMeters:((Stock53.LiveStatus)->Unit)?=null
    var paused = false
        set(value) {
            field=value
            current?.wake?.trySend(Unit)
        }
    fun snapshot() { current?.let { it.single=true; it.wake.trySend(Unit) } }
    suspend fun stopAndJoin() { current?.close(); worker?.join() }
    fun exit() { resumeAddress=null; current?.close() }
    fun listen(on: Boolean) { current?.listen(on) }
    fun key(code: Int, long: Boolean) { current?.key(code,long) }
    fun talk(pressed: Boolean) { current?.talk(pressed) }

    private inner class Session(val token: Long) {
        val screen = ByteArray(1024)
        val hashes = IntArray(8) { -1 }
        val keys = ArrayDeque<Pair<Int,Int>>()
        val wake = Channel<Unit>(Channel.CONFLATED)
        var closed = false
        var held = false
        var sent = false
        var ready = false
        var single = false
        var nextMeter = 0L
        var recover=false
        var wantAudio = false
        var listening = false
        var holdAt = 0L
        var keyAt = 0L
        var nextCheck = 0L
        var nextKeep = 0L
        var shortPages = false
        var playbackErrors = 0L
        var nextStart = 0L

        fun connected() = radio.linkGeneration == token && radio.canReadStock
        fun update(block: (MirrorState) -> MirrorState) {
            if (current === this && !closed) state.value = block(state.value)
        }
        fun close() {
            closed = true
            held = false
            keys.clear()
            wake.trySend(Unit)
        }
        fun key(code: Int, long: Boolean) {
            if (ready && !closed && !held && !sent && keys.size < 8) {
                keys.addLast(code to if (long) 1 else 0)
                wake.trySend(Unit)
            }
        }
        fun listen(on: Boolean) {
            if (!ready || held || sent || closed || sendingPacket || state.value.switching) return
            wantAudio = on
            wake.trySend(Unit)
        }
        fun talk(down: Boolean) {
            if (down && (sendingPacket || !ready || !state.value.canTalk || closed || sent || held ||
                        state.value.switching || keys.isNotEmpty() || now() < keyAt)) return
            held = down
            if (!down) update { it.copy(talking=false) }
            wake.trySend(Unit)
        }
        fun now() = SystemClock.elapsedRealtime()
        fun urgent() = sendingPacket || closed || !connected() || (sent && (!held || now() >= holdAt)) ||
            (held && !sent) || (!held && keys.isNotEmpty() && now() >= keyAt)

        suspend fun audioChange(on: Boolean) {
            update { it.copy(switching=true) }
            if (on) {
                if (audio.wanted.value) {
                    wantAudio=false
                    update { it.copy(note="请先在电台页关闭接收音频", switching=false) }
                    return
                }
                playbackErrors = audio.playbackErrors.value.toLong()
                audio.mirrorPlayback(true)
            }
            if (!on) audio.mirrorPlayback(false)
            try {
                radio.mirrorListen(on,token,on && recover)
                recover=false
                listening = on
                nextCheck = now()+2400
                update { it.copy(listening=on,note=if(on)"手机收听 · 手台静音" else "已恢复手台播放") }
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) {
                listening = false
                wantAudio = false
                update { it.copy(listening=false,note=e.message ?: "收听切换失败") }
            } finally {
                if (!listening) audio.mirrorPlayback(false)
                update { it.copy(switching=false) }
            }
        }

        suspend fun directory(): ByteArray? {
            var key = Mirror.READ
            var action = if (ready) 0 else Mirror.PROBE
            if (sent && !held || held && (!sent || now() >= holdAt)) {
                key = Mirror.PTT
                action = if (!held) Mirror.UP else if (sent) Mirror.KEEP else Mirror.DOWN
                if (!sent) nextStart = now()+1000
                sent = true
                holdAt = now()+145
            } else if (!held && now() >= keyAt && keys.isNotEmpty()) {
                val event = keys.removeFirst()
                key = event.first
                action = event.second
            }
            val reply = radio.mirrorPage(8,key,action,if (sent) 300 else if (ready) 650 else 1300)
            if (key == Mirror.PTT) {
                if (action == Mirror.UP) {
                    sent = false
                    keyAt = now()+120
                    update { it.copy(talking=false,note=when {
                        reply==null -> "松键未确认，已停止续按"
                        it.note.startsWith("发射中") || it.note.startsWith("等待手台") -> "已松开 PTT"
                        else -> it.note
                    }) }
                } else if (reply == null || reply[2].toInt() !in listOf(0,3) ||
                    (action==Mirror.KEEP && reply[2].toInt()==0 && now()>nextStart)) {
                    held = false
                    update { it.copy(talking=false,releaseId=it.releaseId+1,note=when(reply?.get(2)?.toInt()) {
                        null -> "PTT 回执超时，已停止续按"
                        4 -> "手台未进入发射，请检查信道和电量"
                        5 -> "请先退出调频、短波或电台页收音"
                        else -> "PTT 未执行，请回到手台主屏"
                    }) }
                } else if (held) {
                    val live = reply[2].toInt() == 3
                    update { it.copy(talking=live,note=if(live)"发射中 · 请对手台麦克风讲话" else "等待手台确认…") }
                }
            } else if (key != Mirror.READ) {
                keyAt = now() + if (action==1) 1450 else 145
                if (reply == null || reply[2].toInt()!=0) {
                    keys.clear()
                    update { it.copy(note=if(reply==null)"按键回执超时，请核对屏幕" else "手台忙，本次按键未执行") }
                }
            } else if (reply!=null && !ready) {
                update { it.copy(canTalk=reply[3].toInt()==2) }
            }
            return reply
        }

        suspend fun readPage(page: Int): ByteArray? {
            // During USB TX use single-packet replies and let renew/release
            // preempt each quarter. A normal full page spans three transfers.
            if (!shortPages && !(sent && radio.isUsb)) {
                val full = radio.mirrorPage(page,255,0,if(sent) 165 else 650)
                if (full!=null) return full.copyOfRange(4,132)
                if (sent || urgent()) return null
                shortPages = true
            }
            val data = ByteArray(128)
            for (part in 0..3) {
                if (urgent()) return null
                val reply = radio.mirrorPage(page,255,0x80+part,if(sent) 165 else 550) ?: return null
                if (reply.size==132) return reply.copyOfRange(4,132)
                reply.copyInto(data,part*32,4)
            }
            return data
        }

        suspend fun run() {
            var failures = 0
            var pageFailures = 0
            var audioMisses = 0
            var mismatches = 0
            var previous = 0L
            try {
                while (!closed && connected()) {
                    if(sendingPacket && !sent && !held){
                        withTimeoutOrNull(100L){wake.receive()}
                        continue
                    }
                    if (!sent && !held && listening != wantAudio) {
                        audioMisses=0
                        audioChange(wantAudio)
                    }
                    if (!sent && !held && listening && now() >= nextCheck) {
                        nextCheck = now()+2400
                        val playing = audio.playbackErrors.value.toLong()==playbackErrors
                        val stateOn = if (radio.reserveForAudio) true else radio.mirrorStillOn(token)
                        if (stateOn != null) audioMisses=0
                        if (!playing || stateOn==false || (stateOn==null && ++audioMisses>=3)) {
                            wantAudio=false
                            audioChange(false)
                            update { it.copy(note="手机播放中断，已停止收听") }
                        }
                    }
                    if (closed || !connected()) break
                    // A full LCD packet queued behind ADPCM can overflow the
                    // module. During a burst send only the silent lease renewal.
                    val streaming=listening && !radio.isUsb && radio.reserveForAudio
                    if(state.value.carrier!=streaming)update{it.copy(carrier=streaming)}
                    if (streaming && !urgent() && !held && !sent && !single) {
                        if (now()>=nextKeep) {
                            radio.keepMirror(token)
                            nextKeep=now()+2100
                        }
                        withTimeoutOrNull(160L) { wake.receive() }
                        continue
                    }
                    if (paused && ready && !single && !sent && !held && keys.isEmpty()) {
                        withTimeoutOrNull(250L) { wake.receive() }
                        continue
                    }
                    single=false
                    val began = now()
                    val table = directory()
                    if (table==null) {
                        if (!sent && !listening && ++failures>=4) error("手台未返回屏幕，请核对工作台固件和 NOR 资源")
                        continue
                    }
                    failures = 0
                    if (sent && radio.isUsb && !state.value.talking) {
                        // Wait for the first KEEP to confirm TX before polling
                        // a changing display during the PA transition.
                        if (!urgent()) withTimeoutOrNull((holdAt-now()).coerceIn(1,145)) { wake.receive() }
                        continue
                    }
                    var changed = false
                    for (index in 0..7) {
                        if (urgent() || (listening && !radio.isUsb && radio.reserveForAudio && !sent)) break
                        val digest = table.readU16LE(4+index*2)
                        if (hashes[index] == digest) continue
                        val data = readPage(index)
                        if (data == null) {
                            if (!urgent() && !sent && !listening && ++pageFailures >= 4) error("读屏超时，请重新读屏")
                            break
                        }
                        pageFailures = 0
                        if (Mirror.merge(screen,index,data,digest)) {
                            hashes[index]=digest
                            changed = true
                            mismatches=0
                        } else if (!ready && ++mismatches > 12) error("屏幕校验未通过，请重新读屏")
                        if (listening && !radio.isUsb && !sent) break
                    }
                    if (!ready && hashes.none { it<0 }) {
                        ready = true
                        if(recover){wantAudio=true;wake.trySend(Unit)}
                        update { it.copy(note=if (it.canTalk) "按住 PTT，对着手台麦克风讲话" else "当前固件不支持 PTT") }
                    }
                    val ended = now()
                    if (ready) update {
                        it.copy(screen=if (changed || it.screen==null) screen.copyOf() else it.screen,
                            frameMs=ended-began,
                            fps=if (previous==0L || ended<=previous) 0f else 1000f/(ended-previous))
                    }
                    previous=ended
                    // Meter polls share the same command queue as the screen.
                    // Leave the BLE link to audio as soon as squelch opens.
                    if (sampleMeters && ready && !urgent() && !held && !sent && !paused &&
                        (!listening || radio.isUsb || !radio.reserveForAudio && nextCheck-now()>900) && now()>=nextMeter) {
                        nextMeter=now()+when{radio.isUsb->900L;listening->4000L;else->1800L}
                        try {
                            val meter=checkNotNull(radio.mirrorMeters())
                            if(!closed && connected()){
                                update { it.copy(meter=meter,sampledAt=now(),meterLate=false) }
                                onMeters?.invoke(meter)
                            }
                        } catch(e:CancellationException){throw e}
                        catch(_:Exception){update {it.copy(meterLate=true)}}
                    }
                    val interval = when {
                        sent && radio.isUsb -> (holdAt-now()).coerceIn(1,145)
                        sent -> 25L
                        listening && !radio.isUsb -> if (radio.hasRecentAudioTraffic) 1200L else 500L
                        else -> (1000L/frameRate.coerceIn(1,10)-(ended-began)).coerceAtLeast(if(listening) 120L else 25L)
                    }
                    if (!urgent()) withTimeoutOrNull(interval) { wake.receive() }
                }
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) { update { it.copy(screen=null,canTalk=false,failed=true,note=e.message ?: "镜像连接中断") } }
            finally {
                ready = false
                if (sent && connected()) runCatching { radio.mirrorPage(8,Mirror.PTT,Mirror.UP,350) }
                if (listening && connected()) runCatching { radio.mirrorListen(false,token) }
                if (listening) audio.mirrorPlayback(false)
                update { it.copy(talking=false,listening=false,switching=false) }
            }
        }
    }
}
