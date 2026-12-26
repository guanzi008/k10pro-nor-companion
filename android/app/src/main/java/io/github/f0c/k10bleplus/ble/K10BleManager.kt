package io.github.f0c.k10bleplus.ble

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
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
import io.github.f0c.k10bleplus.protocol.readCString
import io.github.f0c.k10bleplus.protocol.readS16LE
import io.github.f0c.k10bleplus.protocol.readU16LE
import io.github.f0c.k10bleplus.protocol.readU32LE
import io.github.f0c.k10bleplus.protocol.writeU16LE
import io.github.f0c.k10bleplus.protocol.writeU32LE
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.atomic.AtomicBoolean
import java.io.ByteArrayOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

sealed class BleConnectionState {
    data object Idle : BleConnectionState()
    data object Scanning : BleConnectionState()
    data class Connecting(val name: String) : BleConnectionState()
    data class Connected(val name: String) : BleConnectionState()
    data class Error(val message: String) : BleConnectionState()

    val isConnected: Boolean get() = this is Connected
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
    private val bluetoothManager = context.getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager
    private val adapter: BluetoothAdapter? get() = bluetoothManager.adapter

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

    val hasRecentAudioTraffic: Boolean
        get() = audioOn && lastAudioFrameUptimeMs > 0L && (SystemClock.uptimeMillis() - lastAudioFrameUptimeMs) < 2000L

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
    val canReadStock: Boolean get() = identityReady && !passwordProtected
    @Volatile var lastStockStatus: Stock53.LiveStatus? = null
        private set
    private val discoveredMap = LinkedHashMap<String, BluetoothDevice>()
    private val parser = K10Protocol.StreamParser()
    private val reports = StockReports()
    private val cmdMutex = Mutex()
    private val writeMutex = Mutex()
    private val sessionId = kotlin.random.Random.nextLong(2, 0x100000000L)

    @Volatile private var pendingCmd: Int = -1
    @Volatile private var pendingDeferred: CompletableDeferred<K10Protocol.DecodedFrame>? = null
    @Volatile private var pendingWriteAck: CompletableDeferred<Int>? = null
    @Volatile private var userInitiatedDisconnect = false
    private var reconnectJob: Job? = null
    private var scanStopJob: Job? = null
    private var mtuDiscoveryJob: Job? = null
    private var readyJob: Job? = null
    private val discovering = AtomicBoolean()

    private val timeFmt = SimpleDateFormat("HH:mm:ss", Locale.US)
    private val logLock = Any()

    /** Switching the phone's Bluetooth off ends the link without a retry that could work. */
    private val adapterReceiver = object : BroadcastReceiver() {
        override fun onReceive(c: Context, intent: Intent) {
            when (intent.getIntExtra(BluetoothAdapter.EXTRA_STATE, BluetoothAdapter.ERROR)) {
                BluetoothAdapter.STATE_OFF -> {
                    val was = _state.value.isConnected
                    reconnectJob?.cancel()
                    cleanupGatt()
                    _state.value = BleConnectionState.Idle
                    if (was) onDisconnected?.invoke()
                }
                BluetoothAdapter.STATE_ON -> attemptAutoReconnect()
            }
        }
    }

    init {
        ContextCompat.registerReceiver(
            context, adapterReceiver, IntentFilter(BluetoothAdapter.ACTION_STATE_CHANGED),
            ContextCompat.RECEIVER_EXPORTED     // sent by the system's Bluetooth process
        )
    }

    fun close() {
        disconnect()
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
        _autoReconnect.value = enabled
        prefs.edit().putBoolean(KEY_AUTO_RECONNECT, enabled).apply()
    }

    fun setShowAllDevices(show: Boolean) {
        _showAllDevices.value = show
    }

    fun forgetSavedDevice() {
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
            _state.value = BleConnectionState.Error("BLE scan failed ($errorCode)")
            log("BLE scan failed: $errorCode")
        }
    }

    fun startScan() {
        val bt = adapter
        if (bt == null || !bt.isEnabled) {
            _state.value = BleConnectionState.Error("Bluetooth is off")
            log("Bluetooth unavailable or disabled")
            return
        }
        reconnectJob?.cancel()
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
        val name = device.name ?: _discoveredDevices.value.firstOrNull { it.address == address }?.name
            ?: _lastDeviceName.value.ifEmpty { "UV-K10 Pro" }
        connectDevice(device, name)
    }

    fun attemptAutoReconnect() {
        if ((!_autoReconnect.value && !fastReconnect) || userInitiatedDisconnect) return
        reconnectSavedDevice()
    }

    fun reconnectSavedDevice() {
        val bt = adapter ?: return
        if (!bt.isEnabled || _state.value.isConnected || gatt != null) return
        val addr = _lastDeviceAddress.value
        if (addr.isEmpty()) return
        try {
            val dev = bt.getRemoteDevice(addr)
            val name = _lastDeviceName.value.ifEmpty { "UV-K10 Pro" }
            log("Reconnecting to $name ($addr)...")
            connectDevice(dev, name)
        } catch (e: Exception) {
            log("Reconnect failed: ${e.message}")
        }
    }

    private fun connectDevice(device: BluetoothDevice, displayName: String) {
        if (Looper.myLooper() == gattHandler.looper) openGatt(device, displayName)
        else gattHandler.post { openGatt(device, displayName) }
    }

    private fun openGatt(device: BluetoothDevice, displayName: String) {
        userInitiatedDisconnect = false
        stopScan()
        reconnectJob?.cancel()
        cleanupGatt()

        _state.value = BleConnectionState.Connecting(displayName)
        log("Connecting to $displayName...")
        gatt = device.connectGatt(context, false, gattCallback, BluetoothDevice.TRANSPORT_LE,
            BluetoothDevice.PHY_LE_1M_MASK, gattHandler)
        if (gatt == null) {
            _state.value = BleConnectionState.Error("无法发起蓝牙连接")
            log("无法发起蓝牙连接")
        }
    }

    fun disconnect() {
        userInitiatedDisconnect = true
        fastReconnect = false
        reconnectJob?.cancel()
        stopScan()
        cleanupGatt()
        _state.value = BleConnectionState.Idle
        log("BLE disconnected by user")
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

    private fun cleanupGatt() {
        val oldGatt = gatt
        gatt = null
        mtuDiscoveryJob?.cancel()
        mtuDiscoveryJob = null
        readyJob?.cancel()
        readyJob = null
        discovering.set(false)
        try {
            oldGatt?.disconnect()
            oldGatt?.close()
        } catch (_: Exception) {
        }
        writeChar = null
        notifyChar = null
        workbenchReady = false
        passwordProtected = false
        identityReady = false
        lastStockStatus = null
        _mtuSize.value = 20
        _firmwareVersion.value = ""
        audioOn = false
        lastAudioFrameUptimeMs = 0L
        parser.reset()
        reports.reset()
        pendingDeferred?.completeExceptionally(IllegalStateException("BLE disconnected"))
        pendingDeferred = null
        pendingCmd = -1
        pendingWriteAck?.completeExceptionally(IllegalStateException("蓝牙已断开"))
        pendingWriteAck = null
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
                val wasUser = userInitiatedDisconnect
                cleanupGatt()
                _state.value = BleConnectionState.Idle
                log("BLE disconnected (status=$status)")
                onDisconnected?.invoke()

                if (!wasUser && (_autoReconnect.value || fastReconnect) && hasSavedDevice) {
                    val delayMs = if (fastReconnect) 450L else 2000L
                    reconnectJob?.cancel()
                    reconnectJob = scope.launch {
                        delay(delayMs)
                        attemptAutoReconnect()
                    }
                }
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
                cleanupGatt()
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
                cleanupGatt()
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
                    g.writeDescriptor(cccd, enable) == BluetoothGatt.GATT_SUCCESS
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
        fastReconnect = false
        val name = g.device.name ?: _lastDeviceName.value.ifEmpty { "UV-K10 Pro" }
        saveLastDevice(g.device.address, name)
        _state.value = BleConnectionState.Connected(name)
        log("FFF3 通知已订阅 · ATT MTU ${_mtuSize.value + 3} · 有效载荷 ${_mtuSize.value} B")
        readyJob = scope.launch {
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
        when (lastStockStatus?.reportMode) {
            6 -> reports.receiveKiss(data) { onAprsFrameReceived?.invoke(it) }
            7, null -> reports.receiveNmea(data) { onRadioPosition?.invoke(it) }
        }
        _rxBytes.value += data.size
        val nowMs = SystemClock.uptimeMillis()
        val frames = parser.append(data, allowPlaceholder = true)
        for (f in frames) {
            when (f.cmd) {
                K10Protocol.IND_APRS_RX -> {
                    val len = f.body.readU16LE(0)
                    if (len in 16..128 && f.body.size >= 4 + len) {
                        onAprsFrameReceived?.invoke(f.body.copyOfRange(4, 4 + len))
                    }
                }
                K10Protocol.IND_AUDIO_STATUS -> {
                    onAudioStatus?.invoke(f.body)
                }
                K10Protocol.IND_ADPCM -> {
                    if (audioOn) {
                        lastAudioFrameUptimeMs = nowMs
                        onAdpcmFrame?.invoke(f.body, nowMs)
                    }
                }
                else -> {
                    if (pendingCmd == f.cmd) {
                        pendingCmd = -1
                        pendingDeferred?.complete(f)
                        pendingDeferred = null
                    }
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
                val started = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    g.writeCharacteristic(ch, part, writeType)
                } else {
                    @Suppress("DEPRECATION")
                    ch.writeType = writeType
                    @Suppress("DEPRECATION")
                    ch.value = part
                    @Suppress("DEPRECATION")
                    if (g.writeCharacteristic(ch)) BluetoothGatt.GATT_SUCCESS else BluetoothGatt.GATT_FAILURE
                }
                check(started == BluetoothGatt.GATT_SUCCESS) { "FFF2 写入提交失败（$started）" }
                if (ack != null) {
                    val status = withTimeout(2500L) { ack.await() }
                    check(status == BluetoothGatt.GATT_SUCCESS) { "FFF2 写入失败（$status）" }
                } else if (index < chunks.lastIndex) {
                    // Write Command has no ATT response. Pace consecutive UART fragments.
                    delay(12L)
                }
            } finally {
                if (pendingWriteAck === ack) pendingWriteAck = null
            }
            _txBytes.value += part.size
        }
    }

    suspend fun sendCommand(
        frame: ByteArray,
        expectReply: Int,
        timeoutMs: Long = 3500L,
        retryInitialStatus: Boolean = false
    ): K10Protocol.DecodedFrame = cmdMutex.withLock {
        if (!_state.value.isConnected || writeChar == null) {
            throw IllegalStateException("Not connected to UV-K10 Pro")
        }
        val connection = checkNotNull(gatt)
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
        pendingCmd = expectReply
        try {
            for (attempt in 1..attempts) {
                check(connection === gatt) { "蓝牙已断开" }
                val before = _rxBytes.value
                try {
                    writeRaw(frame)
                } catch (e: TimeoutCancellationException) {
                    throw IllegalStateException("FFF2 写入未获蓝牙回执", e)
                }
                val wait = if (attempt < attempts) 1400L else timeoutMs
                val reply = if (attempts == 1) withTimeout(wait) { deferred.await() }
                    else withTimeoutOrNull(wait) { deferred.await() }
                if (reply != null) {
                    delay(100)
                    check(connection === gatt) { "蓝牙已断开" }
                    return@withLock reply
                }
                val bytes = _rxBytes.value - before
                val stage = if (hello) "固件握手" else "实时状态"
                log("$stage $attempt/$attempts · FFF2 写入完成，FFF3 收到 ${bytes} B")
                parser.reset()
            }
            if (hello) throw IllegalStateException("已尝试三次握手，未收到有效的 FFF3 回复")
            throw IllegalStateException("手台未返回实时状态，请核对工作台固件和配套 NOR 资源")
        } catch (e: TimeoutCancellationException) {
            if (gatt === connection) parser.reset()
            throw e
        } finally {
            if (pendingDeferred === deferred) {
                pendingDeferred = null
                pendingCmd = -1
            }
        }
    }

    // MARK: - High-Level Commands

    suspend fun handshake(latDeg: Double? = null, lonDeg: Double? = null, altM: Double? = null): String {
        val connection = gatt
        val frame = K10Protocol.makeHandshake(sessionId, System.currentTimeMillis() / 1000L, latDeg, lonDeg, altM)
        val fw = try {
            val tx = checkNotNull(writeChar) { "蓝牙已断开" }
            val withResponse = tx.properties and BluetoothGattCharacteristic.PROPERTY_WRITE != 0
            log("发送固件握手 · FFF2 ${if (withResponse) "有响应" else "无响应"}写入 · ${frame.size} B")
            val rep = sendCommand(frame, K10Protocol.REP_HANDSHAKE, 3500L)
            val version = rep.body.readCString(0, 16)
            check(rep.body.size == 52 && rep.body[18].toInt() == 0 &&
                Regex("(^|[^0-9])8\\.01\\.53([^0-9]|$)").containsMatchIn(version)) {
                "需要中文 8.01.53 固件，手台报告 ${version.ifEmpty { "未知版本" }}"
            }
            check(connection != null && connection === gatt) { "蓝牙已断开" }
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
                if (connection != null && connection === gatt && !identityReady) {
                    cleanupGatt()
                    _state.value = BleConnectionState.Error(message)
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

    private var panelSequence = 0

    suspend fun selectSide(side: Int): Stock53.LiveStatus {
        checkWorkbench()
        check(lastStockStatus?.gauge != null) { "请更新工作台固件和配套资源后再切换 A/B" }
        val seq = ++panelSequence and 255
        val response = sendCommand(Stock53.sideRequest(sessionId, side, seq), Stock53.CMD_PANEL + 1, 1500L).body
        check(response.size == 20 && response[0] == seq.toByte() && response[1].toInt() == 8 &&
            response[3].toInt() == 1) { "A/B 回执不匹配" }
        check(response[2].toInt() == 0) { "手台忙，请回到主屏并结束临时调频再切换" }
        // The stock scanner debounces and applies the key on release.
        // Poll for confirmation, never issue a second toggle.
        repeat(5) {
            delay(if (it == 0) 80L else 250L)
            val status = readLiveStatus()
            if (status.activeSide == side) return status
        }
        error("手台未确认主侧变化，请刷新")
    }

    suspend fun readFrequencies(): Stock53.FrequencyPair {
        checkAccess()
        val token = ByteArray(4) { (sessionId ushr (8 * it)).toByte() }
        val request = K10Protocol.packFrame(Stock53.CMD_FREQUENCIES, token)
        val reply = sendCommand(request, Stock53.CMD_FREQUENCIES + 1, 1100L)
        return checkNotNull(Stock53.frequencies(reply.body)) { "手台频率数据无效" }
    }

    suspend fun readLiveStatus(initial: Boolean = false): Stock53.LiveStatus {
        checkAccess()
        val rep = sendCommand(K10Protocol.packFrame(Stock53.CMD_STATUS), Stock53.CMD_STATUS + 1,
            if (initial || workbenchReady) 1900L else 1200L, retryInitialStatus = initial)
        val status = checkNotNull(Stock53.liveStatus(rep.body)) { "工作台实时状态格式不符" }
        check(status.sides.any { !it.isEmpty }) { "手台还没有返回 A/B 频率" }
        if (!workbenchReady) log("工作台实时状态已同步 · A/B 收发频率、电量和信号")
        if (lastStockStatus?.reportMode != status.reportMode) reports.reset()
        lastStockStatus = status
        workbenchReady = true
        radioGpsOn = status.gpsEnabled
        radioGpsFix = status.gps != null
        return status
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
        val rep = sendCommand(K10Protocol.makeReadRSSI(), K10Protocol.REP_READ_RSSI, 3500L)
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

    suspend fun readBatteryRaw(): Int {
        val rep = sendCommand(K10Protocol.makeReadBattery(), K10Protocol.REP_READ_BATTERY, 3500L)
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
        squelch: Int? = null
    ) {
        checkWorkbench()
        val frame = K10Protocol.makeLiveTune(rxHz, 0L, 0xFFFF, rxCtcssTenths, false, vfo, modulation, bandwidth, squelch)
        val rep = sendCommand(frame, K10Protocol.REP_LIVE_TUNE, 2500L)
        check(rep.body.size == 2) { "调频回复长度不符" }
        val st = rep.body[0].toInt() and 0xFF
        check(st == 0) { Stock53.commandError(st) }
    }

    suspend fun keepTune(): Boolean {
        checkWorkbench()
        val rep = sendCommand(K10Protocol.packFrame(Stock53.CMD_KEEP_TUNE), Stock53.CMD_KEEP_TUNE + 1, 1800L)
        return rep.body.size == 2 && rep.body[0].toInt() == 0
    }

    suspend fun shortwave(body: ByteArray = byteArrayOf(0)): Stock53.ShortwaveState {
        checkWorkbench()
        val rep = sendCommand(K10Protocol.packFrame(Stock53.CMD_SHORTWAVE, body), Stock53.CMD_SHORTWAVE + 1, 3200L)
        return Stock53.shortwave(rep.body)
    }

    suspend fun reloadConfig() {
        checkWorkbench()
        val rep = sendCommand(K10Protocol.makeReloadConfig(), K10Protocol.REP_RELOAD_CFG, 3000L)
        check(rep.body.size == 2 && rep.body[0].toInt() == 0) { "手台忙，未能重新载入信道" }
    }

    suspend fun audio(op: Int): K10AudioReply {
        checkWorkbench()
        if (op == 1) check((lastStockStatus?.reportMode ?: 0) in 0..1) { "请在手台切换到原厂 APRS 上报模式" }
        if (op == 1) audioOn = true
        try {
            val rep = sendCommand(K10Protocol.makeAudioCommand(op), K10Protocol.REP_AUDIO, 3000L)
            val parsed = K10AudioReply.decode(rep.body) ?: throw IllegalStateException("Invalid 0x07E1 reply")
            if (op <= 1) {
                audioOn = (op == 1 && parsed.status == 0)
                log("Audio ${if (op == 1) "ON" else "OFF"}, status=${parsed.status}, hooked=${parsed.hooked}")
            }
            return parsed
        } catch (e: Exception) {
            if (op == 1) audioOn = false
            throw e
        }
    }


    suspend fun sendAprsFrame(ax25: ByteArray) {
        checkAccess()
        require(ax25.size in 16..128)
        val rep = sendCommand(K10Protocol.makeSendAprs(ax25), K10Protocol.REP_SEND_APRS, 4000L)
        val st = if (rep.body.isNotEmpty()) rep.body[0].toInt() and 0xFF else 0
        if (st != 0) throw IllegalStateException("TX busy or rejected (status=$st)")
        log("TX AX.25 frame (${ax25.size} B)")
    }

    companion object {
        private const val KEY_AUTO_RECONNECT = "auto_reconnect"
        private const val KEY_LAST_ADDR = "last_addr"
        private const val KEY_LAST_NAME = "last_name"
    }
}
