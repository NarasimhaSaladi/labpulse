package com.psl.lab

import com.psl.lab.ai.Decision
import com.psl.lab.ai.ToolCallValidator
import com.psl.lab.physics.PendulumAnalyzer
import com.psl.lab.physics.Sample
import com.psl.lab.physics.SlipDetector
import com.psl.lab.physics.SwingDetector
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.random.Random

class PhysicsTest {
    private fun swing(lengthM: Double, ampDeg: Double, seconds: Double = 15.0, fs: Double = 200.0, noise: Double = 0.02): List<Sample> {
        val t = 2 * PI * sqrt(lengthM / 9.78)
        val w = 2 * PI / t
        val a = Math.toRadians(ampDeg)
        val rnd = Random(1)
        return (0 until (seconds * fs).toInt()).map { i ->
            val time = i / fs
            Sample(time, rnd.nextDouble(-noise, noise), a * w * cos(w * time) + rnd.nextDouble(-noise, noise), rnd.nextDouble(-noise, noise))
        }
    }

    @Test fun pendulumRecoversG() {
        val r = PendulumAnalyzer.analyze(swing(0.68, 8.0), 0.68)!!
        assertEquals('y', r.axis)
        assertEquals(9.78, r.g, 0.05)
        assertEquals(8.0, r.amplitudeDeg, 0.8)
        assertTrue(r.warnings.toString(), r.warnings.isEmpty())
    }

    @Test fun largeSwingIsWarned() {
        val r = PendulumAnalyzer.analyze(swing(0.68, 25.0), 0.68)!!
        assertTrue(r.warnings.any { it.contains("too large") })
    }

    @Test fun lowSampleRateIsWarned() {
        val r = PendulumAnalyzer.analyze(swing(0.68, 8.0, fs = 30.0), 0.68)!!
        assertTrue(r.warnings.toString(), r.warnings.any { it.contains("sampled slowly") })
        assertEquals(9.78, r.g, 0.2)
    }

    @Test fun noSwingReturnsNull() {
        assertEquals(null, PendulumAnalyzer.analyze(swing(0.68, 0.0), 0.68))
    }

    @Test fun lt2FitGivesGAndSecondsPendulum() {
        val pts = listOf(0.48, 0.68, 0.88, 1.08).map { it to 2 * PI * sqrt(it / 9.78) }
        val f = PendulumAnalyzer.fitLT2(pts)!!
        assertEquals(9.78, f.g, 1e-6)
        assertEquals(9.78 / (PI * PI), f.secondsPendulumLengthM, 1e-6)
    }

    @Test fun swingDetectorAutoStartStop() {
        val d = SwingDetector(maxRecordSec = 10.0)
        var t = 0.0
        repeat(300) { d.onSample(Sample(t, 0.01, 0.0, 0.0)); t += 0.005 } // held still 1.5 s
        assertEquals(SwingDetector.State.READY, d.state)
        swing(0.68, 8.0, seconds = 12.0).forEach { d.onSample(it.copy(t = t + it.t)) }
        assertEquals(SwingDetector.State.DONE, d.state)
        assertNotNull(PendulumAnalyzer.analyze(d.recorded, 0.68))
    }

    @Test fun handJoltIsNotASwing() {
        val d = SwingDetector()
        var t = 0.0
        repeat(300) { d.onSample(Sample(t, 0.01, 0.0, 0.0)); t += 0.005 }
        assertEquals(SwingDetector.State.READY, d.state)
        repeat(100) { d.onSample(Sample(t, 0.0, 0.6, 0.0)); t += 0.005 } // one quick nudge
        repeat(1200) { d.onSample(Sample(t, 0.01, 0.0, 0.0)); t += 0.005 } // then still
        assertEquals(SwingDetector.State.WAIT_STILL, d.state)
        assertTrue(d.recorded.isEmpty())
    }

    @Test fun slipDetectedNearRealAngle() {
        val d = SlipDetector()
        val g = 9.81
        var t = 0.0
        var theta = 0.0
        var res: com.psl.lab.physics.SlipResult? = null
        while (theta < 25.0 && res == null) { // tilt at 3°/s, static
            val r = Math.toRadians(theta)
            res = d.onSample(Sample(t, 0.0, g * sin(r), g * cos(r)))
            t += 0.01; theta += 0.03
        }
        val r = Math.toRadians(25.0)
        repeat(50) { res = res ?: d.onSample(Sample(t, 0.0, 0.3 * g * cos(r), g * cos(r))); t += 0.01 } // sliding, μk=0.3
        assertNotNull(res)
        assertEquals(25.0, res!!.angleDeg, 1.0)
        assertEquals(0.466, res!!.mu, 0.03)
    }
}

class ToolCallValidatorTest {
    private val fb = Decision.RepeatTrial(1, "fallback")

    @Test fun acceptsValidCallInsideChatterAndFences() {
        val v = ToolCallValidator.validate("Sure!\n```json\n{\"tool\":\"repeat_trial\",\"args\":{\"n\":2,\"reason\":\"कोण बहुत बड़ा था {ज़्यादा}\"}}\n```", fb)
        assertFalse(v.usedFallback)
        assertEquals(2, (v.decision as Decision.RepeatTrial).n)
    }

    @Test fun acceptsProceed() {
        assertTrue(ToolCallValidator.validate("{\"tool\":\"proceed\",\"args\":{\"reason\":\"Good data\"}}", fb).decision is Decision.Proceed)
    }

    @Test fun rejectsBadCallsWithFallback() {
        listOf(
            "no json here",
            "{\"tool\":\"delete_all\",\"args\":{\"reason\":\"x\"}}",
            "{\"tool\":\"repeat_trial\",\"args\":{\"n\":9,\"reason\":\"x\"}}",
            "{\"tool\":\"repeat_trial\",\"args\":{\"n\":1.5,\"reason\":\"x\"}}",
            "{\"tool\":\"proceed\",\"args\":{}}",
            "{\"tool\":\"proceed\",\"args\":{\"reason\":\"x\"}",
        ).forEach {
            val v = ToolCallValidator.validate(it, fb)
            assertTrue(it, v.usedFallback)
            assertEquals(fb, v.decision)
        }
    }
}
