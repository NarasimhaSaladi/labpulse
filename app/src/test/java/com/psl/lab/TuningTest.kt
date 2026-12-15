package com.psl.lab

import com.psl.lab.ai.CpuInfo
import com.psl.lab.ai.GenOptions
import com.psl.lab.ai.StreamGuard
import com.psl.lab.ai.Thinking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class TuningTest {
    private class Run(options: GenOptions) {
        val done = mutableListOf<String>()
        val errors = mutableListOf<Throwable>()
        val cancelled = CountDownLatch(1)
        val guard = StreamGuard(options, {}, { done += it }, { errors += it }, { cancelled.countDown() })
    }

    @Test fun decisionStopsAsSoonAsJsonIsComplete() {
        val r = Run(GenOptions.DECIDE)
        listOf("{\"tool\":\"proceed\",", "\"args\":{\"reason\":\"ok}\"}", "}", " extra words", " more").forEach(r.guard::chunk)
        assertTrue(r.cancelled.await(2, TimeUnit.SECONDS))
        assertEquals("json complete", r.guard.stoppedEarly)
        assertEquals(listOf("{\"tool\":\"proceed\",\"args\":{\"reason\":\"ok}\"}}"), r.done)
        assertEquals(3, r.guard.chunks) // nothing counted after the stop
    }

    @Test fun tokenCapStopsLongAnswers() {
        val r = Run(GenOptions(maxOutputTokens = 5))
        repeat(20) { r.guard.chunk("w ") }
        assertEquals("token limit", r.guard.stoppedEarly)
        assertEquals(5, r.guard.chunks)
        assertEquals(1, r.done.size)
    }

    @Test fun exactlyOneCallbackEvenWhenRuntimeReportsAfterCancel() {
        val r = Run(GenOptions(maxOutputTokens = 1))
        r.guard.chunk("a")
        r.guard.error(IllegalStateException("cancelled")) // runtime reports our own cancel
        r.guard.done()
        assertEquals(listOf("a"), r.done)
        assertTrue(r.errors.isEmpty())
    }

    @Test fun realErrorsArePassedOnOnce() {
        val r = Run(GenOptions())
        r.guard.chunk("partial")
        r.guard.error(RuntimeException("GPU lost"))
        r.guard.done()
        assertEquals(1, r.errors.size)
        assertTrue(r.done.isEmpty())
        assertNull(r.guard.stoppedEarly)
    }

    @Test fun thinkingIsRemovedAndDoesNotTriggerJsonStop() {
        val r = Run(GenOptions.DECIDE)
        r.guard.chunk("<think>maybe {\"a\":1}")
        assertNull(r.guard.stoppedEarly) // braces inside an open think block don't count
        r.guard.chunk("</think>{\"tool\":\"proceed\",\"args\":{\"reason\":\"fine\"}}")
        assertEquals("{\"tool\":\"proceed\",\"args\":{\"reason\":\"fine\"}}", r.done.single())
        assertEquals("Answer", Thinking.strip("<think>\n\n</think>\n\nAnswer"))
    }

    @Test fun closeWaitsForCancelAndCancelIsSkippedIfRuntimeAlreadyEnded() {
        val gate = CountDownLatch(1)
        var calls = 0
        val slow = StreamGuard(GenOptions(maxOutputTokens = 1), {}, {}, {}, { gate.await(); calls++ })
        slow.chunk("x")
        assertTrue(!slow.awaitCancel(100)) // cancel still running: engine must not free native memory yet
        gate.countDown()
        assertTrue(slow.awaitCancel(2_000))
        assertEquals(1, calls)

        var skipped = 0
        val ended = StreamGuard(GenOptions(maxOutputTokens = 1), {}, {}, {}, { skipped++ })
        ended.runtimeEnded()
        ended.chunk("x")
        assertTrue(ended.awaitCancel(2_000))
        assertEquals(0, skipped)
        assertTrue(StreamGuard(GenOptions(), {}, {}, {}, {}).awaitCancel(0)) // no cancel started
    }

    @Test fun threadsUseFastCoresOnly() {
        assertEquals(2, CpuInfo.pickThreads(listOf(1_000_000L, 1_000_000, 1_000_000, 1_000_000, 2_400_000, 2_400_000, 1_000_000, 1_000_000)))
        assertEquals(4, CpuInfo.pickThreads(List(8) { if (it < 2) 4_320_000L else 3_530_000L })) // Snapdragon 8 Elite
        assertNull(CpuInfo.pickThreads(emptyList()))
    }
}
