package com.psl.lab.ai

/**
 * Numbers for the last [LlmEngine.generate] call (-1 = unknown). LiteRT-LM reports its own timings;
 * for MediaPipe the app measures them.
 */
data class TokenUsage(
    val prompt: Int,
    val output: Int,
    val prefillTokensPerSec: Double = -1.0,
    val decodeTokensPerSec: Double = -1.0,
    val ttftSec: Double = -1.0,
    /** "json complete" / "token limit" when the app stopped the model early to save time and battery. */
    val stoppedEarly: String? = null,
)

/** Load-time settings (from models.json, with phone-aware defaults). */
data class EngineSettings(
    /** KV-cache size = prompt + answer tokens. Smaller → less RAM and faster load. Our prompts need < 1024. */
    val contextTokens: Int = DEFAULT_CONTEXT,
    /** CPU decode threads; null = pick the phone's fast cores ([CpuInfo]). */
    val cpuThreads: Int? = null,
) {
    companion object {
        const val DEFAULT_CONTEXT = 1280
        fun of(spec: ModelSpec?) = EngineSettings(spec?.contextTokens ?: DEFAULT_CONTEXT, spec?.cpuThreads)
    }
}

/** Swappable on-device runtime (CPU / GPU / NPU, MediaPipe / LiteRT-LM) behind one interface. */
interface LlmEngine : AutoCloseable {
    val description: String

    /**
     * Streams text chunks via [onChunk]; calls exactly one of [onDone] (full answer, thinking removed) or [onError].
     * [options] limits the work: token cap, greedy decoding, stop after the JSON object, thinking off.
     */
    fun generate(
        prompt: String,
        onChunk: (String) -> Unit,
        onDone: (String) -> Unit,
        onError: (Throwable) -> Unit,
        options: GenOptions = GenOptions(),
    )

    /** Tokens in [text], or -1 if the runtime can't count them up front. */
    fun countTokens(text: String): Int

    /** Counts/timings for the last run. */
    fun lastUsage(): TokenUsage? = null
}
