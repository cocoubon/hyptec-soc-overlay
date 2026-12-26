package com.hyptec.overlay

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
import android.content.Context
import android.os.Handler
import android.os.Looper
import java.nio.charset.StandardCharsets
import java.util.UUID
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit

class BleObdReadOnlyClient(
    private val context: Context,
    private val onUpdate: (soc: Double?, whPerKm: Double?, connected: Boolean) -> Unit
) {
    private val mainHandler = Handler(Looper.getMainLooper())
    private var pollScheduler: ScheduledExecutorService? = null

    private var gatt: BluetoothGatt? = null
    private var writeChar: BluetoothGattCharacteristic? = null
    private var notifyChar: BluetoothGattCharacteristic? = null
    private var scanning = false
    private var connected = false

    private val rxBuffer = StringBuilder()

    private val scanCallback = object : ScanCallback() {
        @SuppressLint("MissingPermission")
        override fun onScanResult(callbackType: Int, result: ScanResult) {
            val dev = result.device ?: return
            val name = dev.name ?: result.scanRecord?.deviceName.orEmpty()
            if (name.contains("IOS-VLink", ignoreCase = true) ||
                name.contains("Vlink", ignoreCase = true) ||
                name.contains("Vgate", ignoreCase = true)
            ) {
                stopScan()
                connect(dev)
            }
        }
    }

    @SuppressLint("MissingPermission")
    fun scanAndConnect() {
        if (connected || scanning) return
        val btManager = context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
        val adapter: BluetoothAdapter = btManager?.adapter ?: return
        if (!adapter.isEnabled) return

        val scanner = adapter.bluetoothLeScanner ?: return
        scanning = true
        val settings = ScanSettings.Builder()
            .setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY)
            .build()
        scanner.startScan(null, settings, scanCallback)

        mainHandler.postDelayed({ stopScan() }, 15_000L)
    }

    @SuppressLint("MissingPermission")
    private fun stopScan() {
        if (!scanning) return
        scanning = false
        val btManager = context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
        runCatching { btManager?.adapter?.bluetoothLeScanner?.stopScan(scanCallback) }
    }

    @SuppressLint("MissingPermission")
    fun connect(device: BluetoothDevice) {
        stopScan()
        gatt = device.connectGatt(context, false, object : BluetoothGattCallback() {
            override fun onConnectionStateChange(g: BluetoothGatt, status: Int, newState: Int) {
                if (newState == BluetoothProfile.STATE_CONNECTED) {
                    g.discoverServices()
                } else if (newState == BluetoothProfile.STATE_DISCONNECTED) {
                    connected = false
                    stopPolling()
                    onUpdate(null, null, false)
                }
            }

            override fun onServicesDiscovered(g: BluetoothGatt, status: Int) {
                if (status != BluetoothGatt.GATT_SUCCESS) return
                setupCharacteristics(g)
            }

            override fun onDescriptorWrite(
                g: BluetoothGatt,
                descriptor: BluetoothGattDescriptor,
                status: Int
            ) {
                connected = true
                onUpdate(null, null, true)
                initAndPoll()
            }

            @Deprecated("Deprecated in Java")
            override fun onCharacteristicChanged(
                g: BluetoothGatt,
                characteristic: BluetoothGattCharacteristic
            ) {
                val text = characteristic.value?.toString(StandardCharsets.UTF_8).orEmpty()
                rxBuffer.append(text)
                if (rxBuffer.contains(">")) {
                    rxBuffer.clear()
                    onUpdate(null, null, true)
                }
            }
        }, BluetoothDevice.TRANSPORT_LE)
    }

    @SuppressLint("MissingPermission")
    private fun setupCharacteristics(g: BluetoothGatt) {
        var w: BluetoothGattCharacteristic? = null
        var n: BluetoothGattCharacteristic? = null

        for (svc in g.services) {
            for (ch in svc.characteristics) {
                val p = ch.properties
                if (w == null && ((p and BluetoothGattCharacteristic.PROPERTY_WRITE) != 0 ||
                        (p and BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE) != 0)
                ) {
                    w = ch
                }
                if (n == null && ((p and BluetoothGattCharacteristic.PROPERTY_NOTIFY) != 0 ||
                        (p and BluetoothGattCharacteristic.PROPERTY_INDICATE) != 0)
                ) {
                    n = ch
                }
            }
        }

        if (w == null || n == null) return
        writeChar = w
        notifyChar = n

        g.setCharacteristicNotification(n, true)
        val cccd = n.getDescriptor(CCCD_UUID)
        if (cccd != null) {
            cccd.value = BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
            g.writeDescriptor(cccd)
        } else {
            connected = true
            onUpdate(null, null, true)
            initAndPoll()
        }
    }

    private fun initAndPoll() {
        stopPolling()
        pollScheduler = Executors.newSingleThreadScheduledExecutor().apply {
            execute {
                listOf("ATZ", "ATE0", "ATL0", "ATS0", "ATSP6").forEach {
                    writeCmd(it)
                    Thread.sleep(300L)
                }
            }
            scheduleAtFixedRate({ writeCmd("0100") }, 2L, 5L, TimeUnit.SECONDS)
        }
    }

    @SuppressLint("MissingPermission")
    private fun writeCmd(cmd: String) {
        val g = gatt ?: return
        val w = writeChar ?: return
        w.value = "$cmd\r".toByteArray(StandardCharsets.UTF_8)
        g.writeCharacteristic(w)
    }

    private fun stopPolling() {
        pollScheduler?.shutdownNow()
        pollScheduler = null
    }

    @SuppressLint("MissingPermission")
    fun disconnect() {
        stopScan()
        stopPolling()
        connected = false
        runCatching { gatt?.disconnect() }
        runCatching { gatt?.close() }
        gatt = null
    }

    companion object {
        private val CCCD_UUID: UUID = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")
    }
}
