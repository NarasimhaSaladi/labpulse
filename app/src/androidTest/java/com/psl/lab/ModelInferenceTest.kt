package com.psl.lab

import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.psl.lab.ai.Decision
import com.psl.lab.ai.Engines
import com.psl.lab.ai.GenOptions
import com.psl.lab.ai.LlmEngine
import com.psl.lab.ai.Prompts
import com.psl.lab.ai.ToolCallValidator
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * Loads a real model on the device and generates text. Skipped unless a model file is present.
 * Push one with scripts/device-test.ps1 -Model <path>. Choose a file with -e model <file name>.
 */
@RunWith(AndroidJUnit4::class)
class ModelInferenceTest {
    private val ctx = InstrumentationRegistry.getInstrumentation().targetContext
    private val args = InstrumentationRegistry.getArguments()

    private fun modelFile(): File? {
        val dirs = listOf(File(ctx.getExternalFilesDir(null), "models"), File("/data/local/tmp/llm"))
        val files = dirs.flatMap { it.listFiles().orEmpty().toList() }
            .filter { it.isFile && it.name.substringAfterLast('.').lowercase() in setOf("litertlm", "task", "bin") }
        val wanted = args.getString("model")
        return if (wanted != null) files.firstOrNull { it.name == wanted } else files.firstOrNull()
    }

    private fun generate(engine: LlmEngine, prompt: String, options: GenOptions = GenOptions.EXPLAIN): String {
        val latch = CountDownLatch(1)
        var out = ""
        var err: Throwable? = null
        engine.generate(prompt, {}, { out = it; latch.countDown() }, { err = it; latch.countDown() }, options)
        assertTrue("generation timed out", latch.await(10, TimeUnit.MINUTES))
        err?.let { throw AssertionError("generation failed", it) }
        return out
    }

    @Test fun loadOnCpuGenerateAndValidateToolCall() {
        val f = modelFile()
        assumeTrue("no model file on device; push one to run this test", f != null)
        val t0 = System.nanoTime()
        Engines.open(ctx, f!!, useGpu = false).use { engine ->
            Log.i(TAG, "engine=${engine.description} warmUp=${Engines.warmUp(engine)}ms")
            val loadMs = (System.nanoTime() - t0) / 1_000_000
            val t1 = System.nanoTime()
            val text = generate(engine, "Reply with one short sentence: what is a pendulum?")
            Log.i(TAG, "model=${f.name} load=${loadMs}ms gen=${(System.nanoTime() - t1) / 1_000_000}ms text=$text")
            assertTrue("empty reply", text.isNotBlank())

            // The decide step must always end in a usable decision (model output or scripted fallback).
            val facts = "experiment: pendulum\nperiod_spread_percent: 6.0\nwarnings: swing angle too large in trial 3"
            val raw = generate(engine, Prompts.decide(facts, hindiReason = false), GenOptions.DECIDE)
            val v = ToolCallValidator.validate(raw, Decision.RepeatTrial(3, "fallback"))
            Log.i(TAG, "decide usage=${engine.lastUsage()} raw=$raw -> ${v.decision} fallback=${v.usedFallback} err=${v.error}")
            assertNotNull(v.decision)
        }
    }

    @Test fun gpuRequestFailsCleanlyOrWorks() {
        val f = modelFile()
        assumeTrue("no model file on device", f != null)
        // Without a usable GPU (e.g. emulator) this must throw a catchable error, not kill the process.
        runCatching { Engines.open(ctx, f!!, useGpu = true).use { generate(it, "Say OK.") } }
            .onFailure { Log.i(TAG, "GPU unavailable (handled): ${it.message}") }
    }

    companion object { const val TAG = "LabPulseE2E" }
}
