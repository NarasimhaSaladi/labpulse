package com.psl.lab.ai

import android.content.Context
import com.google.ai.edge.litertlm.Backend
import com.google.ai.edge.litertlm.Conversation
import com.google.ai.edge.litertlm.ConversationConfig
import com.google.ai.edge.litertlm.Engine
import com.google.ai.edge.litertlm.EngineConfig
import com.google.ai.edge.litertlm.ExperimentalApi
import com.google.ai.edge.litertlm.ExperimentalFlags
import com.google.ai.edge.litertlm.Message
import com.google.ai.edge.litertlm.MessageCallback
import com.google.ai.edge.litertlm.SamplerConfig
import com.google.ai.edge.litertlm.ThinkingConfig
import android.util.Log
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * Google LiteRT-LM runtime for .litertlm models (Qwen 3.5, Gemma 3n…).
 * The model's own chat template is applied by the runtime, so prompts are passed as plain user text.
 *
 * Efficiency:
 *  - KV cache sized for our short prompts ([EngineSettings.contextTokens]) instead of the model maximum
 *  - CPU uses only the fast cores; compiled GPU programs are cached in cacheDir (faster 2nd load)
 *  - per request: output-token cap, thinking off, greedy decoding for JSON, early stop (see [StreamGuard])
 *  - real prefill/decode speeds come from the runtime's own benchmark counters
 * If an engine can't be built (GPU driver, memory, context size), it tries the next safer option and says so.
 */
@OptIn(ExperimentalApi::class) // benchmark counters (ExperimentalFlags / getBenchmarkInfo)
class LiteRtLmEngine(context: Context, modelPath: String, useGpu: Boolean, settings: EngineSettings = EngineSettings()) : LlmEngine {
    private val engine: Engine
    override val description: String
    private var conversation: Conversation? = null
    @Volatile private var usage: TokenUsage? = null
    @Volatile private var current: StreamGuard? = null
    /** Counted down when the runtime has really finished the last request (it may still run briefly after a cancel). */
    @Volatile private var idle = CountDownLatch(0)

    init {
        runCatching { ExperimentalFlags.enableBenchmark = true }
        val cacheDir = context.cacheDir.path
        val name = modelPath.substringAfterLast('/')
        val threads = settings.cpuThreads ?: CpuInfo.recommendedThreads()
        // Most efficient first; each fallback is safer. null context = the model's built-in maximum.
        val attempts = buildList {
            if (useGpu) { add(true to settings.contextTokens); add(true to null) }
            add(false to settings.contextTokens); add(false to null)
        }
        var built: Engine? = null
        var used = attempts.first()
        var firstError: Throwable? = null
        for (a in attempts) {
            try {
                built = build(modelPath, a.first, a.second, threads, cacheDir); used = a; break
            } catch (t: Throwable) {
                if (firstError == null) firstError = t
            }
        }
        engine = built ?: throw firstError!!
        val backend = if (used.first) "GPU" else "CPU${threads?.let { " ×$it" } ?: ""}"
        val ctx = used.second?.let { "ctx $it" } ?: "ctx model max"
        val note = if (used != attempts.first()) " (fallback: ${firstError?.message?.take(70)})" else ""
        description = "LiteRT-LM $backend · $ctx$note · $name"
    }

    private fun build(path: String, gpu: Boolean, maxTokens: Int?, threads: Int?, cacheDir: String): Engine {
        val e = Engine(
            EngineConfig(
                modelPath = path,
                backend = if (gpu) Backend.GPU() else Backend.CPU(threadCount = threads),
                maxNumTokens = maxTokens,
                cacheDir = cacheDir,
            ),
        )
        try {
            e.initialize()
        } catch (t: Throwable) {
            runCatching { e.close() }
            throw t
        }
        return e
    }

    private fun newConversation(options: GenOptions): Conversation = try {
        engine.createConversation(
            ConversationConfig(
                samplerConfig = if (options.greedy) SamplerConfig(topK = 1, topP = 1.0, temperature = 1.0, seed = 0) else null,
                maxOutputToken = options.maxOutputTokens,
                thinkingConfig = ThinkingConfig(enableThinking = options.thinking),
            ),
        )
    } catch (t: Throwable) {
        engine.createConversation() // model doesn't accept these settings: StreamGuard still enforces the limits
    }

    override fun generate(
        prompt: String,
        onChunk: (String) -> Unit,
        onDone: (String) -> Unit,
        onError: (Throwable) -> Unit,
        options: GenOptions,
    ) {
        if (!quiet(15_000)) { onError(IllegalStateException(BUSY)); return }
        usage = null
        // Each run gets a fresh conversation, so tests don't carry earlier context.
        runCatching { conversation?.close() }
        val conv = try {
            newConversation(options).also { conversation = it }
        } catch (t: Throwable) {
            onError(t); return
        }
        val running = CountDownLatch(1).also { idle = it }
        lateinit var guard: StreamGuard
        guard = StreamGuard(options, onChunk,
            onDone = { text -> usage = readUsage(conv, guard); onDone(text) },
            onError = onError,
            cancel = { conv.cancelProcess() })
        current = guard
        try {
            @Suppress("DEPRECATION")
            conv.sendMessageAsync(prompt, object : MessageCallback {
                override fun onMessage(message: Message) = guard.chunk(message.toString())
                override fun onDone() { guard.runtimeEnded(); running.countDown(); guard.done() }
                override fun onError(throwable: Throwable) { guard.runtimeEnded(); running.countDown(); guard.error(throwable) }
            })
        } catch (t: Throwable) {
            guard.runtimeEnded()
            running.countDown()
            guard.error(t)
        }
    }

    private fun readUsage(conv: Conversation, guard: StreamGuard): TokenUsage {
        val b = runCatching { conv.getBenchmarkInfo() }.getOrNull()
        return if (b != null && b.lastDecodeTokenCount > 0) TokenUsage(
            prompt = b.lastPrefillTokenCount,
            output = if (guard.stoppedEarly != null) guard.chunks else b.lastDecodeTokenCount,
            prefillTokensPerSec = b.lastPrefillTokensPerSecond,
            decodeTokensPerSec = b.lastDecodeTokensPerSecond,
            ttftSec = b.timeToFirstTokenInSecond,
            stoppedEarly = guard.stoppedEarly,
        ) else {
            val total = runCatching { conv.getTokenCount() }.getOrDefault(-1)
            TokenUsage(prompt = if (total > guard.chunks) total - guard.chunks else -1, output = guard.chunks,
                stoppedEarly = guard.stoppedEarly)
        }
    }

    /** LiteRT-LM has no standalone tokenizer call; counts come from [lastUsage] after a run. */
    override fun countTokens(text: String): Int = -1

    override fun lastUsage(): TokenUsage? = usage

    /** True once the runtime and any early-stop cancel are finished, so native memory can be freed safely. */
    private fun quiet(ms: Long): Boolean =
        idle.await(ms, TimeUnit.MILLISECONDS) && (current?.awaitCancel(ms) ?: true)

    override fun close() {
        if (!quiet(15_000)) {
            runCatching { conversation?.cancelProcess() }
            // Freeing a conversation the runtime is still decoding into crashes natively; leaking it is the lesser evil.
            if (!quiet(30_000)) { Log.w(TAG, "runtime still busy; not freeing native engine"); return }
        }
        runCatching { conversation?.close() }
        conversation = null
        engine.close()
    }

    private companion object { const val TAG = "LiteRtLmEngine" }
}
