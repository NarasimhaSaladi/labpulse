package com.psl.lab.physics

import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.sqrt
import kotlin.math.tan

data class SlipResult(val angleDeg: Double, val mu: Double, val warnings: List<String>)

/**
 * Angle-of-repose friction (μ = tan θ) from the accelerometer.
 * Phone lies flat (screen up) on a board, top pointing up the slope; the board is tilted slowly.
 * While static the in-plane accel = g·sinθ. When it slips, the in-plane accel drops to μk·g·cosθ,
 * so a sudden drop of the in-plane component marks the slip moment.
 *
 * First version: thresholds must be tuned with real recorded traces.
 */
class SlipDetector(
    private val dropThreshold: Double = 0.4, // m/s² drop of in-plane accel vs. recent max
    private val lookbackSec: Double = 0.5,
    private val minAngleDeg: Double = 3.0,
) {
    private data class P(val t: Double, val inPlane: Double, val tiltDeg: Double, val sideDeg: Double)

    private val hist = ArrayDeque<P>()
    private var smooth: DoubleArray? = null
    var result: SlipResult? = null
        private set
    var currentTiltDeg = 0.0
        private set

    fun onSample(s: Sample): SlipResult? {
        if (result != null) return result
        val a = 0.3
        val sm = smooth?.also {
            it[0] += a * (s.x - it[0]); it[1] += a * (s.y - it[1]); it[2] += a * (s.z - it[2])
        } ?: doubleArrayOf(s.x, s.y, s.z).also { smooth = it }
        val inPlane = sqrt(sm[0] * sm[0] + sm[1] * sm[1])
        val tilt = Math.toDegrees(atan2(inPlane, sm[2]))
        val side = Math.toDegrees(atan2(abs(sm[0]), sm[2]))
        currentTiltDeg = tilt
        hist.addLast(P(s.t, inPlane, tilt, side))
        while (hist.isNotEmpty() && s.t - hist.first().t > lookbackSec) hist.removeFirst()

        val peak = hist.maxBy { it.inPlane }
        if (peak.tiltDeg >= minAngleDeg && peak.inPlane - inPlane > dropThreshold) {
            val warnings = ArrayList<String>()
            val earlier = hist.first()
            val rate = if (peak.t > earlier.t) (peak.tiltDeg - earlier.tiltDeg) / (peak.t - earlier.t) else 0.0
            if (rate > 10) warnings += "Board tilted too fast (%.0f°/s). Tilt slowly.".format(rate)
            if (peak.sideDeg > 5) warnings += "Board tilted sideways or phone not straight on the slope."
            result = SlipResult(peak.tiltDeg, tan(Math.toRadians(peak.tiltDeg)), warnings)
        }
        return result
    }

    fun reset() {
        hist.clear(); smooth = null; result = null
    }
}
