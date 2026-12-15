package com.psl.lab

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.tts.TextToSpeech
import android.widget.TextView
import com.psl.lab.ai.ModelConfig
import com.psl.lab.ai.ModelDownloader
import com.psl.lab.ai.ModelState
import com.psl.lab.metrics.DeviceCheck
import com.psl.lab.metrics.DeviceMetrics
import com.psl.lab.metrics.Experiment
import java.io.File
import java.util.Locale

class MainActivity : Activity() {
    private val handler = Handler(Looper.getMainLooper())
    private lateinit var metricsView: TextView
    private lateinit var checkView: TextView
    private lateinit var metrics: DeviceMetrics
    private var probeTts: TextToSpeech? = null
    private var voiceLine = "Voice (offline TTS): checking…"

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        metrics = DeviceMetrics(this)
        val p = Ui.page(this, "LabPulse — Day 1 test kit")
        p.addView(Ui.text(this, "Offline physics lab partner. Test the risky parts first.", color = Ui.DIM))
        val version = runCatching { packageManager.getPackageInfo(packageName, 0).versionName }.getOrNull() ?: "?"
        p.addView(Ui.text(this, "Version $version", 12f, Ui.DIM))
        p.addView(Ui.button(this, "1 · AI bench — load on-device model, tok/s, TTFT, Hindi, JSON") {
            startActivity(Intent(this, AiBenchActivity::class.java))
        })
        p.addView(experimentButton("2 · Pendulum — raw gyroscope → period → g (auto start/stop)", Experiment.PENDULUM, PendulumActivity::class.java))
        p.addView(experimentButton("3 · Friction on a slope — tilt angle at slip → μ", Experiment.FRICTION, FrictionActivity::class.java))

        p.addView(Ui.text(this, "Phone check", 17f, Ui.ACCENT, bold = true))
        checkView = Ui.text(this, "", 13f, mono = true); p.addView(checkView)
        metricsView = Ui.text(this, "", 13f, Ui.DIM, mono = true)
        p.addView(metricsView)
        p.addView(Ui.text(this, "Files (traces, bench log) → ${getExternalFilesDir(null)?.absolutePath}", 12f, Ui.DIM))

        renderCheck()
        probeTts = TextToSpeech(this) { st ->
            val t = probeTts
            voiceLine = if (st != TextToSpeech.SUCCESS || t == null) "✗ Voice: no text-to-speech engine (text only)" else {
                fun lang(l: Locale) = if (t.isLanguageAvailable(l) >= TextToSpeech.LANG_AVAILABLE) "✓" else "✗"
                "Voice: English ${lang(Locale.ENGLISH)}  Hindi ${lang(Locale("hi", "IN"))}"
            }
            t?.shutdown(); probeTts = null
            renderCheck()
        }
    }

    private fun experimentButton(label: String, e: Experiment, cls: Class<out Activity>) =
        DeviceCheck.blocker(this, e).let { blocker ->
            Ui.button(this, if (blocker == null) label else "$label\n⛔ $blocker") {
                startActivity(Intent(this, cls))
            }.apply { isEnabled = blocker == null }
        }

    private fun renderCheck() {
        checkView.text = buildString {
            DeviceCheck.sensors(this@MainActivity).forEach { s ->
                append(if (s.available) "✓ " else "✗ ").append(s.label)
                if (s.available && s.maxRateHz > 0) append(" · up to ${s.maxRateHz} Hz")
                appendLine()
            }
            appendLine((if (DeviceCheck.hasMicrophone(this@MainActivity)) "✓" else "✗") + " Microphone (planned: spoken viva answers)")
            appendLine(voiceLine)
            val m = metrics.snapshot()
            appendLine((if (m.currentMa != null) "✓" else "✗") + " Battery current reading (for %/hour metric)")
            appendLine((if (m.thermalStatus != "n/a") "✓" else "✗") + " Thermal status API (for model switching)")
            append(modelLine())
        }
    }

    /** Which models from models.json are already on the phone (cheap size check; AI bench can verify SHA-256). */
    private fun modelLine(): String {
        val config = runCatching {
            ModelConfig.load({ assets.open(ModelConfig.FILE_NAME).bufferedReader().use { it.readText() } },
                File(getExternalFilesDir(null), ModelConfig.FILE_NAME))
        }.getOrElse { return "✗ AI model list unreadable: ${it.message}" }
        val ready = ModelDownloader(File(getExternalFilesDir(null), "models")).inventory(config.models)
            .filter { it.spec != null && it.state.usable }
        return if (ready.isEmpty()) "✗ AI model: none on this phone yet (AI bench → Download)"
        else "✓ AI model on phone: " + ready.joinToString(", ") {
            it.spec!!.title.substringBefore(" ·") + if (it.state == ModelState.VERIFIED) " (verified)" else ""
        }
    }

    private val tick = object : Runnable {
        override fun run() {
            metricsView.text = metrics.snapshot().short()
            handler.postDelayed(this, 1000)
        }
    }

    override fun onResume() { super.onResume(); renderCheck(); handler.post(tick) }
    override fun onPause() { super.onPause(); handler.removeCallbacks(tick) }
    override fun onDestroy() { probeTts?.shutdown(); super.onDestroy() }
}
