package com.psl.lab

import com.psl.lab.ai.RecordNotes
import com.psl.lab.ai.RecordNotesValidator
import com.psl.lab.physics.PendulumResult
import com.psl.lab.record.PendulumRecord
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.sqrt

class LabRecordTest {
    private fun trial(lengthM: Double, g: Double = 9.78, amp: Double = 6.0, warnings: List<String> = emptyList()): PendulumResult {
        val t = 2 * PI * sqrt(lengthM / g)
        return PendulumResult('x', 200.0, List(8) { t + if (it % 2 == 0) 0.004 else -0.004 }, t, 0.004, amp, lengthM,
            4 * PI * PI * lengthM / (t * t), g, 0.0, warnings)
    }

    private fun record(vararg t: PendulumResult, prediction: String? = "longer string swings slower") =
        PendulumRecord(t.toList(), prediction, 1_734_000_000_000, "iQOO Test", "1.0")

    @Test fun graphMethodUsedOnlyWithThreeLengthsOnAStraightLine() {
        val three = record(trial(0.48), trial(0.68), trial(0.88))
        assertTrue(three.usesGraph)
        assertEquals(9.78, three.finalG, 0.01)
        assertEquals(0.0, three.percentError, 0.1)
        assertFalse(record(trial(0.48), trial(0.68)).usesGraph)
        assertFalse(record(trial(0.68)).usesGraph)
        assertEquals(9.78, record(trial(0.68)).finalG, 0.01)
    }

    @Test fun uncertaintyIncludesLengthAndTimingTerms() {
        val r = record(trial(0.68))
        val t = r.trials[0]
        val expected = t.g * (0.001 / 0.68 + 2 * (0.004 / sqrt(8.0)) / t.meanPeriod)
        assertEquals(expected, r.deltaG(t), 1e-9)
    }

    @Test fun jsonExportHasTheMeasuredTableAndFlagsBadTrials() {
        val r = record(trial(0.48), trial(0.68, amp = 22.0, warnings = listOf("Swing too large")), trial(0.88))
        assertEquals(listOf(2), r.trialsToRepeat)
        val notes = RecordNotesValidator.scripted(r.finalG, r.gReference, r.percentError, r.prediction, r.trialsToRepeat, 22.0, r.usesGraph, null, null)
        val j = JSONObject(r.toJson(notes).toString())
        assertEquals("labpulse.pendulum.record/v1", j.getString("schema"))
        val rows = j.getJSONArray("trials")
        assertEquals(3, rows.length())
        assertEquals(0.68, rows.getJSONObject(1).getDouble("length_m"), 1e-9)
        assertEquals(8, rows.getJSONObject(1).getInt("oscillations"))
        assertEquals("Swing too large", rows.getJSONObject(1).getJSONArray("warnings").getString(0))
        assertEquals("scripted", j.getJSONObject("ai_notes").getString("source"))
        assertTrue(j.getJSONObject("graph").getDouble("r2") > 0.99)
        assertTrue(notes.errorSources.any { "Trial 2" in it })
        assertTrue(notes.errorSources.any { "22°" in it })
    }

    private val facts = record(trial(0.48), trial(0.68), trial(0.88)).factSheet()

    private fun ai(summary: String, sources: String = "[\"Air drag slows the swing.\"]", improvement: String = "Use a smaller swing.") =
        """Sure! {"summary":"$summary","error_sources":$sources,"improvement":"$improvement"}"""

    @Test fun acceptsGroundedJsonEvenInsideChatterAndThinking() {
        val (n, why) = RecordNotesValidator.validate("<think>let me see</think>" + ai("g is 9.78 m/s2, 0.0% from the reference."), facts, "Qwen")
        assertNull(why)
        assertNotNull(n)
        assertTrue(n!!.fromAi)
        assertEquals(RecordNotes.SOURCE_AI, n.source)
        assertEquals(listOf("Air drag slows the swing."), n.errorSources)
    }

    @Test fun rejectsInventedNumbersIncludingDevanagariDigits() {
        assertEquals("number 9.95 is not in the measured data",
            RecordNotesValidator.validate(ai("g is 9.95 m/s2."), facts, null).second)
        assertTrue(RecordNotesValidator.validate(ai("g का मान ९.९५ है।"), facts, null).second!!.contains("9.95"))
        assertNull(RecordNotesValidator.validate(ai("g का मान ९.७८ है, trial 3 ठीक है।"), facts, null).second)
    }

    @Test fun smallWholeNumbersOnlyPassAsCountsNotAsValues() {
        fun why(s: String) = RecordNotesValidator.validate(ai(s), facts, null).second
        assertNull(why("There are 2 reasons; trial 3 was fine and 8 swings were timed."))
        assertEquals("number 5 is not in the measured data", why("The error was 5% of the reference."))
        assertEquals("number 10 is not in the measured data", why("g = 10 roughly."))
        assertEquals("number 5 is not in the measured data", why("The swing was 5° wide."))
        assertEquals("number 9 is not in the measured data", why("g came out as 9 m/s2."))
        assertNull(why("The amplitude was 6.0° which is fine."))
    }

    @Test fun rejectsSchemaViolations() {
        fun why(raw: String) = RecordNotesValidator.validate(raw, facts, null).second!!
        assertTrue(why("no json here").contains("no JSON"))
        assertTrue(why("""{"summary":"x","improvement":"y"}""").contains("missing"))
        assertTrue(why("""{"summary":"x","error_sources":["a"],"improvement":"y","grade":"A"}""").contains("unexpected"))
        assertTrue(why(ai("x", sources = "\"one\"")).contains("not an array"))
        assertTrue(why(ai("x", sources = "[]")).contains("0 items"))
        assertTrue(why(ai("x", sources = "[\"a\",\"b\",\"c\",\"d\"]")).contains("4 items"))
        assertTrue(why(ai("a".repeat(401))).contains("summary length"))
        assertTrue(why(ai("x", sources = "[3]")).contains("not a string"))
    }
}
