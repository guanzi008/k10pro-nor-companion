package io.github.f0c.k10bleplus.sat

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.roundToLong

/**
 * Automatic satellite pass watcher, Doppler scheduler, AMSAT status filter, and pass quality rater.
 * Ported directly from iOS SatelliteTracker.swift.
 */
class SatelliteTracker(
    private val scope: CoroutineScope,
    initialOnlyRunning: Boolean,
    private val saveOnlyRunning: (Boolean) -> Unit,
    private val stopPhoneAudio: () -> Unit,
    private val isConnected: () -> Boolean,
    private val isBusy: () -> Boolean,
    private val getObserver: () -> Observer?,
    private val getAudioPrefs: () -> Triple<Boolean, Boolean, Boolean>, // wanted, record, sstv
    private val applyAudioPrefs: (wanted: Boolean, record: Boolean, sstv: Boolean) -> Unit,
    private val setAudioSatellite: (name: String?, freq10Hz: Long) -> Unit,
    private val onLiveTune: (hz: Long, squelch: Int?, result: (Boolean) -> Unit) -> Unit,
    private val onReloadConfig: suspend () -> Unit,
    private val onRecomputePasses: () -> Unit,
    private val clock: () -> Long = System::currentTimeMillis,
    private val elapsed: () -> Long = { android.os.SystemClock.elapsedRealtime() }
) {
    enum class CapturePhase { ARMED, ACTIVE }

    data class Capture(
        val sat: AmateurSatellite,
        val aosMs: Long,
        val losMs: Long,
        val maxElDeg: Double,
        val phase: CapturePhase = CapturePhase.ARMED
    ) {
        val startMs: Long get() = aosMs - 30_000L
        val endMs: Long get() = losMs + 30_000L
    }

    private val _fmTracking = MutableStateFlow(false)
    val fmTracking = _fmTracking.asStateFlow()

    private fun track(sat: AmateurSatellite?) {
        val fm = sat?.isFm == true
        val enteringFm = fm && !_fmTracking.value
        _fmTracking.value = fm
        _tracking.value = sat != null
        if (enteringFm) stopPhoneAudio()
    }

    private val _amsat = MutableStateFlow<List<AmsatStatus.Row>>(emptyList())
    val amsat: StateFlow<List<AmsatStatus.Row>> = _amsat.asStateFlow()

    private val _quality = MutableStateFlow<Map<String, PassQuality>>(emptyMap())
    val quality: StateFlow<Map<String, PassQuality>> = _quality.asStateFlow()

    private val _tracking = MutableStateFlow(false)
    val tracking: StateFlow<Boolean> = _tracking.asStateFlow()

    private val _capture = MutableStateFlow<Capture?>(null)
    val capture: StateFlow<Capture?> = _capture.asStateFlow()

    private val _notice = MutableStateFlow<String?>(null)
    val notice: StateFlow<String?> = _notice.asStateFlow()

    private val _onlyRunning = MutableStateFlow(initialOnlyRunning)
    val onlyRunning: StateFlow<Boolean> = _onlyRunning.asStateFlow()

    private var target: AmateurSatellite? = null
    private val doppler = DopplerControl()
    private var passesAtMs: Long = clock()
    private var beforePrefs = Triple(false, true, true)
    private var needsRestore = false
    private var tickerJob: Job? = null
    private val timeFmt = SimpleDateFormat("HH:mm:ss", Locale.US)

    init {
        tickerJob = scope.launch {
            while (isActive) {
                tick()
                delay(1000L)
            }
        }
    }

    fun setOnlyRunning(enabled: Boolean) {
        _onlyRunning.value = enabled
        saveOnlyRunning(enabled)
        onRecomputePasses()
    }

    suspend fun refreshAmsatStatus() {
        val rows = AmsatStatus.fetchLive()
        if (rows.isNotEmpty()) {
            _amsat.value = rows
        }
    }

    fun amsatRows(noradId: Int): List<AmsatStatus.Row> =
        _amsat.value.filter { it.norad == noradId }
            .sortedWith(compareByDescending<AmsatStatus.Row> { it.state.rank }.thenByDescending { it.atMs ?: 0L })

    fun isListed(noradId: Int): Boolean {
        if (!_onlyRunning.value) return true
        val rows = amsatRows(noradId)
        return rows.isEmpty() || rows.any { it.state.running }
    }

    fun ratePasses(passes: List<SatellitePass>) {
        passesAtMs = clock()
        val (lat, lon, height) = getObserver() ?: return
        scope.launch(Dispatchers.Default) {
            val map = HashMap<String, PassQuality>(passes.size)
            for (p in passes) {
                map[p.id] = PassQuality.rate(p, lat, lon, height / 1000)
            }
            _quality.value = map
        }
    }

    fun setTarget(sat: AmateurSatellite) {
        if (_capture.value?.phase == CapturePhase.ACTIVE || target == sat) return
        if (target?.id != sat.id) {
            track(null)
            restore()
        }
        target = sat
        _notice.value = null
    }

    fun setTracking(on: Boolean) {
        if (_capture.value?.phase == CapturePhase.ACTIVE) return
        if (on && target?.orbitOnly != false) return
        track(if (on) target else null)
        if (on) {
            doppler.reset()
            tick()
        } else restore()
    }

    fun tune() {
        if (!isConnected() || isBusy()) return
        val sat = target ?: return
        if (sat.orbitOnly) return
        if (!SatelliteEngine.isCurrent(sat,clock())) return
        val (lat, lon, height) = getObserver() ?: return
        val la = SatelliteEngine.lookAngle(sat, clock(), lat, lon, height / 1000) ?: return
        schedule(la.dopplerDownlinkMHz(sat.downlinkMHz), 0L)
    }

    private fun schedule(rx: Double, threshold: Long) {
        val hz = (rx * 100_000).roundToLong() * 10
        val attempt = doppler.begin(hz, threshold, elapsed()) ?: return
        val openSquelch = !_fmTracking.value && _capture.value?.phase == CapturePhase.ACTIVE
        needsRestore = true
        onLiveTune(hz, if (openSquelch) 0 else null) { ok ->
            if (doppler.finish(attempt, ok)) {
                _notice.value = if (ok)
                    "${timeFmt.format(Date())}  RX ${String.format(Locale.US, "%.5f", hz / 1e6)} MHz"
                else if (_tracking.value) "调频未确认，下次跟踪时重试" else "未能确认接收频率"
            }
        }
    }

    fun disconnected() {
        doppler.reset()
        needsRestore = false
        _notice.value = null
    }

    fun radioReleased() {
        disconnected()
        track(null)
        if (_capture.value?.phase == CapturePhase.ACTIVE) disarm()
    }

    /** FM reservations only track the VFO. SSTV keeps the recording path. */
    fun arm(pass: SatellitePass, sat: AmateurSatellite = pass.satellite) {
        if (sat.orbitOnly || pass.losMs <= clock() || _capture.value!=null) return
        _capture.value = Capture(sat, pass.aosMs, pass.losMs, pass.maxElevationDeg, CapturePhase.ARMED)
        tick()
    }

    fun disarm() {
        val c = _capture.value ?: return
        _capture.value = null
        if (c.phase == CapturePhase.ACTIVE) {
            track(null)
            if (!c.sat.isFm) {
                setAudioSatellite(null, 0L)
                applyAudioPrefs(beforePrefs.first, beforePrefs.second, beforePrefs.third)
            }
            restore()
        }
    }

    private fun restore() {
        doppler.reset()
        _notice.value = null
        if (!needsRestore || !isConnected()) return
        needsRestore = false
        scope.launch {
            try {
                onReloadConfig()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                needsRestore = true
            }
        }
    }

    fun tick() {
        val now = clock()
        val c = _capture.value
        if (c != null) {
            if (now >= c.endMs) {
                disarm()
            } else if (c.phase == CapturePhase.ARMED && now >= c.startMs && isConnected() && !isBusy() &&
                getObserver() != null && SatelliteEngine.isCurrent(c.sat,now)) {
                _capture.value = c.copy(phase = CapturePhase.ACTIVE)
                target = c.sat
                track(c.sat)
                if (!c.sat.isFm) {
                    beforePrefs = getAudioPrefs()
                    setAudioSatellite(c.sat.shortName, (c.sat.downlinkMHz * 100_000.0).roundToLong())
                    applyAudioPrefs(true, true, c.sat.isSstv || beforePrefs.third)
                }
                doppler.reset()
            }
        }
        if (now - passesAtMs > 1_800_000L) {
            passesAtMs = now
            onRecomputePasses()
        }

        if (!_tracking.value || !isConnected() || isBusy()) return
        val sat = target ?: return
        if (sat.orbitOnly) return
        val site = getObserver()
        if (site == null || !SatelliteEngine.isCurrent(sat,now)) {
            restore()
            return
        }
        val la = SatelliteEngine.lookAngle(sat, now, site.lat, site.lon, site.altitude / 1000)
            ?: return restore()
        if (la.elevationDeg <= if (_capture.value?.phase == CapturePhase.ACTIVE) -3.0 else 0.0) {
            restore()
            return
        }

        schedule(la.dopplerDownlinkMHz(sat.downlinkMHz), if (sat.isReceiveOnly) 500L else 250L)
    }

    fun close() {
        tickerJob?.cancel()
        tickerJob = null
    }
}
