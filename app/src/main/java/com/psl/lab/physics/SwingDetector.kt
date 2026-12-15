package com.psl.lab.physics

import kotlin.math.sqrt

/**
 * Hands-free auto start/stop for the pendulum, driven only by the gyroscope.
 * WAIT_STILL  → student holds the phone pulled aside, still
 * READY       → "release now"
 * RECORDING   → swinging detected; record until maxRecordSec or the swing dies out
 * DONE
 */
class SwingDetector(
    // Small-angle swings are slow: 5° on a 1 m string peaks at only ~0.27 rad/s.
    private val stillThreshold: Double = 0.1,  // rad/s (hand tremor while holding)
    private val swingThreshold: Double = 0.25, // rad/s
    private val stillHoldSec: Double = 1.0,
    private val maxRecordSec: Double = 20.0,
    private val deadSwingSec: Double = 2.0,
    private val crossBand: Double = 0.08,
    private val minHalfPeriodSec: Double = 0.3,
    private val confirmCrossings: Int = 4,
    private val confirmWindowSec: Double = 6.0,
) {
    enum class State { WAIT_STILL, READY, RECORDING, SWINGING, DONE }

    var state = State.WAIT_STILL
        private set
    val recorded = ArrayList<Sample>()

    private var stillSince = Double.NaN
    private var recordStart = 0.0
    private var lastBigMotion = 0.0
    private val sign = IntArray(3)
    private val crossings = IntArray(3)
    private val lastCross = DoubleArray(3)

    private fun resetCrossings() { sign.fill(0); crossings.fill(0); lastCross.fill(-1e9) }

    /** A real pendulum swing crosses zero repeatedly on one axis, at least half a period apart; a hand jolt or tremor doesn't. */
    private fun countCrossings(s: Sample) {
        val v = doubleArrayOf(s.x, s.y, s.z)
        for (i in 0..2) {
            val sg = if (v[i] > crossBand) 1 else if (v[i] < -crossBand) -1 else 0
            if (sg == 0) continue
            if (sign[i] != 0 && sg != sign[i] && s.t - lastCross[i] >= minHalfPeriodSec) { crossings[i]++; lastCross[i] = s.t }
            else if (sign[i] != 0 && sg != sign[i]) lastCross[i] = s.t
            sign[i] = sg
        }
    }

    /** Returns true if the state changed. */
    fun onSample(s: Sample): Boolean {
        val mag = sqrt(s.x * s.x + s.y * s.y + s.z * s.z)
        val before = state
        when (state) {
            State.WAIT_STILL -> {
                if (mag < stillThreshold) {
                    if (stillSince.isNaN()) stillSince = s.t
                    if (s.t - stillSince >= stillHoldSec) state = State.READY
                } else stillSince = Double.NaN
            }
            State.READY -> if (mag > swingThreshold) {
                state = State.RECORDING
                recordStart = s.t
                lastBigMotion = s.t
                recorded.clear()
                recorded += s
                resetCrossings()
                countCrossings(s)
            }
            State.RECORDING -> {
                recorded += s
                countCrossings(s)
                if (mag > stillThreshold) lastBigMotion = s.t
                when {
                    crossings.max() >= confirmCrossings -> state = State.SWINGING
                    s.t - recordStart >= confirmWindowSec -> { recorded.clear(); stillSince = Double.NaN; state = State.WAIT_STILL }
                }
            }
            State.SWINGING -> {
                recorded += s
                if (mag > stillThreshold) lastBigMotion = s.t
                if (s.t - recordStart >= maxRecordSec || s.t - lastBigMotion >= deadSwingSec) state = State.DONE
            }
            State.DONE -> Unit
        }
        return state != before
    }

    fun reset() {
        state = State.WAIT_STILL
        stillSince = Double.NaN
        recorded.clear()
    }
}
