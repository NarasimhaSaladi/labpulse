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
    /** Preferred backend when loading: "gpu" or "cpu". */
    val backend: String = "gpu",
    /** "gemma" wraps prompts in the Gemma turn markup (MediaPipe only); "none" sends plain text. */
    val chatTemplate: String = "none",
    /** Expected SHA-256 from models.json. Lets imported / USB-pushed copies be verified offline. */
    val sha256: String? = null,
    /** KV-cache size (prompt + answer tokens); null = [EngineSettings.DEFAULT_CONTEXT]. */
    val contextTokens: Int? = null,
    /** CPU decode threads; null = the phone's fast cores. */
    val cpuThreads: Int? = null,
) {
    val runtime: Runtime? get() = Runtime.forFileName(fileName)

    companion object {
        fun hf(id: String, title: String, repo: String, file: String, approxBytes: Long, gated: Boolean, note: String,
               backend: String = "gpu", chatTemplate: String = "none", sha256: String? = null,
               contextTokens: Int? = null, cpuThreads: Int? = null) = ModelSpec(
            id, title, file, approxBytes, gated, note,
            downloadUrl = "https://huggingface.co/$repo/resolve/main/$file",
            metaUrl = "https://huggingface.co/api/models/$repo/tree/main",
            pageUrl = "https://huggingface.co/$repo",
            backend = backend,
            chatTemplate = chatTemplate,
            sha256 = sha256,
            contextTokens = contextTokens,
            cpuThreads = cpuThreads,
        )
    }
}

/** What is stored for one file in the models folder (see [ModelDownloader.inventory]). */
enum class ModelState(val label: String, val usable: Boolean) {
    VERIFIED("✅ verified (SHA-256 matches)", true),
    SIZE_OK("☑ size matches, checksum not checked yet (tap Verify)", true),
    INCOMPLETE("⏸ partial download (Download resumes it)", false),
    WRONG_SIZE("⚠ wrong size: incomplete copy or a different file", false),
    CORRUPT("❌ checksum mismatch: delete and download again", false),
    UNLISTED("• not in the model list (can still be loaded)", true),
}

data class StoredModel(val file: File, val bytes: Long, val spec: ModelSpec?, val state: ModelState)

sealed class VerifyResult {
    data class Verified(val sha256: String) : VerifyResult()
    data class Mismatch(val expected: String, val actual: String) : VerifyResult()
    /** No reference hash is known (not in models.json and never downloaded by the app). */
    data class NoReference(val actual: String) : VerifyResult()
    data class WrongSize(val have: Long, val expected: Long) : VerifyResult()
    object Missing : VerifyResult()
    object Cancelled : VerifyResult()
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

    /** Usable file on disk, or null. Cheap (no hashing): see [stateOf]. */
    fun installed(spec: ModelSpec): File? {
        val f = fileFor(spec)
        return if (f.isFile && stateOf(f, spec).usable) f else null
    }

    /** Marker "<size> <sha256|unverified|mismatch>" written after a download or a Verify. */
    private fun readMarker(f: File): Pair<Long?, String?>? {
        val m = File(f.path + ".ok")
        if (!m.isFile) return null
        val parts = m.readText().trim().split(' ')
        return parts.getOrNull(0)?.toLongOrNull() to parts.getOrNull(1)
    }

    private fun stateOf(f: File, spec: ModelSpec?): ModelState {
        if (spec == null) return ModelState.UNLISTED
        val size = f.length()
        val marker = readMarker(f)
        if (marker == null) {
            // Imported / adb-pushed copies have no marker; accept them when the size matches the list exactly.
            return if (size == spec.approxBytes) ModelState.SIZE_OK else ModelState.WRONG_SIZE
        }
        val (markedSize, sha) = marker
        return when {
            markedSize != size -> ModelState.WRONG_SIZE
            sha == "mismatch" -> ModelState.CORRUPT
            sha != null && HEX64.matches(sha) ->
                if (spec.sha256 != null && !spec.sha256.equals(sha, ignoreCase = true)) ModelState.CORRUPT else ModelState.VERIFIED
            else -> ModelState.SIZE_OK
        }
    }

    /** Every model file (and partial download) in the folder, matched against the model list. */
    fun inventory(specs: List<ModelSpec>): List<StoredModel> {
        val files = dir.listFiles()?.filter { it.isFile } ?: return emptyList()
        return files.mapNotNull { f ->
            when {
                f.name.endsWith(".part") -> {
                    val spec = specs.firstOrNull { it.fileName == f.name.removeSuffix(".part") }
                    StoredModel(f, f.length(), spec, ModelState.INCOMPLETE)
                }
                Runtime.forFileName(f.name) != null -> {
                    val spec = specs.firstOrNull { it.fileName == f.name }
                    StoredModel(f, f.length(), spec, stateOf(f, spec))
                }
                else -> null
            }
        }.sortedBy { it.file.name }
    }

    /**
     * Reason a file must not be loaded, or null if it's fine. Loading a truncated model can crash the
     * native runtime (killing the app), so this is checked before every Load.
     */
    fun loadBlocker(f: File, spec: ModelSpec?): String? {
        if (!f.isFile) return "${f.name} is missing."
        if (spec == null) return null
        if (spec.approxBytes > 0 && f.length() != spec.approxBytes) {
            return "%s is incomplete or a different file: %.1f MB on the phone, %.1f MB expected. Delete it and download again."
                .format(f.name, f.length() / 1e6, spec.approxBytes / 1e6)
        }
        if (f.parentFile == dir && stateOf(f, spec) == ModelState.CORRUPT) {
            return "${f.name} failed the checksum check. Delete it and download again."
        }
        return null
    }

    /** Re-hashes the stored file (takes ~10-30 s per GB) and records the result for [inventory]. */
    fun verify(spec: ModelSpec, onProgress: (done: Long, total: Long) -> Unit = { _, _ -> }, isCancelled: () -> Boolean = { false }): VerifyResult {
        val f = fileFor(spec)
        if (!f.isFile) return VerifyResult.Missing
        if (spec.approxBytes > 0 && f.length() != spec.approxBytes) return VerifyResult.WrongSize(f.length(), spec.approxBytes)
        val actual = sha256(f, isCancelled, onProgress) ?: return VerifyResult.Cancelled
        val expected = spec.sha256 ?: readMarker(f)?.second?.takeIf { HEX64.matches(it) }
            ?: return VerifyResult.NoReference(actual)
        return if (actual.equals(expected, ignoreCase = true)) {
            markerFor(spec).writeText("${f.length()} $actual")
            VerifyResult.Verified(actual)
        } else {
            markerFor(spec).writeText("${f.length()} mismatch")
            VerifyResult.Mismatch(expected, actual)
        }
    }

    fun partialBytes(spec: ModelSpec): Long = partFor(spec).let { if (it.isFile) it.length() else 0L }

    fun delete(spec: ModelSpec) = deleteFile(fileFor(spec))

    /** Deletes a model file together with its partial download and marker. */
    fun deleteFile(f: File) {
        val base = f.path.removeSuffix(".part")
        File(base).delete(); File("$base.part").delete(); File("$base.ok").delete()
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
        val expectedSha = meta?.second ?: spec.sha256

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
                setRequestProperty("User-Agent", "LabPulse/0.1")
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

    private fun sha256(f: File, isCancelled: () -> Boolean, onProgress: (Long, Long) -> Unit = { _, _ -> }): String? {
        val md = MessageDigest.getInstance("SHA-256")
        val total = f.length()
        var done = 0L
        var lastReport = 0L
        f.inputStream().use { input ->
            val buf = ByteArray(1 shl 20)
            while (true) {
                if (isCancelled()) return null
                val n = input.read(buf)
                if (n < 0) break
                md.update(buf, 0, n)
                done += n
                if (done - lastReport >= 20_000_000L) { lastReport = done; onProgress(done, total) }
            }
        }
        onProgress(done, total)
        return md.digest().joinToString("") { "%02x".format(it) }
    }

    companion object {
        val HEX64 = Regex("[0-9a-fA-F]{64}")
    }
}
