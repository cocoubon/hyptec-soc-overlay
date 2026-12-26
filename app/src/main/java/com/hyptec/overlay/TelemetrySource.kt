package com.hyptec.overlay

enum class TelemetrySource {
    OBD,
    CLOUD_RELAY,
    MANUAL
}

data class VehicleTelemetry(
    val socPercent: Double?,
    val remainingRangeKm: Double?,
    val whPerKm: Double?,
    val updatedEpochMs: Long,
    val source: TelemetrySource
)
