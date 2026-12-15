package com.psl.lab.ai

import org.json.JSONObject

/** The only actions the AI is allowed to take after results (bounded tool-calling). */
sealed class Decision {
    abstract val reason: String
    data class RepeatTrial(val n: Int, override val reason: String) : Decision()
    data class Proceed(override val reason: String) : Decision()
}

data class Validation(val decision: Decision?, val error: String?, val usedFallback: Boolean)

/**
 * Code validates every AI tool call against a fixed schema. Anything invalid → scripted fallback,
 * so the demo can never break.
 *
 * Schema:
 *   {"tool":"repeat_trial","args":{"n":1..5,"reason":"..."}}
 *   {"tool":"proceed","args":{"reason":"..."}}
 */
object ToolCallValidator {
    const val MAX_REASON = 400

    fun validate(raw: String, fallback: Decision): Validation {
        val json = extractJsonObject(raw) ?: return Validation(fallback, "no JSON object found", true)
        return try {
            val o = JSONObject(json)
            val args = o.optJSONObject("args") ?: return Validation(fallback, "missing args", true)
            val reason = args.optString("reason", "").trim()
            if (reason.isEmpty() || reason.length > MAX_REASON) return Validation(fallback, "bad reason", true)
            when (o.optString("tool")) {
                "repeat_trial" -> {
                    val n = args.opt("n")
                    val count = when (n) {
                        is Int -> n
                        is Number -> if (n.toDouble() % 1.0 == 0.0) n.toInt() else -1
                        else -> -1
                    }
                    if (count !in 1..5) Validation(fallback, "n must be integer 1..5", true)
                    else Validation(Decision.RepeatTrial(count, reason), null, false)
                }
                "proceed" -> Validation(Decision.Proceed(reason), null, false)
                else -> Validation(fallback, "unknown tool '${o.optString("tool")}'", true)
            }
        } catch (e: Exception) {
            Validation(fallback, "invalid JSON: ${e.message}", true)
        }
    }

    /** First balanced {...} block, ignoring ```json fences and surrounding chatter. */
    fun extractJsonObject(text: String): String? {
        val start = text.indexOf('{')
        if (start < 0) return null
        var depth = 0
        var inStr = false
        var esc = false
        for (i in start until text.length) {
            val c = text[i]
            if (inStr) {
                if (esc) esc = false else if (c == '\\') esc = true else if (c == '"') inStr = false
                continue
            }
            when (c) {
                '"' -> inStr = true
                '{' -> depth++
                '}' -> if (--depth == 0) return text.substring(start, i + 1)
            }
        }
        return null
    }
}
