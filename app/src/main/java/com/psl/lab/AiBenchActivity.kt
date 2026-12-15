package com.psl.lab

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.content.IntentFilter
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import android.os.BatteryManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.OpenableColumns
import android.text.InputType
import android.view.View
import android.view.WindowManager
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.ProgressBar
import android.widget.Spinner
import android.widget.TextView
import com.psl.lab.ai.AiSession
import com.psl.lab.ai.Decision
import com.psl.lab.ai.DownloadResult
import com.psl.lab.ai.Engines
import com.psl.lab.ai.FactSheet
import com.psl.lab.ai.GenOptions
import com.psl.lab.ai.LiteRtLmEngine
import com.psl.lab.ai.LlmEngine
import com.psl.lab.ai.ModelConfig
import com.psl.lab.ai.ModelDownloader
import com.psl.lab.ai.ModelSpec
import com.psl.lab.ai.Prompts
import com.psl.lab.ai.Runtime
import com.psl.lab.ai.ToolCallValidator
import com.psl.lab.ai.VerifyResult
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
        const val EXTRA_SETUP = "setup"
        const val PREF_TOKEN = "hf_token"
        const val PREF_MODEL_ID = "model_id"
        const val PREF_INFLIGHT = "inflight"
        val MODEL_EXTS = Runtime.EXTENSIONS
    }

    private val exec = Executors.newSingleThreadExecutor()
    private val uiHandler = Handler(Looper.getMainLooper())
    /** Shared with the experiment screens (one model in RAM for the whole app). */
    private val engine: LlmEngine? get() = AiSession.engine
    private lateinit var metrics: DeviceMetrics
    private lateinit var downloader: ModelDownloader
    private lateinit var config: ModelConfig
    private lateinit var configInfo: TextView
    private lateinit var runtimeInfo: TextView
    private lateinit var catalogSpinner: Spinner
    private lateinit var catalogInfo: TextView
    private lateinit var storageInfo: TextView
    private lateinit var tokenBox: EditText
    private lateinit var downloadBtn: Button
    private lateinit var retryBtn: Button
    private var userDeclined = false
    private lateinit var progress: ProgressBar
    @Volatile private var cancelled = false
    private var downloadThread: Thread? = null

    private lateinit var spinner: Spinner
    private lateinit var gpu: CheckBox
    private lateinit var template: CheckBox
    private lateinit var status: TextView
    private lateinit var output: TextView
    private lateinit var stats: TextView
    private var models: List<File> = emptyList()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        AiSession.watchMemory(this)
        metrics = DeviceMetrics(this)
        downloader = ModelDownloader(modelDir())
        val p = Ui.page(this, "AI helper")
        p.addView(Ui.text(this, "The AI downloads by itself the first time. After that it runs on your phone with no internet.", 14f, Ui.DIM))

        catalogSpinner = Spinner(this)
        catalogInfo = Ui.text(this, "", 13f, Ui.DIM)
        tokenBox = EditText(this).apply {
            hint = "Hugging Face read token (only for gated Gemma models)"
            setTextColor(Ui.FG); setHintTextColor(Ui.DIM); isSingleLine = true
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            setText(prefs().getString(PREF_TOKEN, ""))
        }
        downloadBtn = Ui.button(this, "⬇ Download") { userDeclined = false; startDownload() }
        retryBtn = Ui.button(this, "Try the download again") { userDeclined = false; startDownload() }.apply { visibility = View.GONE }
        progress = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply { max = 1000; visibility = View.GONE }
        p.addView(Ui.section(this, "Getting the AI ready"))
        status = Ui.text(this, "Checking…", 16f, Ui.ACCENT, bold = true); p.addView(status)
        p.addView(progress)
        p.addView(retryBtn)
        p.addView(Ui.section(this, "Turn it on"))
        spinner = Spinner(this).apply { visibility = View.GONE }
        p.addView(spinner)
        runtimeInfo = Ui.text(this, "", 13f, Ui.DIM).apply { visibility = View.GONE }
        p.addView(runtimeInfo)
        gpu = CheckBox(this).apply { text = "Use GPU backend"; setTextColor(Ui.FG); isChecked = true }
        template = CheckBox(this).apply {
            text = "Wrap prompt in Gemma chat template (MediaPipe only; LiteRT-LM applies the model's own template)"
            setTextColor(Ui.FG); isChecked = false
        }
        spinner.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) = onModelFileSelected()
            override fun onNothingSelected(parent: AdapterView<*>?) = Unit
        }
        p.addView(Ui.button(this, "Load AI") { load() })
        stats = Ui.text(this, "", 13f, Ui.WARN, mono = true); p.addView(stats)
        output = Ui.text(this, "", 15f); p.addView(output)

        p.addView(Ui.section(this, "Models on this phone"))
        storageInfo = Ui.text(this, "", 12f, mono = true); p.addView(storageInfo)
        p.addView(Ui.text(this, "Models on this phone are stored in a folder that Android hides from the Files app (Android 11+), so check them here. " +
            "A ✅ verified file means the download is complete.", 11f, Ui.DIM))

        val dev = Ui.collapsible(this, p, "Advanced and speed tests")
        dev.addView(Ui.text(this, "Choose or download a model", 14f, Ui.ACCENT, bold = true))
        dev.addView(catalogSpinner)
        dev.addView(catalogInfo)
        dev.addView(tokenBox)
        dev.addView(Ui.row(this, downloadBtn, Ui.button(this, "Cancel") { cancelDownload() }))
        configInfo = Ui.text(this, "", 11f, Ui.DIM); dev.addView(configInfo)
        dev.addView(Ui.text(this, "Check and manage models", 14f, Ui.ACCENT, bold = true))
        dev.addView(Ui.row(this,
            Ui.button(this, "Verify (SHA-256)") { verifySelected() },
            Ui.button(this, "Re-scan") { refreshModels() },
            Ui.button(this, "Delete") { deleteSelected() }))
        dev.addView(Ui.button(this, "📥 Import a model file from phone storage") { pickModel() })
        dev.addView(Ui.row(this, Ui.button(this, "Refresh") { refreshModels(); reloadConfig() }, Ui.button(this, "Unload") { unload() }))
        dev.addView(gpu)
        dev.addView(template)
        dev.addView(Ui.row(this, Ui.button(this, "Explain EN") { run("explain_en") }, Ui.button(this, "Explain HI") { run("explain_hi") }))
        dev.addView(Ui.row(this, Ui.button(this, "Decide JSON EN") { run("json_en") }, Ui.button(this, "Decide JSON HI") { run("json_hi") }))
        dev.addView(Ui.button(this, "Run all 4 tests") { listOf("explain_en", "explain_hi", "json_en", "json_hi").forEach { run(it) } })
        loadConfig()
        refreshModels()
        setupCatalog()
        checkPreviousCrash()
    }

    // ---------------- crash guard: a native crash in the runtime kills the app, so remember what was running ----------------

    private var crashedFile: String? = null

    private fun markInFlight(what: String?) {
        prefs().edit().apply { if (what == null) remove(PREF_INFLIGHT) else putString(PREF_INFLIGHT, what) }.commit()
    }

    private fun checkPreviousCrash() {
        val v = prefs().getString(PREF_INFLIGHT, null) ?: return
        markInFlight(null)
        val (phase, file, backend) = (v.split('|') + listOf("", "", "")).take(3)
        crashedFile = file
        if (models.any { it.name == file }) selectModel(file)
        gpu.isChecked = false
        status.text = "⚠ The app closed unexpectedly last time while ${if (phase == "load") "loading" else "running"} $file on $backend. " +
            "GPU is now off: try CPU, or pick a smaller model."
        status.setTextColor(Ui.WARN)
    }

    // ---------------- model list (assets/models.json, or an override on the phone) ----------------

    private fun configOverride() = File(getExternalFilesDir(null), ModelConfig.FILE_NAME)

    private fun loadConfig() {
        config = ModelConfig.load({ assets.open(ModelConfig.FILE_NAME).bufferedReader().use { it.readText() } }, configOverride())
        configInfo.text = buildString {
            append("Model list: ")
            append(if (config.source == "built-in") "built-in (assets/models.json)" else config.source)
            append(" · ${config.models.size} models")
            config.warning?.let { append("\n⚠ $it") }
        }
        configInfo.setTextColor(if (config.warning != null) Ui.WARN else Ui.DIM)
    }

    private fun reloadConfig() {
        loadConfig()
        setupCatalog()
    }

    /** Shows which runtime will open the chosen file and applies the backend / template the config asks for. */
    private fun onModelFileSelected() {
        val f = models.getOrNull(spinner.selectedItemPosition) ?: run { runtimeInfo.text = ""; return }
        val rt = Runtime.forFileName(f.name)
        val spec = config.byFileName(f.name)
        if (spec != null) {
            gpu.isChecked = spec.backend == "gpu"
            template.isChecked = spec.chatTemplate == "gemma"
        }
        if (f.name == crashedFile) gpu.isChecked = false
        template.isEnabled = rt == Runtime.MEDIAPIPE
        if (rt != Runtime.MEDIAPIPE) template.isChecked = false
        runtimeInfo.text = "Runtime: ${rt?.label ?: "unknown"}" + (spec?.let { " · ${it.title}" } ?: " · not in model list")
    }

    // ---------------- in-app model download ----------------

    private fun prefs() = getSharedPreferences("psl", MODE_PRIVATE)

    private fun setupCatalog() {
        val all = config.models
        catalogSpinner.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item,
            all.map { "%s (%s, %s)".format(it.title, it.runtime?.label ?: "?", if (it.approxBytes > 0) "%.0f MB".format(it.approxBytes / 1e6) else "size ?") })
        val chosen = config.byId(prefs().getString(PREF_MODEL_ID, null)) ?: config.default
        catalogSpinner.setSelection(all.indexOf(chosen).coerceAtLeast(0))
        catalogSpinner.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                prefs().edit().putString(PREF_MODEL_ID, selectedSpec().id).apply()
                updateCatalogInfo()
                downloader.installed(selectedSpec())?.let { selectModel(it.name) }
            }
            override fun onNothingSelected(parent: AdapterView<*>?) = Unit
        }
        updateCatalogInfo()
        downloader.installed(selectedSpec())?.let { selectModel(it.name) }
        if (all.none { downloader.installed(it) != null } && models.isEmpty()) {
            status.text = "The AI is not on this phone yet."
        } else if (downloadThread == null) status.text = "✅ The AI is on this phone."
    }

    private fun selectedSpec(): ModelSpec = config.models[catalogSpinner.selectedItemPosition.coerceIn(0, config.models.size - 1)]

    private fun updateCatalogInfo() {
        val s = selectedSpec()
        val state = when {
            downloader.installed(s) != null -> "✅ On this phone — no download needed."
            downloader.partialBytes(s) > 0 -> "⏸ Partly downloaded (%.0f MB) — Download will resume.".format(downloader.partialBytes(s) / 1e6)
            else -> "Not downloaded."
        }
        catalogInfo.text = "$state\nRuntime: ${s.runtime?.label ?: "?"} · ${s.backend.uppercase()} · ${s.note}" + if (s.gated) "\nAccept licence at ${s.pageUrl}" else ""
        tokenBox.visibility = if (s.gated) View.VISIBLE else View.GONE
        downloadBtn.isEnabled = downloadThread == null
        retryBtn.visibility = if (downloadThread == null && downloader.installed(s) == null) View.VISIBLE else View.GONE
    }

    override fun onResume() {
        super.onResume()
        // Download on its own when no model is on the phone; the student never has to press Download.
        val s = selectedSpec()
        if (!userDeclined && intent.getBooleanExtra(EXTRA_SETUP, false) && downloadThread == null && downloader.installed(s) == null) {
            if (s.gated && tokenBox.text.isBlank()) {
                status.text = "${s.title} needs a Hugging Face token. Open Advanced to add it, or switch to an open model."
            } else startDownload()
        }
    }

    /** Pre-flight checks that need Android APIs; the downloader itself re-checks storage and verifies the file. */
    private fun startDownload() {
        if (downloadThread != null) { status.text = "A download is already running."; return }
        val spec = selectedSpec()
        downloader.installed(spec)?.let {
            status.text = "${spec.fileName} is already on this phone. Skipping download."
            selectModel(it.name); return
        }
        val token = tokenBox.text.toString().trim()
        if (spec.gated && token.isEmpty()) {
            status.text = "${spec.title} is gated: accept the licence at ${spec.pageUrl}, then paste a read token (huggingface.co/settings/tokens)."
            return
        }
        val cm = getSystemService(ConnectivityManager::class.java)
        val caps = cm?.getNetworkCapabilities(cm.activeNetwork)
        if (caps == null || !caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)) {
            status.text = "No internet connection. Turn on Wi-Fi or mobile data for this one-time download."
            return
        }
        val remaining = spec.approxBytes - downloader.partialBytes(spec)
        val warnings = mutableListOf<String>()
        if (cm.isActiveNetworkMetered) warnings += "You are on mobile data / a metered network: about %.0f MB will be used.".format(remaining / 1e6)
        val battery = registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val level = battery?.let { it.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) * 100 / it.getIntExtra(BatteryManager.EXTRA_SCALE, 100).coerceAtLeast(1) } ?: -1
        val plugged = (battery?.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) ?: 0) != 0
        if (level in 0..19 && !plugged) warnings += "Battery is at $level% — plug in the charger."
        if (warnings.isEmpty()) { runDownload(spec, token); return }
        AlertDialog.Builder(this)
            .setTitle("Download ${spec.title}?")
            .setMessage(warnings.joinToString("\n\n"))
            .setPositiveButton("Download anyway") { _, _ -> runDownload(spec, token) }
            .setNegativeButton("Not now") { _, _ -> userDeclined = true; status.text = "Waiting. Tap “Try the download again” when ready." }
            .show()
    }

    private fun runDownload(spec: ModelSpec, token: String) {
        if (spec.gated) prefs().edit().putString(PREF_TOKEN, token).apply()
        cancelled = false
        progress.visibility = View.VISIBLE
        progress.progress = 0
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        status.text = "Connecting… keep the app open."
        val t = Thread {
            val r = downloader.download(spec, token.takeIf { spec.gated },
                onProgress = { done, total ->
                    ui {
                        if (total > 0) progress.progress = (done * 1000 / total).toInt()
                        status.text = if (total > 0) "Downloading %.0f / %.0f MB (%d%%)".format(done / 1e6, total / 1e6, done * 100 / total)
                        else "Downloading %.0f MB".format(done / 1e6)
                        if (total in 1..done) status.text = "Verifying checksum…"
                    }
                },
                isCancelled = { cancelled })
            ui {
                downloadThread = null
                window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                progress.visibility = View.GONE
                when (r) {
                    is DownloadResult.Ready -> {
                        refreshModels(); selectModel(r.file.name)
                        status.text = if (r.alreadyPresent) "AI is on this phone and ready."
                        else "✅ AI downloaded and checked. You can go offline now."
                        if (intent.getBooleanExtra(EXTRA_SETUP, false)) finish()
                    }
                    is DownloadResult.Failed -> status.text = "❌ ${r.reason}"
                    DownloadResult.Cancelled -> status.text = "Download paused."
                }
                updateCatalogInfo()
            }
        }
        downloadThread = t
        updateCatalogInfo()
        t.start()
    }

    private fun cancelDownload() {
        if (downloadThread == null) status.text = "No download running." else { cancelled = true; userDeclined = true }
    }

    private fun deleteSelected() {
        val spec = selectedSpec()
        if (downloadThread != null) { status.text = "Cancel the download first."; return }
        AlertDialog.Builder(this)
            .setMessage("Delete ${spec.fileName} (and any partial download) from this phone?")
            .setPositiveButton("Delete") { _, _ ->
                exec.execute {
                    if (engine?.description?.contains(spec.fileName) == true) AiSession.unloadBlocking()
                    downloader.delete(spec)
                    ui { refreshModels(); updateCatalogInfo(); status.text = "Deleted ${spec.fileName}." }
                }
            }
            .setNegativeButton("Keep", null)
            .show()
    }

    private fun selectModel(name: String) {
        spinner.setSelection(models.indexOfFirst { it.name == name }.coerceAtLeast(0))
        onModelFileSelected()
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
        onModelFileSelected()
        renderInventory()
    }

    /** The "Models on this phone" panel: where models are stored and the state of every file there. */
    private fun renderInventory() {
        val dir = modelDir()
        val inv = downloader.inventory(config.models)
        storageInfo.text = buildString {
            appendLine("Folder: ${dir.absolutePath}")
            appendLine("Free space: %.1f GB".format(dir.usableSpace / 1e9))
            if (inv.isEmpty()) appendLine("No model files yet.")
            inv.forEach { m ->
                appendLine("${m.file.name}")
                appendLine("  %.1f MB · ${m.state.label}".format(m.bytes / 1e6))
            }
            append("Kept when the app is updated. On uninstall Android asks whether to keep app data: choose Keep to avoid downloading again.")
        }
    }

    private fun verifySelected() {
        if (downloadThread != null) { status.text = "Wait for the current download or check to finish."; return }
        val spec = selectedSpec()
        if (!downloader.fileFor(spec).isFile) { status.text = "${spec.fileName} isn't on this phone yet."; return }
        cancelled = false
        status.text = "Verifying ${spec.fileName}…"
        val t = Thread {
            val r = downloader.verify(spec,
                onProgress = { done, total -> ui { if (total > 0) status.text = "Verifying ${spec.fileName}… %d%%".format(done * 100 / total) } },
                isCancelled = { cancelled })
            ui {
                downloadThread = null
                status.text = when (r) {
                    is VerifyResult.Verified -> "✅ ${spec.fileName} is intact (SHA-256 ${r.sha256.take(12)}…)."
                    is VerifyResult.Mismatch -> "❌ ${spec.fileName} is corrupted (SHA-256 ${r.actual.take(12)}…, expected ${r.expected.take(12)}…). Delete it and download again."
                    is VerifyResult.NoReference -> "SHA-256 is ${r.actual.take(16)}…, but there's no reference hash for this model. Add \"sha256\" to models.json to check it."
                    is VerifyResult.WrongSize -> "⚠ ${spec.fileName} is %.1f MB, expected %.1f MB: incomplete or a different file.".format(r.have / 1e6, r.expected / 1e6)
                    VerifyResult.Missing -> "${spec.fileName} isn't on this phone."
                    VerifyResult.Cancelled -> "Check cancelled."
                }
                renderInventory(); updateCatalogInfo()
            }
        }
        downloadThread = t
        t.start()
    }

    private fun load() {
        val f = models.getOrNull(spinner.selectedItemPosition) ?: run { status.text = "No model selected."; return }
        downloader.loadBlocker(f, config.byFileName(f.name))?.let { status.text = "⛔ $it"; return }
        val useGpu = gpu.isChecked
        val wrapGemma = template.isChecked
        val rt = Runtime.forFileName(f.name)
        status.text = "Loading ${f.name} with ${rt?.label}…" +
            if (rt == Runtime.LITERT_LM && useGpu) "\nFirst GPU load compiles programs (can take ~1 min); later loads are faster." else ""
        exec.execute { AiSession.exclusiveLoad {
            AiSession.unloadBlocking()
            val before = metrics.snapshot()
            val t0 = SystemClock.elapsedRealtime()
            markInFlight("load|${f.name}|${if (useGpu) "GPU" else "CPU"}")
            try {
                val e = Engines.open(this, f, useGpu, config.byFileName(f.name))
                val ms = SystemClock.elapsedRealtime() - t0
                ui { status.text = "Loaded in $ms ms. Warming up…" }
                val warm = Engines.warmUp(e)
                markInFlight(null)
                AiSession.install(e, wrapGemma && e !is LiteRtLmEngine)
                ui {
                    status.setTextColor(Ui.ACCENT)
                    status.text = "Loaded ${e.description} in $ms ms" +
                        if (warm >= 0) " · warm-up $warm ms (first answer won't pay it)" else ""
                    stats.text = "before: ${before.short()}\nafter:  ${metrics.snapshot().short()}"
                }
                log("load", e.description, ms, -1, -1.0, -1, "warm-up $warm ms", "")
            } catch (t: Throwable) {
                markInFlight(null)
                ui { status.text = "Load failed: ${t.message}" + if (useGpu) "\nTry again with GPU unticked (CPU)." else "" }
            }
        } }
    }

    private fun unload() {
        exec.execute { AiSession.unloadBlocking(); ui { status.text = "Model unloaded (memory freed)." } }
    }

    private fun run(test: String) {
        exec.execute {
            val e = AiSession.acquire() ?: run { ui { status.text = "Load a model first." }; return@execute }
            try {
            val fact = LabSession.lastPendulum?.let { FactSheet.pendulum(it) } ?: FactSheet.SAMPLE
            val userPrompt = when (test) {
                "explain_en" -> Prompts.explain(fact, hindi = false)
                "explain_hi" -> Prompts.explain(fact, hindi = true)
                "json_en" -> Prompts.decide(fact, hindiReason = false)
                else -> Prompts.decide(fact, hindiReason = true)
            }
            val useTemplate = template.isChecked && e !is LiteRtLmEngine
            val prompt = if (useTemplate) Prompts.gemmaChat(userPrompt) else userPrompt
            val options = if (test.startsWith("json")) GenOptions.DECIDE else GenOptions.EXPLAIN
            val promptTokens = runCatching { e.countTokens(prompt) }.getOrDefault(-1)
            val before = metrics.snapshot()
            ui { status.text = "Running $test…" + if (promptTokens > 0) " (prompt $promptTokens tokens)" else ""; output.text = "" }

            val lock = Object()
            var finished = false
            val tStart = SystemClock.elapsedRealtime()
            var tFirst = 0L
            // Tokens arrive every few ms; repainting the TextView ~15×/s is smooth and leaves the CPU to the model.
            val pending = StringBuilder()
            var flushPosted = false
            fun flush() = synchronized(pending) { output.append(pending); pending.setLength(0); flushPosted = false }
            markInFlight("run|${e.description.substringAfterLast(" · ")}|${e.description.substringBefore(" · ")}")
            e.generate(prompt,
                onChunk = { chunk ->
                    if (tFirst == 0L) tFirst = SystemClock.elapsedRealtime()
                    synchronized(pending) {
                        pending.append(chunk)
                        if (!flushPosted) { flushPosted = true; uiHandler.postDelayed({ flush() }, 66) }
                    }
                },
                onDone = { full ->
                    markInFlight(null)
                    val tEnd = SystemClock.elapsedRealtime()
                    val usage = e.lastUsage()
                    val promptTokens = if (promptTokens > 0) promptTokens else usage?.prompt ?: -1
                    val outTokens = usage?.output ?: runCatching { e.countTokens(full) }.getOrDefault(-1)
                    val ttft = usage?.ttftSec?.takeIf { it > 0 }?.let { (it * 1000).toLong() }
                        ?: if (tFirst > 0) tFirst - tStart else tEnd - tStart
                    val decodeSec = ((tEnd - (if (tFirst > 0) tFirst else tStart)) / 1000.0).coerceAtLeast(1e-3)
                    val tps = usage?.decodeTokensPerSec?.takeIf { it > 0 } ?: if (outTokens > 0) outTokens / decodeSec else -1.0
                    val prefill = usage?.prefillTokensPerSec?.takeIf { it > 0 }
                        ?: if (promptTokens > 0) promptTokens / (ttft / 1000.0) else 0.0
                    val after = metrics.snapshot()
                    var verdict = ""
                    if (test.startsWith("json")) {
                        val v = ToolCallValidator.validate(full, Decision.RepeatTrial(1, "Scripted fallback: repeat once to confirm."))
                        verdict = if (v.usedFallback) "JSON FAIL (${v.error}) → fallback ${v.decision}" else "JSON PASS → ${v.decision}"
                    }
                    ui {
                        flush()
                        if (output.text.toString().trim() != full) output.text = full // thinking removed
                        status.text = "$test done" + (usage?.stoppedEarly?.let { " · stopped early ($it) to save time" } ?: "")
                        stats.text = buildString {
                            appendLine("TTFT %d ms · decode %.1f tok/s · prompt %d tok · output %d tok".format(ttft, tps, promptTokens, outTokens))
                            appendLine("prefill %.0f tok/s · total %.1f s".format(prefill, (tEnd - tStart) / 1000.0) +
                                if (usage?.decodeTokensPerSec?.let { it > 0 } == true) " (runtime counters)" else " (measured)")
                            if (verdict.isNotEmpty()) appendLine(verdict)
                            appendLine("before: ${before.short()}")
                            append("after:  ${after.short()}")
                        }
                    }
                    log(test, e.description, ttft, outTokens, tps, promptTokens, verdict, after.short())
                    synchronized(lock) { finished = true; lock.notifyAll() }
                },
                onError = { t ->
                    markInFlight(null)
                    ui { flush(); status.text = "Error: ${t.message}" }
                    synchronized(lock) { finished = true; lock.notifyAll() }
                },
                options = options)
            // Keep the single executor busy until this generation ends, so "Run all" runs tests sequentially.
            val deadline = SystemClock.elapsedRealtime() + 300_000
            synchronized(lock) {
                while (!finished && SystemClock.elapsedRealtime() < deadline) lock.wait(1_000)
            }
            } finally {
                AiSession.release()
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
        cancelled = true // the .part file is kept, so the next Download resumes
        markInFlight(null) // leaving normally is not a crash
        // The model stays loaded for the experiment screens (lab record notes); AiSession frees it in the background.
        exec.shutdown()
        super.onDestroy()
    }
}
