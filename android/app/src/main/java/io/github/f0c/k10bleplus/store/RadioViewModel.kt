package io.github.f0c.k10bleplus.store

import android.annotation.SuppressLint
import io.github.f0c.k10bleplus.acars.*
import android.app.Application
import android.content.Context
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Bundle
import android.os.Looper
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import io.github.f0c.k10bleplus.aprs.*
import io.github.f0c.k10bleplus.protocol.RadioAprs
import io.github.f0c.k10bleplus.protocol.RadioRelay
import io.github.f0c.k10bleplus.audio.ActiveSatelliteTag
import io.github.f0c.k10bleplus.audio.AudioStreamState
import io.github.f0c.k10bleplus.audio.K10AudioEngine
import io.github.f0c.k10bleplus.ble.K10BleManager
import io.github.f0c.k10bleplus.protocol.AprsDirection
import io.github.f0c.k10bleplus.protocol.AprsPacket
import io.github.f0c.k10bleplus.protocol.Ax25Aprs
import io.github.f0c.k10bleplus.protocol.K10AprsConfig
import io.github.f0c.k10bleplus.protocol.K10Channel
import io.github.f0c.k10bleplus.protocol.K10MemoryMap
import io.github.f0c.k10bleplus.protocol.Stock53
import io.github.f0c.k10bleplus.protocol.K10StockSettings
import io.github.f0c.k10bleplus.protocol.readU16LE
import io.github.f0c.k10bleplus.protocol.readU32LE
import io.github.f0c.k10bleplus.sat.AmateurSatellite
import io.github.f0c.k10bleplus.sat.Observer
import io.github.f0c.k10bleplus.sat.RadioPass
import io.github.f0c.k10bleplus.sat.SatelliteEngine
import io.github.f0c.k10bleplus.sat.SatellitePass
import io.github.f0c.k10bleplus.sat.SatelliteTracker
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.security.MessageDigest
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.roundToLong

data class VfoLiveState(
    val isVfoMode: Boolean = true,
    val channel: K10Channel? = null,
    val frequencyOnly: Boolean = false
)

/** Neighbouring slots in one piece each, for block writes. */
fun consecutiveRuns(list: List<K10Channel>): List<List<K10Channel>> {
    val runs = mutableListOf<MutableList<K10Channel>>()
    for (ch in list.sortedBy { it.index }) {
        val run = runs.lastOrNull()
        if (run != null && run.last().index + 1 == ch.index) run.add(ch) else runs.add(mutableListOf(ch))
    }
    return runs
}

data class RelayStats(val pending:Int=0,val relayed:Int=0,val ack:Int=0,val duplicates:Int=0,
    val skipped:Int=0,val failed:Int=0,val last:String="等待射频报文")

enum class ThemeMode { SYSTEM, LIGHT, DARK }

enum class SettingsSource { DEFAULTS, RADIO, FILE }

class RadioViewModel(application: Application) : AndroidViewModel(application) {
    val ble = K10BleManager(application)
    val acars=AcarsInbox(application,viewModelScope)
    private var acarsJob:Job?=null
    fun receiveAcars(on:Boolean) {
        if(acars.enabled.value==on)return
        if (on && (offlinePass.value || tuner.active || tracker.tracking.value)) {
            acars.hint.value = "请先结束临时调频或卫星跟踪"
            return
        }
        if(on && (ble.isUsb || ble.state.value.isUsb || _isBusy.value || _packetSending.value || ble.audioOn || audio.wanted.value)){
            acars.hint.value="请先断开 USB 并结束收音或传输，再开启蓝牙接收"
            return
        }
        acarsJob?.cancel()
        acars.enabled.value=on
        acars.hint.value=""
        if(on){
            connectionJob?.cancel()
            profileJob?.cancel()
            _liveReady.value=false
            ble.acarsMode(true)
            acarsJob=viewModelScope.launch {mirror.stopAndJoin()}
        }else{
            ble.acarsMode(false)
            if(ble.state.value.isConnected && !ble.isUsb)ble.onConnectedReady?.invoke()
        }
    }
    val audio = K10AudioEngine(application)
    val mirror = MirrorController(viewModelScope,ble,audio)
    val aprsIs = AprsIsClient()

    private val prefs = application.getSharedPreferences("k10_store_prefs", Context.MODE_PRIVATE)
    private val tlePrefs = application.getSharedPreferences("k10_tle_cache", Context.MODE_PRIVATE)

    private val _theme=MutableStateFlow(ThemeMode.entries.firstOrNull {
        it.name==prefs.getString("appearance",null)
    } ?: ThemeMode.SYSTEM)
    val theme=_theme.asStateFlow()
    fun setTheme(mode:ThemeMode){
        _theme.value=mode
        prefs.edit().putString("appearance",mode.name).apply()
    }

    // UI state
    private val _showBleSheet = MutableStateFlow(false)
    val showBleSheet: StateFlow<Boolean> = _showBleSheet.asStateFlow()

    private val _statusBanner = MutableStateFlow<String?>(null)
    val statusBanner: StateFlow<String?> = _statusBanner.asStateFlow()

    private val _isBusy = MutableStateFlow(false)
    val isBusy: StateFlow<Boolean> = _isBusy.asStateFlow()

    private val _progress = MutableStateFlow(0f)
    val progress: StateFlow<Float> = _progress.asStateFlow()

    // Radio live telemetry
    private val _vfoA = MutableStateFlow<VfoLiveState?>(null)
    val vfoA: StateFlow<VfoLiveState?> = _vfoA.asStateFlow()

    private val _vfoB = MutableStateFlow<VfoLiveState?>(null)
    val vfoB: StateFlow<VfoLiveState?> = _vfoB.asStateFlow()

    private val _rssiDbmA = MutableStateFlow<Int?>(null)
    val rssiDbmA: StateFlow<Int?> = _rssiDbmA.asStateFlow()

    private val _rssiDbmB = MutableStateFlow<Int?>(null)
    val rssiDbmB: StateFlow<Int?> = _rssiDbmB.asStateFlow()

    private val _noiseLevel = MutableStateFlow(0)
    val noiseLevel: StateFlow<Int> = _noiseLevel.asStateFlow()

    private val _glitchLevel = MutableStateFlow(0)
    val glitchLevel: StateFlow<Int> = _glitchLevel.asStateFlow()

    private val _batteryBars = MutableStateFlow<Int?>(null)
    val batteryBars = _batteryBars.asStateFlow()
    private val _switchingSide = MutableStateFlow<Int?>(null)
    val switchingSide = _switchingSide.asStateFlow()
    private val _batteryAdc = MutableStateFlow(0)
    val batteryAdc = _batteryAdc.asStateFlow()
    private var batteryCalibration: Int? = null
    private var batteryThresholds: List<Int>? = null
    private val _batteryVoltage = MutableStateFlow<Double?>(null)
    val batteryVoltage = _batteryVoltage.asStateFlow()

    // Channels & Settings
    private val _channels = MutableStateFlow<List<K10Channel>>(emptyList())
    val channels: StateFlow<List<K10Channel>> = _channels.asStateFlow()

    private val recordsRead = mutableMapOf<Int, Stock53.ChannelRecord>()
    private val editedSlots = HashSet<Int>()
    private val _pendingChannels=MutableStateFlow(0)
    val pendingChannels=_pendingChannels.asStateFlow()
    private var channelRadio:String?=null
    private fun radioId()=if(ble.isUsb)"USB-"+ble.linkGeneration else ble.lastDeviceAddress.value

    private val _channelScanLimit = MutableStateFlow(128)
    val channelScanLimit: StateFlow<Int> = _channelScanLimit.asStateFlow()

    private val _stockSettings = MutableStateFlow(K10StockSettings())
    val stockSettings: StateFlow<K10StockSettings> = _stockSettings.asStateFlow()

    private val _settingsSource = MutableStateFlow(SettingsSource.DEFAULTS)
    val settingsSource: StateFlow<SettingsSource> = _settingsSource.asStateFlow()

    private val _settingsDirty = MutableStateFlow(false)
    val settingsDirty: StateFlow<Boolean> = _settingsDirty.asStateFlow()

    // APRS
    private val _aprsConfig = MutableStateFlow(K10AprsConfig())
    val aprsConfig: StateFlow<K10AprsConfig> = _aprsConfig.asStateFlow()

    private val _packets = MutableStateFlow<List<AprsPacket>>(emptyList())
    val packets: StateFlow<List<AprsPacket>> = _packets.asStateFlow()

    private val _isStations = MutableStateFlow<Map<String, AprsPacket>>(emptyMap())
    val isStations: StateFlow<Map<String, AprsPacket>> = _isStations.asStateFlow()

    private val _tncRxCount = MutableStateFlow(0)
    val tncRxCount: StateFlow<Int> = _tncRxCount.asStateFlow()

    private val _tncTxCount = MutableStateFlow(0)
    val tncTxCount: StateFlow<Int> = _tncTxCount.asStateFlow()

    private val _igateEnabled = MutableStateFlow(prefs.getBoolean("igate_enabled",false))
    val igateEnabled: StateFlow<Boolean> = _igateEnabled.asStateFlow()

    private val _igateCallsign = MutableStateFlow(prefs.getString("igate_call", "") ?: "")
    val igateCallsign: StateFlow<String> = _igateCallsign.asStateFlow()

    private val _igateServer = MutableStateFlow(prefs.getString("igate_server", "auto") ?: "auto")
    val igateServer: StateFlow<String> = _igateServer.asStateFlow()

    private val _aprsIsRadiusKm = MutableStateFlow(prefs.getInt("aprs_radius_km", 150))
    val aprsIsRadiusKm: StateFlow<Int> = _aprsIsRadiusKm.asStateFlow()

    private val _mapMaxAgeMinutes = MutableStateFlow(prefs.getInt("map_max_age_min", 180))
    val mapMaxAgeMinutes: StateFlow<Int> = _mapMaxAgeMinutes.asStateFlow()

    // Satellites
    private val _satellites = MutableStateFlow(SatelliteEngine.defaultCatalog)
    val satellites: StateFlow<List<AmateurSatellite>> = _satellites.asStateFlow()

    private val _upcomingPasses = MutableStateFlow<List<SatellitePass>>(emptyList())
    val upcomingPasses: StateFlow<List<SatellitePass>> = _upcomingPasses.asStateFlow()

    private val _tleUpdating = MutableStateFlow(false)
    val tleUpdating: StateFlow<Boolean> = _tleUpdating.asStateFlow()

    private val _satForecastHours = MutableStateFlow(24)
    val satForecastHours: StateFlow<Int> = _satForecastHours.asStateFlow()

    private val _satMinElevationDeg = MutableStateFlow(10.0)
    val satMinElevationDeg: StateFlow<Double> = _satMinElevationDeg.asStateFlow()

    // Calibration & Logs
    private val _calibrationBackup = MutableStateFlow<ByteArray?>(null)
    val calibrationBackup: StateFlow<ByteArray?> = _calibrationBackup.asStateFlow()

    private val _calibrationSha256 = MutableStateFlow("")
    val calibrationSha256: StateFlow<String> = _calibrationSha256.asStateFlow()

    private val _logs = MutableStateFlow<List<String>>(emptyList())
    val logs: StateFlow<List<String>> = _logs.asStateFlow()

    // The initial map centre is not a satellite observer position.
    private var hasPhoneFix = false
    private var phoneFixTime = 0L
    private val _satelliteObserver = MutableStateFlow<Observer?>(null)
    val satelliteObserver = _satelliteObserver.asStateFlow()
    private var passJob: Job? = null
    private var forecastOrigin: Observer? = null
    private val locationListener = object : LocationListener {
        override fun onLocationChanged(location: Location) = takeLocation(location)
        override fun onProviderEnabled(provider: String) {}
        override fun onProviderDisabled(provider: String) {}
        @Deprecated("Called below API 29")
        override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) {}
    }
    private val _phoneLat = MutableStateFlow(31.2304)
    val phoneLat: StateFlow<Double> = _phoneLat.asStateFlow()

    private val _phoneLon = MutableStateFlow(121.4737)
    val phoneLon: StateFlow<Double> = _phoneLon.asStateFlow()

    private val _phoneAlt = MutableStateFlow(20.0)
    val phoneAlt: StateFlow<Double> = _phoneAlt.asStateFlow()

    private var pollingJob: Job? = null
    private var connectionJob: Job? = null
    private var refreshing = false
    private var nextLiveProbe = 0L
    private var nextFrequencyProbe = 0L
    private var nextMeterProbe = 0L
    private var liveFailures = 0
    private var lastLiveError: String? = null
    private var connectionGeneration = 0

    internal val tuner: LiveTuner = LiveTuner(viewModelScope,
        write = { t, allowed ->
            ble.liveTune(t.hz, t.tone, t.side, t.mod, t.bandwidth, t.squelch, allowed)
        },
        read = { ble.readLiveStatus(tuning = true) }, keep = { ble.keepTune() },
        apply = ::applyLiveStatus, lost = ::onRadioTakeover,
        report = { _statusBanner.value = it }
    )
    private fun onRadioTakeover() = tracker.radioReleased()
    private val _liveReady = MutableStateFlow(false)
    val liveReady = _liveReady.asStateFlow()
    private val _radioGps = MutableStateFlow<Stock53.Gps?>(null)
    val radioGps = _radioGps.asStateFlow()
    private var radioGpsReceivedAt = 0L
    private val _reportMode = MutableStateFlow(0)
    val reportMode = _reportMode.asStateFlow()
    private val _shortwave = MutableStateFlow<Stock53.ShortwaveState?>(null)
    val shortwave = _shortwave.asStateFlow()
    private val timeFmt = SimpleDateFormat("HH:mm:ss", Locale.US)

    val offlinePass = MutableStateFlow(false)
    val offlineNote = MutableStateFlow("")
    private fun passOperation(action:suspend (RadioPass.Client)->String) {
        if (_isBusy.value) return
        val generation = connectionGeneration
        val owner = ble.linkGeneration
        val link = RadioPass.Client(ble.lastStockStatus?.cacheSlices==true,ble.isUsb) { command, bytes ->
            withContext(Dispatchers.Main.immediate) {
                if (generation!=connectionGeneration || owner!=ble.linkGeneration)
                    throw java.io.IOException("连接已改变，请重新连接原手台")
                ble.passCommand(command, bytes)
            }
        }
        _isBusy.value=true
        offlineNote.value="正在准备手台任务…"
        viewModelScope.launch {
            try {
                check(_liveReady.value && ble.lastStockStatus?.passCapable==true) {"请连接支持离线跟频的工作台固件"}
                check(!tracker.tracking.value && tracker.capture.value==null && !tuner.active &&
                    !ble.usingSlots && !_packetSending.value && _shortwave.value?.active!=true) {"请先结束手机跟踪、预约和临时调频"}
                // Retire pending starts before waiting for the mirror. A stale
                // phone flag alone cannot prove the radio has released its ADC.
                val starting=audio.streamState.value==AudioStreamState.Starting
                val listening=audio.wanted.value || ble.audioOn || starting
                if (listening) {
                    offlineNote.value="正在结束实时收音…"
                    sstvStartedStream=false
                    audio.setWanted(false)
                    audio.resetSession()
                    audio.setStreamState(AudioStreamState.Off)
                }
                mirror.stopAndJoin()
                fmStop?.join()
                check(connectionGeneration==generation && owner==ble.linkGeneration){"手台连接已改变"}
                if (!offlinePass.value) {
                    if (listening || ble.audioOn || ble.lastStockStatus?.audio==true)
                        check(ble.audio(0)) {"手台尚未关闭收音，请稍后重试"}
                    val status=ble.readLiveStatus()
                    check(connectionGeneration==generation && owner==ble.linkGeneration){"手台连接已改变"}
                    offlinePass.value=status.control==3
                    if(status.audio) check(ble.audio(0)) {"手台仍在收音，请先关闭收音"}
                }
                val result = action(link)
                offlineNote.value = result
                if (generation==connectionGeneration) {
                    try {
                        val status=ble.readLiveStatus()
                        if (generation==connectionGeneration) applyLiveStatus(status)
                    } catch(e:CancellationException) { throw e }
                    catch(_:Exception) { appendLog("任务已处理，等待下次刷新手台状态") }
                }
            } catch(e:CancellationException) { throw e }
            catch(e:Exception) {
                offlineNote.value=e.message?:"手台未响应，请重试"
                appendLog("手台任务 · ${offlineNote.value}")
            } finally { _isBusy.value=false }
        }
    }

    fun syncPass(sat:AmateurSatellite,pass:SatellitePass,site:Observer) = passOperation { passLink ->
        val plan=RadioPass.build(sat,pass,site,System.currentTimeMillis())
        passLink.sync(plan,{offlineNote.value=it})
        offlinePass.value=true
        if(sat.isFm)"已同步 · 手机可以断开。进入过境后按手台 PTT 通话。"
        else "已同步 · 手台会在最高点附近录制，结束后到 SSTV 页取回。"
    }

    fun recordToNor() = passOperation { passLink ->
        val id=kotlin.random.Random.nextInt(1,Int.MAX_VALUE)
        passLink.control(1,id,168,3)
        offlinePass.value=true
        "手台正在录制当前频率，最长 168 秒。可以断开手机。"
    }

    fun stopPass() = passOperation { passLink ->
        val reply=passLink.control()
        if (reply[12].toInt() in 1..2) passLink.control(2,reply.readU32LE(8).toInt())
        delay(160)
        "已请求停止，发射中请先松开 PTT。"
    }

    fun receiveNor() = passOperation { passLink ->
        check(!offlinePass.value){"请先停止手台录制或跟频"}
        check(audio.decodingPath.value==null){"请等待当前解码完成"}
        offlineNote.value="检查手台缓存…"
        val folder=java.io.File(getApplication<Application>().filesDir,"recordings").apply {mkdirs()}
        val (wav,lost)=withContext(Dispatchers.IO) {
            passLink.download(folder){offlineNote.value=it}
        }
        audio.reloadRecordings()
        val record=audio.recordings.value.firstOrNull {it.file==wav}
        if (record!=null) {
            audio.decodeSstvFromRecording(record){count ->
                offlineNote.value=when {
                    count>0 -> "录音已保存 · 解出 $count 张图"
                    count==0 -> "录音已保存 · 没有识别到完整图像"
                    else -> "录音已保存，请稍后重新解码"
                } + if(lost>0)" · 采集缺失 ${lost*10} ms" else ""
            }
            "已取回并校验录音，正在解码…"
        } else "手台没有录到完整音频"
    }

    private val satellitePrefs = application.getSharedPreferences("k10_sat_tracker", Context.MODE_PRIVATE)
    private var fmStop: Job? = null
    val tracker = SatelliteTracker(
        scope = viewModelScope,
        initialOnlyRunning = satellitePrefs.getBoolean("only_running", true),
        saveOnlyRunning = { satellitePrefs.edit().putBoolean("only_running", it).apply() },
        stopPhoneAudio = ::stopAudioForFm,
        isConnected = { _liveReady.value },
        isBusy = { _isBusy.value || offlinePass.value || fmStop?.isActive == true || mirror.active || tuner.restoring || _switchingSide.value != null || ble.usingSlots || _packetSending.value || shortwaveJob?.isActive==true || _shortwave.value?.active==true },
        getObserver = { _satelliteObserver.value },
        getAudioPrefs = { Triple(audio.wanted.value, audio.record.value, audio.sstv.value) },
        applyAudioPrefs = { want, rec, sstv ->
            audio.setRecord(rec)
            audio.setSstv(sstv)
            if (want != audio.wanted.value) toggleAudioStream(want)
        },
        setAudioSatellite = { name, freq10Hz ->
            audio.activeSatellite = if (name != null) ActiveSatelliteTag(name, freq10Hz) else null
        },
        onLiveTune = { hz, sq, done ->
            val side = tuner.confirmed.value?.takeIf { it.satellite }?.side
                ?: if (_stockSettings.value.mainVfoB) 1 else 0
            tuner.request(LiveTuner.Target(hz, side, 0, 0, 0, sq, satellite = true), result = done)
        },
        onReloadConfig = { if (tuner.satellite) restoreSavedChannel() },
        onRecomputePasses = {
            recomputePasses()
            refreshTlesIfOld()
        }
    )

    private val _pass=MutableStateFlow(LoginSecret.read(prefs))
    val pass=_pass.asStateFlow()
    private val _background=MutableStateFlow(prefs.getBoolean("background",false))
    val background=_background.asStateFlow()
    private val _full=MutableStateFlow(false)
    val full=_full.asStateFlow()
    private val _rfConfig=MutableStateFlow<RadioAprs?>(null)
    val rfConfig=_rfConfig.asStateFlow()
    private val _rfNote=MutableStateFlow("连接手台后读取 APRS 配置")
    val rfNote=_rfNote.asStateFlow()
    private val _domestic=MutableStateFlow(prefs.getBoolean("gaode",true))
    val domestic=_domestic.asStateFlow()
    private val relay=RadioRelay()
    private var txJob:Job?=null
    private var relayWorker:Job?=null
    private var latestChannel:RadioRelay.Channel?=null
    private val _relayStats=MutableStateFlow(RelayStats())
    val relayStats=_relayStats.asStateFlow()
    private val _packetSending=MutableStateFlow(false)
    val packetSending=_packetSending.asStateFlow()
    private fun clock()=android.os.SystemClock.elapsedRealtime()
    private fun clearPending(){
        rfEpoch++
        relay.clear()
        relayWorker?.cancel()
        relayWorker=null
        _relayStats.value=RelayStats()
    }
    private var rfEpoch=0
    private var profileJob:Job?=null
    private var uncertain=false
    private var nextMessage=prefs.getInt("message_id",0)
    private var networkRestored=false
    private val _loginError=MutableStateFlow<String?>(null)
    val loginError=_loginError.asStateFlow()
    private val settingsListener=android.content.SharedPreferences.OnSharedPreferenceChangeListener { _,key->
        if(key=="background")_background.value=prefs.getBoolean(key,false)
    }
    fun setDomestic(on:Boolean){_domestic.value=on;prefs.edit().putBoolean("gaode",on).apply()}
    fun setPass(raw:String){
        if(raw.length>5 || raw.any{it !in '0'..'9'})return
        if(raw==_pass.value)return
        if(aprsIs.state.value!=AprsIsState.OFF)stopAprsIs()
        _pass.value=raw
        runCatching{LoginSecret.save(prefs,raw)}.onFailure{appendLog("系统密钥不可用，口令仅本次有效")}
    }
    fun setBackground(on:Boolean){
        val app=getApplication<Application>()
        val intent=android.content.Intent(app,AprsBackground::class.java)
        try{
            if(on)app.startForegroundService(intent) else app.stopService(intent)
            prefs.edit().putBoolean("background",on).apply()
            _background.value=on
        }catch(e:RuntimeException){
            _background.value=false
            appendLog("无法开启后台服务，请检查附近设备权限")
        }
    }
    fun restoreBackground(){
        if(background.value)setBackground(true)
        if(!networkRestored && prefs.getBoolean("is_wanted",false) && aprsIs.state.value==AprsIsState.OFF)
            connectAprsIs()
        networkRestored=true
    }
    fun stopAprsIs(){
        prefs.edit().putBoolean("is_wanted",false).apply()
        aprsIs.disconnect()
    }
    private fun stationKey(config:RadioAprs)=(if(ble.isUsb)"USB" else ble.lastDeviceAddress.value)+"|"+config.call
    fun setFull(on:Boolean){
        clearPending()
        if(on){
            val conf=rfConfig.value?:return
            try{conf.validate()}catch(e:Exception){_rfNote.value=e.message.orEmpty();return}
            prefs.edit().putString("full_station",stationKey(conf)).apply()
        }
        _full.value=on
        prefs.edit().putBoolean("full_aprs",on).apply()
        _rfNote.value=if(on)if(rfConfig.value?.autoReply==0)"全功能已开启 · 自动回执和数字中继" else "全功能已开启 · 由机身自动回复，应用只做数字中继" else "已关闭自动回执和数字中继"
    }
    fun loadAprs(){
        if(!ble.canReadStock || profileJob?.isActive==true)return
        if(offlinePass.value || tuner.active || tracker.tracking.value || ble.usingSlots || audio.wanted.value || !mirror.permitsRelay || txJob?.isActive==true || _isBusy.value){
            _rfNote.value="请先结束收音或等待镜像退出，再读配置"
            return
        }
        val generation=connectionGeneration
        clearPending()
        profileJob=viewModelScope.launch{
            _rfConfig.value=null
            _full.value=false
            _rfNote.value="正在读取手台呼号、路径和前导…"
            try{
                val cfg=RadioAprs.read(ble.readFlash(0x1e000,104))
                if(generation!=connectionGeneration)return@launch
                cfg.validate()
                val wanted=prefs.getBoolean("full_aprs",false)
                _full.value=wanted && stationKey(cfg)==prefs.getString("full_station",null)
                _rfConfig.value=cfg
                _aprsConfig.value=K10AprsConfig(callsign=cfg.call.substringBefore('-'),ssid=cfg.call.substringAfter('-',"0").toInt())
                _rfNote.value=when{
                    wanted && stationKey(cfg)!=prefs.getString("full_station",null)->"设备或呼号已变化，请重新确认全功能"
                    cfg.autoReply!=0->"机身已开启自动回复，应用不重复回执"
                    full.value->"全功能已恢复 · "+cfg.call
                    else->"手台 APRS 配置已读取"
                }
            }catch(e:CancellationException){throw e}
            catch(e:Exception){if(generation==connectionGeneration)_rfNote.value=e.message?:"读取 APRS 设置失败"}
        }
    }
    private fun autoReady(config:RadioAprs)=full.value && stationKey(config)==prefs.getString("full_station",null)
    private fun decision(note:String,skip:Int=0,duplicate:Int=0,failure:Int=0,success:RadioRelay.Packet?=null){
        _relayStats.update { it.copy(pending=relay.size,skipped=it.skipped+skip,duplicates=it.duplicates+duplicate,
            failed=it.failed+failure,relayed=it.relayed+if(success?.ack==false)1 else 0,
            ack=it.ack+if(success?.ack==true)1 else 0,last=note) }
    }
    private fun maybeRelay(frame:ByteArray){
        val cfg=rfConfig.value?:return
        if(!autoReady(cfg))return
        if(uncertain){decision("上次发射未确认，请重连",skip=1);return}
        if(!normalChannel()){decision("当前为临时调频、短波或卫星跟踪",skip=1);return}
        val expired=relay.expire(clock())
        if(expired>0)decision("报文已过期",skip=expired)
        val channel=latestChannel
        if(audio.wanted.value || ble.audioOn || ble.usingSlots){
            decision("收音或槽位正在占用手台",skip=1)
            return
        }
        if(channel==null){
            decision("无法确认同频收发，跳过转发",skip=1)
            return
        }
        when(runCatching{relay.offer(cfg,frame,clock(),channel)}.getOrNull()){
            RadioRelay.Decision.QUEUED->decision("等待信道空闲")
            RadioRelay.Decision.DUPLICATE->{decision("重复报文",duplicate=1);return}
            RadioRelay.Decision.FULL->{decision("待发队列已满",skip=1);return}
            else->{decision("无需回执或路径不匹配",skip=1);return}
        }
        if(relayWorker?.isActive==true)return
        val epoch=rfEpoch
        relayWorker=viewModelScope.launch{
            while(epoch==rfEpoch && relay.size>0 && autoReady(cfg)){
                delay(100)
                if(epoch!=rfEpoch)break
                val count=relay.expire(clock())
                if(count>0)decision("等待超时，跳过旧报文",skip=count)
                if(uncertain || !normalChannel()){
                    val left=relay.size
                    relay.clear()
                    decision(if(uncertain)"上次发送未确认，暂停转发" else "工作模式已改变",skip=left)
                    break
                }
                if(!canTransmit() || txJob?.isActive==true)continue
                val item=relay.next(clock())?:continue
                transmit(item.packet.bytes,item)
                txJob?.join()
            }
        }
    }
    private fun normalChannel()=ble.lastStockStatus?.control==0 && _shortwave.value?.active!=true &&
        !tracker.tracking.value && !tuner.active && shortwaveJob?.isActive!=true
    private fun canTransmit()=ble.canReadStock && liveReady.value && !ble.usingSlots && !_isBusy.value &&
        !ble.audioOn && !audio.wanted.value && mirror.permitsRelay && !uncertain && normalChannel() &&
        _switchingSide.value==null && profileJob?.isActive!=true
    fun sendMessage(to:String,text:String){
        try{
            val cfg=checkNotNull(rfConfig.value){"请先读取手台 APRS 配置"}
            val id=((nextMessage+1)%100000)
            val frame=cfg.message(to,text,id.toString())
            nextMessage=id
            prefs.edit().putInt("message_id",id).apply()
            transmit(frame)
        }catch(e:Exception){_rfNote.value=e.message.orEmpty()}
    }
    fun sendBeacon(){
        try{
            val cfg=checkNotNull(rfConfig.value){"请先读取手台 APRS 配置"}
            updateSatelliteObserver()
            val obs=checkNotNull(satelliteObserver.value){"等待手台或手机有效定位"}
            transmit(cfg.beacon(obs.lat,obs.lon))
        }catch(e:Exception){_rfNote.value=e.message.orEmpty()}
    }
    private fun transmit(frame:ByteArray,item:RadioRelay.Pending?=null){
        if(txJob?.isActive==true||!canTransmit()){
            if(item==null)_rfNote.value=if(uncertain)"上次发射结果未知，请重连后再试" else "请等待手台空闲，结束收音、调频或写频后再发送"
            return
        }
        val epoch=rfEpoch
        val config=rfConfig.value?:return
        val owner=connectionGeneration
        fun allowed()=owner==connectionGeneration && epoch==rfEpoch && config==rfConfig.value &&
            canTransmit() && (item==null || autoReady(config) && relay.owns(item) && clock()<item.expires)
        txJob=viewModelScope.launch {
            if(!allowed())return@launch
            _packetSending.value=true
            mirror.sendingPacket=true
            var submitted=false
            try{
                if(item!=null){
                    // Do not send a delayed packet on a channel selected after RX.
                    // One fresh status read, no NOR lookup, no retry of an uncertain TX.
                    val fresh=ble.mirrorMeters()
                    if(!allowed())return@launch
                    val observed=fresh?.let(RadioRelay.Channel::from)
                    if(fresh!=null)latestChannel=observed
                    if(observed==null || observed!=item.channel){
                        relay.discard(item)
                        decision(when {
                            fresh==null->"无法确认当前信道"
                            fresh.activeSide!=item.channel?.side->"信道已切换，跳过旧报文"
                            observed==null->"无法确认同频收发，跳过转发"
                            else->"信道已切换，跳过旧报文"
                        },skip=1)
                        return@launch
                    }
                }else _rfNote.value="等待手台发射回执…"
                ble.sendAprsFrame(frame){allowed().also { submitted=it }}
                if(owner!=connectionGeneration)return@launch
                _tncTxCount.value++
                Ax25Aprs.decodeAX25(frame,AprsDirection.TX)?.let { addPacket(it) }
                if(epoch!=rfEpoch)return@launch
                if(item!=null){
                    relay.accepted(item,clock())
                    decision((if(item.packet.ack)"已回执 " else "已中继 ")+item.packet.source,success=item.packet)
                }else _rfNote.value="手台已接受发射 · 等待对方接收"
            }catch(e:CancellationException){throw e}
            catch(e:Exception){
                if(owner!=connectionGeneration || epoch!=rfEpoch)return@launch
                if(!submitted && item!=null){
                    if(e.message.orEmpty().contains("超时") && relay.busy(item,clock())){
                        decision("信道读取超时，重新核对 "+item.retries+"/2")
                        return@launch
                    }
                    relay.discard(item)
                    decision("发送条件已变化，取消转发",skip=1)
                    return@launch
                }
                if(item!=null && e is K10BleManager.AprsBusy && relay.busy(item,clock())){
                    decision("手台忙，等待重试 "+item.retries+"/2")
                    return@launch
                }
                uncertain=submitted && e !is K10BleManager.AprsBusy &&
                    (e.message.orEmpty().contains("超时") || e.message.orEmpty().contains("回执长度"))
                val note=if(uncertain)"发射未确认，未重发。请重连后再试" else e.message?:"手台未接受报文"
                if(item!=null){
                    if(uncertain)relay.quarantine(item,clock()) else relay.discard(item)
                    decision(note,failure=1)
                }
                if(uncertain || item==null)_rfNote.value=note
                appendLog("APRS · "+note)
            }finally{
                if(owner==connectionGeneration){
                    mirror.sendingPacket=false
                    _packetSending.value=false
                }
            }
        }
    }

    init {
        prefs.registerOnSharedPreferenceChangeListener(settingsListener)
        ble.onLog = { appendLog(it) }
        mirror.onMeters = { status ->
            offlinePass.value=status.control==3
            latestChannel=RadioRelay.Channel.from(status)
            updateBattery(status.battery,status.gauge)
            updateSignal(status)
            updateRadioGps(status.gps)
            _reportMode.value=status.reportMode
        }
        ble.onAudioStatus = { body ->
            if (body.size >= 12) body.readU16LE(8).takeIf { it in 400..1000 }?.let {
                _batteryVoltage.value = it / 100.0
            }
            val signal = ble.lastStockStatus?.rssi?.takeIf { it > 0 }?.let { it / 2 - 160 }
            audio.enqueueStatus(body, signal)
        }
        ble.onAdpcmFrame = { body, ts ->
            if ((body.size == 165 || body.size == 229) && body[1].toInt() and 0x80 != 0) {
                _batteryBars.value = ((body[1].toInt() ushr 1) and 7).coerceAtMost(5)
            }
            audio.enqueueAudio(body, ts)
        }
        ble.onAudioFrame = { data, ts -> audio.onLegacy12BitFrame(data, ts) }
        audio.onStatusCallback = { viewModelScope.launch { tracker.tick() } }
        ble.onAcars={batch,invalid,gaps->
            viewModelScope.launch {if(acars.enabled.value)acars.accept(batch,invalid,gaps)}
        }
        ble.onAprsFrameReceived = { ax25 ->
            val pkt = Ax25Aprs.decodeAX25(ax25, AprsDirection.RX)
            if (pkt != null) {
                _tncRxCount.value += 1
                val owner=connectionGeneration
                viewModelScope.launch { if(owner==connectionGeneration)maybeRelay(ax25) }
                addPacket(pkt)
                if (_igateEnabled.value) {
                    aprsIs.gateRfPacket(pkt, effectiveIgateCallsign())
                }
            }
        }
        ble.onRadioPosition = { fix -> viewModelScope.launch { updateRadioGps(fix) } }
        ble.onConnectedReady = {
            connectionJob?.cancel()
            connectionGeneration++
            if(ble.isUsb && acars.enabled.value){
                acars.enabled.value=false
                ble.acarsMode(false)
            }
            if(ble.acarsOnly)appendLog("ACARS 蓝牙通知已就绪")
            else connectionJob = viewModelScope.launch { onRadioConnected() }
        }
        ble.onDisconnected = {
            connectionGeneration++
            connectionJob?.cancel()
            connectionJob = null
            nextLiveProbe = 0L
            liveFailures = 0
            nextFrequencyProbe = 0L
            nextMeterProbe = 0L
            lastLiveError = null
            clearPending()
            _packetSending.value=false
            mirror.sendingPacket=false
            profileJob?.cancel()
            _rfConfig.value=null
            _full.value=false
            _rfNote.value="等待重新连接手台"
            uncertain=false
            mirror.disconnected(ble.retrying.value)
            audio.mirrorPlayback(false)
            audio.resetSession()
            _liveReady.value = false
            latestChannel=null
            _radioGps.value = null
            radioGpsReceivedAt = 0L
            updateSatelliteObserver()
            _reportMode.value = 0
            _shortwave.value = null
            tuner.reset()
            fmStop?.cancel()
            fmStop = null
            tracker.disconnected()
            offlinePass.value=false
            offlineNote.value=""
            shortwaveJob?.cancel()
            batteryCalibration = null
            batteryThresholds = null
            audio.setHooked(false)
            _settingsSource.value = SettingsSource.DEFAULTS
            _settingsDirty.value=false
            _stockSettings.value=K10StockSettings()
            _aprsConfig.value=K10AprsConfig()
            _noiseLevel.value=0
            _glitchLevel.value=0
            _statusBanner.value=null
            _batteryBars.value = null
            _switchingSide.value = null
            _batteryAdc.value = 0
            _batteryVoltage.value = null
            _vfoA.value = null
            _vfoB.value = null
            _rssiDbmA.value = null
            _rssiDbmB.value = null
            if (audio.wanted.value) audio.setStreamState(AudioStreamState.Waiting)
            else audio.setStreamState(AudioStreamState.Off)
        }

        aprsIs.onPacketReceived = { pkt ->
            if (pkt.latitude != null && pkt.longitude != null) {
                val next = _isStations.value.toMutableMap()
                next[pkt.mapDisplayName] = pkt
                if (next.size > 800) {
                    val oldest = next.entries.minByOrNull { it.value.timestampMs }?.key
                    if (oldest != null) next.remove(oldest)
                }
                _isStations.value = next
            }
            addPacket(pkt)
        }

        refreshPhoneLocation()
        loadCachedTles()
        startAutoPolling()
        viewModelScope.launch {
            tracker.refreshAmsatStatus()
            recomputePasses()
        }
    }

    fun setShowBleSheet(show: Boolean) { _showBleSheet.value = show }
    fun setChannelScanLimit(limit: Int) { _channelScanLimit.value = limit.coerceIn(1, Stock53.CHANNEL_COUNT) }
    fun clearLogs() { _logs.value = emptyList() }
    fun clearBanner() { _statusBanner.value = null }

    @Synchronized fun appendLog(msg: String) {
        val line = "[${timeFmt.format(Date())}] $msg"
        _logs.value = (_logs.value + line).takeLast(300)
    }

    fun effectiveIgateCallsign(): String =
        _igateCallsign.value.trim().uppercase(Locale.US).ifEmpty { _aprsConfig.value.fullCallsign }

    fun setIgateEnabled(enabled: Boolean) {
        _igateEnabled.value = enabled
        if(!enabled)aprsIs.clearQueued()
        prefs.edit().putBoolean("igate_enabled",enabled).apply()
    }

    fun setIgateCallsign(call: String) {
        val value=call.uppercase(Locale.US)
        if(value==igateCallsign.value)return
        if(aprsIs.state.value!=AprsIsState.OFF)stopAprsIs()
        _igateCallsign.value = value
        prefs.edit().putString("igate_call", _igateCallsign.value).apply()
    }

    fun setIgateServer(server: String) {
        if(igateServer.value==server)return
        // Never send a previously stored passcode to a new host.
        if(aprsIs.state.value!=AprsIsState.OFF)stopAprsIs()
        setPass("")
        _igateServer.value = server
        prefs.edit().putString("igate_server", server).apply()
    }

    fun setAprsIsRadiusKm(km: Int) {
        if(km==_aprsIsRadiusKm.value)return
        _aprsIsRadiusKm.value = km
        prefs.edit().putInt("aprs_radius_km", km).apply()
        if(aprsIs.state.value!=AprsIsState.OFF)connectAprsIs(centerLat=lastCenter?.first,centerLon=lastCenter?.second)
    }

    fun setMapMaxAgeMinutes(mins: Int) {
        _mapMaxAgeMinutes.value = mins
        prefs.edit().putInt("map_max_age_min", mins).apply()
    }

    private fun addPacket(pkt: AprsPacket) {
        _packets.update { (listOf(pkt) + it).take(300) }
    }

    @SuppressLint("MissingPermission")
    fun refreshPhoneLocation() {
        updateSatelliteObserver()
        try {
            val lm = getApplication<Application>().getSystemService(Context.LOCATION_SERVICE) as LocationManager
            val providers = listOf(LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER, LocationManager.PASSIVE_PROVIDER)
            var best: Location? = null
            for (p in providers) {
                if (p != LocationManager.PASSIVE_PROVIDER) {
                    // again for the same listener and provider: replaces the earlier request
                    try { lm.requestLocationUpdates(p, 60_000L, 0f, locationListener, Looper.getMainLooper()) } catch (_: Exception) { }
                }
                val loc = try { lm.getLastKnownLocation(p) } catch (_: Exception) { null }
                if (loc != null && (best == null || loc.time > best.time)) best = loc
            }
            // An old position may be from another town: wait for a new one
            if (best != null && System.currentTimeMillis() - best.time < 30 * 60_000L) takeLocation(best)
        } catch (_: Exception) {
        }
    }

    private fun takeLocation(loc: Location) {
        if (loc.time < phoneFixTime) return
        phoneFixTime = loc.time
        _phoneLat.value = loc.latitude
        _phoneLon.value = loc.longitude
        _phoneAlt.value = loc.altitude
        hasPhoneFix = true
        updateSatelliteObserver()
    }

    private suspend fun shakeHands(): String =
        if (hasPhoneFix) ble.handshake(_phoneLat.value, _phoneLon.value, _phoneAlt.value) else ble.handshake()

    // MARK: - Radio Lifecycle & Boost

    private suspend fun onRadioConnected() {
        _settingsSource.value = SettingsSource.DEFAULTS
        _statusBanner.value = null
        refreshPhoneLocation()
        try {
            ble.handshake()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            _statusBanner.value = "连接手台失败 · ${e.message}"
            return
        }
        if (!ble.canReadStock) {
            _statusBanner.value = "手台需要写频密码，请使用配套写频工具"
            return
        }
        try {
            applyLiveStatus(ble.readLiveStatus(initial = true))
        } catch (e: CancellationException) {
            if (e !is kotlinx.coroutines.TimeoutCancellationException) throw e
            initialStatusMissing()
        } catch (e: Exception) {
            if (!ble.canReadStock) return
            appendLog("首次实时状态读取失败 · ${e.message}")
            initialStatusMissing()
        }
        if (!_liveReady.value && ble.canReadStock) {
            readFrequencyFallback()
            if (ble.canReadStock && !ble.audioOn) refreshFallbackMeters()
        }
        audio.setBoosting(false)
        // CPS reads suspend the stock scanner for up to four half-second
        // ticks. Use live RAM on connect and read settings on explicit request.
        if (_liveReady.value && ble.lastStockStatus?.gauge == null && ble.canReadStock) {
            runCatching { readBatteryCalibration() }
            if (ble.canReadStock) updateBattery(runCatching { ble.readBatteryRaw() }.getOrDefault(_batteryAdc.value))
            readRadioSettingsInternal(silent = true)
        }
        if (liveReady.value && tracker.fmTracking.value) stopAudioForFm()
        else if (liveReady.value && audio.wanted.value) startAudioStreamNow()
        // Restore independently: a quiet mirror is a valid receiver. Never
        // hold connectionJob open while a listener needs telemetry polling.
        if(prefs.getBoolean("full_aprs",false)){
            val owner=connectionGeneration
            viewModelScope.launch{
                var tries=0
                while(owner==connectionGeneration && ble.canReadStock && rfConfig.value==null &&
                    prefs.getBoolean("full_aprs",false) && tries<3){
                    if(!liveReady.value || offlinePass.value || tuner.active || tracker.tracking.value || !mirror.permitsRelay || audio.wanted.value || ble.usingSlots || isBusy.value){
                        delay(500)
                        continue
                    }
                    loadAprs()
                    profileJob?.join()
                    tries++
                    if(rfConfig.value==null)delay(2500L*tries)
                }
            }
        }
    }

    private fun observerPosition(): Pair<Double, Double> =
        _radioGps.value?.let { it.latitude to it.longitude } ?: (_phoneLat.value to _phoneLon.value)

    private fun updateRadioGps(fix: Stock53.Gps?) {
        if (fix != null) radioGpsReceivedAt = System.currentTimeMillis()
        _radioGps.value = fix
        updateSatelliteObserver()
    }

    private fun updateSatelliteObserver() {
        val now = System.currentTimeMillis()
        val radio = _radioGps.value
        val next = when {
            radio != null && now-radioGpsReceivedAt in 0..120_000L ->
                Observer(radio.latitude, radio.longitude, radio.altitude?.toDouble() ?: 0.0, true)
            hasPhoneFix && now-phoneFixTime in 0..1_800_000L ->
                Observer(_phoneLat.value, _phoneLon.value, _phoneAlt.value, false)
            else -> null
        }
        _satelliteObserver.value = next
        val old = forecastOrigin
        if (next == null) {
            passJob?.cancel()
            forecastOrigin = null
            _upcomingPasses.value = emptyList()
        } else if (old == null || old.radio != next.radio || abs(old.lat-next.lat)>0.005 ||
            abs(old.lon-next.lon)>0.005 || abs(old.altitude-next.altitude)>200) recomputePasses()
    }

    private suspend fun startAudioStreamNow() {
        if (_isBusy.value || offlinePass.value || tracker.fmTracking.value || !audio.wanted.value || audio.streamState.value == AudioStreamState.Starting) return
        if (!ble.state.value.isConnected) {
            audio.setStreamState(AudioStreamState.Waiting)
            return
        }
        if (!_liveReady.value) {
            audio.setStreamState(AudioStreamState.Waiting)
            refreshTelemetry()
            return
        }
        if (!ble.audioAllowed) {
            audio.setStreamState(AudioStreamState.Failed("请更新工作台固件，或将蓝牙上报切换到原厂 APRS 模式"))
            return
        }
        val generation = connectionGeneration
        audio.setStreamState(AudioStreamState.Starting)
        if (!ble.isUsb && audio.boost.value) audio.setHooked(ble.requestConnectionPriority(high = true))
        try {
            val started = ble.audio(1)
            if (generation != connectionGeneration || !audio.wanted.value) return
            if (started) {
                audio.setStreamState(AudioStreamState.On)
            } else {
                audio.setStreamState(AudioStreamState.Failed("请退出短波、发射或插件后再开启音频"))
            }
        } catch (e: Exception) {
            if (generation == connectionGeneration && audio.wanted.value)
                audio.setStreamState(AudioStreamState.Failed(e.message ?: "无法启动音频"))
        }
    }

    fun syncTimeAndLocationToRadio() {
        if(!readyForCps())return
        viewModelScope.launch {
            refreshPhoneLocation()
            try {
                val fw = shakeHands()
                _statusBanner.value = if (hasPhoneFix) "时钟和手机定位已同步 · $fw" else "时钟已同步，等待手机定位 · $fw"
            } catch (e: Exception) {
                _statusBanner.value = "同步失败 · ${e.message}"
            }
        }
    }

    private suspend fun restoreSavedChannel() {
        tuner.restore { ble.reloadConfig() }
    }

    private var shortwaveJob: Job? = null

    private val _swBusy=MutableStateFlow(false)
    val swBusy=_swBusy.asStateFlow()

    fun readShortwave() {
        if(offlinePass.value || shortwaveJob?.isActive==true)return
        _swBusy.value=true
        _statusBanner.value=null
        shortwaveJob=viewModelScope.launch {
            try {
                _shortwave.value=ble.shortwave()
            }catch(e:CancellationException){throw e}
            catch(e:Exception){_statusBanner.value="短波状态 · ${e.message}"}
            finally{_swBusy.value=false}
        }
    }

    fun tuneShortwave(hz: Long, mode: Int, bfo: Int, filter: Int, att: Int, volume: Int) {
        if (shortwaveJob?.isActive == true) return
        _swBusy.value=true
        _statusBanner.value=null
        shortwaveJob = viewModelScope.launch {
            try {
                check(!offlinePass.value && !tracker.tracking.value){"请先停止卫星跟踪"}
                require(mode in 1..3 && hz in 150000..30000000) { "请输入有效的短波频率" }
                require(bfo in -15880..15880 && filter in 0..255 && att in 0..37 && volume in 0..63) { "短波参数超出范围" }
                if (mode == 1) require(hz % 1000 == 0L) { "AM 使用 1 kHz 步进" }
                else require(hz>=1_800_000){"边带频率范围为 1.800–30.000 MHz"}
                if (audio.wanted.value) {
                    if (ble.audioOn) check(ble.audio(0)) { "请先关闭收音" }
                    audio.setWanted(false)
                    audio.resetSession()
                    audio.setStreamState(AudioStreamState.Off)
                }
                if (tuner.active || ble.lastStockStatus?.control==1) restoreSavedChannel()
                val body = java.nio.ByteBuffer.allocate(12).order(java.nio.ByteOrder.LITTLE_ENDIAN)
                    .put(1).put(mode.toByte()).putInt(hz.toInt()).putShort(bfo.toShort())
                    .put(filter.toByte()).put(att.toByte()).put(volume.toByte()).put(0).array()
                val result=ble.shortwave(body)
                _shortwave.value=result
                check(result.present && result.active && result.mode==mode && result.hz==hz){"芯片未确认当前频率"}
            } catch(e:CancellationException){throw e}
            catch (e: Exception) {
                _statusBanner.value = "短波调谐失败 · ${e.message}"
            } finally{_swBusy.value=false}
        }
    }

    fun closeShortwave() {
        val pending = shortwaveJob
        val owner=connectionGeneration
        shortwaveJob=viewModelScope.launch {
            pending?.join()
            if (owner==connectionGeneration && _liveReady.value && (_shortwave.value?.active==true || ble.lastStockStatus?.control==2)) {
                try { _shortwave.value = ble.shortwave(byteArrayOf(2)); applyLiveStatus(ble.readLiveStatus()) }
                catch (e: Exception) { _statusBanner.value = e.message }
            }
        }
    }

    fun restoreRadio() {
        if (offlinePass.value) return
        tracker.radioReleased()
        viewModelScope.launch {
            try {
                restoreSavedChannel()
                _statusBanner.value = "已恢复原信道"
            }
            catch (e: Exception) { _statusBanner.value = e.message }
        }
    }

    // FM uses the radio speaker. A previous START may still be waiting for
    // its reply, so let the transport serialize OFF before the first tune.
    private fun stopAudioForFm() {
        if (fmStop?.isActive == true) return
        val stop = ble.audioOn || ble.lastStockStatus?.audio == true ||
            audio.streamState.value == AudioStreamState.Starting
        if (audio.wanted.value || stop) {
            sstvStartedStream = false
            if (audio.wanted.value) audio.setWanted(false)
            audio.resetSession()
            audio.setStreamState(AudioStreamState.Off)
        }
        if (!stop || !ble.canReadStock) return
        val owner = connectionGeneration
        fmStop = viewModelScope.launch {
            if (mirror.active) mirror.stopAndJoin()
            if (connectionGeneration != owner || !ble.canReadStock) return@launch
            try {
                if (!ble.audio(0)) appendLog("FM 跟踪 · 尚未确认收音关闭")
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) { appendLog("FM 跟踪 · 关闭收音未获确认") }
        }
    }

    var sstvStartedStream=false
    fun toggleAudioStream(on: Boolean) {
        if (on && (tracker.fmTracking.value || offlinePass.value || _isBusy.value)) return
        if(!on)sstvStartedStream=false
        audio.setWanted(on)
        viewModelScope.launch {
            if (on) {
                startAudioStreamNow()
            } else {
                audio.resetSession()
                audio.setStreamState(AudioStreamState.Off)
                if (ble.canReadStock && ble.audioOn) {
                    try {
                        if (!ble.audio(0)) _statusBanner.value = "手台尚未关闭收音，请重试"
                    } catch (e: CancellationException) { throw e }
                    catch (e: Exception) { appendLog("停止收音未获确认 · ${e.message}") }
                }
            }
        }
    }

    fun setAudioBoost(enabled: Boolean) {
        audio.setBoost(enabled)
        audio.setBoosting(false)
        if (ble.state.value.isConnected) {
            val ok = ble.requestConnectionPriority(high = enabled)
            audio.setHooked(enabled && ok)
        } else if (!enabled) {
            audio.setHooked(false)
        }
    }

    // MARK: - Telemetry Polling (traffic-aware)

    private fun startAutoPolling() {
        pollingJob = viewModelScope.launch {
            while (isActive) {
                delay(2500L)
                updateSatelliteObserver()
                if (ble.canReadStock && !_isBusy.value && (!ble.hasRecentAudioTraffic || tuner.active)) {
                    refreshTelemetryOnce()
                }
            }
        }
    }

    private fun initialStatusMissing() {
        nextLiveProbe = android.os.SystemClock.elapsedRealtime() + 2500L
        lastLiveError = "已连接，等待手台实时状态。若持续无回复，请更新工作台主固件和配套资源。"
        _statusBanner.value = lastLiveError
    }

    private fun updateFrequencies(pair: Stock53.FrequencyPair) {
        _stockSettings.value = _stockSettings.value.copy(mainVfoB = pair.mainB)
        val rows = pair.sides.map { VfoLiveState(it.index == Stock53.CHANNEL_COUNT, it, frequencyOnly = true) }
        _vfoA.value = rows[0]
        _vfoB.value = rows[1]
    }

    private suspend fun readFrequencyFallback() {
        val generation = connectionGeneration
        try {
            val pair = ble.readFrequencies()
            if (generation != connectionGeneration || !ble.canReadStock || _liveReady.value) return
            updateFrequencies(pair)
            if (_statusBanner.value == lastLiveError) _statusBanner.value = null
            nextFrequencyProbe = 0L
        } catch (e: Exception) {
            if (generation != connectionGeneration || !ble.canReadStock) return
            nextFrequencyProbe = android.os.SystemClock.elapsedRealtime() + 10000L
            if (ble.audioOn) return
            // Keep a readable screen when both live requests time out.
            // Read bookmarks once, then retry live status independently.
            if (_vfoA.value == null && _vfoB.value == null) readSavedDisplay()
            else if (_vfoA.value?.frequencyOnly == true) initialStatusMissing()
        }
    }

    private suspend fun readSavedDisplay() {
        val generation = connectionGeneration
        try {
            val selection = ble.readFlash(Stock53.DISPLAY_BASE, 4)
            for (side in 0..1) {
                val index = selection.readU16LE(side * 2)
                val address = Stock53.displayAddress(index, side) ?: continue
                val attribute = if (index < Stock53.CHANNEL_COUNT)
                    ble.readFlash(Stock53.ATTRIBUTE_BASE + index, 1).single().toInt() and 255 else 0
                if (attribute == 255) continue
                val record = ble.readFlash(address, Stock53.CHANNEL_BYTES)
                val channel = Stock53.savedDisplayChannel(index, record, attribute) ?: continue
                if (generation != connectionGeneration || !ble.canReadStock || _liveReady.value) return
                val row = VfoLiveState(index >= Stock53.CHANNEL_COUNT, channel)
                if (side == 0) _vfoA.value = row else _vfoB.value = row
            }
        } catch (e: Exception) {
            appendLog("读取已保存频率失败 · ${e.message}")
        }
    }

    fun refreshTelemetry() {
        viewModelScope.launch { refreshTelemetryOnce(manual = true) }
    }

    private suspend fun refreshTelemetryOnce(manual: Boolean = false) {
        if (ble.usingSlots || _packetSending.value || shortwaveJob?.isActive==true || mirror.active || !ble.canReadStock || _switchingSide.value != null || refreshing || connectionJob?.isActive == true || _isBusy.value) return
        if ((ble.hasRecentAudioTraffic && !tuner.active) || audio.streamState.value == AudioStreamState.Starting) return
        if (tuner.restoring || tuner.pending.value != null) return
        val generation = connectionGeneration
        val revision = tuner.revision
        refreshing = true
        try {
            if (_liveReady.value || manual || android.os.SystemClock.elapsedRealtime() >= nextLiveProbe) {
                try {
                    val status = ble.readLiveStatus(tuning = tuner.active)
                    if (_isBusy.value || generation != connectionGeneration || revision != tuner.revision || !ble.canReadStock) return
                    val recovered = !_liveReady.value
                    if (!tuner.accept(status, revision)) return
                    // A short control reply can get lost even though a
                    // subsequent 07B1 confirms that the radio started audio.
                    if (tracker.fmTracking.value) {
                        if (status.audio) stopAudioForFm()
                    } else if (audio.wanted.value) {
                        val state = audio.streamState.value
                        if (recovered || state == AudioStreamState.Waiting ||
                            (state is AudioStreamState.Failed && status.audio && !ble.audioOn && ble.audioAllowed) ||
                            (state == AudioStreamState.On && !status.audio && ble.audioAllowed)) {
                            startAudioStreamNow()
                        } else if (state == AudioStreamState.On && status.audio && !ble.isUsb) {
                            try {
                                ble.checkAudioDelivery(status) { audio.wanted.value && generation == connectionGeneration }
                            } catch (e: CancellationException) {
                                throw e
                            } catch (e: Exception) {
                                if (generation == connectionGeneration && audio.wanted.value) {
                                    appendLog("蓝牙音频检查失败 · ${e.message}")
                                    if (!ble.audioOn) audio.setStreamState(AudioStreamState.Waiting)
                                }
                            }
                        }
                    }
                    return
                } catch (e: Exception) {
                    if (generation != connectionGeneration || !ble.canReadStock) return
                    if (revision != tuner.revision) return
                    liveFailures++
                    if (tuner.active) {
                        if (liveFailures == 2) _statusBanner.value = "实时读回延迟，继续保持临时接收"
                        return
                    }
                    if (ble.audioOn) {
                        // Do not run CPS while audio owns the ADC. A missing
                        // status must not clear the active receiver or audio.
                        if (liveFailures == 2) initialStatusMissing()
                        return
                    }
                    if (_liveReady.value && liveFailures == 1) return
                    if (_liveReady.value) {
                        _liveReady.value = false
                        nextFrequencyProbe = 0L
                        initialStatusMissing()
                    }
                    nextLiveProbe = android.os.SystemClock.elapsedRealtime() + 5000L
                    appendLog("实时状态暂不可用，保留当前显示")
                }
            }
            if (ble.audioOn) return
            if (manual || android.os.SystemClock.elapsedRealtime() >= nextFrequencyProbe) readFrequencyFallback()
            if (generation != connectionGeneration || !ble.canReadStock || ble.audioOn) return
            if (manual || android.os.SystemClock.elapsedRealtime() >= nextMeterProbe) refreshFallbackMeters()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            appendLog("读取手台状态失败 · ${e.message}")
        } finally {
            refreshing = false
        }
    }

    private suspend fun readBatteryCalibration() {
        val levels = ble.readFlash(0x020118, 12)
        val thresholds = List(6) { levels.readU16LE(it * 2) }
        batteryCalibration = thresholds[3].takeIf { it in 1000..4095 }
        batteryThresholds = thresholds.takeIf {
            it.all { n -> n in 1..4095 } && it.zipWithNext().all { (a, b) -> a < b }
        }
    }

    private suspend fun refreshFallbackMeters() {
        val generation = connectionGeneration
        var missing = false
        suspend fun readOne(block: suspend () -> Unit) {
            if (!ble.canReadStock || ble.audioOn || generation != connectionGeneration) return
            try {
                block()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                missing = true
                appendLog(e.message ?: "手台未回复")
            }
        }
        // The two stock requests are independent. Never let a missing
        // RSSI reply starve the battery request or the next live probe.
        if (batteryCalibration == null) readOne { readBatteryCalibration() }
        readOne { updateBattery(ble.readBatteryRaw()) }
        readOne { refreshSignal() }
        if (missing && liveFailures >= 2 && batteryCalibration != null) {
            // Validate the stock CPS channel before considering a reconnect.
            readOne { readBatteryCalibration() }
        }
        if (generation == connectionGeneration) nextMeterProbe =
            android.os.SystemClock.elapsedRealtime() + if (missing) 15000L else 5000L
    }

    private suspend fun refreshSignal() {
        val rssi = ble.readRssi()
        val sideB = _stockSettings.value.mainVfoB && !_stockSettings.value.dualWatch
        val dbm = rssi.rssi.takeIf { it > 0 }?.let { it / 2 - 160 }
        _rssiDbmA.value = dbm.takeIf { !sideB && !_stockSettings.value.dualWatch }
        _rssiDbmB.value = dbm.takeIf { sideB }
        _noiseLevel.value = rssi.noise
        _glitchLevel.value = rssi.glitch
    }

    private fun applyLiveStatus(status: Stock53.LiveStatus) {
        if (!_isBusy.value && offlinePass.value && status.control==0)
            offlineNote.value="手台任务已结束"
        offlinePass.value=status.control==3
        latestChannel=RadioRelay.Channel.from(status)
        if (status.gps != null || status.reportMode != 7 ||
            System.currentTimeMillis() - radioGpsReceivedAt > 10000) updateRadioGps(status.gps)
        _reportMode.value = status.reportMode
        _stockSettings.value = _stockSettings.value.copy(mainVfoB = status.activeSide == 1,
            dualWatch = if(_settingsDirty.value) _stockSettings.value.dualWatch else status.gauge?.dualWatch ?: _stockSettings.value.dualWatch)
        val a = status.sides[0]
        val b = status.sides[1]
        _vfoA.value = VfoLiveState(a.index >= Stock53.CHANNEL_COUNT, a)
        _vfoB.value = VfoLiveState(b.index >= Stock53.CHANNEL_COUNT, b)
        liveFailures = 0
        _liveReady.value = true
        if (lastLiveError != null && _statusBanner.value == lastLiveError) _statusBanner.value = null
        lastLiveError = null
        updateSignal(status)
        updateBattery(status.battery, status.gauge)
    }

    private fun updateSignal(status:Stock53.LiveStatus){
        _noiseLevel.value = status.noise
        _glitchLevel.value = status.glitch
        val strength = status.rssi.takeIf { it > 0 }?.let { it / 2 - 160 }
        _rssiDbmA.value = strength.takeIf { status.receiveSide == 0 }
        _rssiDbmB.value = strength.takeIf { status.receiveSide == 1 }
    }

    private fun updateBattery(adc: Int, gauge: Stock53.Gauge? = null) {
        if (adc in 1..4095) _batteryAdc.value = adc
        if (gauge != null) _batteryBars.value = gauge.bars
        else if (batteryThresholds != null) _batteryBars.value = batteryThresholds?.count { adc > it }?.coerceAtMost(5)
        _batteryVoltage.value = gauge?.centivolts?.div(100.0)
            ?: batteryCalibration?.let { (adc * 7.6 / it).takeIf { volts -> volts in 4.0..10.0 } }
    }

    fun selectSide(side: Int) {
        if ((!_liveReady.value && !ble.usbPanel) || _isBusy.value || _switchingSide.value != null) return
        if (offlinePass.value || tuner.active || tracker.tracking.value) {
            _statusBanner.value = "请先恢复原信道，再切换主侧"
            return
        }
        if (_stockSettings.value.mainVfoB == (side == 1)) return
        val generation = connectionGeneration
        _switchingSide.value = side
        viewModelScope.launch {
            try {
                ble.selectSide(side)
                // Poll for the OEM key release without repeating the key.
                repeat(5) {
                    delay(if (it == 0) 140L else 200L)
                    if (generation != connectionGeneration) return@launch
                    if (ble.isUsb && !ble.enhanced) {
                        val pair = ble.readFrequencies()
                        if (pair.mainB != (side == 1)) return@repeat
                        updateFrequencies(pair)
                    } else {
                        val confirmed = ble.readLiveStatus()
                        if (confirmed.activeSide != side) return@repeat
                        applyLiveStatus(confirmed)
                    }
                    _statusBanner.value = null
                    return@launch
                }
                error("手台未确认主侧变化，请刷新")
            } catch (e: Exception) {
                if (generation == connectionGeneration) _statusBanner.value = "切换失败 · ${e.message}"
            } finally {
                if (generation == connectionGeneration) _switchingSide.value = null
            }
        }
    }

    fun sMeterFromDbm(dbm: Int?): Int {
        if (dbm == null) return 0
        return ((dbm + 127) / 6).coerceIn(0, 9)
    }

    fun liveTune(rxMHz: Double, step: Boolean = false, side: Int = 255) {
        if (offlinePass.value || !rxMHz.isFinite() || rxMHz !in 25.0..580.0 || !_liveReady.value || tuner.restoring ||
            _switchingSide.value != null || _isBusy.value || tracker.tracking.value || ble.usingSlots ||
            _packetSending.value || _shortwave.value?.active == true || shortwaveJob?.isActive == true) return
        val selected = if (side in 0..1) side else if (_stockSettings.value.mainVfoB) 1 else 0
        val hz = (rxMHz * 100_000.0).roundToLong() * 10
        _statusBanner.value = null
        tuner.request(LiveTuner.Target(hz, selected), step)
    }

    // MARK: - Channels Read / Write / CSV / BIN

    private fun readyForCps():Boolean{
        if(isBusy.value)return false
        val note=when{
            !ble.canReadStock->"请等待手台连接和握手完成"
            ble.usingSlots || packetSending.value->"请等待当前传输结束"
            audio.wanted.value || ble.audioOn || tracker.tracking.value || _shortwave.value?.active==true ||
                shortwaveJob?.isActive==true || tuner.active || ble.lastStockStatus?.control in listOf(1,2,3)->
                "请先结束收音、临时调频、短波或卫星跟踪"
            else->return true
        }
        _statusBanner.value=note
        return false
    }

    fun readChannels() {
        if(!readyForCps())return
        viewModelScope.launch {
            _isBusy.value = true
            _progress.value = 0f
            _statusBanner.value = "正在读取手台信道…"
            try {
                val owner=connectionGeneration
                val count = _channelScanLimit.value
                val attrs = ble.readFlash(Stock53.ATTRIBUTE_BASE, count)
                val snapshot = mutableMapOf<Int, Stock53.ChannelRecord>()
                val list = (0 until count).map { i ->
                    val attribute = attrs[i].toInt() and 255
                    val raw = if (attribute != 255) ble.readFlash(Stock53.channelAddress(i), 64)
                        else ByteArray(64) { 0xFF.toByte() }
                    val record = Stock53.ChannelRecord(raw, attribute)
                    snapshot[i] = record
                    _progress.value = (i + 1).toFloat() / count
                    record.decode(i)
                }
                check(owner==connectionGeneration){"手台连接已改变"}
                _channels.value = list
                recordsRead.clear()
                recordsRead.putAll(snapshot)
                editedSlots.clear()
                channelRadio=radioId()
                _pendingChannels.value=0
                val used = list.count { !it.isEmpty }
                _statusBanner.value = "已读到 $used 个信道，共检查 $count 槽"
                appendLog("Read $used/$count channels from radio")
            } catch (e: Exception) {
                _statusBanner.value = "读取信道失败 · ${e.message}"
                appendLog("Read channels error: ${e.message}")
            } finally {
                _isBusy.value = false
            }
        }
    }

    fun writeAllChannels() {
        if(!readyForCps())return
        if (!ble.state.value.isConnected || _isBusy.value || _channels.value.isEmpty()) return
        viewModelScope.launch {
            _isBusy.value = true
            _progress.value = 0f
            _statusBanner.value = "正在写入信道…"
            try {
                check(audio.streamState.value != AudioStreamState.On && !tuner.active && _shortwave.value?.active != true) {
                    "请先退出蓝牙音频、短波或临时调频"
                }
                check(channelRadio==null || channelRadio==radioId()){"手台已切换，请先重新读取信道"}
                val generation=connectionGeneration
                val edits = _channels.value.filter { it.index in editedSlots }
                check(edits.isNotEmpty()) { "没有待写入的信道" }
                val plan = mutableListOf<Triple<Int, Stock53.ChannelRecord, Stock53.ChannelRecord>>()
                for (edit in edits) {
                    val i = edit.index
                    val attribute = ble.readFlash(Stock53.ATTRIBUTE_BASE + i, 1)[0].toInt() and 255
                    val current = Stock53.ChannelRecord(ble.readFlash(Stock53.channelAddress(i), 64), attribute)
                    val previous = recordsRead[i]
                    check(if (previous == null) attribute == 255
                        else attribute == previous.attribute && (attribute == 255 || previous.raw.contentEquals(current.raw))) {
                        "信道 ${i + 1} 已变化，请重新读取"
                    }
                    val band = if (edit.isEmpty) 0 else resolveChannelBand(edit.rxFreq10Hz)
                    plan.add(Triple(i, current, current.patch(edit, band)))
                }
                for ((done, entry) in plan.withIndex()) {
                    check(generation==connectionGeneration){"手台连接已改变"}
                    val (i, current, next) = entry
                    if (!current.raw.contentEquals(next.raw)) ble.writeFlash(Stock53.channelAddress(i), next.raw)
                    check(generation==connectionGeneration){"手台连接已改变"}
                    if (current.attribute != next.attribute) {
                        ble.writeFlash(Stock53.ATTRIBUTE_BASE + i, byteArrayOf(next.attribute.toByte()))
                    }
                    recordsRead[i] = next
                    editedSlots.remove(i)
                    _pendingChannels.value=editedSlots.size
                    _progress.value = (done + 1).toFloat() / plan.size
                }
                val loaded = _liveReady.value && runCatching { ble.reloadConfig() }.isSuccess
                _statusBanner.value = if (loaded) "已写入并核对 ${plan.size} 个信道"
                    else "信道已写入并核对。请在手台切换信道载入"
            } catch (e: Exception) {
                _statusBanner.value = "写入信道失败 · ${e.message}"
                appendLog("Write channels error: ${e.message}")
            } finally {
                _isBusy.value = false
            }
        }
    }

    private suspend fun resolveChannelBand(frequency: Long): Int {
        val header = ble.readFlash(Stock53.BAND_HEADER, 16)
        if ((header[8].toInt() and 255) != 1) return Stock53.bandIndex(frequency, null)
        val group = header[9].toInt() and 255
        require(group <= 8) { "请先检查手台的自定义频段组" }
        for (i in 0 until group) {
            check(ble.readFlash(0x1C000L + i * 0x110L, 4).readU32LE(0) == 0x5a5a9876L) {
                "请先检查手台的自定义频段组"
            }
        }
        val start = if (group == 0) Stock53.BAND_HEADER + 16 else 0x1C010L + (group - 1) * 0x110L
        return Stock53.bandIndex(frequency, ble.readFlash(start, 76))
    }

    fun saveChannelLocally(updated: K10Channel) {
        if(_isBusy.value)return
        val list = _channels.value.toMutableList()
        while (list.size <= updated.index) {
            list.add(K10Channel.empty(list.size))
        }
        list[updated.index] = updated
        val previous=recordsRead[updated.index]?.decode(updated.index)?:K10Channel.empty(updated.index)
        if(previous==updated)editedSlots.remove(updated.index) else editedSlots.add(updated.index)
        _pendingChannels.value=editedSlots.size
        _channels.value = list
    }

    fun exportChannelsCsv(): String {
        val sb = StringBuilder("Channel,Name,RxMHz,OffsetMHz,OffsetDir,Power,Bandwidth,Modulation,RxCTCSS,TxCTCSS,BCL,TxLock\n")
        for (ch in _channels.value) {
            if (ch.isEmpty) continue
            sb.append(
                String.format(
                    Locale.US,
                    "%d,%s,%.5f,%.5f,%s,%s,%s,%s,%.1f,%.1f,%d,%d\n",
                    ch.index + 1,
                    "\"" + ch.name.replace("\"", "\"\"") + "\"",
                    ch.rxFreqMHz,
                    ch.txOffsetMHz,
                    ch.offsetDir.name,
                    ch.txPower.name,
                    ch.bandwidth.name,
                    ch.modulation.name,
                    ch.rxCtcssTenths / 10.0,
                    ch.txCtcssTenths / 10.0,
                    if (ch.busyLock) 1 else 0,
                    if (ch.txLock) 1 else 0
                )
            )
        }
        return sb.toString()
    }

    // MARK: - Settings Read / Write / Calibration Backup

    fun validBootLines(settings:K10StockSettings)=runCatching{
        Stock53.nameBytes(settings.bootMsgLine1,16)
        Stock53.nameBytes(settings.bootMsgLine2,16)
    }.isSuccess

    fun updateStockSettings(transform: (K10StockSettings) -> K10StockSettings) {
        if(_settingsSource.value!=SettingsSource.RADIO || isBusy.value)return
        val next=transform(_stockSettings.value)
        _stockSettings.value=next
        _settingsDirty.value=runCatching{
            !Stock53.patchGeneral(next.rawBytes,next).contentEquals(next.rawBytes)
        }.getOrDefault(true)
    }

    fun readRadioSettings() {
        if(!readyForCps())return
        viewModelScope.launch { readRadioSettingsInternal(silent = false) }
    }

    private suspend fun readRadioSettingsInternal(silent: Boolean) {
        val owner=connectionGeneration
        if (!silent) {
            _isBusy.value = true
            _progress.value = 0f
            _statusBanner.value = "正在读取设置…"
        }
        try {
            val raw = ble.readFlash(Stock53.SETTINGS_BASE, Stock53.SETTINGS_BYTES)
            if(owner!=connectionGeneration || silent && _settingsDirty.value)return
            _stockSettings.value = Stock53.readGeneral(raw).copy(
                mainVfoB = if (_vfoA.value?.frequencyOnly == true) _stockSettings.value.mainVfoB
                    else ble.lastStockStatus?.let { it.activeSide == 1 } ?: (raw[0].toInt() == 1),
                squelch = ble.lastStockStatus?.let { it.sides[it.activeSide].squelch } ?: 1
            )
            _settingsSource.value = SettingsSource.RADIO
            _settingsDirty.value = false
            if (!silent) _statusBanner.value = "设置已读取"
        } catch (e: Exception) {
            if (!silent) _statusBanner.value = "读取设置失败 · ${e.message}"
        } finally {
            if (!silent) _isBusy.value = false
        }
    }

    fun writeRadioSettings() {
        if(!readyForCps())return
        if(!settingsDirty.value || settingsSource.value!=SettingsSource.RADIO || !validBootLines(stockSettings.value))return
        if (!ble.state.value.isConnected || _isBusy.value) return
        viewModelScope.launch {
            _isBusy.value = true
            _progress.value = 0f
            _statusBanner.value = "正在写入设置…"
            try {
                check(audio.streamState.value != AudioStreamState.On && !tuner.active && _shortwave.value?.active != true) {
                    "请先退出蓝牙音频、短波或临时调频"
                }
                val owner=connectionGeneration
                val edited = _stockSettings.value
                val now = ble.readFlash(Stock53.SETTINGS_BASE, Stock53.SETTINGS_BYTES)
                check(edited.rawBytes.contentEquals(now)) { "机身设置已有变化，请重新读取" }
                val data = Stock53.patchGeneral(now, edited)
                for ((at, size) in listOf(12 to 1, 16 to 1, 27 to 1, 39 to 1, 0xf8 to 16, 0x108 to 16)) {
                    check(owner==connectionGeneration){"手台连接已改变"}
                    val fragment = data.copyOfRange(at, at + size)
                    if (!fragment.contentEquals(now.copyOfRange(at, at + size))) {
                        ble.writeFlash(Stock53.SETTINGS_BASE + at, fragment)
                    }
                }
                check(owner==connectionGeneration){"手台连接已改变"}
                _stockSettings.value = edited.copy(rawBytes = data)
                _progress.value = 1f
                _settingsDirty.value = false
                _statusBanner.value = "设置已写入并读回。需要时在手台重新开机载入"
            } catch (e: Exception) {
                _statusBanner.value = "写入设置失败 · ${e.message}"
            } finally {
                _isBusy.value = false
            }
        }
    }

    fun backupCalibrationSector() {
        if(!readyForCps())return
        viewModelScope.launch {
            _isBusy.value = true
            _progress.value = 0f
            _statusBanner.value = "正在备份出厂校准数据…"
            try {
                val raw = ble.readFlash(K10MemoryMap.CALIBRATION_BASE, K10MemoryMap.CALIBRATION_SIZE) {
                    _progress.value = it
                }
                _calibrationBackup.value = raw
                val digest = MessageDigest.getInstance("SHA-256").digest(raw)
                val sha = digest.joinToString("") { "%02x".format(it) }
                _calibrationSha256.value = sha
                _statusBanner.value = "已读取校准数据，请导出保存（${raw.size} B）"
                appendLog("Calibration 0x020000 backed up, SHA-256=${sha.take(16)}...")
            } catch (e: Exception) {
                _statusBanner.value = "备份校准数据失败 · ${e.message}"
            } finally {
                _isBusy.value = false
            }
        }
    }

    // MARK: - APRS Actions

    private var lastCenter:Pair<Double,Double>?=null
    fun connectAprsIs(passcode: String = pass.value, centerLat: Double? = null, centerLon: Double? = null) {
        val call = effectiveIgateCallsign()
        val (latitude, longitude) = observerPosition()
        try {
            require(RadioAprs.validCall(call) && call.substringBefore('-')!="N0CALL"){"请先填写 APRS-IS 登录呼号"}
            _loginError.value=null
            aprsIs.connect(_igateServer.value, call, centerLat ?: latitude, centerLon ?: longitude,
                _aprsIsRadiusKm.value, passcode.trim())
            lastCenter=(centerLat?:latitude) to (centerLon?:longitude)
            // Persist the resolved callsign, including when it came from NOR.
            _igateCallsign.value=call
            prefs.edit().putString("igate_call",call).putBoolean("is_wanted",true).apply()
        } catch (e: IllegalArgumentException) {
            _loginError.value=e.message
            _statusBanner.value = e.message
        }
    }

    fun syncRadioAprsLog() {
        if(!readyForCps())return
        viewModelScope.launch {
            _isBusy.value = true
            _progress.value = 0f
            _statusBanner.value = "正在读取机身 APRS 记录…"
            try {
                val totalBytes = K10MemoryMap.APRS_LOG_SLOTS * K10MemoryMap.APRS_LOG_SLOT_SIZE
                val raw = ble.readFlash(K10MemoryMap.APRS_LOG_BASE, totalBytes) { _progress.value = it }
                val history = Stock53.aprsHistory(raw, if (ble.isUsb) "USB" else ble.lastDeviceAddress.value)
                _packets.update { received ->
                    (received + history).distinctBy { it.id }.sortedByDescending { it.timestampMs }.take(300)
                }
                _statusBanner.value = "已同步 ${history.size} 条机身 APRS 记录"
            } catch (e: Exception) {
                _statusBanner.value = "读取机身报文失败 · ${e.message}"
                appendLog("APRS log sync error: ${e.message}")
            } finally {
                _isBusy.value = false
            }
        }
    }

    // MARK: - Satellites

    private fun loadCachedTles() {
        val updated = _satellites.value.map { sat ->
            val l1 = tlePrefs.getString("tle1_${sat.noradId}", "") ?: ""
            val l2 = tlePrefs.getString("tle2_${sat.noradId}", "") ?: ""
            if (l1.isNotEmpty() && l2.isNotEmpty()) sat.copy(tle1 = l1, tle2 = l2) else sat
        }
        _satellites.value = updated
        if (updated.any { it.tle1.isNotEmpty() }) recomputePasses()
        refreshTlesIfOld()
    }

    /** The orbits drift by the day: elements older than one are fetched again. */
    private fun refreshTlesIfOld() {
        if (System.currentTimeMillis() - tlePrefs.getLong("fetched_at", 0L) > 24 * 3_600_000L ||
            _satellites.value.any { it.orbitOnly && it.tle1.isBlank() }) refreshSatelliteTles()
    }

    fun refreshSatelliteTles() {
        if (_tleUpdating.value) return
        viewModelScope.launch {
            _tleUpdating.value = true
            try {
                val norads = _satellites.value.map { it.noradId }.toSet()
                val current = _satellites.value.associateBy { it.noradId }
                val fetched = SatelliteEngine.fetchTles(norads).filter { (id, pair) ->
                    val previous = current.getValue(id)
                    val updated = previous.copy(tle1=pair.first,tle2=pair.second)
                    val now = System.currentTimeMillis()
                    val priorEpoch = SatelliteEngine.tleEpochMs(previous) ?: Long.MIN_VALUE
                    val epoch = SatelliteEngine.tleEpochMs(updated) ?: return@filter false
                    SatelliteEngine.isCurrent(updated,now) &&
                        (epoch >= priorEpoch || !SatelliteEngine.isCurrent(previous,now))
                }
                if (fetched.isNotEmpty()) {
                    val editor = tlePrefs.edit()
                    fetched.forEach { (id, pair) ->
                        editor.putString("tle1_$id", pair.first)
                        editor.putString("tle2_$id", pair.second)
                    }
                    editor.putLong("fetched_at", System.currentTimeMillis())
                    editor.apply()
                    _satellites.value = _satellites.value.map { sat ->
                        val pair = fetched[sat.noradId]
                        if (pair != null) sat.copy(tle1 = pair.first, tle2 = pair.second) else sat
                    }
                    appendLog("Updated TLEs for ${fetched.size} satellites")
                }
                recomputePasses()
                tracker.refreshAmsatStatus()
                recomputePasses()
            } finally {
                _tleUpdating.value = false
            }
        }
    }

    fun setSatFilter(hours: Int, minElDeg: Double) {
        _satForecastHours.value = hours
        _satMinElevationDeg.value = minElDeg
        recomputePasses()
    }

    fun recomputePasses() {
        val site = _satelliteObserver.value ?: return
        passJob?.cancel()
        forecastOrigin = site
        passJob = viewModelScope.launch {
            val now = System.currentTimeMillis()
            val filteredSats = _satellites.value.filter { tracker.isListed(it.noradId) &&
                SatelliteEngine.isCurrent(it, now) }
            val (latitude, longitude) = site
            val passes = withContext(Dispatchers.Default) {
                SatelliteEngine.predictPasses(
                    satellites = filteredSats,
                    obsLat = latitude,
                    obsLon = longitude,
                    hours = _satForecastHours.value,
                    minElDeg = _satMinElevationDeg.value,
                    altKm = site.altitude / 1000.0
                )
            }
            _upcomingPasses.value = passes
            tracker.ratePasses(passes)
        }
    }

    override fun onCleared() {
        prefs.unregisterOnSharedPreferenceChangeListener(settingsListener)
        super.onCleared()
        pollingJob?.cancel()
        connectionJob?.cancel()
        tuner.reset()
        shortwaveJob?.cancel()
        tracker.close()
        audio.stopPlaying()
        audio.close()
        aprsIs.disconnect()
        ble.close()
        try {
            (getApplication<Application>().getSystemService(Context.LOCATION_SERVICE) as LocationManager).removeUpdates(locationListener)
        } catch (_: Exception) {
        }
    }
}
