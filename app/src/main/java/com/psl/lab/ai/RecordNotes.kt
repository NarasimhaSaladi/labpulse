package com.psl.lab.ai

import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.abs

/**
 * The AI's part of the lab record, as structured JSON with a fixed schema:
 *
 *   {"summary": "...", "error_sources": ["...", "..."], "improvement": "..."}
 *
 * LiteRT-LM / MediaPipe can't force a JSON schema while decoding, so the schema is enforced in three layers:
 * the prompt shows it exactly, generation is greedy and stops after the first {...}, and [RecordNotesValidator]
 * checks keys, types, lengths and that every number the AI writes comes from the fact sheet. Anything invalid
 * is replaced by [scripted] notes built from the data, so the PDF never contains a made-up value.
 */
data class RecordNotes(
    val summary: String,
    val errorSources: List<String>,
    val improvement: String,
    /** "ai" when the model's JSON passed validation, otherwise "scripted". */
    val source: String,
    /** Why the AI output was rejected (null when accepted or when no model was used). */
    val rejected: String? = null,
    val model: String? = null,
) {
    val fromAi get() = source == SOURCE_AI

    fun toJson(): JSONObject = JSONObject()
        .put("summary", summary)
        .put("error_sources", JSONArray(errorSources))
        .put("improvement", improvement)
        .put("source", source)
        .put("rejected_reason", rejected ?: JSONObject.NULL)
        .put("model", model ?: JSONObject.NULL)

    companion object {
        const val SOURCE_AI = "ai"
        const val SOURCE_SCRIPTED = "scripted"
    }
}

object RecordNotesSchema {
    const val MAX_SUMMARY = 400
    const val MAX_SOURCE = 160
    const val MAX_SOURCES = 3
    const val MAX_IMPROVEMENT = 220

    /** JSON Schema of the notes (also written into the exported JSON so other tools can validate it). */
    val JSON_SCHEMA: String = """
        {"type":"object","additionalProperties":false,"required":["summary","error_sources","improvement"],
         "properties":{
           "summary":{"type":"string","minLength":1,"maxLength":$MAX_SUMMARY},
           "error_sources":{"type":"array","minItems":1,"maxItems":$MAX_SOURCES,"items":{"type":"string","minLength":1,"maxLength":$MAX_SOURCE}},
           "improvement":{"type":"string","minLength":1,"maxLength":$MAX_IMPROVEMENT}}}
    """.trimIndent()

    fun prompt(factSheet: String, hindi: Boolean): String = """
You are writing the conclusion of a Class 11 physics practical record.
Use ONLY the facts below. Do not calculate anything new. Copy numbers exactly as written in the facts.
${if (hindi) "Write the text values in simple Hindi (Devanagari). Keep physics terms like period, g, amplitude in English." else "Write the text values in simple English."}

FACTS:
$factSheet
Reply with ONLY one JSON object, no markdown, exactly these keys:
{"summary":"<2 sentences: the result for g and how it compares with the reference and the student's prediction>","error_sources":["<1 to 3 likely sources of error for THIS data>"],"improvement":"<1 sentence: what to do differently next time>"}
""".trimIndent()
}

object RecordNotesValidator {
    private val KEYS = setOf("summary", "error_sources", "improvement")
    private val NUMBER = Regex("""\d+(?:\.\d+)?""")

    /** Parses and checks the model reply; returns null + reason when it must not go into the record. */
    fun validate(raw: String, factSheet: String, model: String?): Pair<RecordNotes?, String?> {
        val text = ToolCallValidator.extractJsonObject(Thinking.strip(raw)) ?: return null to "no JSON object in the reply"
        val o = try { JSONObject(text) } catch (e: Exception) { return null to "invalid JSON: ${e.message}" }
        val keys = o.keys().asSequence().toSet()
        (keys - KEYS).takeIf { it.isNotEmpty() }?.let { return null to "unexpected keys $it" }
        (KEYS - keys).takeIf { it.isNotEmpty() }?.let { return null to "missing keys $it" }

        val summary = (o.opt("summary") as? String)?.trim() ?: return null to "summary is not a string"
        val improvement = (o.opt("improvement") as? String)?.trim() ?: return null to "improvement is not a string"
        val arr = o.opt("error_sources") as? JSONArray ?: return null to "error_sources is not an array"
        val sources = (0 until arr.length()).map { (arr.opt(it) as? String)?.trim() ?: return null to "error_sources[$it] is not a string" }

        if (summary.isEmpty() || summary.length > RecordNotesSchema.MAX_SUMMARY) return null to "summary length ${summary.length}"
        if (improvement.isEmpty() || improvement.length > RecordNotesSchema.MAX_IMPROVEMENT) return null to "improvement length ${improvement.length}"
        if (sources.isEmpty() || sources.size > RecordNotesSchema.MAX_SOURCES) return null to "error_sources has ${sources.size} items"
        sources.forEach { if (it.isEmpty() || it.length > RecordNotesSchema.MAX_SOURCE) return null to "an error source has length ${it.length}" }

        val allowed = numbersIn(factSheet)
        for (s in listOf(summary, improvement) + sources) {
            ungrounded(s, allowed)?.let { return null to "number $it is not in the measured data" }
        }
        return RecordNotes(summary, sources, improvement, RecordNotes.SOURCE_AI, model = model) to null
    }

    /** Converts Devanagari digits (०-९) so Hindi text is checked like English. */
    fun normaliseDigits(s: String) = buildString { s.forEach { append(if (it in '०'..'९') '0' + (it - '०') else it) } }

    fun numbersIn(s: String): List<Double> = NUMBER.findAll(normaliseDigits(s)).mapNotNull { it.value.toDoubleOrNull() }.toList()

    /** After a number, these mark a measured quantity (%, °, m/s², s, m, cm, Hindi "percent"/"second"). */
    private val UNIT = Regex("""^\s*(%|°|deg|m/s|m\b|cm\b|s\b|sec|प्रतिशत|सेकंड|मीटर)""")
    /** Before a number, "=" or "g of" also marks a value, e.g. "g = 10", "error of 3". */
    private val VALUE_BEFORE = Regex("""(=|≈|~|\bg\s+(is|was|of)|\berror\s+(is|was|of))\s*$""", RegexOption.IGNORE_CASE)

    /**
     * First number in [text] that matches no fact (within 1% or 0.01), or null when all are grounded.
     * Small whole counting numbers ("2 reasons", "trial 3") are allowed, but not when written as a value
     * ("3%", "8°", "g = 10", "10 m/s²"): those must come from the facts like any other number.
     */
    fun ungrounded(text: String, facts: List<Double>): String? {
        val t = normaliseDigits(text)
        for (m in NUMBER.findAll(t)) {
            val v = m.value.toDoubleOrNull() ?: continue
            val isValue = UNIT.containsMatchIn(t.substring(m.range.last + 1)) ||
                VALUE_BEFORE.containsMatchIn(t.substring(0, m.range.first))
            if (!m.value.contains('.') && v <= 10 && !isValue) continue
            if (facts.any { abs(it - v) <= maxOf(0.01, abs(it) * 0.01) }) continue
            return m.value
        }
        return null
    }

    /** Notes written by code from the measured data: used without a model, or when the model's JSON is rejected. */
    fun scripted(
        finalG: Double, gReference: Double, percentError: Double, prediction: String?,
        trialsToRepeat: List<Int>, maxAmplitudeDeg: Double, usesGraph: Boolean, rejected: String?, model: String?,
    ): RecordNotes {
        val dir = if (percentError >= 0) "above" else "below"
        val summary = String.format(java.util.Locale.ROOT,
            "The measured value of g is %.2f m/s² (%s), which is %.1f%% %s the reference value of %.2f m/s².",
            finalG, if (usesGraph) "from the L–T² graph" else "mean of the trials", abs(percentError), dir, gReference) +
            (if (!prediction.isNullOrBlank()) " Compare this with your prediction: \"${prediction.trim().take(120)}\"." else "")
        val sources = buildList {
            if (trialsToRepeat.isNotEmpty()) add("Trial ${trialsToRepeat.joinToString()} had data-quality warnings (see the observation table).")
            if (maxAmplitudeDeg > 10) add(String.format(java.util.Locale.ROOT, "A large swing (up to %.0f°) makes the period longer than the small-angle formula assumes.", maxAmplitudeDeg))
            add("The length is measured to the phone's centre, which is only an estimate of the bob's centre of mass.")
            add("Air drag and twisting of the phone slowly change the swing.")
        }.take(RecordNotesSchema.MAX_SOURCES)
        val improvement = when {
            trialsToRepeat.isNotEmpty() -> "Repeat the flagged trials with a small swing (under 10°) and the phone held steady in its pouch."
            !usesGraph -> "Measure at least 3 different string lengths so g can be found from the slope of the L–T² graph."
            else -> "Take more oscillations per trial and keep the swing below 10° to reduce the error further."
        }
        return RecordNotes(summary, sources, improvement, RecordNotes.SOURCE_SCRIPTED, rejected, model)
    }
}
