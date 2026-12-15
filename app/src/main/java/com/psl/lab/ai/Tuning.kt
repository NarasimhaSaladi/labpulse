package com.psl.lab.ai

import java.io.File
import java.util.concurrent.atomic.AtomicBoolean

internal const val BUSY = "The model is still finishing the previous answer. Try again in a moment."

/**
 * Per-request decoding settings. On a phone, every generated token costs ~20-60 ms and battery,
 * so the cheapest optimisation is not generating tokens we don't need.
 */
data class GenOptions(
    /** Hard cap on generated tokens (counted as streamed chunks; the runtime limit is also set where supported). */
    val maxOutputTokens: Int = 320,
    /** Always pick the most likely token: repeatable output, best for JSON decisions. */
    val greedy: Boolean = false,
    /** Stop the model as soon as one complete {...} object has streamed (the decision is all we need). */
    val stopAfterJson: Boolean = false,
    /** Qwen 3.x can "think" for hundreds of tokens first; off = answer straight away. */
    val thinking: Boolean = false,
) {
    companion object {
        /** Guiding question + ≤3 sentences; Hindi (Devanagari) needs ~2-3x the tokens of English. */
        val EXPLAIN = GenOptions(maxOutputTokens = 320)
        /** {"tool":"repeat_trial","args":{"n":3,"reason":"…"}} is ~40-70 tokens. */
        val DECIDE = GenOptions(maxOutputTokens = 120, greedy = true, stopAfterJson = true)
        /** Lab-record notes JSON: summary + 1-3 error sources + improvement; ~120 tokens English, ~300 Hindi. */
        val RECORD = GenOptions(maxOutputTokens = 420, greedy = true, stopAfterJson = true)
        val WARM_UP = GenOptions(maxOutputTokens = 1, greedy = true)
    }
}

/** Removes <think>…</think> reasoning (and an unfinished <think> block) so only the answer is shown / validated. */
object Thinking {
    private val closed = Regex("(?s)<think>.*?</think>")
    fun strip(text: String): String {
        val t = closed.replace(text, "")
        val open = t.indexOf("<think>")
        return (if (open >= 0) t.substring(0, open) else t).trim()
    }
}

/**
 * Wraps one streaming generation for both runtimes:
 *  - enforces [GenOptions.maxOutputTokens] and [GenOptions.stopAfterJson] by cancelling the runtime early
 *  - guarantees exactly one of onDone / onError, even if the runtime reports again after a cancel
 * Plain JVM code so it is unit-tested without a phone.
 */
class StreamGuard(
    private val options: GenOptions,
    private val onChunk: (String) -> Unit,
    private val onDone: (String) -> Unit,
    private val onError: (Throwable) -> Unit,
    private val cancel: () -> Unit,
) {
    private val text = StringBuilder()
    private val finished = AtomicBoolean(false)
    private val cancelStarted = AtomicBoolean(false)
    private val cancelFinished = java.util.concurrent.CountDownLatch(1)
    @Volatile private var runtimeEnded = false
    @Volatile var chunks = 0; private set
    /** Why we stopped the model early ("json complete", "token limit"), or null if it stopped by itself. */
    @Volatile var stoppedEarly: String? = null; private set
    val isFinished get() = finished.get()

    /** Engines call this from the runtime's own done/error callback, before [done]/[error]. */
    fun runtimeEnded() { runtimeEnded = true }

    /**
     * Waits until no cancel call can still touch the native session. Engines must call this before closing
     * the conversation/session, otherwise a late cancel could hit freed native memory.
     */
    fun awaitCancel(timeoutMs: Long): Boolean =
        !cancelStarted.get() || cancelFinished.await(timeoutMs, java.util.concurrent.TimeUnit.MILLISECONDS)

    fun chunk(s: String) {
        if (finished.get() || s.isEmpty()) return
        text.append(s)
        chunks++
        onChunk(s)
        val reason = when {
            options.stopAfterJson && s.contains('}') &&
                ToolCallValidator.extractJsonObject(Thinking.strip(text.toString())) != null -> "json complete"
            chunks >= options.maxOutputTokens -> "token limit"
            else -> null
        }
        if (reason != null) {
            stoppedEarly = reason
            cancelStarted.set(true)
            // Cancel off the runtime's callback thread: some runtimes must not be re-entered from their own callback.
            Thread({
                try { if (!runtimeEnded) runCatching(cancel) } finally { cancelFinished.countDown() }
            }, "llm-cancel").start()
            finish()
        }
    }

    fun done() = finish()

    fun error(t: Throwable) {
        if (stoppedEarly != null) { finish(); return } // the runtime reporting our own cancel is not a failure
        if (finished.compareAndSet(false, true)) onError(t)
    }

    private fun finish() {
        if (finished.compareAndSet(false, true)) onDone(Thinking.strip(text.toString()))
    }
}

/** Picks CPU threads for LLM decoding: the fast cores only, 2-4 threads (more threads fight over memory bandwidth). */
object CpuInfo {
    fun pickThreads(maxFreqsKhz: List<Long>): Int? {
        val known = maxFreqsKhz.filter { it > 0 }
        if (known.isEmpty()) return null
        val top = known.max()
        return known.count { it >= top * 0.6 }.coerceIn(2, 4)
    }

    fun recommendedThreads(): Int? = runCatching {
        val cpus = File("/sys/devices/system/cpu").listFiles { f -> f.name.matches(Regex("cpu\\d+")) }.orEmpty()
        pickThreads(cpus.map { runCatching { File(it, "cpufreq/cpuinfo_max_freq").readText().trim().toLong() }.getOrDefault(0L) })
    }.getOrNull()
}
