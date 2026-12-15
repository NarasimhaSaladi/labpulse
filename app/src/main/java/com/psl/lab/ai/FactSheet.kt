package com.psl.lab.ai

import com.psl.lab.physics.PendulumResult

/**
 * Experiment Fact Sheet: built by code; the ONLY data the AI sees. Every number comes from code.
 */
object FactSheet {
    fun pendulum(r: PendulumResult, predictionText: String = "not recorded"): String = buildString {
        appendLine("EXPERIMENT: Simple pendulum (CBSE Class 11, Exp 7)")
        appendLine("length_m: %.3f".format(r.lengthM))
        appendLine("periods_s: " + r.periods.joinToString(", ") { "%.3f".format(it) })
        appendLine("mean_period_s: %.3f".format(r.meanPeriod))
        appendLine("period_spread_percent: %.1f".format(100 * r.stdPeriod / r.meanPeriod))
        appendLine("amplitude_deg: %.1f".format(r.amplitudeDeg))
        appendLine("g_measured: %.2f m/s2".format(r.g))
        appendLine("g_reference: 9.78 m/s2")
        appendLine("percent_error: %.1f".format(r.percentError))
        appendLine("student_prediction: $predictionText")
        appendLine("warnings: " + if (r.warnings.isEmpty()) "none" else r.warnings.joinToString(" | "))
    }

    /** Fixed sample used by the AI bench when no real trial has been recorded yet. */
    val SAMPLE = """
        EXPERIMENT: Simple pendulum (CBSE Class 11, Exp 7)
        length_m: 0.680
        periods_s: 1.662, 1.659, 1.671, 1.598, 1.664
        mean_period_s: 1.651
        period_spread_percent: 1.8
        amplitude_deg: 22.0
        g_measured: 9.85 m/s2
        g_reference: 9.78 m/s2
        percent_error: 0.7
        student_prediction: "A longer string makes the period shorter"
        warnings: Swing angle too large (22°). Pull the phone aside less (under 15°).
    """.trimIndent()
}

object Prompts {
    fun explain(factSheet: String, hindi: Boolean): String = """
        You are a friendly physics lab partner for an Indian Class 11 student.
        Use ONLY the numbers in the fact sheet. Do not invent numbers.
        ${if (hindi) "Reply in simple Hindi (Devanagari). Keep physics terms like period, amplitude, g in English." else "Reply in simple English."}
        First ask ONE short guiding question, then explain in at most 3 sentences:
        compare the student's prediction with the result and mention any warning.

        FACT SHEET:
        $factSheet
    """.trimIndent()

    fun decide(factSheet: String, hindiReason: Boolean): String = """
        You decide the next step of a physics experiment. Read the fact sheet.
        If there are warnings or period_spread_percent > 2, call repeat_trial. Otherwise call proceed.
        Respond with ONLY one JSON object, no other text. Allowed formats:
        {"tool":"repeat_trial","args":{"n":<integer 1-5>,"reason":"<one sentence>"}}
        {"tool":"proceed","args":{"reason":"<one sentence>"}}
        ${if (hindiReason) "Write the reason in Hindi (Devanagari)." else "Write the reason in English."}

        FACT SHEET:
        $factSheet
    """.trimIndent()

    fun gemmaChat(userText: String) = "<start_of_turn>user\n$userText<end_of_turn>\n<start_of_turn>model\n"
}
