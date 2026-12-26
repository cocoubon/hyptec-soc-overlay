package com.hyptec.overlay

import android.annotation.SuppressLint
import android.app.AlertDialog
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.widget.ArrayAdapter
import android.widget.ListView

data class BtCandidate(
    val name: String,
    val address: String,
    val isBle: Boolean,
    val rssi: Int? = null,
    val device: BluetoothDevice
) {
    fun label(): String {
        val mode = if (isBle) "BLE 4.0" else "Classic SPP"
        val signal = rssi?.let { " · ${it}dBm" }.orEmpty()
        return "$name [$mode]$signal\n$address"
    }
}

class BluetoothPickerDialog(
    private val context: Context,
    private val onSelected: (BtCandidate) -> Unit
) {
    private val handler = Handler(Looper.getMainLooper())
    private val candidates = linkedMapOf<String, BtCandidate>()
    private var dialog: AlertDialog? = null
    private var scannerRunning = false

    private val adapter = ArrayAdapter<String>(
        context,
        android.R.layout.simple_list_item_1,
        mutableListOf()
    )

    private val scanCallback = object : ScanCallback() {
        @SuppressLint("MissingPermission")
        override fun onScanResult(callbackType: Int, result: ScanResult) {
            val dev = result.device ?: return
            val name = dev.name ?: result.scanRecord?.deviceName ?: "BLE Device"
            addOrUpdate(
                BtCandidate(
                    name = name,
                    address = dev.address,
                    isBle = true,
                    rssi = result.rssi,
                    device = dev
                )
            )
        }
    }

    @SuppressLint("MissingPermission")
    fun show() {
        val btManager = context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
        val btAdapter: BluetoothAdapter? = btManager?.adapter
        if (btAdapter == null || !btAdapter.isEnabled) {
            AlertDialog.Builder(context)
                .setTitle("Bluetooth ปิดอยู่")
                .setMessage("กรุณาเปิด Bluetooth บน S24 Ultra ก่อนสแกนหาช่องสัญญาณ")
                .setPositiveButton("ตกลง", null)
                .show()
            return
        }

        candidates.clear()
        btAdapter.bondedDevices?.forEach { dev ->
            val name = dev.name ?: "Paired Device"
            addOrUpdate(
                BtCandidate(
                    name = name,
                    address = dev.address,
                    isBle = false,
                    rssi = null,
                    device = dev
                )
            )
        }

        val listView = ListView(context).apply {
            adapter = this@BluetoothPickerDialog.adapter
            setOnItemClickListener { _, _, position, _ ->
                val list = candidates.values.toList()
                val chosen = list.getOrNull(position) ?: return@setOnItemClickListener
                stopBleScan()
                dialog?.dismiss()
                onSelected(chosen)
            }
        }

        dialog = AlertDialog.Builder(context)
            .setTitle("เลือกช่องสัญญาณ OBD / Bluetooth")
            .setView(listView)
            .setNegativeButton("ปิด") { _, _ -> stopBleScan() }
            .setOnDismissListener { stopBleScan() }
            .show()

        startBleScan(btAdapter)
    }

    private fun addOrUpdate(item: BtCandidate) {
        val key = "${item.address}_${if (item.isBle) "BLE" else "SPP"}"
        candidates[key] = item
        handler.post {
            adapter.clear()
            adapter.addAll(candidates.values.map { it.label() })
            adapter.notifyDataSetChanged()
        }
    }

    @SuppressLint("MissingPermission")
    private fun startBleScan(btAdapter: BluetoothAdapter) {
        val scanner = btAdapter.bluetoothLeScanner ?: return
        stopBleScan()
        scannerRunning = true
        val settings = ScanSettings.Builder()
            .setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY)
            .build()
        scanner.startScan(null, settings, scanCallback)
        handler.postDelayed({ stopBleScan() }, 12_000L)
    }

    @SuppressLint("MissingPermission")
    private fun stopBleScan() {
        if (!scannerRunning) return
        scannerRunning = false
        val btManager = context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
        runCatching { btManager?.adapter?.bluetoothLeScanner?.stopScan(scanCallback) }
    }
}
