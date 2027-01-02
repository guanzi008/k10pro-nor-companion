package io.github.f0c.k10bleplus.ble

import android.annotation.SuppressLint
import io.github.f0c.k10bleplus.acars.*
import io.github.f0c.k10bleplus.protocol.Mirror
import io.github.f0c.k10bleplus.protocol.TuneRejected
import android.app.PendingIntent
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.bluetooth.BluetoothStatusCodes
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import androidx.core.content.ContextCompat
import io.github.f0c.k10bleplus.protocol.K10AudioReply
import io.github.f0c.k10bleplus.protocol.K10Protocol
import io.github.f0c.k10bleplus.protocol.Stock53
import io.github.f0c.k10bleplus.protocol.StockReports
import io.github.f0c.k10bleplus.protocol.matchesReply
import io.github.f0c.k10bleplus.protocol.readCString
import io.github.f0c.k10bleplus.protocol.readS16LE
import io.github.f0c.k10bleplus.protocol.readU16LE
import io.github.f0c.k10bleplus.protocol.readU32LE
import io.github.f0c.k10bleplus.protocol.writeU16LE
import io.github.f0c.k10bleplus.protocol.writeU32LE
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

sealed class BleConnectionState {
    data object Idle : BleConnectionState()
    data object Scanning : BleConnectionState()
    data class Connecting(val name: String, val usb: Boolean = false) : BleConnectionState()
    data class Connected(val name: String, val usb: Boolean = false) : BleConnectionState()
    data class Error(val message: String) : BleConnectionState()

    val isConnected: Boolean get() = this is Connected
    val isUsb: Boolean get() = (this is Connected && usb) || (this is Connecting && usb)
}

data class DiscoveredK10Device(
    val address: String,
    val name: String,
    val rssi: Int,
    val lastSeenMs: Long = System.currentTimeMillis()
)

data class RssiReading(
    val rssi: Int,
    val noise: Int,
    val glitch: Int,
    val vfoADbm: Int?,
    val vfoBDbm: Int?
)

@SuppressLint("MissingPermission")
class K10BleManager(private val context: Context) {
    private val prefs = context.getSharedPreferences("k10_ble_prefs", Context.MODE_PRIVATE)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val gattHandler = Handler(Looper.getMainLooper())
    private val bluetoothManager = context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
    private val adapter: BluetoothAdapter? get() = bluetoothManager?.adapter

    private val _state = MutableStateFlow<BleConnectionState>(BleConnectionState.Idle)
    val state: StateFlow<BleConnectionState> = _state.asStateFlow()

    private val _discoveredDevices = MutableStateFlow<List<DiscoveredK10Device>>(emptyList())
    val discoveredDevices: StateFlow<List<DiscoveredK10Device>> = _discoveredDevices.asStateFlow()

    private val _firmwareVersion = MutableStateFlow("")
    val firmwareVersion: StateFlow<String> = _firmwareVersion.asStateFlow()

    private val _mtuSize = MutableStateFlow(20)
    val mtuSize: StateFlow<Int> = _mtuSize.asStateFlow()

    private val _autoReconnect = MutableStateFlow(prefs.getBoolean(KEY_AUTO_RECONNECT, true))
    val autoReconnect: StateFlow<Boolean> = _autoReconnect.asStateFlow()

    private val _showAllDevices = MutableStateFlow(false)
    val showAllDevices: StateFlow<Boolean> = _showAllDevices.asStateFlow()

    private val _lastDeviceName = MutableStateFlow(prefs.getString(KEY_LAST_NAME, "") ?: "")
    val lastDeviceName: StateFlow<String> = _lastDeviceName.asStateFlow()

    private val _lastDeviceAddress = MutableStateFlow(prefs.getString(KEY_LAST_ADDR, "") ?: "")
    val lastDeviceAddress: StateFlow<String> = _lastDeviceAddress.asStateFlow()

    private val _txBytes = MutableStateFlow(0L)
    val txBytes: StateFlow<Long> = _txBytes.asStateFlow()

    private val _rxBytes = MutableStateFlow(0L)
    val rxBytes: StateFlow<Long> = _rxBytes.asStateFlow()

    private val _recentLogs = MutableStateFlow<List<String>>(emptyList())
    val recentLogs: StateFlow<List<String>> = _recentLogs.asStateFlow()

    val hasSavedDevice: Boolean get() = _lastDeviceAddress.value.isNotEmpty()

    @Volatile var radioGpsOn: Boolean = false
    @Volatile var radioGpsFix: Boolean = false
    @Volatile var audioOn: Boolean = false
    @Volatile var fastReconnect: Boolean = false
    @Volatile private var lastAudioFrameUptimeMs: Long = 0L

    // An open carrier precedes the first ADPCM packet. Avoid queuing an
    // LCD response into the module while that first frame is in flight.
    @Volatile private var quietUntil = 0L
    val reserveForAudio get() = hasRecentAudioTraffic || (audioOn && SystemClock.uptimeMillis()<quietUntil)
    val hasRecentAudioTraffic: Boolean
        get() = audioOn && lastAudioFrameUptimeMs > 0L && (SystemClock.uptimeMillis() - lastAudioFrameUptimeMs) < 2000L

    private val acarsStream=AcarsStream()
    @Volatile var acarsOnly=false
        private set
    var onAcars:((List<AcarsBlock>,Int,Int)->Unit)?=null
    fun acarsMode(on:Boolean){
        if(on==acarsOnly)return
        acarsStream.reset()
        if(on){
            quietStatusReads=0
            failedHealthChecks=0
        }
        acarsOnly=on
    }
    var onAprsFrameReceived: ((ByteArray) -> Unit)? = null
    var onRadioPosition: ((Stock53.Gps) -> Unit)? = null
    var onAudioFrame: ((ByteArray, Long) -> Unit)? = null
    var onAdpcmFrame: ((ByteArray, Long) -> Unit)? = null
    var onAudioStatus: ((ByteArray) -> Unit)? = null
    var onConnectedReady: (() -> Unit)? = null
    var onDisconnected: (() -> Unit)? = null
    var onLog: ((String) -> Unit)? = null

    @Volatile private var gatt: BluetoothGatt? = null
    private var writeChar: BluetoothGattCharacteristic? = null
    private var notifyChar: BluetoothGattCharacteristic? = null
    @Volatile private var workbenchReady = false
    @Volatile private var passwordProtected = false
    @Volatile private var identityReady = false
    val canReadStock: Boolean get() = identityReady && !passwordProtected && !(acarsOnly && !isUsb)
    @Volatile var lastStockStatus: Stock53.LiveStatus? = null
        private set
    private val usbManager = context.getSystemService(Context.USB_SERVICE) as? UsbManager
    private val usbAction = context.packageName + ".USB_PERMISSION"
    @Volatile private var usb: UsbRadio? = null
    @Volatile private var usbPending: Int? = null
    private var usbRetryAfter = 0L
    private var installerOpen: CompletableDeferred<CdcPort>? = null
    internal var installerPort: CdcPort? = null
        private set
    private var installerDevice: Int? = null
    internal var installerLost: (() -> Unit)? = null

    // Transfer sole ownership of the existing CDC hardware to the installer.
    // Neither BLE telemetry nor the live mirror can consume its responses.
    internal suspend fun claimInstaller(): CdcPort = withContext(Dispatchers.Main.immediate) {
        check(installerOpen == null && installerPort == null && usbPending == null) { "手台正在连接" }
        val result = CompletableDeferred<CdcPort>()
        try {
            requestUsb(result)
            withTimeoutOrNull(35000) { result.await() } ?: error("USB 授权超时")
        } catch (e: Exception) {
            if (installerOpen === result && usbRequest != null) cancelUsbRequest("USB 授权已取消")
            else if (installerOpen === result || installerPort != null) disconnect()
            throw e
        }
    }
    // Slot-first connection. Keep the same permission, CDC handle and endpoints.
    internal fun resumeAfterSlots(port:CdcPort):Boolean {
        val device=installerDevice?:return false
        if (port!==installerPort || usb!=null)return false
        installerPort=null
        installerDevice=null
        startUsb(UsbRadio(device,port))
        return true
    }

    internal fun releaseInstaller(port: CdcPort) {
        if (port === installerPort) disconnect()
    }
    @Volatile private var generation = 0L
    private var usbRequest: PendingIntent? = null
    private var permissionId = 0L
    val isUsb: Boolean get() = usb != null
    @Volatile var usbPanel = false
        private set
    @Volatile private var compactAudio = false
    private val delivery = BleAudioDelivery()
    private val audioMutex = Mutex()
    val audioAllowed: Boolean get() = isUsb || lastStockStatus?.bleAudio != null ||
        (lastStockStatus?.reportMode ?: 0) in 0..1
    private var failedHealthChecks = 0
    @Volatile var enhanced = false
        private set
    private var usbHeartbeat: Job? = null
    private val discoveredMap = LinkedHashMap<String, BluetoothDevice>()
    private val parser = K10Protocol.StreamParser(bleAudio = true)
    private val reports = StockReports()
    private val cmdMutex = Mutex()
    private val writeMutex = Mutex()
    private var sessionId = kotlin.random.Random.nextLong(2, 0x100000000L)

    @Volatile private var pendingMatch: ((K10Protocol.DecodedFrame) -> Boolean)? = null
    @Volatile private var pendingDeferred: CompletableDeferred<K10Protocol.DecodedFrame>? = null
    @Volatile private var pendingWriteAck: CompletableDeferred<Int>? = null
    @Volatile private var renewingNotify: CompletableDeferred<Int>? = null
    private var quietStatusReads = 0
    @Volatile private var userInitiatedDisconnect = false
    private var reconnectJob: Job? = null
    private var retryCount=0
    private val _retrying=MutableStateFlow(false)
    val retrying=_retrying.asStateFlow()
    @Volatile var usingSlots=false
        private set

    internal fun shareSlots(id:Int):InstallerPort {
        val owner=checkNotNull(usb)
        check(!usingSlots && !audioOn && lastStockStatus?.control in listOf(null,0) && _state.value.isConnected){"请先结束收音或等待 USB 就绪"}
        usingSlots=true
        return InstallerPort(id,null,false) { frame ->
            check(usingSlots && usb===owner){"USB 连接已变更"}
            sendCommand(frame,0x4b81,4000L).body
        }
    }

    internal fun leaveSlots(){usingSlots=false}
    private fun stopRetry(){
        reconnectJob?.cancel()
        retryCount=0
        _retrying.value=false
    }
    private fun scheduleRetry(){
        if(userInitiatedDisconnect || !hasSavedDevice || (!_autoReconnect.value && !fastReconnect) ||
            usbPending!=null || installerPort!=null || isUsb || gatt!=null)return
        reconnectJob?.cancel()
        _retrying.value=true
        val wait=if(fastReconnect)450L else minOf(15000L,1500L shl minOf(retryCount,4))
        retryCount++
        log("蓝牙意外断开，${wait} ms 后重连 · 第 ${retryCount} 次")
        reconnectJob=scope.launch(Dispatchers.Main.immediate) {
            delay(wait)
            attemptAutoReconnect()
        }
    }
    private var scanStopJob: Job? = null
    private var mtuDiscoveryJob: Job? = null
    private var readyJob: Job? = null
    private var connectTimeout: Job? = null
    private val discovering = AtomicBoolean()

    private val timeFmt = SimpleDateFormat("HH:mm:ss", Locale.US)
    private val logLock = Any()

    /** Switching the phone's Bluetooth off ends the link without a retry that could work. */
    private val adapterReceiver = object : BroadcastReceiver() {
        override fun onReceive(c: Context, intent: Intent) {
            if (isUsb || installerPort != null || installerOpen != null || usbPending != null) return
            when (intent.getIntExtra(BluetoothAdapter.EXTRA_STATE, BluetoothAdapter.ERROR)) {
                BluetoothAdapter.STATE_OFF -> {
                    val was = _state.value.isConnected
                    reconnectJob?.cancel()
                    cleanupConnection()
                    _state.value = BleConnectionState.Idle
                    if (was) onDisconnected?.invoke()
                }
                BluetoothAdapter.STATE_ON -> attemptAutoReconnect()
            }
        }
    }

    private val usbReceiver = object : BroadcastReceiver() {
        override fun onReceive(c: Context, intent: Intent) {
            if (intent.action == UsbManager.ACTION_USB_DEVICE_DETACHED) {
                @Suppress("DEPRECATION")
                val device = intent.getParcelableExtra<UsbDevice>(UsbManager.EXTRA_DEVICE) ?: return
                if (device.deviceId == usbPending && usbRequest != null && device.deviceId != usb?.deviceId) {
                    cancelUsbRequest("USB 数据线已断开")
                } else if (device.deviceId == usb?.deviceId || device.deviceId == usbPending || device.deviceId == installerDevice) {
                    disconnect()
                    log("USB 数据线已断开")
                }
            } else if (intent.action == usbAction && usbPending != null &&
                intent.getLongExtra("request", -1L) == permissionId && usbRequest != null) {
                // Validate the original device again after the system permission dialog.
                val device = usbManager?.deviceList?.values?.singleOrNull {
                    it.deviceId == usbPending && StockCdcPort.matches(it)
                }
                when {
                    device == null -> cancelUsbRequest("USB 数据线已断开")
                    usbManager.hasPermission(device) -> openUsb(usbManager, device)
                    else -> cancelUsbRequest("未授权访问 USB 手台")
                }
            }
        }
    }

    fun connectUsb() {
        if (isUsb || installerPort != null || usbPending != null) return
        requestUsb(null)
    }

    private fun cancelUsbRequest(reason: String) {
        usbRequest?.cancel()
        usbRequest = null
        usbPending = null
        val request = installerOpen
        installerOpen = null
        if (gatt == null && !isUsb) {
            reconnectJob?.cancel()
            stopScan()
            _state.value = BleConnectionState.Error(reason)
        }
        log(reason)
        request?.completeExceptionally(IOException(reason))
    }

    // Keep an existing session until we have a single device and an actual USB grant.
    private fun requestUsb(request: CompletableDeferred<CdcPort>?) {
        val manager = usbManager
        val candidates = manager?.deviceList?.values?.filter(StockCdcPort::matches).orEmpty()
        installerOpen = request
        if (manager == null || candidates.size != 1) {
            cancelUsbRequest(if (candidates.size > 1) "请只连接一台 K10 Pro"
                else "未找到 USB 手台，请正常开机并用 OTG 数据线连接")
            return
        }
        val device = candidates.single()
        usbPending = device.deviceId
        if (gatt == null && !isUsb) {
            stopScan()
            _state.value = BleConnectionState.Connecting("USB · UV-K10 Pro", usb = true)
        }
        try {
            if (manager.hasPermission(device)) openUsb(manager, device)
            else {
                val id = ++permissionId
                val intent = Intent(usbAction).setPackage(context.packageName).putExtra("request", id)
                val pending = PendingIntent.getBroadcast(context, id.toInt(), intent,
                    PendingIntent.FLAG_ONE_SHOT or PendingIntent.FLAG_IMMUTABLE)
                usbRequest = pending
                manager.requestPermission(device, pending)
            }
        } catch (e: Exception) { cancelUsbRequest("USB 授权失败 · ${e.message}") }
    }

    private fun openUsb(manager: UsbManager, device: UsbDevice) {
        val request = installerOpen
        installerOpen = null
        usbRequest = null
        stopRetry()
        if (gatt != null || isUsb) disconnect()
        else {
            userInitiatedDisconnect = true
            reconnectJob?.cancel()
            stopScan()
            cleanupConnection()
        }
        installerOpen = request
        usbPending = device.deviceId
        _state.value = BleConnectionState.Connecting("USB · UV-K10 Pro", usb = true)
        val token = generation
        val remaining = usbRetryAfter - SystemClock.elapsedRealtime()
        scope.launch {
            if (remaining > 0) delay(remaining.coerceAtMost(800L))
            if (token != generation || usbPending != device.deviceId) return@launch
            if (request != null) {
                val raw = runCatching { StockCdcPort.openPort(manager,device) }
                gattHandler.post {
                    if (generation != token || request !== installerOpen) {
                        raw.getOrNull()?.close()
                        return@post
                    }
                    val port = raw.getOrElse {
                        usbFailed(it.message ?: "打开 USB 失败")
                        return@post
                    }
                    installerOpen = null
                    installerDevice = device.deviceId
                    installerPort = port
                    usbPending = null
                    log("USB 已交给安装器")
                    request.complete(port)
                }
                return@launch
            }
            val result = runCatching { StockCdcPort.open(manager, device) }
            gattHandler.post {
                if (token != generation || usbPending != device.deviceId) {
                    result.getOrNull()?.close()
                    return@post
                }
                val radio = result.getOrElse {
                    usbFailed("USB 连接失败 · ${it.message}")
                    return@post
                }
                usbPending = null
                startUsb(radio)
            }
        }
    }

    private fun startUsb(radio:UsbRadio){
        usb = radio
        radio.start(scope, { n -> if (usb === radio) _rxBytes.value += n }, { frame ->
            gattHandler.post { if (usb === radio) handleFrame(frame, SystemClock.uptimeMillis()) }
        }, { error ->
            gattHandler.post { if (usb === radio) usbFailed(error.message ?: "USB 读取失败") }
        })
        _state.value = BleConnectionState.Connected("USB · UV-K10 Pro", usb = true)
        log("USB CDC 接口已打开")
        onConnectedReady?.invoke()
    }

    private fun usbFailed(reason: String) {
        usbRetryAfter = SystemClock.elapsedRealtime() + 800L
        cleanupConnection()
        _state.value = BleConnectionState.Error(reason)
        log(reason)
        onDisconnected?.invoke()
    }

    init {
        ContextCompat.registerReceiver(context, usbReceiver, IntentFilter(usbAction).apply {
            addAction(UsbManager.ACTION_USB_DEVICE_DETACHED)
        }, ContextCompat.RECEIVER_NOT_EXPORTED)
        ContextCompat.registerReceiver(
            context, adapterReceiver, IntentFilter(BluetoothAdapter.ACTION_STATE_CHANGED),
            ContextCompat.RECEIVER_EXPORTED     // sent by the system's Bluetooth process
        )
    }

    fun close() {
        disconnect()
        scope.cancel()
        try { context.unregisterReceiver(usbReceiver) } catch (_: Exception) { }
        try { context.unregisterReceiver(adapterReceiver) } catch (_: Exception) { }
    }

    private fun log(msg: String) {
        synchronized(logLock) {
            val line = "[${timeFmt.format(Date())}] $msg"
            _recentLogs.value = (_recentLogs.value + line).takeLast(12)
        }
        Log.d("K10Workbench", msg)
        onLog?.invoke(msg)
    }

    fun setAutoReconnect(enabled: Boolean) {
        if(!enabled)stopRetry()
        _autoReconnect.value = enabled
        prefs.edit().putBoolean(KEY_AUTO_RECONNECT, enabled).apply()
    }

    fun setShowAllDevices(show: Boolean) {
        _showAllDevices.value = show
    }

    fun forgetSavedDevice() {
        stopRetry()
        _lastDeviceAddress.value = ""
        _lastDeviceName.value = ""
        prefs.edit().remove(KEY_LAST_ADDR).remove(KEY_LAST_NAME).apply()
        log("Cleared saved BLE device")
    }

    private fun saveLastDevice(address: String, name: String) {
        _lastDeviceAddress.value = address
        _lastDeviceName.value = name
        prefs.edit().putString(KEY_LAST_ADDR, address).putString(KEY_LAST_NAME, name).apply()
    }

    // MARK: - Scan / Connect / Reconnect / Disconnect

    private val scanCallback = object : ScanCallback() {
        override fun onScanResult(callbackType: Int, result: ScanResult) {
            val device = result.device ?: return
            val name = device.name ?: result.scanRecord?.deviceName ?: ""
            val upper = name.uppercase(Locale.US)
            val isSaved = _lastDeviceAddress.value.isNotEmpty() && device.address.equals(_lastDeviceAddress.value, ignoreCase = true)
            val isK10 = upper.contains("K10") || upper.contains("K8_") || upper.contains("QUANSHENG") || isSaved
            if (!isK10 && !(_showAllDevices.value && name.isNotEmpty())) return

            discoveredMap[device.address] = device
            val displayName = name.ifEmpty { device.address }
            val item = DiscoveredK10Device(device.address, displayName, result.rssi)
            val list = _discoveredDevices.value.toMutableList()
            val idx = list.indexOfFirst { it.address == item.address }
            if (idx >= 0) list[idx] = item else list.add(item)
            list.sortByDescending { it.rssi }
            _discoveredDevices.value = list
        }

        override fun onScanFailed(errorCode: Int) {
            if (_state.value !is BleConnectionState.Scanning) return
            _state.value = BleConnectionState.Error("BLE scan failed ($errorCode)")
            log("BLE scan failed: $errorCode")
        }
    }

    fun startScan() {
        val bt = adapter
        if (_state.value.isConnected || _state.value is BleConnectionState.Connecting) return
        if (bt == null || !runCatching { bt.isEnabled }.getOrDefault(false)) {
            _state.value = BleConnectionState.Error("Bluetooth is off")
            log("Bluetooth unavailable or disabled")
            return
        }
        stopRetry()
        _discoveredDevices.value = emptyList()
        discoveredMap.clear()
        _state.value = BleConnectionState.Scanning
        val settings = ScanSettings.Builder()
            .setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY)
            .build()
        try {
            bt.bluetoothLeScanner?.startScan(null, settings, scanCallback)
            log("Scanning for UV-K10 Pro BLE devices...")
        } catch (e: Exception) {
            _state.value = BleConnectionState.Error(e.message ?: "Scan error")
            log("Scan error: ${e.message}")
        }
        scanStopJob?.cancel()
        scanStopJob = scope.launch {
            delay(15_000)
            if (_state.value is BleConnectionState.Scanning) stopScan()
        }
    }

    fun stopScan() {
        scanStopJob?.cancel()
        try {
            adapter?.bluetoothLeScanner?.stopScan(scanCallback)
        } catch (_: Exception) {
        }
        if (_state.value is BleConnectionState.Scanning) {
            _state.value = BleConnectionState.Idle
        }
    }

    fun connect(address: String) {
        val device = discoveredMap[address] ?: try {
            adapter?.getRemoteDevice(address)
        } catch (_: Exception) {
            null
        } ?: return
        val name = runCatching { device.name }.getOrNull() ?: _discoveredDevices.value.firstOrNull { it.address == address }?.name
            ?: _lastDeviceName.value.ifEmpty { "UV-K10 Pro" }
        connectDevice(device, name)
    }

    fun attemptAutoReconnect() {
        if ((!_autoReconnect.value && !fastReconnect) || userInitiatedDisconnect) return
        reconnectSavedDevice()
    }

    fun reconnectSavedDevice() {
        val bt = adapter ?: return
        if (usbPending != null || _state.value.isConnected || gatt != null || !runCatching { bt.isEnabled }.getOrDefault(false)) return
        val addr = _lastDeviceAddress.value
        if (addr.isEmpty()) return
        try {
            val dev = bt.getRemoteDevice(addr)
            val name = _lastDeviceName.value.ifEmpty { "UV-K10 Pro" }
            log("Reconnecting to $name ($addr)...")
            connectDevice(dev, name)
        } catch (e: Exception) {
            log("Reconnect failed: ${e.message}")
            scheduleRetry()
        }
    }

    private fun connectDevice(device: BluetoothDevice, displayName: String) {
        if (Looper.myLooper() == gattHandler.looper) openGatt(device, displayName)
        else {
            val token = generation
            gattHandler.post { if (generation == token && usbPending == null && !isUsb) openGatt(device, displayName) }
        }
    }

    private fun openGatt(device: BluetoothDevice, displayName: String) {
        if (isUsb || installerPort != null || installerOpen != null || usbPending != null || gatt != null) return
        userInitiatedDisconnect = false
        stopScan()
        reconnectJob?.cancel()
        cleanupConnection()

        _state.value = BleConnectionState.Connecting(displayName)
        log("Connecting to $displayName...")
        gatt = runCatching {
            device.connectGatt(context, false, gattCallback, BluetoothDevice.TRANSPORT_LE,
                BluetoothDevice.PHY_LE_1M_MASK, gattHandler)
        }.getOrNull()
        if (gatt == null) {
            _state.value = BleConnectionState.Error("无法发起蓝牙连接")
            log("无法发起蓝牙连接")
            if(device.address==_lastDeviceAddress.value)scheduleRetry()
        } else {
            val link = gatt
            connectTimeout = scope.launch(Dispatchers.Main.immediate) {
                delay(35000L)
                if (link === gatt && _state.value is BleConnectionState.Connecting)
                    linkLost("蓝牙连接或订阅超时")
            }
        }
    }

    fun disconnect() {
        userInitiatedDisconnect = true
        fastReconnect = false
        stopRetry()
        stopScan()
        cleanupConnection()
        _state.value = BleConnectionState.Idle
        log("连接已断开")
        onDisconnected?.invoke()
    }

    fun requestConnectionPriority(high: Boolean): Boolean {
        val g = gatt ?: return false
        val priority = if (high) {
            BluetoothGatt.CONNECTION_PRIORITY_HIGH
        } else {
            BluetoothGatt.CONNECTION_PRIORITY_BALANCED
        }
        val ok = try {
            g.requestConnectionPriority(priority)
        } catch (e: Exception) {
            log("BLE priority request failed: ${e.message}")
            false
        }
        val label = if (high) "HIGH" else "BALANCED"
        log("Requested BLE connection priority: $label (ok=$ok)")
        return ok
    }

    private fun cleanupConnection() {
        acarsStream.reset()
        generation++
        val waiting = installerOpen
        installerOpen = null
        val owned = installerPort
        installerPort = null
        installerDevice = null
        if (owned!=null) {
            runCatching { owned.close() }
            installerLost?.invoke()
        }
        waiting?.completeExceptionally(IOException("USB 未获授权或设备已断开"))
        usbPending = null
        usbRequest?.cancel()
        usbRequest = null
        if(usingSlots){usingSlots=false;installerLost?.invoke()}
        val oldUsb = usb
        usb = null
        usbPanel = false
        enhanced = false
        taggedStatus = false
        compactAudio = false
        delivery.resetLink()
        usbHeartbeat?.cancel()
        usbHeartbeat = null
        if (oldUsb != null) runCatching { oldUsb.close() }
        failedHealthChecks = 0
        quietStatusReads = 0
        renewingNotify?.completeExceptionally(IllegalStateException("蓝牙已断开"))
        renewingNotify = null
        sessionId = kotlin.random.Random.nextLong(2, 0x100000000L)
        val oldGatt = gatt
        gatt = null
        mtuDiscoveryJob?.cancel()
        mtuDiscoveryJob = null
        readyJob?.cancel()
        readyJob = null
        connectTimeout?.cancel()
        connectTimeout = null
        discovering.set(false)
        runCatching { oldGatt?.disconnect() }
        runCatching { oldGatt?.close() }
        writeChar = null
        notifyChar = null
        workbenchReady = false
        passwordProtected = false
        identityReady = false
        channelNames.clear()
        lastStockStatus = null
        _mtuSize.value = 20
        _firmwareVersion.value = ""
        audioOn = false
        lastAudioFrameUptimeMs = 0L
        parser.reset()
        reports.reset()
        pendingDeferred?.completeExceptionally(IllegalStateException("BLE disconnected"))
        pendingDeferred = null
        pendingMatch = null
        pendingWriteAck?.completeExceptionally(IllegalStateException("蓝牙已断开"))
        pendingWriteAck = null
    }

    private fun linkLost(reason: String) {
        val retry = !userInitiatedDisconnect && (_autoReconnect.value || fastReconnect) && hasSavedDevice
        cleanupConnection()
        _state.value = BleConnectionState.Idle
        log(reason)
        if (retry) scheduleRetry() else stopRetry()
        onDisconnected?.invoke()
    }

    private val gattCallback = object : BluetoothGattCallback() {
        override fun onConnectionStateChange(g: BluetoothGatt, status: Int, newState: Int) {
            if (g !== gatt) return
            if (newState == BluetoothProfile.STATE_CONNECTED && status == BluetoothGatt.GATT_SUCCESS) {
                val name = g.device.name ?: _lastDeviceName.value.ifEmpty { "UV-K10 Pro" }
                saveLastDevice(g.device.address, name)
                log("BLE link connected, requesting MTU...")
                if (!g.requestMtu(247)) {
                    discoverServices(g)
                } else {
                    // Continue service discovery if no MTU callback is delivered.
                    mtuDiscoveryJob = scope.launch {
                        delay(1800L)
                        if (g === gatt && _state.value is BleConnectionState.Connecting && notifyChar == null) {
                            discoverServices(g)
                        }
                    }
                }
            } else if (newState == BluetoothProfile.STATE_DISCONNECTED || status != BluetoothGatt.GATT_SUCCESS) {
                linkLost("BLE disconnected (status=$status)")
            }
        }

        override fun onMtuChanged(g: BluetoothGatt, mtu: Int, status: Int) {
            if (g !== gatt) return
            if (status == BluetoothGatt.GATT_SUCCESS) _mtuSize.value = max(20, mtu - 3)
            log("MTU negotiated: $mtu (payload ${_mtuSize.value} B)")
            discoverServices(g)
            mtuDiscoveryJob?.cancel()
            mtuDiscoveryJob = null
        }

        override fun onServicesDiscovered(g: BluetoothGatt, status: Int) {
            if (g !== gatt) return
            if (status != BluetoothGatt.GATT_SUCCESS) {
                log("Service discovery failed ($status), connecting again")
                g.disconnect()              // the disconnect callback cleans up and retries
                return
            }
            var targetService = g.getService(K10Protocol.SERVICE_UUID)
            if (targetService == null) {
                targetService = g.services.firstOrNull { svc ->
                    val u = svc.uuid.toString().uppercase(Locale.US)
                    !u.startsWith(K10Protocol.FORBIDDEN_OTA_PREFIX) && (u.startsWith("0000FF12") || u == "FF12")
                }
            }
            if (targetService == null) {
                cleanupConnection()
                _state.value = BleConnectionState.Error("0xFF12 UART service not found")
                log("Service 0xFF12 not found")
                return
            }

            writeChar = targetService.getCharacteristic(K10Protocol.WRITE_CHAR_UUID)
                ?: targetService.characteristics.firstOrNull { it.uuid.toString().uppercase(Locale.US).startsWith("0000FFF2") }
            notifyChar = targetService.getCharacteristic(K10Protocol.NOTIFY_CHAR_UUID)
                ?: targetService.characteristics.firstOrNull { it.uuid.toString().uppercase(Locale.US).startsWith("0000FFF3") }

            val tx = writeChar
            val nch = notifyChar
            if (tx == null || nch == null) {
                cleanupConnection()
                _state.value = BleConnectionState.Error("Missing FFF2/FFF3 characteristics")
                log("Missing FFF2 or FFF3")
                return
            }

            val notification = nch.properties and BluetoothGattCharacteristic.PROPERTY_NOTIFY != 0
            val indication = nch.properties and BluetoothGattCharacteristic.PROPERTY_INDICATE != 0
            val writeProperties = BluetoothGattCharacteristic.PROPERTY_WRITE or
                BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE
            if (tx.properties and writeProperties == 0 ||
                (!notification && !indication) || !g.setCharacteristicNotification(nch, true)) {
                log("FFF2/FFF3 属性不支持当前蓝牙串口")
                g.disconnect()
                return
            }
            val cccd = nch.getDescriptor(K10Protocol.CCCD_UUID)
            if (cccd != null) {
                val enable = if (notification) BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
                    else BluetoothGattDescriptor.ENABLE_INDICATION_VALUE
                val started = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    g.writeDescriptor(cccd, enable) == BluetoothStatusCodes.SUCCESS
                } else {
                    @Suppress("DEPRECATION")
                    cccd.value = enable
                    @Suppress("DEPRECATION")
                    g.writeDescriptor(cccd)
                }
                if (!started) g.disconnect()
            } else {
                g.disconnect()
            }
        }

        override fun onDescriptorWrite(g: BluetoothGatt, descriptor: BluetoothGattDescriptor, status: Int) {
            if (g === gatt && descriptor.characteristic === notifyChar && descriptor.uuid == K10Protocol.CCCD_UUID) {
                renewingNotify?.let { it.complete(status); return }
                if (_state.value.isConnected) return
                if (status == BluetoothGatt.GATT_SUCCESS) {
                    markConnected(g)
                } else {
                    log("Enable notify failed ($status), connecting again")
                    g.disconnect()
                }
            }
        }

        override fun onCharacteristicWrite(g: BluetoothGatt, characteristic: BluetoothGattCharacteristic, status: Int) {
            if (g === gatt && characteristic === writeChar) pendingWriteAck?.complete(status)
        }

        override fun onCharacteristicChanged(g: BluetoothGatt, characteristic: BluetoothGattCharacteristic, value: ByteArray) {
            if (g === gatt && characteristic === notifyChar) handleIncomingBytes(value)
        }

        @Deprecated("Deprecated in API 33")
        override fun onCharacteristicChanged(g: BluetoothGatt, characteristic: BluetoothGattCharacteristic) {
            @Suppress("DEPRECATION")
            val data = characteristic.value ?: return
            if (g === gatt && characteristic === notifyChar) handleIncomingBytes(data)
        }
    }

    private fun markConnected(g: BluetoothGatt) {
        connectTimeout?.cancel()
        stopRetry()
        fastReconnect = false
        val name = g.device.name ?: _lastDeviceName.value.ifEmpty { "UV-K10 Pro" }
        saveLastDevice(g.device.address, name)
        _state.value = BleConnectionState.Connected(name)
        log("FFF3 通知已订阅 · ATT MTU ${_mtuSize.value + 3} · 有效载荷 ${_mtuSize.value} B")
        readyJob = scope.launch(Dispatchers.Main.immediate) {
            // Give the radio module a chance to apply CCCD and finish forwarding its status.
            delay(120L)
            if (g === gatt) onConnectedReady?.invoke()
        }
    }

    private fun discoverServices(g: BluetoothGatt) {
        if (g === gatt && discovering.compareAndSet(false, true) && !g.discoverServices()) {
            log("无法开始服务发现")
            g.disconnect()
        }
    }

    private fun handleIncomingBytes(data: ByteArray) {
        if (data.isEmpty()) return
        if(acarsOnly && !isUsb){
            _rxBytes.value+=data.size
            val blocks=acarsStream.append(data)
            onAcars?.invoke(blocks,acarsStream.invalid,acarsStream.gaps)
            return
        }
        if (!audioOn || isUsb) when (lastStockStatus?.reportMode) {
            6 -> reports.receiveKiss(data) { onAprsFrameReceived?.invoke(it) }
            7, null -> reports.receiveNmea(data) { onRadioPosition?.invoke(it) }
        }
        _rxBytes.value += data.size
        val nowMs = SystemClock.uptimeMillis()
        val frames = parser.append(data, allowPlaceholder = true)
        for (frame in frames) handleFrame(frame, nowMs)
    }

    private fun handleFrame(f: K10Protocol.DecodedFrame, nowMs: Long) {
        when (f.cmd) {
            K10Protocol.IND_APRS_RX -> {
                if (f.body.size < 4) return
                val len = f.body.readU16LE(0)
                if (len in 16..236 && f.body.size >= 4 + len) {
                    onAprsFrameReceived?.invoke(f.body.copyOfRange(4, 4 + len))
                }
            }
            K10Protocol.IND_AUDIO_STATUS -> {
                if (audioOn && !isUsb && f.body.size == 12) {
                    val open=f.body[0].toInt()==1
                    delivery.carrier(open)
                    quietUntil=if(open)nowMs+1250 else 0L
                }
                onAudioStatus?.invoke(f.body)
            }
            K10Protocol.IND_ADPCM -> {
                if (audioOn && (isUsb || delivery.accept(f.body))) {
                    lastAudioFrameUptimeMs = nowMs
                    onAdpcmFrame?.invoke(f.body, nowMs)
                }
            }
            else -> {
                if (pendingMatch?.invoke(f) == true) {
                    // Completing on Main.immediate can synchronously submit
                    // the next LCD page. Retire this request before resuming it.
                    val completed = pendingDeferred
                    pendingMatch = null
                    pendingDeferred = null
                    completed?.complete(f)
                }
            }
        }
    }

    // MARK: - Transport

    private suspend fun writeRaw(data: ByteArray) = writeMutex.withLock {
        val g = gatt ?: throw IllegalStateException("Not connected")
        val ch = writeChar ?: throw IllegalStateException("Missing write characteristic")
        val withResponse = ch.properties and BluetoothGattCharacteristic.PROPERTY_WRITE != 0
        val writeType = if (withResponse) BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
            else BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE
        val chunks = K10Protocol.bleChunks(data, _mtuSize.value)
        for ((index, part) in chunks.withIndex()) {
            check(g === gatt) { "蓝牙已断开" }
            val ack = if (withResponse) CompletableDeferred<Int>() else null
            try {
                pendingWriteAck = ack
                writeGattPart(ack) {
                    check(g === gatt) { "蓝牙已断开" }
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                        g.writeCharacteristic(ch, part, writeType)
                    } else {
                        @Suppress("DEPRECATION")
                        ch.writeType = writeType
                        @Suppress("DEPRECATION")
                        ch.value = part
                        @Suppress("DEPRECATION")
                        if (g.writeCharacteristic(ch)) BluetoothGatt.GATT_SUCCESS else BluetoothGatt.GATT_FAILURE
                    }
                }
                if (ack == null && index < chunks.lastIndex) delay(12L)
            } catch (e: CancellationException) {
                // Android may still have an accepted write in flight.
                if (g === gatt && (ack?.isActive == true || index < chunks.lastIndex)) {
                    withContext(NonCancellable + Dispatchers.Main.immediate) {
                        if (g === gatt) linkLost("已取消未完成的 FFF2 写入")
                    }
                }
                throw e
            } finally {
                if (pendingWriteAck === ack) pendingWriteAck = null
            }
            _txBytes.value += part.size
        }
    }

    private suspend fun sendCommand(
        frame: ByteArray,
        expectReply: Int,
        timeoutMs: Long = 3500L,
        retryInitialStatus: Boolean = false,
        optionalName: Boolean = false,
        allowed: () -> Boolean = {true}
    ): K10Protocol.DecodedFrame {
        val token = generation
        return cmdMutex.withLock {
            check(token == generation && _state.value.isConnected) { "手台连接已改变" }
            check(!acarsOnly || isUsb){"ACARS 正在接收，请先退出接收模式"}
            check(allowed()){"请求已取消"}
            val port = usb
            check(!usingSlots || expectReply==0x4b81){"正在管理应用槽"}
            if (port != null) {
                try {
                    val reply = port.exchange(frame, expectReply, if(expectReply==0x4b81 || expectReply==K10Protocol.REP_SEND_APRS || expectReply==Stock53.CMD_SHORTWAVE+1)timeoutMs else minOf(timeoutMs, 1800L)) { sent, _ ->
                        _txBytes.value += sent
                    }
                    check(port === usb) { "USB 已断开" }
                    return@withLock reply
                } catch (e: IOException) {
                    // A telemetry timeout may coexist with a healthy stream.
                    // Keep the CDC reader alive and let the next probe resync.
                    if (e is UsbReplyTimeout && (expectReply == 0x07bd || expectReply == 0x07d5 || expectReply == 0x4b81 || expectReply==K10Protocol.REP_SEND_APRS || optionalName || expectReply == Stock53.CMD_PANEL + 1 || expectReply in setOf(
                            Stock53.CMD_STATUS + 1, Stock53.CMD_FREQUENCIES + 1, Stock53.CMD_SHORTWAVE + 1,
                            K10Protocol.REP_LIVE_TUNE, K10Protocol.REP_RELOAD_CFG, Stock53.CMD_KEEP_TUNE + 1,
                            K10Protocol.REP_READ_BATTERY, K10Protocol.REP_READ_RSSI, K10Protocol.REP_AUDIO))) throw e
                    withContext(NonCancellable + Dispatchers.Main.immediate) {
                        if (port === usb) usbFailed(e.message ?: "USB 通讯失败")
                    }
                    throw e
                }
            }
            val connection = checkNotNull(gatt) { "蓝牙已断开" }
            try {
                bleCommand(connection, frame, expectReply, timeoutMs, retryInitialStatus, optionalName)
            } catch (e: GattWriteFailure) {
                // Close before releasing cmdMutex. Callbacks from the retired
                // GATT cannot satisfy a new command, even after reconnection.
                withContext(NonCancellable + Dispatchers.Main.immediate) {
                    if (gatt === connection) linkLost("${e.message}，已关闭失效的蓝牙连接")
                }
                throw e
            }
        }
    }

    private suspend fun bleCommand(
        connection: BluetoothGatt, frame: ByteArray, expectReply: Int,
        timeoutMs: Long, retryInitialStatus: Boolean, optionalName: Boolean
    ): K10Protocol.DecodedFrame {
        val hello = expectReply == K10Protocol.REP_HANDSHAKE
        val initialStatus = retryInitialStatus && expectReply == Stock53.CMD_STATUS + 1 && !workbenchReady
        // Only repeat a HELLO with the same session ID or the first read-only
        // status request. A lost write acknowledgement is ambiguous.
        val attempts = when {
            hello -> 3
            initialStatus -> 2
            else -> 1
        }
        val deferred = CompletableDeferred<K10Protocol.DecodedFrame>()
        pendingDeferred = deferred
        pendingMatch = { matchesReply(frame, expectReply, it) }
        try {
            for (attempt in 1..attempts) {
                check(connection === gatt) { "蓝牙已断开" }
                if(acarsOnly)throw CancellationException("ACARS 接收中")
                val before = _rxBytes.value
                if (!deferred.isCompleted) writeRaw(frame)
                val wait = if (attempt < attempts) 1400L else timeoutMs
                val reply = withTimeoutOrNull(wait) { deferred.await() }
                if (reply != null) {
                    quietStatusReads = 0
                    failedHealthChecks = 0
                    if (expectReply != Stock53.CMD_PANEL + 1 && expectReply != 0x07bd) delay(100)
                    check(connection === gatt) { "蓝牙已断开" }
                    return reply
                }
                if(acarsOnly)throw CancellationException("ACARS 接收中")
                val bytes = _rxBytes.value - before
                val stage = if (hello) "固件握手" else "命令 0x${expectReply.toString(16)}"
                val detail = if (expectReply==0x07bd && frame.size>=24) {
                    val op=frame[8].toInt() and 255
                    val page=frame.readU32LE(16)
                    val size=when(op) {
                        0,2 -> if(frame.size==28)frame.readU32LE(20).toInt() ushr 8 else if(op==2)208 else 32
                        else -> 0
                    }
                    " · 操作 $op，页号 $page，预期 ${28+size} B"
                } else ""
                log("$stage $attempt/$attempts · FFF2 写入完成，FFF3 收到 ${bytes} B$detail")
                parser.expireReply(expectReply)
                if (!hasRecentAudioTraffic) parser.reset()
                if (bytes == 0L && !hasRecentAudioTraffic && workbenchReady &&
                    expectReply == Stock53.CMD_STATUS + 1 && ++quietStatusReads >= 2) {
                    quietStatusReads = 0
                    renewNotifications(connection)
                } else if (bytes > 0L || hasRecentAudioTraffic) quietStatusReads = 0
            }
            if (hello) throw GattWriteFailure("握手三次无回复")
            // Missing telemetry is not a link failure. Only a failed stock
            // read after another timeout is evidence that the link is down.
            if (!optionalName && expectReply == K10Protocol.REP_READ_FLASH && ++failedHealthChecks >= 2)
                throw GattWriteFailure("连续两次原厂读取无回复")
            throw GattReplyTimeout(expectReply)
        } finally {
            if (pendingDeferred === deferred) {
                pendingDeferred = null
                pendingMatch = null
            }
        }
    }

    // The command mutex is held. Refresh CCCD without calling markConnected
    // or re-running a HELLO. A late descriptor cannot complete a newer one.
    private suspend fun renewNotifications(connection: BluetoothGatt) {
        if (connection !== gatt || hasRecentAudioTraffic) return
        val rx = notifyChar ?: return
        val cccd = rx.getDescriptor(K10Protocol.CCCD_UUID) ?: return
        val value = if (rx.properties and BluetoothGattCharacteristic.PROPERTY_NOTIFY != 0)
            BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE else BluetoothGattDescriptor.ENABLE_INDICATION_VALUE
        val pending = CompletableDeferred<Int>()
        renewingNotify = pending
        try {
            if (!connection.setCharacteristicNotification(rx, true)) return
            val submitted = if (Build.VERSION.SDK_INT >= 33) {
                connection.writeDescriptor(cccd, value) == BluetoothStatusCodes.SUCCESS
            } else {
                @Suppress("DEPRECATION")
                cccd.value = value
                @Suppress("DEPRECATION")
                connection.writeDescriptor(cccd)
            }
            if (!submitted) return
            val status = withContext(NonCancellable) { withTimeoutOrNull(2000L) { pending.await() } }
            if (status == null) throw GattWriteFailure("FFF3 通知订阅超时")
            log(if (status == 0) "已重新订阅 FFF3，等待下一次状态回复" else "FFF3 订阅未确认（$status）")
        } finally {
            if (renewingNotify === pending) renewingNotify = null
        }
    }

    // MARK: - High-Level Commands

    suspend fun handshake(latDeg: Double? = null, lonDeg: Double? = null, altM: Double? = null): String {
        val token = generation
        val frame = K10Protocol.makeHandshake(sessionId, System.currentTimeMillis() / 1000L, latDeg, lonDeg, altM)
        val fw = try {
            if (isUsb) log("发送 USB 固件握手")
            else {
                val tx = checkNotNull(writeChar) { "蓝牙已断开" }
                val withResponse = tx.properties and BluetoothGattCharacteristic.PROPERTY_WRITE != 0
                log("发送固件握手 · FFF2 ${if (withResponse) "有响应" else "无响应"}写入 · ${frame.size} B")
            }
            val rep = sendCommand(frame, K10Protocol.REP_HANDSHAKE, 3500L)
            val version = rep.body.readCString(0, 16)
            check(rep.body.size == 52 && rep.body[18].toInt() == 0 &&
                Regex("(^|[^0-9])8\\.01\\.53([^0-9]|$)").containsMatchIn(version)) {
                "需要中文 8.01.53 固件，手台报告 ${version.ifEmpty { "未知版本" }}"
            }
            check(token == generation) { "手台已断开" }
            if (isUsb && rep.body[16].toInt() == 0) {
                val request = K10Protocol.packFrame(0x4b80, byteArrayOf(-1,0,1,0))
                val info = sendCommand(request, 0x4b81).body
                check(info.size == 16 && (info[5].toInt() == 15 || info[5].toInt() == 17 || info[5].toInt() == 19 || info[5].toInt() == 21) &&
                    info.take(8) == listOf<Byte>(-1,0,1,0,0,info[5],16,0)) {
                    "USB 需要 8.01.53 工作台固件"
                }
                usbPanel = true
            }
            passwordProtected = rep.body[16].toInt() != 0
            identityReady = true
            _firmwareVersion.value = version
            version
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            val message = "固件握手失败 · ${error.message}"
            log(message)
            gattHandler.post {
                if (token == generation && !identityReady && (!acarsOnly || isUsb)) {
                    val lost=!isUsb && !userInitiatedDisconnect && error is GattWriteFailure
                    cleanupConnection()
                    _state.value = BleConnectionState.Error(message)
                    if(lost)scheduleRetry()
                    onDisconnected?.invoke()
                }
            }
            throw error
        }
        if (latDeg != null && lonDeg != null) {
            val ns = if (latDeg >= 0) "N" else "S"
            val ew = if (lonDeg >= 0) "E" else "W"
            log(String.format(Locale.US, "Handshake OK, FW: %s · GPS %.5f%s %.5f%s %dm", fw, abs(latDeg), ns, abs(lonDeg), ew, (altM ?: 0.0).roundToInt()))
        } else {
            log("Handshake OK, FW: $fw · time synced")
        }
        return fw
    }

    private val channelNames = java.util.concurrent.ConcurrentHashMap<Int, ByteArray>()
    private var panelSequence = 0

    private suspend fun fullNames(status: Stock53.LiveStatus, body: ByteArray): Stock53.LiveStatus {
        val token = generation
        val sides = status.sides.mapIndexed { side, ch ->
            val prefix = Stock53.namePrefix(body,side) ?: return@mapIndexed ch
            val index = ch.index
            var name = channelNames[index]?.takeIf { it.copyOf(prefix.size).contentEquals(prefix) }
            // Standard CPS reads pause the stock scanner. Do not start one
            // in a receive session or while a temporary tuning lease is held.
            if (token != generation) error("手台连接已改变")
            if (name == null && !audioOn && !status.audio && status.control == 0) {
                val address = Stock53.channelAddress(index) + Stock53.NAME_OFFSET
                val request = K10Protocol.makeReadFlash(address,Stock53.NAME_BYTES,sessionId)
                try {
                    val data = sendCommand(request,K10Protocol.REP_READ_FLASH,1250L, optionalName = true).body
                    if (token == generation && data.size == 8 + Stock53.NAME_BYTES &&
                        data.readU32LE(0) == address && data.readU16LE(4) == Stock53.NAME_BYTES &&
                        data.readU16LE(6) == 0 && data.copyOfRange(8,8+prefix.size).contentEquals(prefix)) {
                        name = data.copyOfRange(8,data.size)
                        channelNames[index] = name
                    }
                } catch (e: CancellationException) { throw e }
                catch (e: Exception) {
                    if (token != generation || !canReadStock) throw e
                    log("频道 ${index+1} 名称未读全，保留实时状态")
                }
            }
            if (name == null) ch else ch.copy(name = Stock53.decodeName(name,0,Stock53.NAME_BYTES))
        }
        check(token == generation) { "手台连接已改变" }
        return status.copy(sides=sides)
    }

    val linkGeneration: Long get() = generation

    suspend fun mirrorPage(page: Int, key: Int, action: Int, timeout: Long): ByteArray? {
        checkWorkbench()
        val seq = ++panelSequence and 255
        val frame = Mirror.request(sessionId, seq, page, key, action)
        val body = try {
            sendCommand(frame, Stock53.CMD_PANEL + 1, timeout).body
        } catch (e: UsbReplyTimeout) {
            return null
        } catch (e: IllegalStateException) {
            if (!canReadStock || !e.message.orEmpty().startsWith("等待手台回复超时")) throw e
            return null
        }
        return Mirror.reply(body, seq, page, key, action)
    }

    // Separate from the persisted audio/recording preferences. Explicitly
    // check the new flag before borrowing the amplifier on older radios.
    suspend fun mirrorMeters(): Stock53.LiveStatus? {
        checkWorkbench()
        val frame=K10Protocol.packFrame(Stock53.CMD_STATUS)
        return Stock53.liveStatus(sendCommand(frame,Stock53.CMD_STATUS+1,500).body)
    }

    private suspend fun <T> replyOrNull(token: Long, block: suspend () -> T): T? {
        check(token == generation && canReadStock) { "手台连接已改变" }
        return try { block() } catch (e: Exception) {
            if (e is CancellationException || token != generation || !canReadStock ||
                (e !is UsbReplyTimeout && !(e is IllegalStateException && e.message.orEmpty().startsWith("等待手台回复超时")))) throw e
            null
        }
    }

    private suspend fun mirrorCommand(op: Int, token: Long): K10AudioReply? = replyOrNull(token) {
        val flags = if (op != 1) 0 else Mirror.PHONE or when {
            isUsb -> 0
            compactAudio && !delivery.shortOnly -> 0xc0
            else -> 0x80
        }
        val frame = K10Protocol.packFrame(K10Protocol.CMD_AUDIO,byteArrayOf(op.toByte(),flags.toByte()))
        val body = sendCommand(frame,K10Protocol.REP_AUDIO,if (op==1) 1500L else 900L).body
        check(token == generation && body.size == 12 && body[11].toInt() and Mirror.PHONE != 0) {
            "手机收听需要更新工作台固件和 NOR 资源"
        }
        check(body[0].toInt() == 0) { "手台忙，请退出插件或短波后再试" }
        checkNotNull(K10AudioReply.decode(body))
    }

    // An idle channel can stay quiet indefinitely. A missing read is
    // inconclusive, and cannot turn off playback or replay a START.
    suspend fun mirrorStillOn(token: Long): Boolean? = audioMutex.withLock {
        val state = mirrorCommand(2, token) ?: return@withLock null
        if (!state.on || !state.hooked) return@withLock false
        if (!isUsb && compactAudio && !delivery.shortOnly && !hasRecentAudioTraffic &&
            delivery.missing(Stock53.BleAudio(state.capturing,241,(state.sent+state.dropped) and 0xffff))) {
            delivery.useShortFrames()
            log("镜像未收到完整的 241 B 音频，切换到 177 B")
            val switched = mirrorCommand(1,token) ?: return@withLock null
            return@withLock switched.on && switched.hooked
        }
        true
    }

    // Serialise the complete OFF sequence with respect to other audio changes.
    // Only OFF is idempotent. Keep GATT open when its write completed.
    private suspend fun stopAudioConfirmed(token: Long, phone: Boolean): Boolean {
        audioOn = false
        lastAudioFrameUptimeMs = 0
        suspend fun request(op: Int) = replyOrNull(token) {
            val reply = sendCommand(K10Protocol.makeAudioCommand(op),K10Protocol.REP_AUDIO,850L)
            checkNotNull(K10AudioReply.decode(reply.body))
        }
        repeat(3) { attempt ->
            val stopped = request(0)
            if (stopped != null && stopped.status == 0 && !stopped.on) return true
            if (attempt == 0) {
                val state = request(2)
                if (state != null && state.status == 0 && !state.on) return true
            }
            if (attempt < 2) delay(120L)
        }
        if (replyOrNull(token) { mirrorMeters() }?.audio == false) return true
        if (phone) {
            // No display reads during this wait. The 550-tick speaker
            // lease can expire even if every OFF command was lost.
            delay(5800L)
            if (replyOrNull(token) { mirrorMeters() }?.audio == false) return true
        }
        val last = request(0)
        return last != null && last.status == 0 && !last.on
    }

    suspend fun mirrorListen(on: Boolean, token: Long, shortFrames:Boolean=false) = audioMutex.withLock {
        checkWorkbench()
        check(token == generation)
        if (!on) {
            check(stopAudioConfirmed(token,true)) { "已停止本机播放，手台尚未确认关闭" }
            return@withLock
        }
        check(!audioOn) { "电台收音已开启，请先关闭" }
        val state = mirrorCommand(2,token) ?: mirrorCommand(2,token) ?: error("未收到收音状态")
        check(!state.on || state.hooked) { "电台收音已开启，请先关闭" }
        delivery.start()
        if (shortFrames && !isUsb) delivery.useShortFrames()
        quietUntil=0
        lastAudioFrameUptimeMs = 0
        audioOn = true
        try {
            val result = if (state.on && !shortFrames) state else mirrorCommand(1,token) ?: mirrorCommand(2,token)
            if (result == null) {
                stopAudioConfirmed(token,true)
                error("未收到手机收听回执，请重试")
            }
            check(result.on && result.hooked) { "手台未确认收听状态" }
        } catch (e: Exception) {
            if (token == generation) audioOn = false
            throw e
        }
    }

    suspend fun selectSide(side: Int) {
        checkAccess()
        check(usbPanel || lastStockStatus?.gauge != null) { "请更新工作台固件和配套资源后再切换 A/B" }
        val seq = ++panelSequence and 255
        val response = sendCommand(Stock53.sideRequest(sessionId, side, seq), Stock53.CMD_PANEL + 1, 1500L).body
        check(response.size == 20 && response[0] == seq.toByte() && response[1].toInt() == 8 &&
            response[3].toInt() == 1) { "A/B 回执不匹配" }
        check(response[2].toInt() == 0) { "手台忙，请回到主屏并结束临时调频再切换" }
    }

    suspend fun readFrequencies(): Stock53.FrequencyPair {
        checkAccess()
        val token = ByteArray(4) { (sessionId ushr (8 * it)).toByte() }
        val request = K10Protocol.packFrame(Stock53.CMD_FREQUENCIES, token)
        val reply = sendCommand(request, Stock53.CMD_FREQUENCIES + 1, 1100L)
        return checkNotNull(Stock53.frequencies(reply.body)) { "手台频率数据无效" }
    }

    private var statusSequence = 0
    private var taggedStatus = false

    suspend fun readLiveStatus(initial: Boolean = false, tuning: Boolean = false): Stock53.LiveStatus {
        checkAccess()
        val request = if (!initial && taggedStatus) {
            statusSequence = statusSequence % 127 + 1
            Stock53.statusRequest(statusSequence, tuning)
        } else K10Protocol.packFrame(Stock53.CMD_STATUS)
        val rep = sendCommand(request, Stock53.CMD_STATUS + 1,
            if (tuning) 850L else if (initial || workbenchReady) 1900L else 1200L,
            retryInitialStatus = initial)
        val status = checkNotNull(Stock53.liveStatus(rep.body)) { "工作台实时状态格式不符" }
        check(status.sides.any { !it.isEmpty }) { "手台还没有返回 A/B 频率" }
        if (!workbenchReady) log("工作台实时状态已同步 · A/B 收发频率、电量和信号")
        if (lastStockStatus?.reportMode != status.reportMode) reports.reset()
        enhanced = rep.body[95].toInt() == 0x38
        taggedStatus = enhanced && rep.body[3].toInt() and Stock53.STATUS_TAGS != 0
        compactAudio = enhanced && !isUsb && rep.body[58].toInt() == 0x40 && _mtuSize.value >= 241
        if (isUsb && enhanced && usbHeartbeat == null) {
            val port = usb
            usbHeartbeat = scope.launch(Dispatchers.Main.immediate) {
                while (usb === port) {
                    delay(1500)
                    if (usb !== port) break
                    if (!usingSlots && (audioOn || lastStockStatus?.control == 2)) {
                        try { renewSilently() }
                        catch (e: CancellationException) { throw e }
                        catch (e: Exception) { if (usb === port) usbFailed(e.message ?: "USB 已断开") }
                    }
                }
            }
        }
        workbenchReady = true
        radioGpsOn = status.gpsEnabled
        radioGpsFix = status.gps != null
        if (!status.audio && !hasRecentAudioTraffic && !audioMutex.isLocked) audioOn = false
        return fullNames(status,rep.body).also { lastStockStatus = it }
    }

    private fun checkAccess() {
        check(identityReady) { "请先连接配套 8.01.53 固件" }
        check(!passwordProtected) { "手台启用了写频密码，请用配套写频工具访问" }
    }

    private fun checkWorkbench() {
        checkAccess()
        check(workbenchReady) { "手台需要配套的工作台 NOR 资源" }
    }

    suspend fun readRssi(): RssiReading {
        val rep = sendCommand(K10Protocol.makeReadRSSI(), K10Protocol.REP_READ_RSSI, 1200L)
        val rssi = rep.body.readU16LE(0)
        val noise = if (rep.body.size > 2) rep.body[2].toInt() and 0xFF else 0
        val glitch = if (rep.body.size > 3) rep.body[3].toInt() and 0xFF else 0
        var aDbm: Int? = null
        var bDbm: Int? = null
        if (rep.body.size >= 8) {
            val a = rep.body.readS16LE(4)
            val b = rep.body.readS16LE(6)
            if (a in -189..19) aDbm = a
            if (b in -189..19) bDbm = b
        }
        return RssiReading(rssi, noise, glitch, aDbm, bDbm)
    }

    internal suspend fun passCommand(command:Int, body:ByteArray):ByteArray {
        checkWorkbench()
        check(lastStockStatus?.passCapable==true){"请先更新工作台固件和运行库"}
        require(command==0x07bc || command==0x07d4)
        val read = command==0x07bc && body[0].toInt() in setOf(0,2)
        val timeout = if(read && lastStockStatus?.cacheSlices==true) 1250L else 2600L
        return sendCommand(K10Protocol.packFrame(command,body),command+1,timeout).body
    }

    suspend fun readBatteryRaw(): Int {
        val rep = sendCommand(K10Protocol.makeReadBattery(), K10Protocol.REP_READ_BATTERY, 1200L)
        return rep.body.readU16LE(0)
    }

    suspend fun readFlash(address: Long, length: Int, onProgress: ((Float) -> Unit)? = null): ByteArray {
        checkAccess()
        require(address >= 0 && length in 1..0x40000 && address + length <= 0x40000L)
        val out = ByteArrayOutputStream(length)
        var offset = 0
        while (offset < length) {
            val chunk = min(K10Protocol.MAX_FLASH_CHUNK, length - offset)
            val addr = address + offset
            val req = K10Protocol.makeReadFlash(addr, chunk, sessionId)
            var block: ByteArray? = null
            val rep = sendCommand(req, K10Protocol.REP_READ_FLASH, 2500L)
            if (rep.body.size == 8 + chunk && rep.body.readU32LE(0) == addr &&
                rep.body.readU16LE(4) == chunk && rep.body.readU16LE(6) == 0) {
                block = rep.body.copyOfRange(8, 8 + chunk)
            }
            if (block == null) throw IllegalStateException("Read flash 0x${addr.toString(16)} failed")
            out.write(block)
            offset += chunk
            onProgress?.invoke(offset.toFloat() / length.toFloat())
        }
        return out.toByteArray()
    }

    suspend fun writeFlash(address: Long, data: ByteArray) {
        checkAccess()
        require(Stock53.canWrite(address, data.size)) { "该地址不属于工作台可编辑区域" }
        if (address < Stock53.ATTRIBUTE_BASE) channelNames.remove((address / Stock53.CHANNEL_BYTES).toInt())
        val req = K10Protocol.makeWriteFlash(address, data, 0, sessionId)
        val rep = sendCommand(req, K10Protocol.REP_WRITE_FLASH, 3300L)
        check(rep.body.size == 4 && rep.body.readU32LE(0) == address) { "写入回执地址不符" }
        check(readFlash(address, data.size).contentEquals(data)) { "写入后读回校验失败，请刷新手台数据" }
    }

    suspend fun liveTune(
        rxHz: Long,
        rxCtcssTenths: Int = 0xFFFF,
        vfo: Int = 0xFF,
        modulation: Int = 0xFF,
        bandwidth: Int = 0xFF,
        squelch: Int? = null,
        allowed: () -> Boolean = { true }
    ) {
        checkWorkbench()
        val frame = K10Protocol.makeLiveTune(rxHz, 0L, 0xFFFF, rxCtcssTenths, false, vfo, modulation, bandwidth, squelch)
        val rep = sendCommand(frame, K10Protocol.REP_LIVE_TUNE, 1200L, allowed = allowed)
        check(rep.body.size == 2) { "调频回复长度不符" }
        val st = rep.body[0].toInt() and 0xFF
        if (st != 0) throw TuneRejected(st, Stock53.commandError(st))
    }

    private suspend fun renewSilently() {
        val token = generation
        cmdMutex.withLock {
            check(token == generation && enhanced && canReadStock)
            val frame = K10Protocol.packFrame(Stock53.CMD_KEEP_TUNE, byteArrayOf(1))
            val port = usb
            if (port != null) port.renew(frame) { n, _ -> _txBytes.value += n }
            else {
                val link = gatt
                // Cancelling a renewal after FFF2 submission must not tear down
                // the GATT when the operator taps Restore.
                try { withContext(NonCancellable) { writeRaw(frame) } }
                catch (e: GattWriteFailure) {
                    if (link === gatt) linkLost(e.message ?: "蓝牙已断开")
                    throw e
                }
            }
        }
    }

    suspend fun keepMirror(token:Long) {
        if(token==generation && !isUsb && audioOn && enhanced)renewSilently()
    }

    suspend fun keepTune(): Boolean {
        checkWorkbench()
        if (enhanced) {
            if (!isUsb || !audioOn) renewSilently() // USB audio already has a dedicated heartbeat.
            return true
        }
        val rep = sendCommand(K10Protocol.packFrame(Stock53.CMD_KEEP_TUNE), Stock53.CMD_KEEP_TUNE + 1, 1800L)
        check(rep.body.size == 2) { "续期回执长度不符" }
        return rep.body[0].toInt() == 0
    }

    suspend fun shortwave(body: ByteArray = byteArrayOf(0)): Stock53.ShortwaveState {
        checkWorkbench()
        val token=generation
        suspend fun command(payload:ByteArray)=replyOrNull(token) {
            val rep=sendCommand(K10Protocol.packFrame(Stock53.CMD_SHORTWAVE,payload),
                Stock53.CMD_SHORTWAVE+1,if(payload.size>1) 6500L else 1800L)
            Stock53.shortwave(rep.body)
        }
        return command(body) ?: command(byteArrayOf(0)) ?: error("手台未返回短波状态")
    }

    suspend fun reloadConfig() {
        checkWorkbench()
        val rep = sendCommand(K10Protocol.makeReloadConfig(), K10Protocol.REP_RELOAD_CFG, 3000L)
        check(rep.body.size == 2 && rep.body[0].toInt() == 0) { "手台忙，未能重新载入信道" }
    }

    private suspend fun audioRequest(op: Int): K10AudioReply {
        val command = K10Protocol.makeAudioCommand(op, compactAudio && !delivery.shortOnly,
            !isUsb && lastStockStatus?.bleAudio != null)
        val rep = sendCommand(command, K10Protocol.REP_AUDIO, 3000L)
        return checkNotNull(K10AudioReply.decode(rep.body)) { "手台音频状态格式不符" }
    }

    suspend fun audio(op: Int): Boolean {
        val token = generation
        return audioMutex.withLock {
            check(token == generation)
            setAudio(op, token)
        }
    }

    private suspend fun setAudio(op: Int, token: Long): Boolean {
        checkWorkbench()
        if (op == 0) return stopAudioConfirmed(token,false)
        val start = op == 1
        if (start) {
            check(audioAllowed) { "请更新工作台固件，或在手台切换到原厂 APRS 上报模式" }
            lastAudioFrameUptimeMs = 0
            delivery.start()
            audioOn = true // 07E6 may precede the command acknowledgement.
        }
        try {
            var result = try {
                audioRequest(op)
            } catch (e: Exception) {
                if (e is CancellationException || token != generation || !canReadStock ||
                    (e !is UsbReplyTimeout && e !is IllegalStateException)) throw e
                if (start && !isUsb && delivery.received) {
                    log("未收到开启回执，已收到蓝牙音频帧")
                    return true
                }
                // Never repeat an ambiguous start. Read the actual radio state.
                try {
                    audioRequest(2)
                } catch (timeout: Exception) {
                    if (timeout is CancellationException || token != generation || !start || !canReadStock) throw timeout
                    if (delivery.received || replyOrNull(token) { mirrorMeters() }?.audio == true) {
                        log("收音回执延迟，已确认手台开启收音")
                        return true
                    }
                    stopAudioConfirmed(token,false)
                    throw timeout
                }
            }
            var retries = 0
            while (result.reportPending && start && !isUsb && retries++ < 4) {
                delay(220)
                check(token == generation)
                result = audioRequest(op)
            }
            check(token == generation)
            audioOn = result.on && result.status == 0
            if (result.reportPending) error("手台正在发送上报数据，稍后再开启音频")
            val size = if (compactAudio && !delivery.shortOnly) 241 else 177
            log("音频${if (audioOn) "已开启 · $size B" else "已关闭"} · 状态 ${result.status}")
            return result.status == 0 && result.on == start
        } catch (e: Exception) {
            if (token == generation && (start || op == 0)) audioOn = false
            throw e
        }
    }

    suspend fun checkAudioDelivery(status: Stock53.LiveStatus, wanted: () -> Boolean) {
        if (isUsb || !compactAudio || delivery.shortOnly || !status.audio) return
        val token = generation
        fun current() = token == generation && wanted() && audioOn && !hasRecentAudioTraffic
        audioMutex.withLock {
            if (!current()) return
            val progress = status.bleAudio ?: run {
                // 0.4.0 has the counters only in 07E1. Avoid extra traffic
                // when the receiver is quiet.
                if (!delivery.opened) return
                val r = audioRequest(2)
                if (!r.on || r.status != 0) return
                Stock53.BleAudio(r.capturing, 241, (r.sent + r.dropped) and 0xffff)
            }
            if (!current() || !delivery.missing(progress)) return
            log("手台采集计数 ${progress.attempted}，未收到完整的 241 B 音频，切换到 177 B")
            delivery.useShortFrames()
            if (status.bleAudio == null) {
                if (!setAudio(0,token) || token != generation || !wanted()) return
            }
            check(setAudio(1,token)) { "未能切换蓝牙音频帧长" }
        }
    }


    class AprsBusy:IllegalStateException("手台当前无法发射，请检查信道、频率和电量")

    suspend fun sendAprsFrame(ax25: ByteArray, allowed: () -> Boolean) {
        checkAccess()
        check(!isUsb || enhanced) { "请更新工作台固件" }
        require(ax25.size in 16..126)
        val rep = sendCommand(K10Protocol.makeSendAprs(ax25), K10Protocol.REP_SEND_APRS, 9000L, allowed=allowed)
        check(rep.body.size==4){"手台回执长度异常，请勿重复发送"}
        val st=rep.body[0].toInt() and 255
        if (st==1) throw AprsBusy()
        if (st != 0) throw IllegalStateException("手台忙或拒绝发射，检查信道、频率和电量（$st）")
        log("TX AX.25 frame (${ax25.size} B)")
    }

    companion object {
        private const val KEY_AUTO_RECONNECT = "auto_reconnect"
        private const val KEY_LAST_ADDR = "last_addr"
        private const val KEY_LAST_NAME = "last_name"
    }
}
