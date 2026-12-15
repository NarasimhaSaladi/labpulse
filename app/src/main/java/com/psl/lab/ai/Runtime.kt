package com.psl.lab.ai

/** On-device LLM runtimes the app ships. The model file format decides which one can load it. */
enum class Runtime(val label: String) {
    MEDIAPIPE("MediaPipe"),
    LITERT_LM("LiteRT-LM");

    companion object {
        val EXTENSIONS = setOf("task", "bin", "litertlm")

        fun forFileName(name: String): Runtime? = when (name.substringAfterLast('.', "").lowercase()) {
            "task", "bin" -> MEDIAPIPE
            "litertlm" -> LITERT_LM
            else -> null
        }
    }
}
