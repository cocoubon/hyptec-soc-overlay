package com.hyptec.overlay

import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothProfile
import android.content.Context
import android.os.Build
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.util.UUID

class BleObdReadOnlyClient(
    private val context: Context,
    private val onTelemetryUpdated: (socPercent: Double?, whPerKm: Double?, connected: Boolean) -> Unit
) {
    private val serviceUuid = UUID.fromString("e7810a71-73ae-499d-8c15-faa9aef0c3f2")
    private val charUuid = UUID.fromString("bef8d6c9-9c21-4c9e-b632-bd58c1009f9f")
    private val cccdUuid = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")

    private var gatt: BluetoothGatt? = null
    private val rxBuffer = StringBuilder()

    private val _connected = MutableStateFlow(false)
    val connected: StateFlow<Boolean> = _connected

    private val allowedReadOnlyPrefixes = listOf(
        "ATZ", "ATE0", "ATL0", "ATS0", "ATSP", "ATSH", "ATCRA", "ATCAF", "01", "22"
    )

    @SuppressLint("MissingPermission")
    fun connect(device: BluetoothDevice) {
        gatt?.close()
        gatt = device.connectGatt(context, false, callback, BluetoothDevice.TRANSPORT_LE)
    }

    @SuppressLint("MissingPermission")
    fun disconnect() {
        gatt?.disconnect()
        gatt?.close()
        gatt = null
        _connected.value = false
        onTelemetryUpdated(null, null, false)
    }

    @SuppressLint("MissingPermission")
    fun sendReadOnlyCommand(cmd: String) {
        val clean = cmd.trim().uppercase()
        if (clean.startsWith("04") || clean.startsWith("14") || clean.contains("RST")) return
        if (allowedReadOnlyPrefixes.none { clean.startsWith(it) }) return

        val g = gatt ?: return
        val characteristic = g.getService(serviceUuid)?.getCharacteristic(charUuid) ?: return
        val payload = "$clean\r".toByteArray(Charsets.US_ASCII)

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            g.writeCharacteristic(
                characteristic,
                payload,
                BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
            )
        } else {
            @Suppress("DEPRECATION")
            characteristic.writeType = BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
            @Suppress("DEPRECATION")
            characteristic.value = payload
            @Suppress("DEPRECATION")
            g.writeCharacteristic(characteristic)
        }
    }

    private val callback = object : BluetoothGattCallback() {
        @SuppressLint("MissingPermission")
        override fun onConnectionStateChange(g: BluetoothGatt, status: Int, newState: Int) {
            if (newState == BluetoothProfile.STATE_CONNECTED) {
                _connected.value = true
                g.discoverServices()
            } else if (newState == BluetoothProfile.STATE_DISCONNECTED) {
                _connected.value = false
                onTelemetryUpdated(null, null, false)
            }
        }

        @SuppressLint("MissingPermission")
        override fun onServicesDiscovered(g: BluetoothGatt, status: Int) {
            val ch = g.getService(serviceUuid)?.getCharacteristic(charUuid) ?: return
            g.setCharacteristicNotification(ch, true)
            ch.getDescriptor(cccdUuid)?.let { desc ->
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    g.writeDescriptor(desc, BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE)
                } else {
                    @Suppress("DEPRECATION")
                    desc.value = BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
                    @Suppress("DEPRECATION")
                    g.writeDescriptor(desc)
                }
            }
            sendReadOnlyCommand("ATE0")
        }

        override fun onCharacteristicChanged(
            g: BluetoothGatt,
            characteristic: BluetoothGattCharacteristic,
            value: ByteArray
        ) {
            handleIncomingBytes(value)
        }

        @Deprecated("Deprecated in Android 13+")
        override fun onCharacteristicChanged(
            g: BluetoothGatt,
            characteristic: BluetoothGattCharacteristic
        ) {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
                @Suppress("DEPRECATION")
                val bytes = characteristic.value ?: return
                handleIncomingBytes(bytes)
            }
        }
    }

    private fun handleIncomingBytes(bytes: ByteArray) {
        val chunk = bytes.toString(Charsets.US_ASCII)
        rxBuffer.append(chunk)
        if (rxBuffer.contains(">")) {
            val frame = rxBuffer.toString()
            rxBuffer.clear()
            parseObdFrame(frame)
        }
    }

    private fun parseObdFrame(frame: String) {
        // เติมตัวถอดรหัส PID/CAN Frame เฉพาะรุ่น Hyptec HT (Read-only)
        onTelemetryUpdated(null, null, _connected.value)
    }
}
