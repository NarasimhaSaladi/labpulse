package com.psl.lab

import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.psl.lab.physics.PendulumResult
import com.psl.lab.record.LabRecordExporter
import com.psl.lab.record.PendulumRecord
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import kotlin.math.PI
import kotlin.math.sqrt

/** Draws a real lab record on the device (no model needed) and reads the PDF back with Android's renderer. */
@RunWith(AndroidJUnit4::class)
class LabRecordPdfTest {
    private fun trial(l: Double, warnings: List<String> = emptyList()): PendulumResult {
        val t = 2 * PI * sqrt(l / 9.78)
        return PendulumResult('x', 200.0, List(8) { t }, t, 0.003, 6.0, l, 9.78, 9.78, 0.0, warnings)
    }

    @Test fun pdfAndJsonAreWrittenAndReadable() {
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        val trials = (1..30).map { trial(0.40 + 0.02 * it, if (it == 5) listOf("Swing too large") else emptyList()) }
        val record = PendulumRecord(trials, "लंबी डोरी → धीमा झूला", System.currentTimeMillis(), "test", "test")
        val notes = LabRecordExporter.notes(record, engine = null, wrap = { it }, hindi = true)
        val out = LabRecordExporter.export(ctx, record, notes)

        assertTrue(out.pdf.length() > 2000)
        assertEquals("%PDF", out.pdf.inputStream().use { String(ByteArray(4).also { b -> it.read(b) }) })
        // 30 trials overflow page 1, so the table must continue on the next page.
        assertTrue("pages=${out.pages}", out.pages >= 3)
        ParcelFileDescriptor.open(out.pdf, ParcelFileDescriptor.MODE_READ_ONLY).use { fd ->
            PdfRenderer(fd).use { assertEquals(out.pages, it.pageCount) }
        }
        val json = JSONObject(out.json.readText())
        assertEquals(30, json.getJSONArray("trials").length())
        assertEquals("scripted", json.getJSONObject("ai_notes").getString("source"))
        out.pdf.delete(); out.json.delete()
        out.publicPdf?.let { ctx.contentResolver.delete(it, null, null) }
    }
}
