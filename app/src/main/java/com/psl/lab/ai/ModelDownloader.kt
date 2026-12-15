package com.psl.lab.ai

import org.json.JSONArray
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

data class ModelSpec(
    val id: String,
    val title: String,
    val fileName: String,
    val approxBytes: Long,
    val gated: Boolean,
    val note: String,
    val downloadUrl: String,
    /** Hugging Face tree API URL, used to fetch the exact size + SHA-256 before downloading. */
    val metaUrl: String?,
    val pageUrl: String,
) {
    companion object {
        fun hf(id: String, title: String, repo: String, file: String, approxBytes: Long, gated: Boolean, note: String) = ModelSpec(
            id, title, file, approxBytes, gated, note,
            downloadUrl = "https://huggingface.co/$repo/resolve/main/$file",
            metaUrl = "https://huggingface.co/api/models/$repo/tree/main",
            pageUrl = "https://huggingface.co/$repo",
        )
    }
}

/** Model tiers for the day-1 bench and later model switching (small = hot / low battery, large = cool / charging). */
object ModelCatalog {
    val ALL = listOf(
        ModelSpec.hf("qwen25-05b", "Qwen 2.5 0.5B (q8) · small tier", "litert-community/Qwen2.5-0.5B-Instruct",
            "Qwen2.5-0.5B-Instruct_multi-prefill-seq_q8_ekv1280.task", 546_660_344, false, "Open, no login needed. Fastest."),
        ModelSpec.hf("gemma3-1b", "Gemma 3 1B (int4) · default tier", "litert-community/Gemma3-1B-IT",
            "gemma3-1b-it-int4.task", 554_661_243, true, "Needs Hugging Face token + accepted Gemma licence."),
        ModelSpec.hf("qwen25-15b", "Qwen 2.5 1.5B (q8) · large tier", "litert-community/Qwen2.5-1.5B-Instruct",
            "Qwen2.5-1.5B-Instruct_multi-prefill-seq_q8_ekv1280.task", 1_597_913_616, false, "Open, no login needed."),
        ModelSpec.hf("gemma3n-e2b", "Gemma 3n E2B (int4) · best Hindi", "google/gemma-3n-E2B-it-litert-preview",
            "gemma-3n-E2B-it-int4.task", 3_136_226_711, true, "Needs token + licence (manual approval). Big: Wi-Fi only."),
    )
}

sealed class DownloadResult {
    data class Ready(val file: File, val alreadyPresent: Boolean) : DownloadResult()
    data class Failed(val reason: String, val needsLicence: Boolean = false) : DownloadResult()
    object Cancelled : DownloadResult()
}

/**
 * Resumable, verified model download (plain JVM code, unit-tested with a local HTTP server).
 *  - skips if the model is already on the phone and was verified before
 *  - resumes a broken download from the .part file (HTTP Range)
 *  - checks free space, then verifies size + SHA-256 before the file becomes usable
 *  - sends the Hugging Face token only to the original host, never to the CDN it redirects to
 */
class ModelDownloader(private val dir: File, private val safetyMarginBytes: Long = 100_000_000L) {

    fun fileFor(spec: ModelSpec) = File(dir, spec.fileName)
    private fun partFor(spec: ModelSpec) = File(dir, spec.fileName + ".part")
    private fun markerFor(spec: ModelSpec) = File(dir, spec.fileName + ".ok")

    /** Verified file on disk, or null. Cheap: compares size with the marker written after verification. */
    fun installed(spec: ModelSpec): File? {
        val f = fileFor(spec)
        val m = markerFor(spec)
        if (!f.isFile) return null
        // Imported / adb-pushed copies have no marker; accept them when the size matches the catalog exactly.
        if (!m.isFile) return if (f.length() == spec.approxBytes) f else null
        val size = m.readText().trim().split(' ').firstOrNull()?.toLongOrNull()
        return if (size == f.length()) f else null
    }

    fun partialBytes(spec: ModelSpec): Long = partFor(spec).let { if (it.isFile) it.length() else 0L }

    fun delete(spec: ModelSpec) {
        fileFor(spec).delete(); partFor(spec).delete(); markerFor(spec).delete()
    }

    fun download(
        spec: ModelSpec,
        token: String?,
        onProgress: (done: Long, total: Long) -> Unit = { _, _ -> },
        isCancelled: () -> Boolean = { false },
    ): DownloadResult {
        installed(spec)?.let { return DownloadResult.Ready(it, alreadyPresent = true) }
        dir.mkdirs()
        val auth = token?.trim()?.takeIf { it.isNotEmpty() }

        val meta = try {
            fetchMeta(spec, auth)
        } catch (e: LicenceException) {
            return licenceFailure(spec, auth)
        } catch (e: IOException) {
            return DownloadResult.Failed("No internet connection (${e.message}). Connect to Wi-Fi; download is needed only once.")
        }
        val expectedSize = meta?.first
        val expectedSha = meta?.second

        val part = partFor(spec)
        var have = partialBytes(spec)
        if (expectedSize != null && have > expectedSize) { part.delete(); have = 0 }
        val need = (expectedSize ?: spec.approxBytes) - have + safetyMarginBytes
        if (dir.usableSpace in 1 until need) {
            return DownloadResult.Failed("Not enough storage: need %.1f GB free, have %.1f GB.".format(need / 1e9, dir.usableSpace / 1e9))
        }

        try {
            var restarted = false
            while (true) {
                val conn = open(spec.downloadUrl, auth, rangeFrom = have)
                val code = conn.responseCode
                when {
                    code == 401 || code == 403 -> { conn.disconnect(); return licenceFailure(spec, auth) }
                    code == 404 -> { conn.disconnect(); return DownloadResult.Failed("Model file not found on the server (404).") }
                    code == 416 -> { // Range not satisfiable: .part is already complete (or bogus).
                        conn.disconnect()
                        if (expectedSize != null && have == expectedSize) break
                        if (restarted) return DownloadResult.Failed("Server rejected resume (416).")
                        part.delete(); have = 0; restarted = true; continue
                    }
                    code == 200 || code == 206 -> {
                        val append = code == 206 && have > 0
                        if (!append) have = 0 // server ignored Range → start over
                        val len = conn.getHeaderFieldLong("Content-Length", -1)
                        val total = expectedSize ?: if (len >= 0) have + len else -1
                        val r = conn.inputStream.use { copy(it, part, append, have, total, onProgress, isCancelled) }
                        conn.disconnect()
                        if (r == null) return DownloadResult.Cancelled
                        have = r
                        break
                    }
                    else -> { conn.disconnect(); return DownloadResult.Failed("Download failed: HTTP $code.") }
                }
            }
        } catch (e: IOException) {
            return DownloadResult.Failed("Connection lost at %.0f MB (${e.message}). Tap Download again to resume.".format(partialBytes(spec) / 1e6))
        }

        if (expectedSize != null && part.length() != expectedSize) {
            return DownloadResult.Failed("Incomplete file (%d of %d bytes). Tap Download again to resume.".format(part.length(), expectedSize))
        }
        if (expectedSha != null) {
            val actual = sha256(part, isCancelled) ?: return DownloadResult.Cancelled
            if (!actual.equals(expectedSha, ignoreCase = true)) {
                part.delete()
                return DownloadResult.Failed("Downloaded file is corrupted (checksum mismatch). It was deleted; please download again.")
            }
        }
        val dest = fileFor(spec)
        dest.delete()
        if (!part.renameTo(dest)) return DownloadResult.Failed("Could not save the model file.")
        markerFor(spec).writeText("${dest.length()} ${expectedSha ?: "unverified"}")
        return DownloadResult.Ready(dest, alreadyPresent = false)
    }

    private class LicenceException : IOException()

    private fun licenceFailure(spec: ModelSpec, auth: String?) = DownloadResult.Failed(
        if (auth == null) "${spec.title} is gated. Accept the licence on Hugging Face and paste a read token."
        else "Hugging Face refused the token. Check it is valid and that this account accepted the licence.",
        needsLicence = true,
    )

    /** (size, sha256) from the HF tree API; null if the API isn't available (download still works, unverified). */
    private fun fetchMeta(spec: ModelSpec, auth: String?): Pair<Long, String?>? {
        val url = spec.metaUrl ?: return null
        val conn = open(url, auth, rangeFrom = 0)
        try {
            val code = conn.responseCode
            if (code == 401 || code == 403) throw LicenceException()
            if (code != 200) return null
            val arr = JSONArray(conn.inputStream.bufferedReader().readText())
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                if (o.optString("path") != spec.fileName) continue
                val lfs = o.optJSONObject("lfs")
                val sha = lfs?.optString("oid")?.takeIf { Regex("[0-9a-fA-F]{64}").matches(it) }
                val size = lfs?.optLong("size", -1)?.takeIf { it > 0 } ?: o.optLong("size", -1)
                return if (size > 0) size to sha else null
            }
            return null
        } catch (e: org.json.JSONException) {
            return null
        } finally {
            conn.disconnect()
        }
    }

    /** Follows redirects manually so the token is never sent to a different host (e.g. the CDN). */
    private fun open(url: String, auth: String?, rangeFrom: Long): HttpURLConnection {
        val originHost = URL(url).host
        var current = URL(url)
        repeat(6) {
            val c = (current.openConnection() as HttpURLConnection).apply {
                instanceFollowRedirects = false
                connectTimeout = 15_000
                readTimeout = 30_000
                setRequestProperty("User-Agent", "PocketScienceLab/0.1")
                if (auth != null && current.host == originHost) setRequestProperty("Authorization", "Bearer $auth")
                if (rangeFrom > 0) setRequestProperty("Range", "bytes=$rangeFrom-")
            }
            val code = c.responseCode
            if (code in 300..399 && code != 304) {
                val loc = c.getHeaderField("Location") ?: return c
                c.disconnect()
                current = URL(current, loc)
            } else return c
        }
        throw IOException("Too many redirects")
    }

    /** Returns total bytes in the .part file, or null if cancelled (the .part is kept for resume). */
    private fun copy(
        input: InputStream, part: File, append: Boolean, startAt: Long, total: Long,
        onProgress: (Long, Long) -> Unit, isCancelled: () -> Boolean,
    ): Long? {
        var done = startAt
        var lastReport = 0L
        FileOutputStream(part, append).use { out ->
            val buf = ByteArray(1 shl 16)
            while (true) {
                if (isCancelled()) return null
                val n = input.read(buf)
                if (n < 0) break
                out.write(buf, 0, n)
                done += n
                if (done - lastReport >= 1_000_000L) { lastReport = done; onProgress(done, total) }
            }
        }
        onProgress(done, total)
        return done
    }

    private fun sha256(f: File, isCancelled: () -> Boolean): String? {
        val md = MessageDigest.getInstance("SHA-256")
        f.inputStream().use { input ->
            val buf = ByteArray(1 shl 20)
            while (true) {
                if (isCancelled()) return null
                val n = input.read(buf)
                if (n < 0) break
                md.update(buf, 0, n)
            }
        }
        return md.digest().joinToString("") { "%02x".format(it) }
    }
}
