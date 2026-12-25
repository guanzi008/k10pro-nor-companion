// SPDX-License-Identifier: Apache-2.0
// Adapted from f0c K10 BLE Plus. Retains scanning, GATT discovery and notification subscription.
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
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeout
import java.util.Locale
import java.util.UUID

sealed interface BleConnectionState {
    data object Idle : BleConnectionState
    data object Scanning : BleConnectionState
    data class Connecting(val name: String) : BleConnectionState
    data class Connected(val name: String) : BleConnectionState
    data class Error(val message: String) : BleConnectionState
}

data class DiscoveredK10Device(val address: String, val name: String, val rssi: Int)

@SuppressLint("MissingPermission")
class K10BleManager(private val context: Context) {
    private val bluetooth = context.getSystemService(BluetoothManager::class.java)
    private val main = Handler(Looper.getMainLooper())
    private val devices = LinkedHashMap<String, BluetoothDevice>()
    private val _state = MutableStateFlow<BleConnectionState>(BleConnectionState.Idle)
    private val _discovered = MutableStateFlow<List<DiscoveredK10Device>>(emptyList())
    val state = _state.asStateFlow()
    val discoveredDevices = _discovered.asStateFlow()
    var onUartBytes: ((ByteArray) -> Unit)? = null

    private var gatt: BluetoothGatt? = null
    private var writeCharacteristic: BluetoothGattCharacteristic? = null
    private var notifyCharacteristic: BluetoothGattCharacteristic? = null
    private var negotiatedMtu = 23
    private var mtuDeadline: Runnable? = null
    private var pendingWrite: CompletableDeferred<Boolean>? = null
    private val writeMutex = Mutex()
    private val stopOnTimeout = Runnable { stopScan() }

    private val adapterReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.getIntExtra(BluetoothAdapter.EXTRA_STATE, BluetoothAdapter.ERROR) == BluetoothAdapter.STATE_OFF &&
                _state.value != BleConnectionState.Idle) {
                fail("蓝牙已关闭")
            }
        }
    }

    init {
        ContextCompat.registerReceiver(context, adapterReceiver,
            IntentFilter(BluetoothAdapter.ACTION_STATE_CHANGED), ContextCompat.RECEIVER_EXPORTED)
    }

    private val scanCallback = object : ScanCallback() {
        override fun onScanResult(callbackType: Int, result: ScanResult) {
            if (_state.value != BleConnectionState.Scanning) return
            val device = result.device
            val name = device.name ?: result.scanRecord?.deviceName ?: return
            val upper = name.uppercase(Locale.US)
            if (!upper.contains("K10") && !upper.contains("K8_") && !upper.contains("QUANSHENG")) return
            devices[device.address] = device
            val item = DiscoveredK10Device(device.address, name, result.rssi)
            _discovered.value = (_discovered.value.filter { it.address != item.address } + item)
                .sortedByDescending { it.rssi }
        }

        override fun onScanFailed(errorCode: Int) {
            if (_state.value == BleConnectionState.Scanning) fail("搜索失败（$errorCode）")
        }
    }

    fun startScan() {
        stopScan()
        val scanner = runCatching { bluetooth?.adapter?.bluetoothLeScanner }.getOrNull()
        if (scanner == null) { fail("请开启蓝牙"); return }
        devices.clear()
        _discovered.value = emptyList()
        _state.value = BleConnectionState.Scanning
        val settings = ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build()
        try {
            scanner.startScan(null, settings, scanCallback)
            main.postDelayed(stopOnTimeout, 15_000)
        } catch (_: SecurityException) { fail("请允许附近设备权限") }
    }

    private fun stopScan() {
        main.removeCallbacks(stopOnTimeout)
        if (_state.value == BleConnectionState.Scanning) {
            _state.value = BleConnectionState.Idle
            runCatching { bluetooth?.adapter?.bluetoothLeScanner?.stopScan(scanCallback) }
        }
    }

    fun connect(address: String) {
        val device = devices[address] ?: run { fail("请重新搜索手台"); return }
        stopScan()
        releaseGatt()
        _state.value = BleConnectionState.Connecting(device.name ?: "UV-K10 Pro")
        gatt = runCatching {
            device.connectGatt(context, false, callback, BluetoothDevice.TRANSPORT_LE,
                BluetoothDevice.PHY_LE_1M_MASK, main)
        }.getOrNull()
        if (gatt == null) fail("无法连接手台")
    }

    private fun releaseGatt() {
        val previous = gatt
        gatt = null
        writeCharacteristic = null
        notifyCharacteristic = null
        negotiatedMtu = 23
        mtuDeadline?.let(main::removeCallbacks)
        mtuDeadline = null
        pendingWrite?.complete(false)
        pendingWrite = null
        runCatching { previous?.disconnect() }
        runCatching { previous?.close() }
    }

    private fun fail(message: String) {
        stopScan()
        releaseGatt()
        _state.value = BleConnectionState.Error(message)
    }

    fun disconnect() {
        stopScan()
        releaseGatt()
        _state.value = BleConnectionState.Idle
    }

    fun close() {
        disconnect()
        context.unregisterReceiver(adapterReceiver)
    }

    private fun discover(link: BluetoothGatt) {
        mtuDeadline?.let(main::removeCallbacks)
        mtuDeadline = null
        if (!link.discoverServices()) fail("无法读取手台的蓝牙服务")
    }

    fun audioPriority(high: Boolean) {
        runCatching {
            gatt?.requestConnectionPriority(if (high) BluetoothGatt.CONNECTION_PRIORITY_HIGH
                else BluetoothGatt.CONNECTION_PRIORITY_BALANCED)
        }
    }

    private val callback = object : BluetoothGattCallback() {
        override fun onConnectionStateChange(link: BluetoothGatt, status: Int, newState: Int) {
            if (link !== gatt) return
            if (newState == BluetoothProfile.STATE_CONNECTED && status == BluetoothGatt.GATT_SUCCESS) {
                if (link.requestMtu(247)) {
                    val timeout = Runnable { if (link === gatt) discover(link) }
                    mtuDeadline = timeout
                    main.postDelayed(timeout, 2400)
                } else discover(link)
            } else if (newState == BluetoothProfile.STATE_DISCONNECTED || status != BluetoothGatt.GATT_SUCCESS) {
                fail("手台连接已断开（$status）")
            }
        }

        override fun onMtuChanged(link: BluetoothGatt, mtu: Int, status: Int) {
            if (link === gatt && status == BluetoothGatt.GATT_SUCCESS) negotiatedMtu = mtu
            if (link === gatt && mtuDeadline != null) discover(link)
        }

        override fun onServicesDiscovered(link: BluetoothGatt, status: Int) {
            if (link !== gatt) return
            if (status != BluetoothGatt.GATT_SUCCESS) { fail("无法读取手台的蓝牙服务"); return }
            val service = link.getService(SERVICE_UUID)
            val tx = service?.getCharacteristic(WRITE_UUID)
            val rx = service?.getCharacteristic(NOTIFY_UUID)
            if (tx == null || rx == null || tx.properties and BluetoothGattCharacteristic.PROPERTY_WRITE == 0 ||
                rx.properties and BluetoothGattCharacteristic.PROPERTY_NOTIFY == 0) {
                fail("找不到 FF12、FFF2 或 FFF3")
                return
            }
            val descriptor = rx.getDescriptor(CCCD_UUID)
            if (descriptor == null || !link.setCharacteristicNotification(rx, true)) {
                fail("无法订阅 FFF3 通知")
                return
            }
            writeCharacteristic = tx
            notifyCharacteristic = rx
            val enabled = if (Build.VERSION.SDK_INT >= 33) {
                link.writeDescriptor(descriptor, BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE) == BluetoothGatt.GATT_SUCCESS
            } else {
                @Suppress("DEPRECATION")
                descriptor.value = BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
                @Suppress("DEPRECATION")
                link.writeDescriptor(descriptor)
            }
            if (!enabled) fail("无法启用 FFF3 通知描述符")
        }

        override fun onDescriptorWrite(link: BluetoothGatt, descriptor: BluetoothGattDescriptor, status: Int) {
            if (link !== gatt || descriptor.uuid != CCCD_UUID || descriptor.characteristic !== notifyCharacteristic) return
            if (status == BluetoothGatt.GATT_SUCCESS) _state.value = BleConnectionState.Connected(link.device.name ?: "UV-K10 Pro")
            else fail("手台拒绝 FFF3 订阅（$status）")
        }

        override fun onCharacteristicWrite(link: BluetoothGatt, characteristic: BluetoothGattCharacteristic, status: Int) {
            if (link === gatt && characteristic === writeCharacteristic) pendingWrite?.complete(status == BluetoothGatt.GATT_SUCCESS)
        }

        override fun onCharacteristicChanged(link: BluetoothGatt, characteristic: BluetoothGattCharacteristic, bytes: ByteArray) {
            if (link === gatt && characteristic === notifyCharacteristic && bytes.isNotEmpty()) onUartBytes?.invoke(bytes.copyOf())
        }

        @Deprecated("Android 12 and older callback")
        override fun onCharacteristicChanged(link: BluetoothGatt, characteristic: BluetoothGattCharacteristic) {
            @Suppress("DEPRECATION")
            val bytes = characteristic.value ?: return
            onCharacteristicChanged(link, characteristic, bytes)
        }
    }

    suspend fun writeCompanion(data: ByteArray) = writeMutex.withLock {
        val link = gatt ?: error("连接已断开")
        val tx = writeCharacteristic ?: error("FFF2 不可用")
        check(_state.value is BleConnectionState.Connected) { "手台尚未连接" }
        check(data.size <= negotiatedMtu - 3) { "蓝牙包容量不足，请重新连接手台" }
        val ack = CompletableDeferred<Boolean>()
        pendingWrite = ack
        try {
            val started = if (Build.VERSION.SDK_INT >= 33) {
                link.writeCharacteristic(tx, data, BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT) == BluetoothGatt.GATT_SUCCESS
            } else {
                @Suppress("DEPRECATION")
                tx.writeType = BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
                @Suppress("DEPRECATION")
                tx.value = data
                @Suppress("DEPRECATION")
                link.writeCharacteristic(tx)
            }
            check(started && withTimeout(2500L) { ack.await() }) { "手台未接收 FFF2 写入" }
            delay(120L)
        } finally { if (pendingWrite === ack) pendingWrite = null }
    }

    companion object {
        private val SERVICE_UUID = UUID.fromString("0000ff12-0000-1000-8000-00805f9b34fb")
        private val WRITE_UUID = UUID.fromString("0000fff2-0000-1000-8000-00805f9b34fb")
        private val NOTIFY_UUID = UUID.fromString("0000fff3-0000-1000-8000-00805f9b34fb")
        private val CCCD_UUID = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")
    }
}
