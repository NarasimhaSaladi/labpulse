package com.psl.lab.ai

/** Token counts the runtime reported for the last [LlmEngine.generate] call (-1 = unknown). */
data class TokenUsage(val prompt: Int, val output: Int)

/** Swappable on-device runtime (CPU / GPU / NPU, MediaPipe / LiteRT-LM) behind one interface. */
interface LlmEngine : AutoCloseable {
    val description: String

    /** Streams text chunks via [onChunk]; calls [onDone] with the full text or [onError]. */
    fun generate(prompt: String, onChunk: (String) -> Unit, onDone: (String) -> Unit, onError: (Throwable) -> Unit)

    /** Tokens in [text], or -1 if the runtime can't count them up front. */
    fun countTokens(text: String): Int

    /** Counts from the runtime for the last run, when it reports them (LiteRT-LM). */
    fun lastUsage(): TokenUsage? = null
}
