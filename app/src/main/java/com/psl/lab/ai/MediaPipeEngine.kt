package com.psl.lab.ai

import android.content.Context
import com.google.mediapipe.tasks.genai.llminference.LlmInference
import com.google.mediapipe.tasks.genai.llminference.LlmInferenceSession
import android.util.Log
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * MediaPipe LLM Inference runtime for Gemma-family / Qwen 2.5 .task / .bin bundles.
 * Each request runs in its own session, so sampling can be set per request (greedy for JSON) and the
 * request can be cancelled as soon as the answer is complete or the token cap is hit ([StreamGuard]).
 */
class MediaPipeEngine(context: Context, modelPath: String, useGpu: Boolean, settings: EngineSettings = EngineSettings()) : LlmEngine {
    override val description = "MediaPipe ${if (useGpu) "GPU" else "CPU"} · ctx ${settings.contextTokens} · ${modelPath.substringAfterLast('/')}"

    private val llm: LlmInference = LlmInference.createFromOptions(
        context,
        LlmInference.LlmInferenceOptions.builder()
            .setModelPath(modelPath)
            .setMaxTokens(settings.contextTokens) // prompt + answer; sizes the KV cache
            .setMaxTopK(DEFAULT_TOP_K)
            .setPreferredBackend(if (useGpu) LlmInference.Backend.GPU else LlmInference.Backend.CPU)
            .build(),
    )
    private var session: LlmInferenceSession? = null
    @Volatile private var idle = CountDownLatch(0)
    @Volatile private var usage: TokenUsage? = null
    @Volatile private var current: StreamGuard? = null

    override fun generate(
        prompt: String,
        onChunk: (String) -> Unit,
        onDone: (String) -> Unit,
        onError: (Throwable) -> Unit,
        options: GenOptions,
    ) {
        if (!quiet(15_000)) { onError(IllegalStateException(BUSY)); return }
        usage = null
        runCatching { session?.close() }
        val s = try {
            LlmInferenceSession.createFromOptions(
                llm,
                LlmInferenceSession.LlmInferenceSessionOptions.builder().apply {
                    if (options.greedy) setTopK(1).setTemperature(1f) else setTopK(DEFAULT_TOP_K).setTemperature(0.8f)
                }.build(),
            ).also { session = it }
        } catch (t: Throwable) {
            onError(t); return
        }
        val running = CountDownLatch(1).also { idle = it }
        lateinit var guard: StreamGuard
        guard = StreamGuard(options, onChunk,
            onDone = { text -> usage = TokenUsage(-1, guard.chunks, stoppedEarly = guard.stoppedEarly); onDone(text) },
            onError = onError,
            cancel = { s.cancelGenerateResponseAsync() })
        current = guard
        try {
            s.addQueryChunk(prompt)
            // The last piece arrives with done=true only after the returned future has completed,
            // so this listener (not the future) is the only place that ends the stream.
            s.generateResponseAsync { partial, done ->
                if (!partial.isNullOrEmpty()) guard.chunk(partial)
                if (done) { guard.runtimeEnded(); running.countDown(); guard.done() }
            }
        } catch (t: Throwable) {
            guard.runtimeEnded()
            running.countDown()
            guard.error(t)
        }
    }

    override fun countTokens(text: String): Int = llm.sizeInTokens(text)

    override fun lastUsage(): TokenUsage? = usage

    /** True once the runtime and any early-stop cancel are finished, so the session can be closed safely. */
    private fun quiet(ms: Long): Boolean =
        idle.await(ms, TimeUnit.MILLISECONDS) && (current?.awaitCancel(ms) ?: true)

    override fun close() {
        if (!quiet(15_000)) {
            runCatching { session?.cancelGenerateResponseAsync() }
            if (!quiet(30_000)) { Log.w(TAG, "runtime still busy; not freeing native engine"); return }
        }
        runCatching { session?.close() }
        session = null
        llm.close()
    }

    private companion object { const val DEFAULT_TOP_K = 40; const val TAG = "MediaPipeEngine" }
}
