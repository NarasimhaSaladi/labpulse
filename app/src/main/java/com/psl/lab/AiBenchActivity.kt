package com.psl.lab

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.os.SystemClock
import android.provider.OpenableColumns
import android.widget.ArrayAdapter
import android.widget.CheckBox
import android.widget.Spinner
import android.widget.TextView
import com.psl.lab.ai.Decision
import com.psl.lab.ai.FactSheet
import com.psl.lab.ai.LlmEngine
import com.psl.lab.ai.MediaPipeEngine
import com.psl.lab.ai.Prompts
import com.psl.lab.ai.ToolCallValidator
import com.psl.lab.metrics.DeviceMetrics
import java.io.File
import java.util.concurrent.Executors

/**
 * Day-1 model bench: load a quantised model from disk, then measure load time, TTFT, decode tok/s,
 * Hindi quality and JSON tool-call reliability. Every run is appended to bench_log.csv.
 */
class AiBenchActivity : Activity() {
    private companion object {
        const val REQ_MODEL = 42
        val MODEL_EXTS = setOf("task", "bin", "litertlm")
    }

    private val exec = Executors.newSingleThreadExecutor()
    private var engine: LlmEngine? = null
    private lateinit var metrics: DeviceMetrics

    private lateinit var spinner: Spinner
    private lateinit var gpu: CheckBox
    private lateinit var template: CheckBox
    private lateinit var status: TextView
    private lateinit var output: TextView
    private lateinit var stats: TextView
    private var models: List<File> = emptyList()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        metrics = DeviceMetrics(this)
        val p = Ui.page(this, "AI bench (on-device)")
        p.addView(Ui.text(this, "No laptop? Download a .task model in Chrome, then tap Import.\nModels live in: ${modelDir().absolutePath}", 12f, Ui.DIM))
        p.addView(Ui.button(this, "📥 Import model from phone storage (e.g. Downloads)") { pickModel() })
        spinner = Spinner(this); p.addView(spinner)
        gpu = CheckBox(this).apply { text = "Use GPU backend"; setTextColor(Ui.FG); isChecked = true }; p.addView(gpu)
        template = CheckBox(this).apply {
            text = "Wrap prompt in Gemma chat template (turn off if the .task already applies it)"
            setTextColor(Ui.FG); isChecked = false
        }
        p.addView(template)
        p.addView(Ui.row(this, Ui.button(this, "Refresh") { refreshModels() }, Ui.button(this, "Load") { load() }, Ui.button(this, "Unload") { unload() }))
        p.addView(Ui.row(this, Ui.button(this, "Explain EN") { run("explain_en") }, Ui.button(this, "Explain HI") { run("explain_hi") }))
        p.addView(Ui.row(this, Ui.button(this, "Decide JSON EN") { run("json_en") }, Ui.button(this, "Decide JSON HI") { run("json_hi") }))
        p.addView(Ui.button(this, "Run all 4 tests") { listOf("explain_en", "explain_hi", "json_en", "json_hi").forEach { run(it) } })
        status = Ui.text(this, "No model loaded.", 15f, Ui.ACCENT, bold = true); p.addView(status)
        stats = Ui.text(this, "", 13f, Ui.WARN, mono = true); p.addView(stats)
        output = Ui.text(this, "", 15f); p.addView(output)
        refreshModels()
    }

    private fun modelDir() = File(getExternalFilesDir(null), "models").apply { mkdirs() }

    private fun pickModel() {
        val i = Intent(Intent.ACTION_OPEN_DOCUMENT).apply { addCategory(Intent.CATEGORY_OPENABLE); type = "*/*" }
        startActivityForResult(i, REQ_MODEL)
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == REQ_MODEL && resultCode == RESULT_OK) data?.data?.let { importModel(it) }
    }

    /** Copies a user-picked model into app storage. No INTERNET permission needed. */
    private fun importModel(uri: Uri) {
        val (name, size) = contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)
            ?.use { c -> if (c.moveToFirst()) c.getString(0) to c.getLong(1) else null } ?: ("model.task" to -1L)
        if (name.substringAfterLast('.', "").lowercase() !in MODEL_EXTS) {
            status.text = "Not a model file: $name (expected .task / .bin / .litertlm)"; return
        }
        val dir = modelDir()
        if (size > 0 && dir.usableSpace < size + 200_000_000L) {
            status.text = "Not enough free space for $name (%.1f GB needed).".format(size / 1e9); return
        }
        status.text = "Importing $name…"
        Thread {
            val part = File(dir, "$name.part")
            try {
                contentResolver.openInputStream(uri)!!.use { input ->
                    part.outputStream().use { out ->
                        val buf = ByteArray(1 shl 20)
                        var copied = 0L
                        var lastShown = 0L
                        while (true) {
                            val n = input.read(buf)
                            if (n < 0) break
                            out.write(buf, 0, n)
                            copied += n
                            if (copied - lastShown > 50_000_000L) {
                                lastShown = copied
                                val pct = if (size > 0) " (%d%%)".format(copied * 100 / size) else ""
                                ui { status.text = "Importing $name… %.0f MB$pct".format(copied / 1e6) }
                            }
                        }
                    }
                }
                val dest = File(dir, name)
                dest.delete()
                if (!part.renameTo(dest)) throw java.io.IOException("rename failed")
                ui {
                    refreshModels()
                    spinner.setSelection(models.indexOfFirst { it.name == name }.coerceAtLeast(0))
                    status.text = "Imported $name. You can delete the copy in Downloads. Tap Load."
                }
            } catch (t: Throwable) {
                part.delete()
                ui { status.text = "Import failed: ${t.message}" }
            }
        }.start()
    }

    private fun refreshModels() {
        models = listOf(modelDir(), File("/data/local/tmp/llm"))
            .flatMap { it.listFiles()?.toList() ?: emptyList() }
            .filter { it.extension.lowercase() in MODEL_EXTS }
            .sortedBy { it.length() }
        spinner.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item,
            models.map { "%s  (%.0f MB)".format(it.name, it.length() / 1e6) }.ifEmpty { listOf("No models found") })
    }

    private fun load() {
        val f = models.getOrNull(spinner.selectedItemPosition) ?: run { status.text = "No model selected."; return }
        val useGpu = gpu.isChecked
        status.text = "Loading ${f.name}…"
        exec.execute {
            engine?.close(); engine = null
            val before = metrics.snapshot()
            val t0 = SystemClock.elapsedRealtime()
            try {
                val e = MediaPipeEngine(this, f.absolutePath, useGpu)
                val ms = SystemClock.elapsedRealtime() - t0
                engine = e
                ui {
                    status.text = "Loaded ${e.description} in $ms ms"
                    stats.text = "before: ${before.short()}\nafter:  ${metrics.snapshot().short()}"
                }
                log("load", e.description, ms, -1, -1.0, -1, "", "")
            } catch (t: Throwable) {
                ui { status.text = "Load failed: ${t.message}" }
            }
        }
    }

    private fun unload() {
        exec.execute { engine?.close(); engine = null; ui { status.text = "Model unloaded (memory freed)." } }
    }

    private fun run(test: String) {
        exec.execute {
            val e = engine ?: run { ui { status.text = "Load a model first." }; return@execute }
            val fact = LabSession.lastPendulum?.let { FactSheet.pendulum(it) } ?: FactSheet.SAMPLE
            val userPrompt = when (test) {
                "explain_en" -> Prompts.explain(fact, hindi = false)
                "explain_hi" -> Prompts.explain(fact, hindi = true)
                "json_en" -> Prompts.decide(fact, hindiReason = false)
                else -> Prompts.decide(fact, hindiReason = true)
            }
            val prompt = if (template.isChecked) Prompts.gemmaChat(userPrompt) else userPrompt
            val promptTokens = runCatching { e.countTokens(prompt) }.getOrDefault(-1)
            val before = metrics.snapshot()
            ui { status.text = "Running $test… (prompt $promptTokens tokens)"; output.text = "" }

            val lock = Object()
            var finished = false
            val tStart = SystemClock.elapsedRealtime()
            var tFirst = 0L
            e.generate(prompt,
                onChunk = { chunk ->
                    if (tFirst == 0L) tFirst = SystemClock.elapsedRealtime()
                    ui { output.append(chunk) }
                },
                onDone = { full ->
                    val tEnd = SystemClock.elapsedRealtime()
                    val outTokens = runCatching { e.countTokens(full) }.getOrDefault(-1)
                    val ttft = if (tFirst > 0) tFirst - tStart else tEnd - tStart
                    val decodeSec = ((tEnd - (if (tFirst > 0) tFirst else tStart)) / 1000.0).coerceAtLeast(1e-3)
                    val tps = if (outTokens > 0) outTokens / decodeSec else -1.0
                    val after = metrics.snapshot()
                    var verdict = ""
                    if (test.startsWith("json")) {
                        val v = ToolCallValidator.validate(full, Decision.RepeatTrial(1, "Scripted fallback: repeat once to confirm."))
                        verdict = if (v.usedFallback) "JSON FAIL (${v.error}) → fallback ${v.decision}" else "JSON PASS → ${v.decision}"
                    }
                    ui {
                        status.text = "$test done"
                        stats.text = buildString {
                            appendLine("TTFT %d ms · decode %.1f tok/s · prompt %d tok · output %d tok".format(ttft, tps, promptTokens, outTokens))
                            appendLine("prefill ≈ %.0f tok/s".format(if (promptTokens > 0) promptTokens / (ttft / 1000.0) else 0.0))
                            if (verdict.isNotEmpty()) appendLine(verdict)
                            appendLine("before: ${before.short()}")
                            append("after:  ${after.short()}")
                        }
                    }
                    log(test, e.description, ttft, outTokens, tps, promptTokens, verdict, after.short())
                    synchronized(lock) { finished = true; lock.notifyAll() }
                },
                onError = { t ->
                    ui { status.text = "Error: ${t.message}" }
                    synchronized(lock) { finished = true; lock.notifyAll() }
                })
            // Keep the single executor busy until this generation ends, so "Run all" runs tests sequentially.
            val deadline = SystemClock.elapsedRealtime() + 300_000
            synchronized(lock) {
                while (!finished && SystemClock.elapsedRealtime() < deadline) lock.wait(1_000)
            }
        }
    }

    private fun log(test: String, model: String, ms: Long, outTok: Int, tps: Double, promptTok: Int, verdict: String, metricsStr: String) {
        val f = File(getExternalFilesDir(null), "bench_log.csv")
        if (!f.exists()) f.writeText("time,test,model,ms(load|ttft),prompt_tokens,output_tokens,tok_per_s,verdict,metrics\n")
        fun q(s: String) = "\"" + s.replace("\"", "'") + "\""
        f.appendText("${System.currentTimeMillis()},$test,${q(model)},$ms,$promptTok,$outTok,%.2f,${q(verdict)},${q(metricsStr)}\n".format(tps))
    }

    private fun ui(block: () -> Unit) = runOnUiThread(block)

    override fun onDestroy() {
        exec.execute { engine?.close(); engine = null }
        exec.shutdown()
        super.onDestroy()
    }
}
