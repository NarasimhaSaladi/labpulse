package com.psl.lab.ai

import android.content.ComponentCallbacks2
import android.content.Context
import android.content.res.Configuration
import java.io.File
import java.util.concurrent.Executors

/**
 * One on-device model for the whole app, so a model loaded in the AI bench is reused by the experiment
 * screens (and the other way round). Loading a 2B model takes 10-60 s and ~2 GB of RAM, so we never hold two.
 *
 * Thread safety (several screens and the memory callback touch the same native model):
 *  - code that uses the engine wraps the use in [acquire] / [release]; a model is closed only when no one uses it
 *  - loads run one at a time ([exclusiveLoad]), and [install] closes whatever model was there before
 */
object AiSession {
    private val lock = Object()
    private val loadLock = Object()
    private var users = 0
    private var current: LlmEngine? = null

    val engine: LlmEngine? get() = synchronized(lock) { current }

    /** MediaPipe Gemma .task files need the prompt wrapped in Gemma turns; LiteRT-LM applies the model's own template. */
    @Volatile var gemmaTemplate = false

    fun wrap(prompt: String) = if (gemmaTemplate) Prompts.gemmaChat(prompt) else prompt

    private val closer = Executors.newSingleThreadExecutor { r -> Thread(r, "ai-close") }
    @Volatile private var watching = false

    /** Same crash marker the AI bench reads on start ("load|file|GPU"), so a native crash is reported next time. */
    const val PREFS = "psl"
    const val PREF_INFLIGHT = "inflight"
    /** A use longer than this is treated as stuck; the engine's own close() then cancels and waits safely. */
    private const val MAX_USE_WAIT_MS = 180_000L

    /** The loaded engine, marked as in use until [release]; null when no model is loaded. */
    fun acquire(): LlmEngine? = synchronized(lock) { current?.also { users++ } }

    fun release() = synchronized(lock) { if (users > 0) users--; lock.notifyAll() }

    /** Makes [e] the shared engine; any previous engine is closed once nobody is using it. */
    fun install(e: LlmEngine, gemma: Boolean) {
        val old = synchronized(lock) { current.also { current = e; gemmaTemplate = gemma } }
        if (old != null && old !== e) closer.execute { closeWhenIdle(old) }
    }

    /** Runs [block] while no other load can run (two loads at once would hold two models in RAM). */
    fun <T> exclusiveLoad(block: () -> T): T = synchronized(loadLock) { block() }

    /** Frees the model and waits until it is closed (call off the main thread, e.g. before loading another). */
    fun unloadBlocking() {
        val e = synchronized(lock) { current.also { current = null } } ?: return
        closeWhenIdle(e)
    }

    /** Frees the model in the background. */
    fun unload() {
        val e = synchronized(lock) { current.also { current = null } } ?: return
        closer.execute { closeWhenIdle(e) }
    }

    private fun closeWhenIdle(e: LlmEngine) {
        val deadline = System.currentTimeMillis() + MAX_USE_WAIT_MS
        synchronized(lock) {
            while (users > 0 && System.currentTimeMillis() < deadline) lock.wait(500)
        }
        runCatching { e.close() }
    }

    fun config(context: Context): ModelConfig = ModelConfig.load(
        { context.assets.open(ModelConfig.FILE_NAME).bufferedReader().use { it.readText() } },
        File(context.getExternalFilesDir(null), ModelConfig.FILE_NAME),
    )

    fun downloader(context: Context) = ModelDownloader(File(context.getExternalFilesDir(null), "models"))

    /** A downloaded, usable model: the default one if present, otherwise the first usable one in list order. */
    fun readyModel(context: Context): Pair<File, ModelSpec>? {
        val cfg = config(context)
        val dl = downloader(context)
        val order = listOfNotNull(cfg.default) + cfg.models.filter { it != cfg.default }
        for (spec in order) {
            val f = dl.installed(spec) ?: continue
            if (dl.loadBlocker(f, spec) == null) return f to spec
        }
        return null
    }

    /** Loads [model] with its configured backend (blocking: call from a background thread), replacing any loaded engine. */
    fun load(context: Context, model: Pair<File, ModelSpec>): LlmEngine = exclusiveLoad {
        val (file, spec) = model
        val gpu = spec.backend == "gpu"
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        unloadBlocking()
        prefs.edit().putString(PREF_INFLIGHT, "load|${file.name}|${if (gpu) "GPU" else "CPU"}").commit()
        try {
            val e = Engines.open(context, file, gpu, spec)
            Engines.warmUp(e)
            install(e, spec.chatTemplate == "gemma" && e !is LiteRtLmEngine)
            e
        } finally {
            prefs.edit().remove(PREF_INFLIGHT).commit()
        }
    }

    /** Frees the model when LabPulse goes to the background, so Android doesn't kill the whole app for RAM. */
    fun watchMemory(context: Context) {
        if (watching) return
        watching = true
        context.applicationContext.registerComponentCallbacks(object : ComponentCallbacks2 {
            override fun onTrimMemory(level: Int) {
                @Suppress("DEPRECATION")
                if (level >= ComponentCallbacks2.TRIM_MEMORY_BACKGROUND) unload()
            }
            override fun onConfigurationChanged(newConfig: Configuration) = Unit
            @Deprecated("Deprecated in Java") override fun onLowMemory() = unload()
        })
    }
}
