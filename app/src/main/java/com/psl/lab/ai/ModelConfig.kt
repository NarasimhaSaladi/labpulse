package com.psl.lab.ai

import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * The list of models the app offers, read from JSON so models can be swapped without a rebuild.
 *  - built-in: app/src/main/assets/models.json (shipped in the APK)
 *  - override: <app files>/models.json on the phone (adb push / edit), used instead when present and valid
 */
data class ModelConfig(
    val defaultId: String?,
    val models: List<ModelSpec>,
    val source: String,
    val warning: String? = null,
) {
    fun byId(id: String?): ModelSpec? = models.firstOrNull { it.id == id }
    fun byFileName(name: String): ModelSpec? = models.firstOrNull { it.fileName == name }
    val default: ModelSpec? get() = byId(defaultId) ?: models.firstOrNull()

    companion object {
        const val FILE_NAME = "models.json"

        /** Override file wins; if it is broken, the built-in list is used and [warning] says why. */
        fun load(builtIn: () -> String, override: File): ModelConfig {
            if (override.isFile) {
                try {
                    return parse(override.readText(), override.absolutePath)
                } catch (e: Exception) {
                    return parse(builtIn(), "built-in").copy(warning = "Ignored ${override.name}: ${e.message}")
                }
            }
            return parse(builtIn(), "built-in")
        }

        /** Throws IllegalArgumentException with a readable reason when the JSON is unusable. */
        fun parse(text: String, source: String): ModelConfig {
            val root = try {
                JSONObject(text)
            } catch (e: Exception) {
                throw IllegalArgumentException("not valid JSON (${e.message})")
            }
            val arr: JSONArray = root.optJSONArray("models") ?: throw IllegalArgumentException("missing \"models\" list")
            val seen = HashSet<String>()
            val models = (0 until arr.length()).map { i ->
                val o = arr.optJSONObject(i) ?: throw IllegalArgumentException("models[$i] is not an object")
                spec(o, i).also { if (!seen.add(it.id)) throw IllegalArgumentException("duplicate id \"${it.id}\"") }
            }
            if (models.isEmpty()) throw IllegalArgumentException("\"models\" is empty")
            val defaultId = root.optString("default", "").ifEmpty { null }
            if (defaultId != null && models.none { it.id == defaultId }) {
                throw IllegalArgumentException("default \"$defaultId\" is not in the list")
            }
            return ModelConfig(defaultId, models, source)
        }

        private fun spec(o: JSONObject, i: Int): ModelSpec {
            fun req(key: String) = o.optString(key, "").trim().ifEmpty { throw IllegalArgumentException("models[$i] needs \"$key\"") }
            val id = req("id")
            val file = req("file")
            if (file.contains('/') || file.contains('\\')) throw IllegalArgumentException("$id: \"file\" must be a file name, not a path")
            if (Runtime.forFileName(file) == null) throw IllegalArgumentException("$id: \"$file\" must end in .task, .bin or .litertlm")
            val bytes = o.optLong("bytes", 0L)
            if (bytes < 0) throw IllegalArgumentException("$id: \"bytes\" can't be negative")
            val backend = o.optString("backend", "gpu").lowercase()
            if (backend != "gpu" && backend != "cpu") throw IllegalArgumentException("$id: \"backend\" must be gpu or cpu")
            val template = o.optString("chatTemplate", "none").lowercase()
            if (template != "none" && template != "gemma") throw IllegalArgumentException("$id: \"chatTemplate\" must be none or gemma")
            val title = o.optString("title", id)
            val gated = o.optBoolean("gated", false)
            val note = o.optString("note", "")
            val repo = o.optString("repo", "").trim()
            val url = o.optString("url", "").trim()
            val sha = o.optString("sha256", "").trim().lowercase().ifEmpty { null }
            if (sha != null && !ModelDownloader.HEX64.matches(sha)) throw IllegalArgumentException("$id: \"sha256\" must be 64 hex characters")
            fun optInt(key: String, range: IntRange): Int? {
                if (!o.has(key) || o.isNull(key)) return null
                val v = o.optInt(key, Int.MIN_VALUE)
                if (v !in range) throw IllegalArgumentException("$id: \"$key\" must be a whole number ${range.first}-${range.last}")
                return v
            }
            val ctx = optInt("contextTokens", 256..32768)
            val threads = optInt("cpuThreads", 1..16)
            return when {
                repo.isNotEmpty() -> ModelSpec.hf(id, title, repo, file, bytes, gated, note, backend, template, sha, ctx, threads)
                url.startsWith("https://") || url.startsWith("http://") ->
                    ModelSpec(id, title, file, bytes, gated, note, downloadUrl = url, metaUrl = null, pageUrl = url,
                        backend = backend, chatTemplate = template, sha256 = sha, contextTokens = ctx, cpuThreads = threads)
                else -> throw IllegalArgumentException("$id: needs \"repo\" (Hugging Face) or an http(s) \"url\"")
            }
        }
    }
}
