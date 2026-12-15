package com.psl.lab.physics

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sqrt

/** One 3-axis sensor reading. t in seconds. */
data class Sample(val t: Double, val x: Double, val y: Double, val z: Double)

data class PendulumResult(
    val axis: Char,
    val sampleRateHz: Double,
    val periods: List<Double>,
    val meanPeriod: Double,
    val stdPeriod: Double,
    val amplitudeDeg: Double,
    val lengthM: Double,
    val g: Double,
    /** g using the finite-amplitude correction T0 = T / (1 + theta0^2 / 16). */
    val gCorrected: Double,
    val percentError: Double,
    val warnings: List<String>,
)

data class LineFit(val slope: Double, val intercept: Double, val r2: Double) {
    /** For an L–T² plot (x = L in m, y = T² in s²): g = 4π² / slope. */
    val g: Double get() = 4 * PI * PI / slope
    /** Effective length of the seconds pendulum (T = 2 s). */
    val secondsPendulumLengthM: Double get() = (4.0 - intercept) / slope
}

/**
 * Pendulum signal processing on gyroscope data. The phone is the bob, so angular
 * velocity about the swing axis is ω(t) = θ0·(2π/T)·cos(2πt/T).
 */
object PendulumAnalyzer {
    const val G_REFERENCE = 9.78 // Bengaluru
    const val MAX_SMALL_ANGLE_DEG = 15.0
    const val MIN_RATE_HZ = 50.0

    fun analyze(
        samples: List<Sample>,
        lengthM: Double,
        gRef: Double = G_REFERENCE,
        skipStartSec: Double = 0.5,
    ): PendulumResult? {
        if (samples.size < 50) return null
        val t0 = samples.first().t
        val data = samples.filter { it.t - t0 >= skipStartSec }
        if (data.size < 50) return null

        val duration = data.last().t - data.first().t
        if (duration <= 0) return null
        val fs = (data.size - 1) / duration

        val axes = listOf(
            'x' to data.map { it.x },
            'y' to data.map { it.y },
            'z' to data.map { it.z },
        )
        val vars = axes.map { variance(it.second) }
        val mainIdx = vars.indices.maxBy { vars[it] }
        val axis = axes[mainIdx].first
        val raw = axes[mainIdx].second
        val mean = raw.average()
        val sig = movingAverage(raw.map { it - mean }, maxOf(1, (fs * 0.03).toInt()))
        val t = data.map { it.t }

        val peakAbs = sig.maxOf { abs(it) }
        if (peakAbs < 0.1) return null // not swinging
        val hyst = 0.2 * peakAbs

        // Upward zero crossings with hysteresis and linear interpolation.
        val crossings = ArrayList<Double>()
        var armed = false
        for (i in 1 until sig.size) {
            if (sig[i] < -hyst) armed = true
            if (armed && sig[i - 1] < 0 && sig[i] >= 0) {
                val frac = -sig[i - 1] / (sig[i] - sig[i - 1])
                crossings += t[i - 1] + frac * (t[i] - t[i - 1])
                armed = false
            }
        }
        val rawPeriods = crossings.zipWithNext { a, b -> b - a }
        if (rawPeriods.size < 3) return null

        val warnings = ArrayList<String>()
        if (fs < MIN_RATE_HZ) warnings += "Sensor sampled slowly (%.0f Hz); timing is less precise on this phone.".format(fs)
        val med = median(rawPeriods)
        val periods = rawPeriods.filter { abs(it - med) / med < 0.3 }
        if (periods.size < rawPeriods.size) {
            warnings += "Some swings were irregular and were ignored (phone may have been bumped)."
        }
        if (periods.size < 3) return null
        if (periods.size < 5) warnings += "Few oscillations recorded; record at least 5–10 swings."

        val meanT = periods.average()
        val stdT = sqrt(periods.sumOf { (it - meanT) * (it - meanT) } / (periods.size - 1).coerceAtLeast(1))
        if (stdT / meanT > 0.02) warnings += "Swing timing varied a lot between oscillations; repeat the trial."

        // Peak angular velocity per cycle → angular amplitude θ0 = ωmax·T/(2π).
        val cyclePeaks = crossings.zipWithNext { a, b ->
            sig.indices.filter { t[it] in a..b }.maxOfOrNull { abs(sig[it]) } ?: 0.0
        }
        val omegaMax = median(cyclePeaks)
        val theta0 = omegaMax * meanT / (2 * PI)
        val amplitudeDeg = Math.toDegrees(theta0)
        if (amplitudeDeg > MAX_SMALL_ANGLE_DEG) {
            warnings += "Swing angle too large (%.0f°). Pull the phone aside less (under %.0f°).".format(amplitudeDeg, MAX_SMALL_ANGLE_DEG)
        }

        val otherVar = vars.filterIndexed { i, _ -> i != mainIdx }.sum()
        if (sqrt(otherVar / vars[mainIdx]) > 0.35) {
            warnings += "Phone wobbled or twisted while swinging; keep the swing in one plane."
        }

        val g = 4 * PI * PI * lengthM / (meanT * meanT)
        val t0Corr = meanT / (1 + theta0 * theta0 / 16)
        val gCorr = 4 * PI * PI * lengthM / (t0Corr * t0Corr)
        val err = 100 * (g - gRef) / gRef
        if (abs(err) > 5) warnings += "Result is %.1f%% away from %.2f m/s²; check the string length.".format(err, gRef)

        return PendulumResult(axis, fs, periods, meanT, stdT, amplitudeDeg, lengthM, g, gCorr, err, warnings)
    }

    /** Least-squares fit of T² against L. points = (L in m, T in s). */
    fun fitLT2(points: List<Pair<Double, Double>>): LineFit? {
        if (points.map { it.first }.distinct().size < 2) return null
        val xs = points.map { it.first }
        val ys = points.map { it.second * it.second }
        val mx = xs.average()
        val my = ys.average()
        val sxy = xs.indices.sumOf { (xs[it] - mx) * (ys[it] - my) }
        val sxx = xs.sumOf { (it - mx) * (it - mx) }
        val slope = sxy / sxx
        val intercept = my - slope * mx
        val ssTot = ys.sumOf { (it - my) * (it - my) }
        val ssRes = xs.indices.sumOf { val e = ys[it] - (slope * xs[it] + intercept); e * e }
        val r2 = if (ssTot == 0.0) 1.0 else 1 - ssRes / ssTot
        return LineFit(slope, intercept, r2)
    }

    private fun variance(v: List<Double>): Double {
        val m = v.average()
        return v.sumOf { (it - m) * (it - m) } / v.size
    }

    private fun median(v: List<Double>): Double {
        val s = v.sorted()
        return if (s.size % 2 == 1) s[s.size / 2] else (s[s.size / 2 - 1] + s[s.size / 2]) / 2
    }

    private fun movingAverage(v: List<Double>, w: Int): List<Double> {
        if (w <= 1) return v
        val out = DoubleArray(v.size)
        var sum = 0.0
        val half = w / 2
        val prefix = DoubleArray(v.size + 1)
        for (i in v.indices) { sum += v[i]; prefix[i + 1] = sum }
        for (i in v.indices) {
            val a = (i - half).coerceAtLeast(0)
            val b = (i + half + 1).coerceAtMost(v.size)
            out[i] = (prefix[b] - prefix[a]) / (b - a)
        }
        return out.toList()
    }
}
