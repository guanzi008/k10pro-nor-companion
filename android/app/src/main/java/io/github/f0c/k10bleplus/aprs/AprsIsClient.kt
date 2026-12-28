package io.github.f0c.k10bleplus.aprs

import io.github.f0c.k10bleplus.protocol.AprsDirection
import io.github.f0c.k10bleplus.protocol.AprsPacket
import io.github.f0c.k10bleplus.protocol.Ax25Aprs
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.BufferedReader
import java.io.ByteArrayOutputStream
import java.io.InputStreamReader
import java.io.OutputStream
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.update
import java.net.InetSocketAddress
import java.net.Socket
import java.nio.charset.StandardCharsets
import java.util.Locale

enum class AprsIsState { OFF, CONNECTING, LOGGED }

class AprsIsClient internal constructor(private val port:Int=14580) {
    private class Uplink(val call:String,val connection:Socket) {
        val lines=Channel<ByteArray>(32)
        private val recent=mutableMapOf<String,Long>()
        @Synchronized fun offer(pkt:AprsPacket,data:ByteArray):Boolean{
            val now=System.nanoTime()
            recent.entries.removeAll{now-it.value>30_000_000_000L}
            val key=pkt.source+">"+pkt.destination+":"+pkt.rawInfo?.toString(Charsets.ISO_8859_1)
            if(key in recent)return true
            if(lines.trySend(data).isFailure)return false
            recent[key]=now
            return true
        }
    }
    @Volatile private var uplink:Uplink?=null
    private fun retireWriter(){
        uplink?.lines?.cancel()
        uplink=null
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val _state = MutableStateFlow(AprsIsState.OFF)
    val state: StateFlow<AprsIsState> = _state.asStateFlow()

    private val _verified = MutableStateFlow(false)
    val verified: StateFlow<Boolean> = _verified.asStateFlow()

    private val _activeHost = MutableStateFlow("rotate.aprs2.net")
    val activeHost: StateFlow<String> = _activeHost.asStateFlow()

    private val _rxCount = MutableStateFlow(0)
    val rxCount: StateFlow<Int> = _rxCount.asStateFlow()

    private val _gatedCount = MutableStateFlow(0)
    val gatedCount: StateFlow<Int> = _gatedCount.asStateFlow()

    private val _lastError = MutableStateFlow<String?>(null)
    val lastError: StateFlow<String?> = _lastError.asStateFlow()

    var onPacketReceived: ((AprsPacket) -> Unit)? = null

    /** Counts connect() / disconnect(): a session of an earlier one must not touch the state. */
    private val lock = Any()
    private var generation = 0
    private var socket: Socket? = null
    private var readerJob: Job? = null

    private inline fun ifCurrent(gen: Int, block: () -> Unit): Boolean = synchronized(lock) {
        if (gen != generation) return@synchronized false
        block()
        true
    }

    /** Connects, and connects again 10 s after a lost link until [disconnect]. */
    fun connect(
        host: String,
        callsign: String,
        lat: Double,
        lon: Double,
        radiusKm: Int,
        loginPasscode: String = ""
    ) {
        require(callsign.matches(Regex("[A-Z0-9]{1,6}(-[0-9]{1,2})?"))) { "APRS-IS 呼号格式不符" }
        require(host=="auto" || host.matches(Regex("[a-zA-Z0-9.-]{1,253}"))){"请输入 APRS-IS 服务器域名"}
        require(radiusKm in 1..500 && lat in -90.0..90.0 && lon in -180.0..180.0)
        val pass = loginPasscode.ifBlank { "-1" }
        require(pass == "-1" || pass.matches(Regex("[0-9]{1,5}"))) { "APRS-IS 登录口令格式不符" }
        disconnect()
        val gen = synchronized(lock) { generation }
        val targetHost = if (host == "auto") "rotate.aprs2.net" else host
        _activeHost.value = targetHost
        _state.value = AprsIsState.CONNECTING
        _lastError.value = null

        val filter = String.format(Locale.US, "r/%.3f/%.3f/%d", lat, lon, radiusKm)
        val login = "user $callsign pass $pass vers K10BlePlus-Android 1.0 filter $filter\r\n"

        readerJob = scope.launch {
            while (isActive) {
                var error = "Connection closed by the server"
                try {
                    session(gen, targetHost, login, callsign, pass!="-1")
                } catch (e: Exception) {
                    error = e.message ?: "APRS-IS error"
                }
                val again = ifCurrent(gen) {
                    retireWriter()
                    socket = null
                    _verified.value = false
                    _state.value = AprsIsState.CONNECTING
                    _lastError.value = error
                }
                if (!again) break
                delay(10_000L)
            }
        }
    }

    private fun session(gen: Int, host: String, login: String, call:String, withPass:Boolean) {
        Socket().use { s ->
            if (!ifCurrent(gen) { socket = s }) return
            s.connect(InetSocketAddress(host,port), 8000)
            s.soTimeout = 60_000            // the server sends a comment line every 20 s
            val reader = BufferedReader(InputStreamReader(s.getInputStream(), StandardCharsets.UTF_8))
            s.getOutputStream().apply {
                write(login.toByteArray(StandardCharsets.UTF_8))
                flush()
            }
            val deadline=System.nanoTime()+15_000_000_000L
            s.soTimeout=15_000
            var logged=false
            while (true) {
                val line = reader.readLine() ?: return
                if(!logged && System.nanoTime()>deadline)throw java.io.IOException("等待 APRS-IS 登录回执超时")
                if (line.trimStart().startsWith("# logresp",ignoreCase=true)) {
                    val result=loginResult(line,call)?:throw java.io.IOException("APRS-IS 登录回执不匹配")
                    logged=true
                    s.soTimeout=60_000
                    if(!ifCurrent(gen){
                        retireWriter()
                        val verified=withPass && result
                        _lastError.value=if(withPass && !result)"口令未通过验证，当前只接收" else null
                        if(verified){
                            val writer=Uplink(call,s)
                            uplink=writer
                            scope.launch{writeLoop(writer,gen)}
                        }
                        _state.value=AprsIsState.LOGGED
                        _verified.value=verified
                    })return
                } else if (logged && !line.startsWith("#") && line.isNotBlank()) {
                    val pkt = Ax25Aprs.parseTnc2Line(line, AprsDirection.NET) ?: continue
                    if (!ifCurrent(gen) { _rxCount.value += 1 }) return
                    onPacketReceived?.invoke(pkt)
                }
            }
        }
    }

    private suspend fun writeLoop(writer:Uplink,gen:Int){
        try{
            val out:OutputStream=writer.connection.getOutputStream()
            for(line in writer.lines){
                if(uplink!==writer)return
                out.write(line)
                out.flush()
                _gatedCount.update{it+1}
            }
        }catch(_:kotlinx.coroutines.CancellationException){return}
        catch(_:Exception){
            ifCurrent(gen){
                if(uplink===writer){
                    _lastError.value="APRS-IS 转发中断，正在重新连接"
                    _verified.value=false
                    retireWriter()
                    runCatching{writer.connection.close()}
                }
            }
        }
    }

    fun clearQueued(){
        val writer=uplink?:return
        while(writer.lines.tryReceive().isSuccess)Unit
    }

    fun gateRfPacket(pkt:AprsPacket,gateCallsign:String){
        val writer=uplink?:return
        if(gateCallsign!=writer.call || pkt.source==writer.call || pkt.direction!=AprsDirection.RX)return
        val data=buildGateLine(pkt,gateCallsign)?:return
        if(!writer.offer(pkt,data) && uplink===writer)_lastError.value="网络发送队列已满，跳过报文"
    }

    fun disconnect() {
        val old = synchronized(lock) {
            generation++
            retireWriter()
            _state.value = AprsIsState.OFF
            _verified.value = false
            socket.also { socket = null }
        }
        readerJob?.cancel()
        readerJob = null
        if (old != null) {
            scope.launch {                  // no network calls on the main thread
                try { old.close() } catch (_: Exception) { }
            }
        }
    }

    companion object {
        private val loginResponse=Regex("""#\s+logresp\s+(\S+)\s+(verified|unverified)(?:[,\s].*)?""",RegexOption.IGNORE_CASE)
        internal fun loginResult(line:String,call:String):Boolean?{
            val result=loginResponse.matchEntire(line.trim())?:return null
            if(!result.groupValues[1].equals(call,true))return null
            return result.groupValues[2].equals("verified",true)
        }
        private fun blocked(path: String): Boolean {
            val u = path.uppercase(Locale.US)
            return listOf("TCPIP", "TCPXX", "NOGATE", "RFONLY").any { u.contains(it) } ||
                u.split(',').any { it.trim().startsWith("QA") }
        }

        /**
         * The line an RX-only iGate sends (qAO), by the rules of aprs-is.net: nothing that came from
         * the Internet or asks not to be gated, no queries, third-party packets unwrapped. The
         * information field goes out byte for byte: Mic-E uses unprintable bytes.
         */
        fun buildGateLine(pkt: AprsPacket, gateCallsign: String): ByteArray? {
            var src = pkt.source
            var dst = pkt.destination
            var path = pkt.path
            var info = pkt.rawInfo?.toString(StandardCharsets.ISO_8859_1) ?: return null
            if (blocked(pkt.rfPath ?: path) || info.startsWith("?") || !gateCallsign.matches(Regex("[A-Z0-9]{1,6}(-([0-9]|1[0-5]))?"))) return null

            if (info.startsWith("}")) {
                val body = info.substring(1)
                val gt = body.indexOf('>')
                val colon = body.indexOf(':')
                if (gt <= 0 || colon <= gt) return null
                src = body.substring(0, gt)
                val header = body.substring(gt + 1, colon)
                dst = header.substringBefore(',')
                path = header.substringAfter(',', "")
                if (blocked(path)) return null
                info = body.substring(colon + 1)
            }
            val cut = info.indexOfFirst { it == '\r' || it == '\n' || it == '\u0000' }
            if (cut >= 0) info = info.substring(0, cut)
            if (src.isEmpty() || dst.isEmpty() || info.isEmpty() || info[0] in "}?" ||
                (src+dst+path).any { it.isISOControl() || it==':' || it=='>' })return null

            val header = if (path.isEmpty()) "$src>$dst" else "$src>$dst,$path"
            val out = ByteArrayOutputStream()
            out.write("$header,qAO,$gateCallsign:".toByteArray(StandardCharsets.ISO_8859_1))
            out.write(info.toByteArray(StandardCharsets.ISO_8859_1))
            out.write(0x0D)
            out.write(0x0A)
            return out.toByteArray().takeIf{it.size<=512}
        }
    }
}
