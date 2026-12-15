package com.psl.lab.record

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.pdf.PdfDocument
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import com.psl.lab.ai.RecordNotes
import java.io.File
import java.io.FileOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.abs

/** Draws a [PendulumRecord] as an A4 PDF lab record (black + yellow LabPulse header, tables, L–T² graph). */
object LabRecordPdf {
    private const val W = 595
    private const val H = 842
    private const val M = 40f
    private const val BOTTOM = H - 48f
    private val YELLOW = Color.rgb(0xFF, 0xD1, 0x00)
    private val INK = Color.rgb(0x11, 0x11, 0x11)
    private val GREY = Color.rgb(0x66, 0x66, 0x66)
    private val RULE = Color.rgb(0xCC, 0xCC, 0xCC)
    private val ZEBRA = Color.rgb(0xF4, 0xF4, 0xF4)
    private val FLAG = Color.rgb(0xFF, 0xF4, 0xCC)

    fun write(record: PendulumRecord, notes: RecordNotes, out: File): Int {
        val doc = PdfDocument()
        try {
            val pages = Writer(doc, record).apply { draw(record, notes) }.finish()
            out.parentFile?.mkdirs()
            FileOutputStream(out).use { doc.writeTo(it) }
            return pages
        } finally {
            doc.close()
        }
    }

    private fun f(fmt: String, vararg a: Any?) = String.format(Locale.ROOT, fmt, *a)

    private class Writer(val doc: PdfDocument, val record: PendulumRecord) {
        var pageNo = 0
        lateinit var page: PdfDocument.Page
        lateinit var c: Canvas
        var y = 0f
        val body = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { color = INK; textSize = 10.5f }
        val small = TextPaint(body).apply { textSize = 8.5f; color = GREY }
        val bold = TextPaint(body).apply { typeface = Typeface.DEFAULT_BOLD }
        val h2 = TextPaint(bold).apply { textSize = 13f }
        val fill = Paint().apply { style = Paint.Style.FILL }
        val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 0.6f; color = RULE }

        init { newPage() }

        fun newPage() {
            if (pageNo > 0) footerAndFinish()
            pageNo++
            page = doc.startPage(PdfDocument.PageInfo.Builder(W, H, pageNo).create())
            c = page.canvas
            fill.color = Color.BLACK; c.drawRect(0f, 0f, W.toFloat(), 26f, fill)
            fill.color = YELLOW; c.drawRect(0f, 26f, W.toFloat(), 29f, fill)
            c.drawText("LabPulse · Lab Record", M, 18f, TextPaint(bold).apply { color = YELLOW; textSize = 11f })
            val d = "Simple pendulum"
            c.drawText(d, W - M - small.measureText(d), 18f, TextPaint(small).apply { color = Color.WHITE })
            y = 48f
        }

        fun footerAndFinish() {
            c.drawLine(M, H - 34f, W - M, H - 34f, line)
            c.drawText("Numbers computed by code from phone sensor data · AI text validated against the data · generated offline on the phone",
                M, H - 22f, small)
            val p = "page $pageNo"
            c.drawText(p, W - M - small.measureText(p), H - 22f, small)
            doc.finishPage(page)
        }

        fun finish(): Int { footerAndFinish(); return pageNo }

        fun ensure(h: Float) { if (y + h > BOTTOM) newPage() }

        fun layout(s: String, p: TextPaint, width: Int) =
            StaticLayout.Builder.obtain(s, 0, s.length, p, width).setAlignment(Layout.Alignment.ALIGN_NORMAL).setLineSpacing(1.5f, 1f).build()

        fun para(s: String, p: TextPaint = body, indent: Float = 0f, gap: Float = 6f) {
            val l = layout(s, p, (W - 2 * M - indent).toInt())
            ensure(l.height.toFloat())
            c.save(); c.translate(M + indent, y); l.draw(c); c.restore()
            y += l.height + gap
        }

        fun heading(s: String) {
            ensure(60f)
            y += 6f
            fill.color = YELLOW; c.drawRect(M, y, M + 4f, y + 15f, fill)
            c.drawText(s, M + 10f, y + 12.5f, h2)
            y += 24f
        }

        fun keyValues(rows: List<Pair<String, String>>) {
            rows.forEach { (k, v) ->
                val l = layout(v, body, (W - 2 * M - 170).toInt())
                ensure(l.height.toFloat() + 4)
                c.drawText(k, M, y + 10.5f, bold)
                c.save(); c.translate(M + 170, y); l.draw(c); c.restore()
                y += maxOf(16f, l.height + 4f)
            }
            y += 4f
        }

        /** Table with a yellow header row, zebra stripes and highlighted [flagged] rows (0-based). */
        fun table(headers: List<String>, rows: List<List<String>>, weights: List<Float>, flagged: Set<Int> = emptySet()) {
            val total = weights.sum()
            val widths = weights.map { it / total * (W - 2 * M) }
            val rowH = 17f
            fun header() {
                fill.color = YELLOW; c.drawRect(M, y, W - M, y + rowH + 2, fill)
                var x = M
                headers.forEachIndexed { i, h -> c.drawText(fit(h, bold, widths[i]), x + 4, y + 12.5f, TextPaint(bold).apply { textSize = 9f }); x += widths[i] }
                y += rowH + 2
            }
            ensure(rowH * 3); header()
            rows.forEachIndexed { r, cells ->
                if (y + rowH > BOTTOM) { newPage(); header() }
                fill.color = when { r in flagged -> FLAG; r % 2 == 1 -> ZEBRA; else -> Color.WHITE }
                c.drawRect(M, y, W - M, y + rowH, fill)
                var x = M
                cells.forEachIndexed { i, s -> c.drawText(fit(s, body, widths[i]), x + 4, y + 12f, TextPaint(body).apply { textSize = 9.5f }); x += widths[i] }
                c.drawLine(M, y + rowH, W - M, y + rowH, line)
                y += rowH
            }
            y += 8f
        }

        fun fit(s: String, p: Paint, w: Float): String {
            if (p.measureText(s) <= w - 6) return s
            var t = s
            while (t.isNotEmpty() && p.measureText("$t…") > w - 6) t = t.dropLast(1)
            return "$t…"
        }

        /** Scatter plot with optional best-fit line. Axes start at zero so the line's intercept is visible. */
        fun graph(title: String, xLabel: String, yLabel: String, pts: List<Pair<Double, Double>>, line: Pair<Double, Double>?) {
            val gh = 190f
            ensure(gh + 40)
            c.drawText(title, M, y + 10f, bold); y += 18f
            val left = M + 42; val right = W - M - 10; val top = y; val bottom = y + gh - 28
            val xMax = (pts.maxOf { it.first } * 1.15).coerceAtLeast(1e-6)
            val yMax = (pts.maxOf { it.second } * 1.15).coerceAtLeast(1e-6)
            fun px(x: Double) = (left + x / xMax * (right - left)).toFloat()
            fun py(v: Double) = (bottom - v / yMax * (bottom - top)).toFloat()
            val axis = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = INK; strokeWidth = 0.8f }
            for (i in 0..4) {
                val gy = top + (bottom - top) * i / 4
                c.drawLine(left, gy, right, gy, this.line)
                c.drawText(f("%.2f", yMax * (4 - i) / 4), M, gy + 3, small)
                val gx = left + (right - left) * i / 4
                c.drawText(f("%.2f", xMax * i / 4), gx - 8, bottom + 12, small)
            }
            c.drawLine(left, top, left, bottom, axis); c.drawLine(left, bottom, right, bottom, axis)
            line?.let { (slope, icpt) ->
                val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = INK; strokeWidth = 1.2f }
                // Draw the true line and let the plot area clip it (clamping the ends would change its slope).
                c.save(); c.clipRect(left, top, right, bottom)
                c.drawLine(px(0.0), py(icpt), px(xMax), py(icpt + slope * xMax), p)
                c.restore()
            }
            val dot = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = INK }
            val dotFill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = YELLOW }
            pts.forEach { (x, v) -> c.drawCircle(px(x), py(v), 4.2f, dot); c.drawCircle(px(x), py(v), 3f, dotFill) }
            c.drawText(xLabel, (left + right) / 2 - small.measureText(xLabel) / 2, bottom + 24, small)
            c.save(); c.rotate(-90f, M - 4, (top + bottom) / 2); c.drawText(yLabel, M - 4 - small.measureText(yLabel) / 2, (top + bottom) / 2, small); c.restore()
            y = bottom + 34
        }

        fun draw(r: PendulumRecord, n: RecordNotes) {
            val date = SimpleDateFormat("d MMM yyyy, HH:mm", Locale.ENGLISH).format(Date(r.createdAtMillis))
            c.drawText("Experiment: Simple pendulum", M, y + 14f, TextPaint(bold).apply { textSize = 17f }); y += 24f
            para("CBSE Class 11 · Section A · Experiment 7", small, gap = 8f)
            keyValues(listOf(
                "Name" to "________________________",
                "Class / Roll no." to "________________________",
                "Date" to date,
                "Device" to "${r.device} (gyroscope) · LabPulse ${r.appVersion}",
            ))

            heading("Aim")
            para("To find the acceleration due to gravity (g) with a simple pendulum, using the phone as the bob, and to find the effective length of the seconds pendulum from the L–T² graph.")
            heading("Apparatus")
            para("Smartphone (the bob, in a pouch) with its gyroscope, strong thread, rigid support, metre scale.")
            heading("Theory")
            para("For small swings the time period is T = 2π√(L/g), so g = 4π²L / T². L is measured from the point of suspension to the centre of the phone. A graph of L against T² is a straight line through the origin; its slope (T² per metre) gives g = 4π² / slope.")

            heading("Observation table")
            val flagged = r.trials.withIndex().filter { it.value.warnings.isNotEmpty() }.map { it.index }.toSet()
            table(
                listOf("#", "L (m)", "Osc.", "T (s)", "±σ (s)", "T² (s²)", "Amp. (°)", "g (m/s²)", "Quality"),
                r.trials.mapIndexed { i, t ->
                    listOf("${i + 1}", f("%.3f", t.lengthM), "${t.periods.size}", f("%.3f", t.meanPeriod), f("%.3f", t.stdPeriod),
                        f("%.3f", t.meanPeriod * t.meanPeriod), f("%.1f", t.amplitudeDeg), f("%.2f ± %.2f", t.g, r.deltaG(t)),
                        if (t.warnings.isEmpty()) "OK" else "Repeat")
                },
                listOf(0.5f, 1f, 0.7f, 1f, 1f, 1f, 1f, 1.6f, 1f), flagged,
            )
            if (flagged.isNotEmpty()) {
                para("Data-quality warnings (highlighted rows):", bold, gap = 2f)
                r.trials.forEachIndexed { i, t -> t.warnings.forEach { para("Trial ${i + 1}: $it", body, indent = 10f, gap = 2f) } }
                y += 6f
            }

            heading("Calculations")
            val rows = mutableListOf(
                "Mean g of trials" to f("%.3f m/s²", r.meanG),
                "Uncertainty (Δg)" to f("± %.3f m/s²  (Δg/g = ΔL/L + 2ΔT/T, ΔL = 1 mm)", r.finalDeltaG),
            )
            r.fit?.let {
                rows += "L–T² graph slope" to f("%.4f s²/m   (r² = %.4f)", it.slope, it.r2)
                rows += "g from graph" to f("4π² / slope = %.3f m/s²%s", it.g, if (r.usesGraph) "" else "  (not used: needs ≥3 lengths and r² ≥ 0.98)")
                if (r.usesGraph) rows += "Seconds pendulum length" to f("%.3f m  (length with T = 2 s)", it.secondsPendulumLengthM)
            }
            rows += "Reference g" to f("%.2f m/s²", r.gReference)
            rows += "Percentage error" to f("%.1f %%  (%s the reference)", abs(r.percentError), if (r.percentError >= 0) "above" else "below")
            keyValues(rows)

            if (r.distinctLengths >= 2 && r.fit != null) {
                graph("Graph: L–T² (points = trials, line = best fit)", "L (m)", "T² (s²)",
                    r.trials.map { it.lengthM to it.meanPeriod * it.meanPeriod }, r.fit.slope to r.fit.intercept)
            } else {
                para("L–T² graph: measure at least 2 (better 3+) different string lengths to draw it.", small)
            }
            val last = r.trials.last()
            if (last.periods.size >= 2) {
                graph("Graph: period of each oscillation (last trial)", "oscillation number", "T (s)",
                    last.periods.mapIndexed { i, p -> (i + 1).toDouble() to p }, null)
            }

            heading("Result")
            para(f("g = %.2f ± %.2f m/s²  (%s); percentage error %.1f %%.", r.finalG, r.finalDeltaG, r.finalMethod, abs(r.percentError)), bold)
            r.prediction?.takeIf { it.isNotBlank() }?.let { para("Student's prediction before measuring: \"${it.trim()}\"") }

            heading(if (n.fromAi) "Discussion (on-device AI, checked)" else "Discussion")
            para(n.summary)
            para("Likely sources of error:", bold, gap = 2f)
            n.errorSources.forEach { para("•  $it", indent = 8f, gap = 2f) }
            y += 4f
            para("Next time: ${n.improvement}")
            para(when {
                n.fromAi -> "Written by ${n.model ?: "the on-device model"} as JSON, then checked by code: schema, length, and every number matched against the measured data."
                n.rejected != null -> "The AI's answer was not used (${n.rejected}); this text was written by code from the measurements."
                else -> "Written by code from the measurements (no AI model was loaded)."
            }, small)

            heading("Precautions")
            listOf(
                "Keep the swing small (amplitude under 10°) so the formula T = 2π√(L/g) holds.",
                "Use a rigid support and an inextensible thread; the phone must not twist or slip in its pouch.",
                "Measure L from the point of suspension to the centre of the phone.",
                "Let the phone settle before the swing, and keep the swing in one vertical plane.",
                "Repeat each length and repeat any trial that is flagged.",
            ).forEach { para("•  $it", indent = 8f, gap = 2f) }
        }
    }
}
