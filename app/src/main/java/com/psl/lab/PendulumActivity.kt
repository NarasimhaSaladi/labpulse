package com.psl.lab

import android.app.Activity
import android.app.AlertDialog
import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.SystemClock
import android.widget.Button
import android.widget.CheckBox
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.Bundle
import android.speech.tts.TextToSpeech
import android.text.InputType
import android.widget.EditText
import android.widget.TextView
import com.psl.lab.ai.AiSession
import com.psl.lab.metrics.DeviceCheck
import com.psl.lab.metrics.Experiment
import com.psl.lab.physics.PendulumAnalyzer
import com.psl.lab.physics.PendulumResult
import com.psl.lab.physics.Sample
import com.psl.lab.physics.SwingDetector
import com.psl.lab.physics.TraceIO
import com.psl.lab.record.LabRecordExporter
import com.psl.lab.record.PendulumRecord
import java.io.File
import java.util.concurrent.Executors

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
    private lateinit var headline: TextView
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

    private lateinit var prediction: EditText
    private lateinit var hindiNotes: CheckBox
    private lateinit var recordBtn: Button
    private lateinit var recordStatus: TextView
    private lateinit var openRow: android.widget.LinearLayout
    private val work = Executors.newSingleThreadExecutor()
    private var lastExport: LabRecordExporter.Output? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        sm = getSystemService(SENSOR_SERVICE) as SensorManager
        gyro = sm.getDefaultSensor(Sensor.TYPE_GYROSCOPE)
        tts = TextToSpeech(this) { st -> if (!Ui.initVoice(this, tts, st)) { tts?.shutdown(); tts = null } }

        val p = Ui.page(this, "Pendulum")
        p.addView(Ui.text(this, "Put the phone in a cloth pouch on a string. Swing it over a bed or cushion.", color = Ui.DIM))

        p.addView(Ui.section(this, "1 · String length"))
        val lenLabel = Ui.text(this, "$stringCm cm (knot to top of phone)", 14f)
        p.addView(lenLabel)
        p.addView(Ui.row(this, *listOf(40, 60, 80, 100).map { cm ->
            Ui.button(this, "$cm cm") { stringCm = cm; lenLabel.text = "$cm cm (knot to top of phone)" }
        }.toTypedArray()))

        p.addView(Ui.section(this, "2 · Measure"))
        val startBtn = Ui.button(this, "▶ Start") { startTrial() }
        p.addView(startBtn)
        status = Ui.text(this, "Press Start.", 18f, Ui.ACCENT, bold = true); p.addView(status)
        headline = Ui.text(this, "", 22f, Ui.FG, bold = true); p.addView(headline)

        AiSession.watchMemory(this)
        p.addView(Ui.section(this, "3 · Lab record"))
        recordBtn = Ui.button(this, "📄 Make lab record (PDF)") { makeRecord() }
        p.addView(recordBtn)
        recordStatus = Ui.text(this, "Do at least one trial first.", 13f, Ui.DIM); p.addView(recordStatus)
        openRow = Ui.row(this, Ui.button(this, "Open PDF") { openPdf() }, Ui.button(this, "Share") { sharePdf() })
        openRow.visibility = android.view.View.GONE
        p.addView(openRow)

        val more = Ui.collapsible(this, p, "More options and details")
        prediction = EditText(this).apply {
            hint = "Your prediction (e.g. longer string → slower swing)"
            setTextColor(Ui.FG); setHintTextColor(Ui.DIM)
        }
        more.addView(Ui.text(this, "Prediction (goes into the lab record)", 13f, Ui.DIM))
        more.addView(prediction)
        phoneHeightCm = EditText(this).apply {
            setText("16.0"); inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL
            setTextColor(Ui.FG); hint = "Phone height (cm)"
        }
        more.addView(Ui.text(this, "Phone height in cm", 13f, Ui.DIM))
        more.addView(phoneHeightCm)
        hindiNotes = CheckBox(this).apply { text = "AI discussion in हिंदी"; setTextColor(Ui.FG) }
        more.addView(hindiNotes)
        more.addView(Ui.button(this, "↺ Repeat instruction") { speak(status.text.toString()) })
        more.addView(Ui.button(this, "Replay last saved trace") { replayLast() })
        more.addView(Ui.button(this, "Clear trials") { trials.clear(); renderTrials(); headline.text = "" })
        live = Ui.text(this, "gyro: –", 13f, Ui.DIM, mono = true); more.addView(live)
        result = Ui.text(this, "", 14f, mono = true); more.addView(result)
        trialsView = Ui.text(this, "", 14f, mono = true); more.addView(trialsView)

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
            SwingDetector.State.RECORDING -> status.text = "Movement detected… checking for a real swing."
            SwingDetector.State.SWINGING -> setStatus("Swinging detected. Recording…")
            SwingDetector.State.WAIT_STILL -> setStatus("That was not a steady swing. Hold the phone still, then release it.")
            SwingDetector.State.DONE -> { running = false; finishTrial(ArrayList(detector.recorded)) }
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
        headline.text = "g = %.2f m/s²   (T = %.2f s)".format(r.g, r.meanPeriod)
        setStatus(if (r.warnings.isEmpty()) "Trial done. Catch the phone." else "Trial done, but: ${r.warnings.first()}. Consider repeating.")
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

    // ---------------- lab record (PDF + JSON) ----------------

    private fun makeRecord() {
        if (trials.isEmpty()) { recordStatus.text = "Record at least one trial first (or use Replay)."; return }
        val record = PendulumRecord(
            trials = ArrayList(trials),
            prediction = prediction.text.toString().trim().ifEmpty { null },
            createdAtMillis = System.currentTimeMillis(),
            device = "${Build.MANUFACTURER} ${Build.MODEL}",
            appVersion = runCatching { packageManager.getPackageInfo(packageName, 0).versionName }.getOrNull() ?: "?",
        )
        if (AiSession.engine != null) { buildRecord(record, loadModel = false); return }
        val ready = AiSession.readyModel(this)
        if (ready == null) {
            recordStatus.text = "No AI model downloaded, so the discussion will be written by code. (Get a model in the AI bench.)"
            buildRecord(record, loadModel = false)
            return
        }
        AlertDialog.Builder(this)
            .setTitle("AI discussion?")
            .setMessage("Load ${ready.second.title} to write the discussion? Loading takes about 10–60 s. " +
                "Without it, the discussion is written by code from your data.")
            .setPositiveButton("Load AI") { _, _ -> buildRecord(record, loadModel = true) }
            .setNegativeButton("Without AI") { _, _ -> buildRecord(record, loadModel = false, skipAi = true) }
            .show()
    }

    private fun buildRecord(record: PendulumRecord, loadModel: Boolean, skipAi: Boolean = false) {
        recordBtn.isEnabled = false
        openRow.visibility = android.view.View.GONE
        val hindi = hindiNotes.isChecked
        work.execute {
            val out = try {
                var loadError: String? = null
                if (loadModel) {
                    val ready = AiSession.readyModel(this)
                    if (ready != null) {
                        ui { recordStatus.text = "Loading ${ready.second.title}…" }
                        runCatching { AiSession.load(this, ready) }.onFailure { loadError = "model failed to load: ${it.message}" }
                    }
                }
                // Marked in use, so a background unload or another screen's load can't free it mid-answer.
                val engine = if (skipAi) null else AiSession.acquire()
                val t0 = SystemClock.elapsedRealtime()
                val notes = try {
                    if (engine != null) ui { recordStatus.text = "AI is writing the discussion (JSON)…" }
                    LabRecordExporter.notes(record, engine, AiSession::wrap, hindi)
                } finally {
                    if (engine != null) AiSession.release()
                }.let { n -> if (engine == null && loadError != null) n.copy(rejected = loadError) else n }
                val aiMs = if (engine != null) SystemClock.elapsedRealtime() - t0 else 0
                ui { recordStatus.text = "Drawing the PDF…" }
                LabRecordExporter.export(this, record, notes, aiMs)
            } catch (t: Throwable) {
                ui { recordBtn.isEnabled = true; recordStatus.setTextColor(Ui.WARN); recordStatus.text = "Could not make the record: ${t.message}" }
                return@execute
            }
            ui { showExport(out) }
        }
    }

    private fun showExport(o: LabRecordExporter.Output) {
        lastExport = o
        recordBtn.isEnabled = true
        recordStatus.setTextColor(Ui.ACCENT)
        recordStatus.text = buildString {
            appendLine("✅ Lab record ready · ${o.pages} page(s)")
            appendLine(when {
                o.notes.fromAi -> "Discussion: on-device AI (${o.aiMs / 1000.0} s), JSON passed all checks"
                o.notes.rejected != null -> "Discussion: written by code (AI answer rejected: ${o.notes.rejected})"
                else -> "Discussion: written by code (no AI)"
            })
            if (o.publicPdf != null) appendLine("Files app → Download/LabPulse/${o.pdf.name}")
            appendLine("App copy: ${o.pdf.absolutePath}")
            append("Data (JSON): ${o.json.name}")
        }
        openRow.visibility = android.view.View.VISIBLE
    }

    private fun openPdf() {
        val uri = lastExport?.publicPdf ?: run {
            recordStatus.text = "Open the PDF with a file manager: ${lastExport?.pdf?.absolutePath}"; return
        }
        try {
            startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(uri, "application/pdf").addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))
        } catch (e: ActivityNotFoundException) {
            recordStatus.text = "No PDF viewer installed. Open Files → Download/LabPulse."
        }
    }

    private fun sharePdf() {
        val uri: Uri = lastExport?.publicPdf ?: run { recordStatus.text = "Sharing needs Android 10+. File: ${lastExport?.pdf?.absolutePath}"; return }
        startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("application/pdf")
            .putExtra(Intent.EXTRA_STREAM, uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION), "Share lab record"))
    }

    private fun ui(block: () -> Unit) = runOnUiThread { if (!isDestroyed) block() }

    private fun renderTrials() {
        recordStatus.setTextColor(Ui.DIM)
        recordStatus.text = if (trials.isEmpty()) "Record at least one trial first." else "${trials.size} trial(s) ready for the lab record."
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
        work.shutdown()
        tts?.shutdown()
        super.onDestroy()
    }
}
