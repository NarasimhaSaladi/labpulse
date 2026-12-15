package com.psl.lab.metrics

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.os.Build
import android.os.PowerManager
import kotlin.math.abs

data class MetricsSnapshot(
    val batteryPct: Int,
    val batteryTempC: Double,
    val currentMa: Double?,
    val voltageV: Double,
    val charging: Boolean,
    /** Projected battery use in %/hour from the live current reading. */
    val drainPctPerHour: Double?,
    val thermalStatus: String,
    val thermalHeadroom: Float?,
) {
    fun short() = "🔋%d%% %.1f°C %s %s%s · thermal %s".format(
        batteryPct, batteryTempC, if (charging) "⚡" else "",
        currentMa?.let { "%.0fmA".format(it) } ?: "current n/a",
        drainPctPerHour?.let { " (~%.1f%%/h)".format(it) } ?: "", thermalStatus,
    )
}

class DeviceMetrics(private val ctx: Context) {
    private val bm = ctx.getSystemService(Context.BATTERY_SERVICE) as BatteryManager
    private val pm = ctx.getSystemService(Context.POWER_SERVICE) as PowerManager

    fun snapshot(): MetricsSnapshot {
        val intent: Intent? = ctx.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val level = intent?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
        val scale = intent?.getIntExtra(BatteryManager.EXTRA_SCALE, 100) ?: 100
        val pct = if (level >= 0) level * 100 / scale else bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)
        val temp = (intent?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, 0) ?: 0) / 10.0
        val volt = (intent?.getIntExtra(BatteryManager.EXTRA_VOLTAGE, 0) ?: 0) / 1000.0
        val status = intent?.getIntExtra(BatteryManager.EXTRA_STATUS, -1) ?: -1
        val charging = status == BatteryManager.BATTERY_STATUS_CHARGING || status == BatteryManager.BATTERY_STATUS_FULL

        // CURRENT_NOW is specified in µA, but some OEMs report mA; sign convention also varies.
        // Phones without a fuel gauge return Int.MIN_VALUE (or 0): report "n/a" instead of a fake number.
        val rawInt = bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CURRENT_NOW)
        val curMa: Double? = when {
            rawInt == Int.MIN_VALUE || rawInt == 0 -> null
            abs(rawInt) > 20_000 -> rawInt / 1000.0
            else -> rawInt.toDouble()
        }

        val chargeUah = bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CHARGE_COUNTER).toDouble()
        val fullMah = if (chargeUah > 0 && pct > 0) chargeUah / 1000.0 / (pct / 100.0) else null
        val drain = if (fullMah != null && curMa != null && !charging) abs(curMa) / fullMah * 100 else null

        val thermal = if (Build.VERSION.SDK_INT >= 29) when (pm.currentThermalStatus) {
            PowerManager.THERMAL_STATUS_NONE -> "none"
            PowerManager.THERMAL_STATUS_LIGHT -> "light"
            PowerManager.THERMAL_STATUS_MODERATE -> "moderate"
            PowerManager.THERMAL_STATUS_SEVERE -> "SEVERE"
            PowerManager.THERMAL_STATUS_CRITICAL -> "CRITICAL"
            else -> "EMERGENCY"
        } else "n/a"
        val headroom = if (Build.VERSION.SDK_INT >= 30) pm.getThermalHeadroom(10).takeIf { !it.isNaN() } else null

        return MetricsSnapshot(pct, temp, curMa, volt, charging, drain, thermal, headroom)
    }
}
