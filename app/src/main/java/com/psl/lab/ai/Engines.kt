package com.psl.lab.ai

import android.content.Context
import android.os.SystemClock
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

object Engines {
    /**
     * Opens [file] with the runtime that matches its format (.task/.bin → MediaPipe, .litertlm → LiteRT-LM),
     * using the load settings from its models.json entry when known.
     */
    fun open(context: Context, file: File, useGpu: Boolean, spec: ModelSpec? = null): LlmEngine {
        val settings = EngineSettings.of(spec)
        return when (Runtime.forFileName(file.name)) {
            Runtime.MEDIAPIPE -> MediaPipeEngine(context, file.absolutePath, useGpu, settings)
            Runtime.LITERT_LM -> LiteRtLmEngine(context, file.absolutePath, useGpu, settings)
            null -> throw IllegalArgumentException("Not a model file: ${file.name} (expected .task / .bin / .litertlm)")
        }
    }

    /**
     * Runs a 1-token request right after loading, so the one-off costs (GPU shader setup, first allocations)
     * are paid on the Load button and not on the student's first question. Returns ms, or -1 if it failed.
     */
    fun warmUp(engine: LlmEngine, timeoutSec: Long = 90): Long {
        val t0 = SystemClock.elapsedRealtime()
        val latch = CountDownLatch(1)
        var ok = false
        engine.generate("Hi", {}, { ok = true; latch.countDown() }, { latch.countDown() }, GenOptions.WARM_UP)
        return if (latch.await(timeoutSec, TimeUnit.SECONDS) && ok) SystemClock.elapsedRealtime() - t0 else -1
    }
}
