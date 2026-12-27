package com.aslan.assistant.service

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.os.Build
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Lightweight on-demand battery health & charge reporter.
 * Runs ONLY when the user explicitly asks about battery/charge — zero background receivers or drain.
 */
data class BatteryHealthReport(
    val levelPercent: Int,
    val isCharging: Boolean,
    val plugTypeLabel: String,
    val healthLabel: String,
    val temperatureCelsius: Float,
    val voltageVolts: Float,
    val currentMa: Int?,
    val cycleCount: Int?,
    val estimatedFullMah: Int?,
    val designCapacityMah: Int?,
    val estimatedHealthPercent: Int?
) {
    fun toSpokenReport(): String = buildString {
        append("Pil seviyeniz yüzde $levelPercent, ")
        append(if (isCharging) "$plugTypeLabel ile şarj oluyor. " else "pil üzerinde çalışıyor. ")
        append("Pil durumu: $healthLabel, sıcaklık %.1f derece. ".format(temperatureCelsius))
        if (estimatedHealthPercent != null && estimatedFullMah != null && designCapacityMah != null) {
            append("Tahmini pil sağlığı yüzde $estimatedHealthPercent ($estimatedFullMah / $designCapacityMah mAh). ")
        }
        if (cycleCount != null && cycleCount >= 0) {
            append("Şarj döngüsü: $cycleCount.")
        }
    }.trim()
}

object BatteryHealthAnalyzer {
    fun inspect(context: Context): BatteryHealthReport {
        val intent = context.applicationContext.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val bm = context.getSystemService(Context.BATTERY_SERVICE) as? BatteryManager

        val rawLevel = intent?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
        val rawScale = intent?.getIntExtra(BatteryManager.EXTRA_SCALE, 100) ?: 100
        val level = if (rawLevel >= 0 && rawScale > 0) ((rawLevel * 100f) / rawScale).roundToInt()
        else bm?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)?.coerceIn(0, 100) ?: 0

        val status = intent?.getIntExtra(BatteryManager.EXTRA_STATUS, -1) ?: -1
        val isCharging = status == BatteryManager.BATTERY_STATUS_CHARGING ||
            status == BatteryManager.BATTERY_STATUS_FULL ||
            bm?.isCharging == true

        val plugged = intent?.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) ?: 0
        val plugType = when (plugged) {
            BatteryManager.BATTERY_PLUGGED_AC -> "priz adaptörü"
            BatteryManager.BATTERY_PLUGGED_USB -> "USB"
            BatteryManager.BATTERY_PLUGGED_WIRELESS -> "kablosuz şarj"
            else -> if (isCharging) "şarj cihazı" else "pil"
        }

        val healthInt = intent?.getIntExtra(BatteryManager.EXTRA_HEALTH, BatteryManager.BATTERY_HEALTH_UNKNOWN)
            ?: BatteryManager.BATTERY_HEALTH_UNKNOWN
        val healthLabel = when (healthInt) {
            BatteryManager.BATTERY_HEALTH_GOOD -> "İyi"
            BatteryManager.BATTERY_HEALTH_OVERHEAT -> "Aşırı ısınmış"
            BatteryManager.BATTERY_HEALTH_DEAD -> "Ömrü bitmiş"
            BatteryManager.BATTERY_HEALTH_OVER_VOLTAGE -> "Aşırı voltaj"
            BatteryManager.BATTERY_HEALTH_COLD -> "Soğuk"
            else -> "Normal"
        }

        val tempC = (intent?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, 0) ?: 0) / 10f
        val voltageMv = intent?.getIntExtra(BatteryManager.EXTRA_VOLTAGE, 0) ?: 0
        val voltageV = if (voltageMv > 100) voltageMv / 1000f else voltageMv.toFloat()

        val rawCurrent = bm?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CURRENT_NOW)
        val currentMa = if (rawCurrent != null && rawCurrent != Int.MIN_VALUE && rawCurrent != 0) {
            if (abs(rawCurrent) > 20_000) rawCurrent / 1000 else rawCurrent
        } else null

        val cycleCount = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            intent?.getIntExtra(BatteryManager.EXTRA_CYCLE_COUNT, -1)?.takeIf { it >= 0 }
        } else null

        val chargeCounterUah = bm?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CHARGE_COUNTER)
        val estimatedFullMah = if (chargeCounterUah != null && chargeCounterUah > 100_000 && level >= 15) {
            ((chargeCounterUah / 1000.0) / (level / 100.0)).roundToInt().takeIf { it in 800..15_000 }
        } else null

        val designMah = readSystemDesignCapacityMah(context)
        val healthPct = if (estimatedFullMah != null && designMah != null && designMah > 0) {
            ((estimatedFullMah * 100.0) / designMah).roundToInt().coerceIn(30, 100)
        } else null

        return BatteryHealthReport(
            levelPercent = level,
            isCharging = isCharging,
            plugTypeLabel = plugType,
            healthLabel = healthLabel,
            temperatureCelsius = tempC,
            voltageVolts = voltageV,
            currentMa = currentMa,
            cycleCount = cycleCount,
            estimatedFullMah = estimatedFullMah,
            designCapacityMah = designMah,
            estimatedHealthPercent = healthPct
        )
    }

    @SuppressLint("PrivateApi")
    private fun readSystemDesignCapacityMah(context: Context): Int? {
        return runCatching {
            val cls = Class.forName("com.android.internal.os.PowerProfile")
            val ctor = cls.getConstructor(Context::class.java)
            val profile = ctor.newInstance(context.applicationContext)
            val method = cls.getMethod("getBatteryCapacity")
            (method.invoke(profile) as? Double)?.roundToInt()?.takeIf { it in 1000..15_000 }
        }.getOrNull()
    }
}
