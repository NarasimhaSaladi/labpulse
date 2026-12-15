package com.psl.lab

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.tts.TextToSpeech
import android.widget.LinearLayout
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
    private lateinit var checkView: LinearLayout
    private lateinit var aiHolder: LinearLayout
    private lateinit var expHolder: LinearLayout
    private var autoOpened = false
    private lateinit var metrics: DeviceMetrics
    private var probeTts: TextToSpeech? = null
    private var voiceLine = "Voice (offline TTS): checking…"

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        metrics = DeviceMetrics(this)
        val p = Ui.page(this, "LabPulse")
        val version = runCatching { packageManager.getPackageInfo(packageName, 0).versionName }.getOrNull() ?: "?"
        p.addView(Ui.text(this, "Real physics experiments, using your phone's sensors. Works offline.", 14f, Ui.DIM))

        p.addView(Ui.section(this, "Pick an experiment"))
        expHolder = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        p.addView(expHolder)

        p.addView(Ui.section(this, "AI helper"))
        aiHolder = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        p.addView(aiHolder)

        val more = Ui.collapsible(this, p, "Phone details")
        checkView = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        more.addView(Ui.card(this).apply { addView(checkView) })
        metricsView = Ui.text(this, "", 12f, Ui.DIM, mono = true)
        more.addView(metricsView)
        more.addView(Ui.text(this, "Saved files:\n${getExternalFilesDir(null)?.absolutePath}", 11f, Ui.DIM))
        p.addView(Ui.text(this, "Version $version", 11f, Ui.DIM))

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

    private fun openAiSetup() = startActivity(Intent(this, AiBenchActivity::class.java).putExtra("setup", true))

    /** Without the AI model nothing else works, so experiments stay locked and the download page opens by itself. */
    private fun renderExperiments(aiReady: Boolean) {
        expHolder.removeAllViews()
        val lock = if (aiReady) null else "Needs the AI helper first. It is downloading, see below."
        fun add(title: String, sub: String, e: Experiment, cls: Class<out Activity>) =
            expHolder.addView(card(title, sub, lock ?: DeviceCheck.blocker(this, e)) { startActivity(Intent(this, cls)) })
        add("Pendulum", "Measure gravity (g) with a swinging phone", Experiment.PENDULUM, PendulumActivity::class.java)
        add("Friction on a slope", "Find how grippy a surface is (μ)", Experiment.FRICTION, FrictionActivity::class.java)
    }

    private fun underTest() = runCatching { Class.forName("androidx.test.platform.app.InstrumentationRegistry") }.isSuccess

    override fun onStart() {
        super.onStart()
        if (!autoOpened && !modelRows().all { it.first } && !underTest()) {
            autoOpened = true
            openAiSetup()
        }
    }

    /** Tappable card: bold title, dim subtitle, and an orange reason when the phone can't run it. */
    private fun card(title: String, subtitle: String, blocker: String?, onClick: () -> Unit) =
        Ui.card(this, tappable = true, enabled = blocker == null).apply {
            fun line(s: String, size: Float, color: Int, bold: Boolean = false) =
                Ui.text(this@MainActivity, s, size, color, bold).apply { setTextIsSelectable(false) }
            addView(line(title, 17f, if (blocker == null) Ui.FG else Ui.DISABLED_FG, true))
            addView(line(subtitle, 13f, Ui.DIM))
            if (blocker != null) addView(line("⛔ $blocker", 12f, Ui.WARN))
            else addView(line("Open  ›", 13f, Ui.ACCENT, true))
            isEnabled = blocker == null
            isClickable = blocker == null
            if (blocker == null) setOnClickListener { onClick() }
        }

    private fun renderCheck() {
        val ctx = this
        val rows = modelRows()
        val ready = rows.all { it.first }
        renderExperiments(ready)
        aiHolder.removeAllViews()
        aiHolder.addView(
            if (ready) card("AI helper is ready", rows.first().second.removePrefix("AI model: "), null) { openAiSetup() }
            else card("Getting the AI helper", "Downloads automatically (one time). Tap to see progress.", null) { openAiSetup() }
        )
        checkView.removeAllViews()
        fun label(s: String) = checkView.addView(Ui.text(ctx, s.uppercase(), 11f, Ui.DIM, bold = true).apply { setTextIsSelectable(false) })
        fun row(ok: Boolean, s: String, d: String = "") = checkView.addView(Ui.statusRow(ctx, ok, s, d))

        label("Sensors")
        DeviceCheck.sensors(ctx).forEach { s ->
            row(s.available, s.label, if (s.available && s.maxRateHz > 0) "${s.maxRateHz} Hz" else "")
        }
        label("Voice")
        row(DeviceCheck.hasMicrophone(ctx), "Microphone", "viva answers")
        val voiceOk = !voiceLine.startsWith("✗")
        row(voiceOk, voiceLine.removePrefix("✗ ").removePrefix("Voice: "))
        label("Power")
        val m = metrics.snapshot()
        row(m.currentMa != null, "Battery current", "%/hour")
        row(m.thermalStatus != "n/a", "Thermal status", "model switching")
        label("AI model")
        modelRows().forEach { (ok, s) -> row(ok, s) }
    }

    /** Which models from models.json are already on the phone (cheap size check; AI bench can verify SHA-256). */
    private fun modelRows(): List<Pair<Boolean, String>> {
        val config = runCatching {
            ModelConfig.load({ assets.open(ModelConfig.FILE_NAME).bufferedReader().use { it.readText() } },
                File(getExternalFilesDir(null), ModelConfig.FILE_NAME))
        }.getOrElse { return listOf(false to "AI model list unreadable: ${it.message}") }
        val ready = ModelDownloader(File(getExternalFilesDir(null), "models")).inventory(config.models)
            .filter { it.spec != null && it.state.usable }
        return if (ready.isEmpty()) listOf(false to "AI model: none yet · open AI bench → Download")
        else ready.map {
            true to ("AI model: " + it.spec!!.title.substringBefore(" ·") + if (it.state == ModelState.VERIFIED) " (verified)" else "")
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
