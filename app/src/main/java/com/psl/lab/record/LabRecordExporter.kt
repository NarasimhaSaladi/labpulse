package com.psl.lab.record

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import com.psl.lab.ai.GenOptions
import com.psl.lab.ai.LlmEngine
import com.psl.lab.ai.RecordNotes
import com.psl.lab.ai.RecordNotesSchema
import com.psl.lab.ai.RecordNotesValidator
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** Builds the lab record: AI notes (validated JSON) → PDF + JSON in app storage → copy in Download/LabPulse. */
object LabRecordExporter {
    data class Output(val pdf: File, val json: File, val pages: Int, val notes: RecordNotes, val publicPdf: Uri?, val aiMs: Long)

    const val AI_TIMEOUT_SEC = 120L

    /** Asks the model for the notes JSON (blocking) and validates it; falls back to scripted notes on any problem. */
    fun notes(record: PendulumRecord, engine: LlmEngine?, wrap: (String) -> String, hindi: Boolean): RecordNotes {
        val facts = record.factSheet()
        fun fallback(reason: String?, model: String?) = RecordNotesValidator.scripted(
            record.finalG, record.gReference, record.percentError, record.prediction, record.trialsToRepeat,
            record.trials.maxOf { it.amplitudeDeg }, record.usesGraph, reason, model)
        if (engine == null) return fallback(null, null)

        val done = CountDownLatch(1)
        var text: String? = null
        var error: Throwable? = null
        try {
            engine.generate(wrap(RecordNotesSchema.prompt(facts, hindi)), onChunk = {},
                onDone = { text = it; done.countDown() }, onError = { error = it; done.countDown() }, options = GenOptions.RECORD)
        } catch (t: Throwable) {
            return fallback("model error: ${t.message}", engine.description)
        }
        if (!done.await(AI_TIMEOUT_SEC, TimeUnit.SECONDS)) return fallback("model took longer than $AI_TIMEOUT_SEC s", engine.description)
        error?.let { return fallback("model error: ${it.message}", engine.description) }
        val (notes, reason) = RecordNotesValidator.validate(text.orEmpty(), facts, engine.description)
        return notes ?: fallback(reason, engine.description)
    }

    fun export(context: Context, record: PendulumRecord, notes: RecordNotes, aiMs: Long = 0): Output {
        val dir = File(context.getExternalFilesDir(null), "records").apply { mkdirs() }
        val base = "LabPulse_Pendulum_" + SimpleDateFormat("yyyyMMdd_HHmmss", Locale.ROOT).format(Date(record.createdAtMillis))
        val pdf = File(dir, "$base.pdf")
        val json = File(dir, "$base.json")
        val pages = LabRecordPdf.write(record, notes, pdf)
        json.writeText(record.toJson(notes).put("ai_notes_schema", org.json.JSONObject(RecordNotesSchema.JSON_SCHEMA)).toString(2))
        val publicUri = runCatching { copyToDownloads(context, pdf) }.getOrNull()
        return Output(pdf, json, pages, notes, publicUri, aiMs)
    }

    /** Android 10+: a copy in Download/LabPulse that the student can open from the Files app (no permission needed). */
    private fun copyToDownloads(context: Context, file: File): Uri? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return null
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, file.name)
            put(MediaStore.MediaColumns.MIME_TYPE, "application/pdf")
            put(MediaStore.MediaColumns.RELATIVE_PATH, "Download/LabPulse")
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        val resolver = context.contentResolver
        val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values) ?: return null
        try {
            resolver.openOutputStream(uri)!!.use { out -> file.inputStream().use { it.copyTo(out) } }
            resolver.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
            return uri
        } catch (t: Throwable) {
            resolver.delete(uri, null, null)
            throw t
        }
    }
}
