package com.hyptec.overlay

import android.content.Context
import android.content.Intent
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit

class GacCloudClient(
    private val context: Context,
    private val onStatus: (status: String, soc: Double?, whPerKm: Double?) -> Unit
) {
    private val executor = Executors.newSingleThreadExecutor()
    private var scheduler: ScheduledExecutorService? = null

    fun saveBackupJson(rawJson: String): Boolean {
        return runCatching {
            val obj = JSONObject(rawJson)
            val prefs = context.getSharedPreferences("hyptec_prefs", Context.MODE_PRIVATE)
            prefs.edit()
                .putString("cloud_backup_json", rawJson)
                .putString("cloud_token", obj.optString("token", ""))
                .putString("cloud_refresh_token", obj.optString("refresh_token", ""))
                .putString("cloud_main_token", obj.optString("main_token", ""))
                .putString("cloud_main_refresh_token", obj.optString("main_refresh_token", ""))
                .putString("cloud_region", obj.optString("region", "TH").ifBlank { "TH" })
                .putLong("cloud_expire_time", obj.optLong("expire_time", 0L))
                .apply()

            val vin = obj.optString("vin", "")
            if (vin.isNotBlank() && vin != "null") {
                prefs.edit().putString("cloud_vin", vin).apply()
            }
            true
        }.getOrDefault(false)
    }

    fun startPolling(intervalSeconds: Long = 45L) {
        stopPolling()
        scheduler = Executors.newSingleThreadScheduledExecutor().apply {
            scheduleAtFixedRate({ fetchOnce() }, 0L, intervalSeconds.coerceAtLeast(20L), TimeUnit.SECONDS)
        }
    }

    fun stopPolling() {
        scheduler?.shutdownNow()
        scheduler = null
    }

    fun fetchOnce() {
        executor.execute {
            val prefs = context.getSharedPreferences("hyptec_prefs", Context.MODE_PRIVATE)
            var token = prefs.getString("cloud_token", "").orEmpty()
            val refreshToken = prefs.getString("cloud_refresh_token", "").orEmpty()
            val expireTime = prefs.getLong("cloud_expire_time", 0L)
            val region = prefs.getString("cloud_region", "TH").orEmpty().ifBlank { "TH" }

            if (token.isBlank()) {
                onStatus("CLOUD_NO_TOKEN", null, null)
                return@execute
            }

            // ต่ออายุ token อัตโนมัติหากใกล้หมดอายุ (เผื่อไว้ 2 นาที)
            if (expireTime > 0L && System.currentTimeMillis() > expireTime - 120_000L && refreshToken.isNotBlank()) {
                val refreshed = refreshAccessToken(region, refreshToken)
                if (!refreshed.isNullOrBlank()) {
                    token = refreshed
                    prefs.edit().putString("cloud_token", token).apply()
                }
            }

            var vin = prefs.getString("cloud_vin", "").orEmpty()
            if (vin.isBlank()) {
                vin = fetchVehicleVin(region, token).orEmpty()
                if (vin.isNotBlank()) {
                    prefs.edit().putString("cloud_vin", vin).apply()
                }
            }

            if (vin.isBlank()) {
                onStatus("CLOUD_NEED_VIN", null, null)
                return@execute
            }

            val telemetry = fetchVehicleStatus(region, token, vin)
            if (telemetry == null) {
                onStatus("CLOUD_FETCH_ERR", null, null)
                return@execute
            }

            val soc = telemetry.first
            val whPerKm = telemetry.second
            prefs.edit()
                .putBoolean("cloud_active", true)
                .putString("last_obd_status", "CLOUD_OK:$vin")
                .apply()

            val intent = Intent(OverlayService.ACTION_UPDATE_CLOUD_TELEMETRY).apply {
                setPackage(context.packageName)
                if (soc != null) putExtra(OverlayService.EXTRA_CLOUD_SOC, soc)
                if (whPerKm != null) putExtra(OverlayService.EXTRA_CLOUD_WH_PER_KM, whPerKm)
            }
            context.sendBroadcast(intent)
            onStatus("CLOUD_OK", soc, whPerKm)
        }
    }

    private fun refreshAccessToken(region: String, refreshToken: String): String? {
        val baseUrl = baseHost(region)
        val body = JSONObject().put("refreshToken", refreshToken).toString()
        val resp = httpJson("POST", "$baseUrl/sso/v1/refresh", null, body) ?: return null
        return runCatching {
            val root = JSONObject(resp)
            val data = root.optJSONObject("data") ?: root
            data.optString("token", data.optString("accessToken", "")).ifBlank { null }
        }.getOrNull()
    }

    private fun fetchVehicleVin(region: String, token: String): String? {
        val baseUrl = baseHost(region)
        val resp = httpJson("GET", "$baseUrl/iov-vehicle-gateway/api/v1/vehicles", token, null) ?: return null
        return runCatching {
            val root = JSONObject(resp)
            val arr = root.optJSONArray("data")
                ?: root.optJSONObject("data")?.optJSONArray("list")
            if (arr != null && arr.length() > 0) {
                val first = arr.optJSONObject(0)
                first?.optString("vin", "")?.ifBlank { null }
            } else {
                null
            }
        }.getOrNull()
    }

    private fun fetchVehicleStatus(region: String, token: String, vin: String): Pair<Double?, Double?>? {
        val baseUrl = baseHost(region)
        val resp = httpJson("GET", "$baseUrl/iov-vehicle-gateway/api/v1/vehicles/$vin/status", token, null)
            ?: return null
        return runCatching {
            val root = JSONObject(resp)
            val data = root.optJSONObject("data") ?: root

            val soc = sequenceOf(
                data.optDouble("soc", Double.NaN),
                data.optDouble("batterySoc", Double.NaN),
                data.optDouble("evSoc", Double.NaN)
            ).firstOrNull { !it.isNaN() && it in 0.0..100.0 }

            val kwhPer100 = sequenceOf(
                data.optDouble("avgPowerConsumption", Double.NaN),
                data.optDouble("powerConsumption", Double.NaN),
                data.optDouble("energyConsumption", Double.NaN)
            ).firstOrNull { !it.isNaN() && it in 3.0..80.0 }

            val whPerKm = kwhPer100?.times(10.0)
            soc to whPerKm
        }.getOrNull()
    }

    private fun baseHost(region: String): String {
        return when (region.uppercase()) {
            "TH" -> "https://iov-th.gac-api.com"
            else -> "https://iov-intl.gac-api.com"
        }
    }

    private fun httpJson(method: String, urlStr: String, bearer: String?, body: String?): String? {
        return runCatching {
            val conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
                requestMethod = method
                connectTimeout = 10_000
                readTimeout = 12_000
                setRequestProperty("Accept", "application/json")
                if (!bearer.isNullOrBlank()) {
                    setRequestProperty("Authorization", "Bearer $bearer")
                }
                if (body != null) {
                    doOutput = true
                    setRequestProperty("Content-Type", "application/json")
                    OutputStreamWriter(outputStream, Charsets.UTF_8).use {
                        it.write(body)
                        it.flush()
                    }
                }
            }
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val text = stream?.let { s ->
                BufferedReader(InputStreamReader(s, Charsets.UTF_8)).use { it.readText() }
            }
            conn.disconnect()
            if (code in 200..299) text else null
        }.getOrNull()
    }
}
