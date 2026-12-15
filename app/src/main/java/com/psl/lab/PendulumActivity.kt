package com.psl.lab

import android.app.Activity
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.Bundle
import android.speech.tts.TextToSpeech
import android.text.InputType
import android.widget.EditText
import android.widget.TextView
import com.psl.lab.metrics.DeviceCheck
import com.psl.lab.metrics.Experiment
import com.psl.lab.physics.PendulumAnalyzer
import com.psl.lab.physics.PendulumResult
import com.psl.lab.physics.Sample
import com.psl.lab.physics.SwingDetector
import com.psl.lab.physics.TraceIO
import java.io.File

/** Shared in-memory session so the AI bench can use the real last trial. */
object LabSession {
    var lastPendulum: PendulumResult? = null
}

class PendulumActivity : Activity(), SensorEventListener {
    private lateinit var sm: SensorManager
    private var gyro: Sensor? = null
    private var tts: TextToSpeech? = null

    private lateinit var live: TextView
    private lateinit var status: TextView
    private lateinit var result: TextView
    private lateinit var trialsView: TextView
    private lateinit var phoneHeightCm: EditText

    private var stringCm = 60
    private val detector = SwingDetector()
    private var running = false
    private var t0Ns = 0L
    private var rateCount = 0
    private var rateStartNs = 0L
    private var rateHz = 0.0
    private var lastUiNs = 0L
    private val trials = ArrayList<PendulumResult>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        sm = getSystemService(SENSOR_SERVICE) as SensorManager
        gyro = sm.getDefaultSensor(Sensor.TYPE_GYROSCOPE)
        tts = TextToSpeech(this) { st -> if (!Ui.initVoice(this, tts, st)) { tts?.shutdown(); tts = null } }

        val p = Ui.page(this, "Pendulum (Class 11 · Exp 7)")
        p.addView(Ui.text(this, "Put the phone in a cloth pouch on a string. Swing over a bed/cushion.", color = Ui.DIM))
        live = Ui.text(this, "gyro: –", 13f, Ui.DIM, mono = true); p.addView(live)

        val lenLabel = Ui.text(this, "String length (knot → top of phone): $stringCm cm")
        p.addView(lenLabel)
        p.addView(Ui.row(this, *listOf(40, 60, 80, 100).map { cm ->
            Ui.button(this, "$cm cm") { stringCm = cm; lenLabel.text = "String length (knot → top of phone): $cm cm" }
        }.toTypedArray()))
        phoneHeightCm = EditText(this).apply {
            setText("16.0"); inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL
            setTextColor(Ui.FG); hint = "Phone height (cm)"
        }
        p.addView(Ui.text(this, "Phone height in cm (code adds half of it to reach the phone's centre):", 13f, Ui.DIM))
        p.addView(phoneHeightCm)

        val startBtn = Ui.button(this, "▶ Start trial (hands-free)") { startTrial() }
        p.addView(startBtn)
        p.addView(Ui.button(this, "↺ Repeat instruction") { speak(status.text.toString()) })
        p.addView(Ui.button(this, "Replay: analyse last saved trace") { replayLast() })
        p.addView(Ui.button(this, "Clear trials") { trials.clear(); renderTrials() })
        status = Ui.text(this, "Press Start.", 17f, Ui.ACCENT, bold = true); p.addView(status)
        result = Ui.text(this, "", 14f, mono = true); p.addView(result)
        trialsView = Ui.text(this, "", 14f, mono = true); p.addView(trialsView)

        val blocker = DeviceCheck.blocker(this, Experiment.PENDULUM)
        if (blocker != null) {
            status.text = "$blocker Replay of saved traces still works."
            startBtn.isEnabled = false
        } else {
            val maxHz = if (gyro!!.minDelay > 0) 1_000_000 / gyro!!.minDelay else 0
            live.text = "gyro: ${gyro!!.name} · max rate $maxHz Hz"
            if (maxHz in 1 until DeviceCheck.MIN_PENDULUM_RATE_HZ) {
                status.text = "Warning: this gyroscope is slow ($maxHz Hz), so timing will be less precise."
            }
        }
    }

    private fun lengthM(): Double {
        val h = phoneHeightCm.text.toString().toDoubleOrNull() ?: 16.0
        return (stringCm + h / 2) / 100.0
    }

    private fun startTrial() {
        detector.reset()
        running = true
        t0Ns = 0L
        setStatus("Pull the phone aside a little, less than a hand-width, and hold it still.")
    }

    private fun setStatus(s: String) {
        status.text = s
        speak(s)
    }

    private fun speak(s: String) {
        tts?.speak(s, TextToSpeech.QUEUE_FLUSH, null, "psl")
    }

    override fun onSensorChanged(e: SensorEvent) {
        if (rateStartNs == 0L) rateStartNs = e.timestamp
        rateCount++
        if (e.timestamp - rateStartNs > 1_000_000_000L) {
            rateHz = rateCount * 1e9 / (e.timestamp - rateStartNs); rateCount = 0; rateStartNs = e.timestamp
        }
        if (e.timestamp - lastUiNs > 100_000_000L) {
            lastUiNs = e.timestamp
            live.text = "gyro rad/s  x %+6.2f  y %+6.2f  z %+6.2f   %.0f Hz".format(e.values[0], e.values[1], e.values[2], rateHz)
        }
        if (!running) return
        if (t0Ns == 0L) t0Ns = e.timestamp
        val s = Sample((e.timestamp - t0Ns) / 1e9, e.values[0].toDouble(), e.values[1].toDouble(), e.values[2].toDouble())
        if (detector.onSample(s)) when (detector.state) {
            SwingDetector.State.READY -> setStatus("Release now.")
            SwingDetector.State.RECORDING -> setStatus("Swinging detected. Recording…")
            SwingDetector.State.DONE -> { running = false; finishTrial(ArrayList(detector.recorded)) }
            else -> Unit
        }
    }

    private fun finishTrial(samples: List<Sample>) {
        val file = File(getExternalFilesDir("traces"), "pendulum_${stringCm}cm_${System.currentTimeMillis()}.csv")
        TraceIO.write(file, samples)
        analyseAndShow(samples, lengthM(), "saved ${file.name}")
    }

    private fun replayLast() {
        val f = TraceIO.latest(getExternalFilesDir("traces"), "pendulum_")
        if (f == null) { status.text = "No saved traces yet."; return }
        val cm = Regex("_(\\d+)cm_").find(f.name)?.groupValues?.get(1)?.toIntOrNull() ?: stringCm
        val h = phoneHeightCm.text.toString().toDoubleOrNull() ?: 16.0
        analyseAndShow(TraceIO.read(f), (cm + h / 2) / 100.0, "replayed ${f.name}")
    }

    private fun analyseAndShow(samples: List<Sample>, lenM: Double, note: String) {
        val r = PendulumAnalyzer.analyze(samples, lenM)
        if (r == null) {
            setStatus("Could not find enough clean swings. Please repeat the trial.")
            result.text = "${samples.size} samples · $note"
            return
        }
        LabSession.lastPendulum = r
        trials += r
        setStatus(if (r.warnings.isEmpty()) "Trial done. Catch the phone." else "Trial done, with warnings. Catch the phone.")
        result.text = buildString {
            appendLine(note)
            appendLine("axis %c · %.0f Hz · %d samples".format(r.axis, r.sampleRateHz, samples.size))
            appendLine("L = %.3f m".format(r.lengthM))
            appendLine("T = %.3f ± %.3f s  (%d periods)".format(r.meanPeriod, r.stdPeriod, r.periods.size))
            appendLine("amplitude ≈ %.1f°".format(r.amplitudeDeg))
            appendLine("g = %.2f m/s²  (corrected %.2f)  error %+.1f%%".format(r.g, r.gCorrected, r.percentError))
            r.warnings.forEach { appendLine("⚠ $it") }
        }
        renderTrials()
    }

    private fun renderTrials() {
        if (trials.isEmpty()) { trialsView.text = ""; return }
        trialsView.text = buildString {
            appendLine("Observation table")
            appendLine("  #   L(m)    T(s)    T²(s²)   g")
            trials.forEachIndexed { i, r ->
                appendLine("%3d  %.3f  %.3f  %.3f  %.2f".format(i + 1, r.lengthM, r.meanPeriod, r.meanPeriod * r.meanPeriod, r.g))
            }
            PendulumAnalyzer.fitLT2(trials.map { it.lengthM to it.meanPeriod })?.let { f ->
                appendLine("L–T² fit: slope %.3f s²/m, r² %.4f".format(f.slope, f.r2))
                appendLine("g from graph = %.2f m/s²".format(f.g))
                appendLine("seconds pendulum length = %.3f m".format(f.secondsPendulumLengthM))
            } ?: appendLine("Record at least two different lengths for the L–T² graph.")
        }
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit

    override fun onResume() {
        super.onResume()
        gyro?.let { sm.registerListener(this, it, SensorManager.SENSOR_DELAY_FASTEST) }
    }

    override fun onPause() {
        super.onPause()
        sm.unregisterListener(this)
    }

    override fun onDestroy() {
        tts?.shutdown()
        super.onDestroy()
    }
}
