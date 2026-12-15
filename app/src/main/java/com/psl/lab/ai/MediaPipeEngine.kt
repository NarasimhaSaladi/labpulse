package com.psl.lab.ai

import android.content.Context
import com.google.mediapipe.tasks.genai.llminference.LlmInference

/** MediaPipe LLM Inference runtime for Gemma-family .task / .bin model bundles. */
class MediaPipeEngine(context: Context, modelPath: String, useGpu: Boolean, maxTokens: Int = 1024) : LlmEngine {
    override val description = "MediaPipe ${if (useGpu) "GPU" else "CPU"} · ${modelPath.substringAfterLast('/')}"

    private val llm: LlmInference = LlmInference.createFromOptions(
        context,
        LlmInference.LlmInferenceOptions.builder()
            .setModelPath(modelPath)
            .setMaxTokens(maxTokens)
            .setPreferredBackend(if (useGpu) LlmInference.Backend.GPU else LlmInference.Backend.CPU)
            .build(),
    )

    override fun generate(prompt: String, onChunk: (String) -> Unit, onDone: (String) -> Unit, onError: (Throwable) -> Unit) {
        val sb = StringBuilder()
        try {
            llm.generateResponseAsync(prompt) { partial, done ->
                if (!partial.isNullOrEmpty()) {
                    sb.append(partial)
                    onChunk(partial)
                }
                if (done) onDone(sb.toString())
            }
        } catch (t: Throwable) {
            onError(t)
        }
    }

    override fun countTokens(text: String): Int = llm.sizeInTokens(text)

    override fun close() = llm.close()
}
