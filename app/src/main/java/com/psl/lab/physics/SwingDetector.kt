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
) {
    enum class State { WAIT_STILL, READY, RECORDING, DONE }

    var state = State.WAIT_STILL
        private set
    val recorded = ArrayList<Sample>()

    private var stillSince = Double.NaN
    private var recordStart = 0.0
    private var lastBigMotion = 0.0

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
            }
            State.RECORDING -> {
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
