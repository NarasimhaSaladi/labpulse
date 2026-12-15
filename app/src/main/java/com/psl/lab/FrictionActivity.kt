package com.psl.lab

import android.app.Activity
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.Bundle
import android.speech.tts.TextToSpeech
import android.widget.TextView
import com.psl.lab.metrics.DeviceCheck
import com.psl.lab.metrics.Experiment
import com.psl.lab.physics.Sample
import com.psl.lab.physics.SlipDetector
import com.psl.lab.physics.TraceIO
import java.io.File

class FrictionActivity : Activity(), SensorEventListener {
    private lateinit var sm: SensorManager
    private var acc: Sensor? = null
    private var tts: TextToSpeech? = null
    private lateinit var live: TextView
    private lateinit var status: TextView
    private lateinit var resultView: TextView

    private val detector = SlipDetector()
    private var running = false
    private var t0Ns = 0L
    private var lastUiNs = 0L
    private val trace = ArrayList<Sample>()
    private val results = ArrayList<Double>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        sm = getSystemService(SENSOR_SERVICE) as SensorManager
        acc = sm.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)
        tts = TextToSpeech(this) { st -> if (!Ui.initVoice(this, tts, st)) { tts?.shutdown(); tts = null } }

        val p = Ui.page(this, "Friction on a slope (Class 11 · Exp 9)")
        p.addView(Ui.text(this, "Angle-of-repose method: μ = tan θ. Put the phone screen-up on a stiff book, top pointing up the slope. Lift one end slowly until it slides.", color = Ui.DIM))
        live = Ui.text(this, "tilt: –", 20f, Ui.FG, mono = true); p.addView(live)
        val startBtn = Ui.button(this, "▶ Start trial") {
            detector.reset(); trace.clear(); t0Ns = 0L; running = true
            say("Keep the book flat. Now lift one end slowly.")
        }
        p.addView(startBtn)
        p.addView(Ui.button(this, "Clear trials") { results.clear(); resultView.text = "" })
        status = Ui.text(this, "Press Start.", 17f, Ui.ACCENT, bold = true); p.addView(status)
        resultView = Ui.text(this, "", 14f, mono = true); p.addView(resultView)
        DeviceCheck.blocker(this, Experiment.FRICTION)?.let { status.text = it; startBtn.isEnabled = false }
    }

    private fun say(s: String) { status.text = s; tts?.speak(s, TextToSpeech.QUEUE_FLUSH, null, "psl") }

    override fun onSensorChanged(e: SensorEvent) {
        if (t0Ns == 0L) t0Ns = e.timestamp
        val s = Sample((e.timestamp - t0Ns) / 1e9, e.values[0].toDouble(), e.values[1].toDouble(), e.values[2].toDouble())
        if (running) {
            trace += s
            detector.onSample(s)?.let { r ->
                running = false
                TraceIO.write(File(getExternalFilesDir("traces"), "friction_${System.currentTimeMillis()}.csv"), trace)
                results += r.mu
                say("Slip detected at %.1f degrees.".format(r.angleDeg))
                val mean = results.average()
                resultView.text = buildString {
                    appendLine("θ_slip = %.1f°   μ = tan θ = %.3f".format(r.angleDeg, r.mu))
                    r.warnings.forEach { appendLine("⚠ $it") }
                    appendLine()
                    appendLine("Trials μ: " + results.joinToString(", ") { "%.3f".format(it) })
                    appendLine("mean μ = %.3f  (n=%d)".format(mean, results.size))
                }
            }
        }
        if (e.timestamp - lastUiNs > 100_000_000L) {
            lastUiNs = e.timestamp
            val tilt = Math.toDegrees(Math.atan2(Math.hypot(s.x, s.y), s.z))
            live.text = "tilt %.1f°   a=(%+.2f, %+.2f, %+.2f)".format(tilt, s.x, s.y, s.z)
        }
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit
    override fun onResume() { super.onResume(); acc?.let { sm.registerListener(this, it, SensorManager.SENSOR_DELAY_GAME) } }
    override fun onPause() { super.onPause(); sm.unregisterListener(this) }
    override fun onDestroy() { tts?.shutdown(); super.onDestroy() }
}
