package com.psl.lab.record

import com.psl.lab.ai.RecordNotes
import com.psl.lab.physics.LineFit
import com.psl.lab.physics.PendulumAnalyzer
import com.psl.lab.physics.PendulumResult
import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.abs
import kotlin.math.sqrt

/**
 * Everything printed in the pendulum lab record. Every number here is computed by code from the sensor
 * trials; the AI only adds the text in [RecordNotes]. Plain Kotlin, so it is unit-tested on the laptop.
 */
data class PendulumRecord(
    val trials: List<PendulumResult>,
    val prediction: String?,
    val createdAtMillis: Long,
    val device: String,
    val appVersion: String,
    val gReference: Double = PendulumAnalyzer.G_REFERENCE,
    /** Least count of the metre scale used to measure the string (1 mm). */
    val lengthLeastCountM: Double = 0.001,
) {
    init { require(trials.isNotEmpty()) { "record needs at least one trial" } }

    val fit: LineFit? = PendulumAnalyzer.fitLT2(trials.map { it.lengthM to it.meanPeriod })
    val distinctLengths = trials.map { "%.3f".format(java.util.Locale.ROOT, it.lengthM) }.distinct().size

    /** Maximum-error estimate per trial: Δg/g = ΔL/L + 2·ΔT/T, with ΔT = standard error of the mean period. */
    fun deltaG(r: PendulumResult): Double {
        val dT = if (r.periods.isEmpty()) 0.0 else r.stdPeriod / sqrt(r.periods.size.toDouble())
        return r.g * (lengthLeastCountM / r.lengthM + 2 * dT / r.meanPeriod)
    }

    val meanG = trials.map { it.g }.average()
    /** The graph method is used only when trustworthy: ≥3 different lengths and a straight line (r² ≥ 0.98). */
    val usesGraph = fit != null && distinctLengths >= 3 && fit.r2 >= 0.98 && fit.slope > 0
    val finalG: Double = if (usesGraph) fit!!.g else meanG
    val finalMethod: String = if (usesGraph) "slope of the L–T² graph (g = 4π² / slope)" else "mean of the trials (g = 4π²L / T²)"
    val finalDeltaG = trials.map { deltaG(it) }.average()
    val percentError = 100 * (finalG - gReference) / gReference

    /** Trials that should be repeated (any data-quality warning), 1-based. */
    val trialsToRepeat = trials.withIndex().filter { it.value.warnings.isNotEmpty() }.map { it.index + 1 }

    fun toJson(notes: RecordNotes?): JSONObject = JSONObject().apply {
        put("schema", "labpulse.pendulum.record/v1")
        put("experiment", "Simple pendulum (CBSE Class 11, Section A, Experiment 7)")
        put("created_at_ms", createdAtMillis)
        put("device", device)
        put("app_version", appVersion)
        put("prediction", prediction?.takeIf { it.isNotBlank() } ?: JSONObject.NULL)
        put("g_reference", gReference)
        put("trials", JSONArray().apply {
            trials.forEachIndexed { i, r ->
                put(JSONObject().apply {
                    put("trial", i + 1)
                    put("length_m", r.lengthM.round(4))
                    put("oscillations", r.periods.size)
                    put("period_s", r.meanPeriod.round(4))
                    put("period_sd_s", r.stdPeriod.round(4))
                    put("period_sq_s2", (r.meanPeriod * r.meanPeriod).round(4))
                    put("amplitude_deg", r.amplitudeDeg.round(2))
                    put("g", r.g.round(3))
                    put("g_corrected", r.gCorrected.round(3))
                    put("delta_g", deltaG(r).round(3))
                    put("sensor_axis", r.axis.toString())
                    put("sample_rate_hz", r.sampleRateHz.round(1))
                    put("warnings", JSONArray(r.warnings))
                })
            }
        })
        put("graph", fit?.let {
            JSONObject().put("slope_s2_per_m", it.slope.round(4)).put("intercept_s2", it.intercept.round(4))
                .put("r2", it.r2.round(5)).put("g", it.g.round(3)).put("seconds_pendulum_length_m", it.secondsPendulumLengthM.round(4))
        } ?: JSONObject.NULL)
        put("result", JSONObject().put("g", finalG.round(3)).put("delta_g", finalDeltaG.round(3))
            .put("percent_error", percentError.round(2)).put("method", finalMethod))
        put("ai_notes", notes?.toJson() ?: JSONObject.NULL)
    }

    /** The fact sheet the AI sees for the record notes. Only these numbers may appear in its text. */
    fun factSheet(): String = buildString {
        appendLine("EXPERIMENT: Simple pendulum (CBSE Class 11, Exp 7). The phone is the bob; its gyroscope timed the swings.")
        trials.forEachIndexed { i, r ->
            appendLine(f("trial %d: length_m=%.3f oscillations=%d period_s=%.3f amplitude_deg=%.1f g=%.2f warnings=%s",
                i + 1, r.lengthM, r.periods.size, r.meanPeriod, r.amplitudeDeg, r.g,
                if (r.warnings.isEmpty()) "none" else r.warnings.joinToString(" | ")))
        }
        fit?.let { appendLine(f("graph: slope=%.3f r2=%.4f g_from_graph=%.2f", it.slope, it.r2, it.g)) }
        appendLine(f("final_g: %.2f m/s2 (%s)", finalG, if (usesGraph) "from graph" else "mean of trials"))
        appendLine(f("uncertainty_g: %.2f", finalDeltaG))
        appendLine(f("g_reference: %.2f m/s2", gReference))
        appendLine(f("percent_error: %.1f (%s reference)", abs(percentError), if (percentError >= 0) "above" else "below"))
        appendLine("trials_to_repeat: " + (trialsToRepeat.joinToString().ifEmpty { "none" }))
        appendLine("student_prediction: " + (prediction?.takeIf { it.isNotBlank() } ?: "not recorded"))
    }

    private fun f(fmt: String, vararg a: Any?) = String.format(java.util.Locale.ROOT, fmt, *a)
    private fun Double.round(d: Int): Double { val m = Math.pow(10.0, d.toDouble()); return Math.round(this * m) / m }
}
