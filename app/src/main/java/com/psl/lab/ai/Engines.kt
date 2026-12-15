package com.psl.lab.ai

import android.content.Context
import java.io.File

object Engines {
    /** Opens [file] with the runtime that matches its format (.task/.bin → MediaPipe, .litertlm → LiteRT-LM). */
    fun open(context: Context, file: File, useGpu: Boolean): LlmEngine = when (Runtime.forFileName(file.name)) {
        Runtime.MEDIAPIPE -> MediaPipeEngine(context, file.absolutePath, useGpu)
        Runtime.LITERT_LM -> LiteRtLmEngine(context, file.absolutePath, useGpu)
        null -> throw IllegalArgumentException("Not a model file: ${file.name} (expected .task / .bin / .litertlm)")
    }
}
