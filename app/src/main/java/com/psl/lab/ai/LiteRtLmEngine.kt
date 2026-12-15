package com.psl.lab.ai

import android.content.Context
import com.google.ai.edge.litertlm.Backend
import com.google.ai.edge.litertlm.Conversation
import com.google.ai.edge.litertlm.Engine
import com.google.ai.edge.litertlm.EngineConfig
import com.google.ai.edge.litertlm.Message
import com.google.ai.edge.litertlm.MessageCallback

/**
 * Google LiteRT-LM runtime for .litertlm models (Qwen 3.5, Gemma 3n…).
 * The model's own chat template is applied by the runtime, so prompts are passed as plain user text.
 * If the GPU engine can't be built (driver, memory), it falls back to the CPU and says so in [description].
 */
class LiteRtLmEngine(context: Context, modelPath: String, useGpu: Boolean, maxTokens: Int = 2048) : LlmEngine {
    private val engine: Engine
    override val description: String
    private var conversation: Conversation? = null
    @Volatile private var usage: TokenUsage? = null

    init {
        val cacheDir = context.cacheDir.path // compiled GPU programs are cached here → faster 2nd load
        val name = modelPath.substringAfterLast('/')
        var backend = if (useGpu) "GPU" else "CPU"
        engine = try {
            build(modelPath, useGpu, maxTokens, cacheDir)
        } catch (t: Throwable) {
            if (!useGpu) throw t
            backend = "CPU (GPU failed: ${t.message?.take(80)})"
            build(modelPath, false, maxTokens, cacheDir)
        }
        description = "LiteRT-LM $backend · $name"
    }

    private fun build(path: String, gpu: Boolean, maxTokens: Int, cacheDir: String): Engine {
        val e = Engine(
            EngineConfig(
                modelPath = path,
                backend = if (gpu) Backend.GPU() else Backend.CPU(),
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

    override fun generate(prompt: String, onChunk: (String) -> Unit, onDone: (String) -> Unit, onError: (Throwable) -> Unit) {
        usage = null
        // Each run gets a fresh conversation, so benchmarks don't carry earlier context.
        runCatching { conversation?.close() }
        val conv = try {
            engine.createConversation().also { conversation = it }
        } catch (t: Throwable) {
            onError(t); return
        }
        val sb = StringBuilder()
        var chunks = 0
        try {
            @Suppress("DEPRECATION")
            conv.sendMessageAsync(prompt, object : MessageCallback {
                override fun onMessage(message: Message) {
                    val s = message.toString()
                    if (s.isNotEmpty()) {
                        sb.append(s)
                        chunks++
                        onChunk(s)
                    }
                }

                override fun onDone() {
                    val total = runCatching { conv.getTokenCount() }.getOrDefault(-1)
                    usage = TokenUsage(prompt = if (total > chunks) total - chunks else -1, output = chunks)
                    onDone(sb.toString())
                }

                override fun onError(throwable: Throwable) = onError(throwable)
            })
        } catch (t: Throwable) {
            onError(t)
        }
    }

    /** LiteRT-LM has no standalone tokenizer call; counts come from [lastUsage] after a run. */
    override fun countTokens(text: String): Int = -1

    override fun lastUsage(): TokenUsage? = usage

    override fun close() {
        runCatching { conversation?.close() }
        conversation = null
        engine.close()
    }
}
