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

object BleDevicePickerDialog {

    data class DiscoveredDevice(
        val device: BluetoothDevice,
        val label: String,
        val isBle: Boolean
    )

    @SuppressLint("MissingPermission")
    fun show(
        context: Context,
        onSelected: (DiscoveredDevice) -> Unit
    ) {
        val btManager = context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
        val adapter: BluetoothAdapter? = btManager?.adapter
        if (adapter == null || !adapter.isEnabled) {
            AlertDialog.Builder(context)
                .setTitle("Bluetooth ปิดอยู่")
                .setMessage("กรุณาเปิด Bluetooth บนเครื่องก่อนสแกนหา OBD")
                .setPositiveButton("ตกลง", null)
                .show()
            return
        }

        val items = mutableListOf<DiscoveredDevice>()
        val labels = mutableListOf<String>()
        val seenAddresses = mutableSetOf<String>()

        // รวมอุปกรณ์ที่ Pair ไว้ในเครื่อง (เช่น Android-Vlink) เป็นตัวเลือกสำรอง
        adapter.bondedDevices?.forEach { bonded ->
            val addr = bonded.address.orEmpty()
            if (addr.isNotEmpty() && seenAddresses.add("CL:$addr")) {
                val name = bonded.name ?: "Unknown Classic"
                val text = "$name  [Classic / $addr]"
                items.add(DiscoveredDevice(bonded, text, isBle = false))
                labels.add(text)
            }
        }

        val listAdapter = ArrayAdapter(context, android.R.layout.simple_list_item_1, labels)
        val listView = ListView(context).apply {
            adapter = listAdapter
        }

        val dialog = AlertDialog.Builder(context)
            .setTitle("เลือกช่องสัญญาณ OBD (สแกนในแอป)")
            .setView(listView)
            .setNegativeButton("ปิด", null)
            .create()

        val scanner = adapter.bluetoothLeScanner
        val handler = Handler(Looper.getMainLooper())

        val scanCallback = object : ScanCallback() {
            override fun onScanResult(callbackType: Int, result: ScanResult) {
                val dev = result.device ?: return
                val addr = dev.address.orEmpty()
                if (addr.isEmpty() || !seenAddresses.add("BLE:$addr")) return

                val name = dev.name ?: result.scanRecord?.deviceName ?: "BLE Device"
                val rssi = result.rssi
                val text = "$name  [BLE ${rssi}dBm / $addr]"

                handler.post {
                    items.add(0, DiscoveredDevice(dev, text, isBle = true))
                    labels.add(0, text)
                    listAdapter.notifyDataSetChanged()
                }
            }
        }

        listView.setOnItemClickListener { _, _, position, _ ->
            runCatching { scanner?.stopScan(scanCallback) }
            handler.removeCallbacksAndMessages(null)
            dialog.dismiss()
            onSelected(items[position])
        }

        dialog.setOnDismissListener {
            runCatching { scanner?.stopScan(scanCallback) }
            handler.removeCallbacksAndMessages(null)
        }

        dialog.show()

        scanner?.startScan(
            null,
            ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build(),
            scanCallback
        )
        handler.postDelayed({
            runCatching { scanner?.stopScan(scanCallback) }
        }, 15_000L)
    }
}
