package com.psl.lab.ai

/** Swappable on-device runtime (CPU / GPU / NPU, MediaPipe / llama.cpp / LiteRT-LM) behind one interface. */
interface LlmEngine : AutoCloseable {
    val description: String

    /** Streams text chunks via [onChunk]; calls [onDone] with the full text or [onError]. */
    fun generate(prompt: String, onChunk: (String) -> Unit, onDone: (String) -> Unit, onError: (Throwable) -> Unit)

    fun countTokens(text: String): Int
}
