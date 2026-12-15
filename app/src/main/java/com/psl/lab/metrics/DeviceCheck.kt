package com.psl.lab.metrics

import android.content.Context
import android.content.pm.PackageManager
import android.hardware.Sensor
import android.hardware.SensorManager

data class SensorInfo(
    val label: String,
    val available: Boolean,
    val name: String?,
    /** Max rate the driver advertises; 0 = unknown / on-change sensor. */
    val maxRateHz: Int,
)

/** What each experiment needs. Sideloaded APKs ignore <uses-feature>, so this is checked at runtime. */
enum class Experiment(val title: String, val sensorType: Int, val sensorLabel: String) {
    PENDULUM("Pendulum", Sensor.TYPE_GYROSCOPE, "gyroscope"),
    FRICTION("Friction on a slope", Sensor.TYPE_ACCELEROMETER, "accelerometer"),
}

object DeviceCheck {
    /** Minimum useful sampling rate for timing a pendulum period to ~1%. */
    const val MIN_PENDULUM_RATE_HZ = 50

    private val SENSORS = listOf(
        "Gyroscope (pendulum)" to Sensor.TYPE_GYROSCOPE,
        "Accelerometer (friction, tilt)" to Sensor.TYPE_ACCELEROMETER,
        "Magnetometer (planned)" to Sensor.TYPE_MAGNETIC_FIELD,
        "Ambient light (planned: light experiment)" to Sensor.TYPE_LIGHT,
        "Proximity (planned)" to Sensor.TYPE_PROXIMITY,
    )

    fun sensors(ctx: Context): List<SensorInfo> {
        val sm = ctx.getSystemService(Context.SENSOR_SERVICE) as SensorManager
        return SENSORS.map { (label, type) ->
            val s = sm.getDefaultSensor(type)
            SensorInfo(label, s != null, s?.name, if (s != null && s.minDelay > 0) 1_000_000 / s.minDelay else 0)
        }
    }

    fun sensor(ctx: Context, e: Experiment): Sensor? =
        (ctx.getSystemService(Context.SENSOR_SERVICE) as SensorManager).getDefaultSensor(e.sensorType)

    /** null = OK, otherwise a student-friendly reason the experiment can't run on this phone. */
    fun blocker(ctx: Context, e: Experiment): String? =
        if (sensor(ctx, e) == null) "This phone has no ${e.sensorLabel}, so ${e.title} can't run on it." else null

    fun hasMicrophone(ctx: Context) = ctx.packageManager.hasSystemFeature(PackageManager.FEATURE_MICROPHONE)
}
