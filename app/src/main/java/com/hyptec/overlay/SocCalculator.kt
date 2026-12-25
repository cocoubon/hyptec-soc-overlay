package com.hyptec.overlay

import kotlin.math.roundToInt

object SocCalculator {
    const val USABLE_CAPACITY_KWH = 83.3

    fun estimateArrivalSoc(
        currentSocPercent: Double,
        remainingKm: Double,
        whPerKm: Double
    ): Double {
        val usedKwh = (remainingKm * whPerKm) / 1000.0
        val remainingKwh = (currentSocPercent / 100.0) * USABLE_CAPACITY_KWH - usedKwh
        return ((remainingKwh / USABLE_CAPACITY_KWH) * 100.0)
            .coerceIn(0.0, 100.0)
    }

    fun formatArrivalSocWithWh(
        arrivalSoc: Double,
        whPerKm: Double,
        bleConnected: Boolean
    ): String {
        val socRounded = (arrivalSoc * 10.0).roundToInt() / 10.0
        val whRounded = whPerKm.roundToInt()
        val tag = if (bleConnected) "BLE" else "EST"
        return "ถึงปลายทาง ~$socRounded% · $whRounded Wh/km [$tag]"
    }
}
