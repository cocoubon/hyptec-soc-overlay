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
    private var lastCommand = ""
    private var currentHeader = "7DF"
    private var probeStep = 0

    // ชุด Header + PID สำรอง (หลีกเลี่ยง 7E3 + 220101 ที่ตอบ 7F2211)
    private val probePairs = listOf(
        "7DF" to "015B",
        "7DF" to "0142",
        "7E4" to "220101",
        "7E5" to "220101",
        "7E2" to "220101",
        "7B0" to "220101",
        "7E3" to "22F190"
    )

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
        val adapter: BluetoothAdapter? = btManager?.adapter
        if (adapter == null || !adapter.isEnabled) return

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
                    saveDiag("DISCONNECTED", "-")
                    onUpdate(null, null, false)
                }
            }

            override fun onServicesDiscovered(g: BluetoothGatt, status: Int) {
                if (status != BluetoothGatt.GATT_SUCCESS) {
                    saveDiag("GATT_ERR_$status", "-")
                    return
                }
                setupCharacteristics(g)
            }

            override fun onDescriptorWrite(
                g: BluetoothGatt,
                descriptor: BluetoothGattDescriptor,
                status: Int
            ) {
                connected = true
                saveDiag("NOTIFY_OK", "-")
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
                    val frame = rxBuffer.toString()
                        .replace("\r", " ")
                        .replace("\n", " ")
                        .replace(">", "")
                        .trim()
                    rxBuffer.clear()
                    handleFrame(frame)
                }
            }
        }, BluetoothDevice.TRANSPORT_LE)
    }

    fun sendCustomProbe(header: String, pid: String) {
        val cleanHeader = header.trim().uppercase()
        val cleanPid = pid.trim().uppercase()
        if (!connected || gatt == null || writeChar == null) {
            saveDiag("PROBE_QUEUED:$cleanHeader/$cleanPid", "NOT_CONNECTED")
            return
        }
        Executors.newSingleThreadExecutor().execute {
            setHeader(cleanHeader)
            Thread.sleep(250L)
            writeCmd(cleanPid)
        }
    }

    private fun handleFrame(frame: String) {
        val cleanHex = frame.replace(" ", "").uppercase()
        val payload = stripEcho(cleanHex, lastCommand)

        val manualLocked = context.getSharedPreferences("hyptec_prefs", Context.MODE_PRIVATE)
            .getBoolean("manual_override_enabled", false)
        if (manualLocked) {
            saveDiag("LOCKED:$currentHeader:$lastCommand", payload.ifEmpty { "-" })
            onUpdate(null, null, true)
            return
        }

        if (payload.isEmpty() || payload.contains("NODATA") || payload.contains("ERROR")) {
            saveDiag("NO_DATA:$currentHeader:$lastCommand", payload.ifEmpty { "-" })
            onUpdate(null, null, true)
            return
        }

        val nrcIndex = payload.indexOf("7F")
        if (nrcIndex >= 0 && payload.length >= nrcIndex + 6) {
            val sid = payload.substring(nrcIndex + 2, nrcIndex + 4)
            val nrc = payload.substring(nrcIndex + 4, nrcIndex + 6)
            val nrcLabel = when (nrc) {
                "11" -> "NRC_11_NOT_SUPPORTED"
                "12" -> "NRC_12_SUBFUNC_NOT_SUPPORTED"
                "22" -> "NRC_22_CONDITIONS_NOT_CORRECT"
                "31" -> "NRC_31_OUT_OF_RANGE"
                else -> "NRC_$nrc"
            }
            saveDiag("$currentHeader:$lastCommand ($sid/$nrcLabel)", payload.substring(nrcIndex))
            onUpdate(null, null, true)
            return
        }

        saveDiag("$currentHeader:$lastCommand", payload)

        var parsedSoc: Double? = null
        if (lastCommand == "015B" && payload.contains("415B")) {
            val data = payload.substringAfter("415B")
            if (data.length >= 2) {
                val raw = data.substring(0, 2).toIntOrNull(16)
                if (raw != null) {
                    val pct = (raw * 100.0) / 255.0
                    if (pct in 0.0..100.0) parsedSoc = pct
                }
            }
        }

        onUpdate(parsedSoc, null, true)
    }

    private fun stripEcho(hex: String, cmd: String): String {
        val cleanCmd = cmd.trim().uppercase()
        if (cleanCmd.isNotEmpty() && hex.startsWith(cleanCmd)) {
            return hex.removePrefix(cleanCmd)
        }
        return hex
    }

    private fun saveDiag(status: String, raw: String) {
        context.getSharedPreferences("hyptec_prefs", Context.MODE_PRIVATE)
            .edit()
            .putString("last_obd_status", status)
            .putString("last_obd_raw", raw.take(160))
            .apply()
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

        if (w == null || n == null) {
            saveDiag("NO_UART", "-")
            return
        }
        writeChar = w
        notifyChar = n

        g.setCharacteristicNotification(n, true)
        val cccd = n.getDescriptor(CCCD_UUID)
        if (cccd != null) {
            cccd.value = BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
            g.writeDescriptor(cccd)
        } else {
            connected = true
            saveDiag("POLL_NO_CCCD", "-")
            onUpdate(null, null, true)
            initAndPoll()
        }
    }

    private fun initAndPoll() {
        stopPolling()
        probeStep = 0
        pollScheduler = Executors.newSingleThreadScheduledExecutor().apply {
            execute {
                listOf("ATZ", "ATE0", "ATL0", "ATS0", "ATSP6").forEach {
                    writeCmd(it)
                    Thread.sleep(350L)
                }
            }
            scheduleAtFixedRate({
                val manualLocked = context.getSharedPreferences("hyptec_prefs", Context.MODE_PRIVATE)
                    .getBoolean("manual_override_enabled", false)
                if (manualLocked) return@scheduleAtFixedRate

                val customHeader = context.getSharedPreferences("hyptec_prefs", Context.MODE_PRIVATE)
                    .getString("custom_probe_header", null)?.trim()?.uppercase()
                val customPid = context.getSharedPreferences("hyptec_prefs", Context.MODE_PRIVATE)
                    .getString("custom_probe_pid", null)?.trim()?.uppercase()

                val isBlockedDefault = customHeader == "7E3" && customPid == "220101"
                val (header, pid) = if (
                    probeStep % 4 == 0 &&
                    !customHeader.isNullOrBlank() &&
                    !customPid.isNullOrBlank() &&
                    !isBlockedDefault
                ) {
                    customHeader to customPid
                } else {
                    probePairs[probeStep % probePairs.size]
                }
                probeStep++

                setHeader(header)
                Thread.sleep(250L)
                writeCmd(pid)
            }, 3L, 5L, TimeUnit.SECONDS)
        }
    }

    private fun setHeader(header: String) {
        currentHeader = header
        writeCmd("ATSH$header")
    }

    @SuppressLint("MissingPermission")
    private fun writeCmd(cmd: String) {
        val g = gatt ?: return
        val w = writeChar ?: return
        if (!cmd.startsWith("AT")) lastCommand = cmd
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
