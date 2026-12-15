package com.psl.lab

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.psl.lab.ai.DownloadResult
import com.psl.lab.ai.ModelDownloader
import com.psl.lab.ai.ModelSpec
import com.psl.lab.ai.ModelState
import com.psl.lab.ai.VerifyResult
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.io.RandomAccessFile
import java.net.HttpURLConnection
import java.net.URL

/**
 * Real Hugging Face HTTPS download on the device, into app storage like the real models folder:
 * download → cancel part-way → resume → SHA-256 verified → skipped when present → corrupt → caught → delete.
 * Uses a 7 MB public file (Qwen2.5-0.5B tokenizer.json) so it is quick; skipped without internet.
 */
@RunWith(AndroidJUnit4::class)
class ModelStorageE2ETest {
    private val ctx = InstrumentationRegistry.getInstrumentation().targetContext
    private lateinit var dir: File

    private val spec = ModelSpec.hf(
        id = "e2e", title = "E2E test file", repo = "Qwen/Qwen2.5-0.5B-Instruct", file = "tokenizer.json",
        approxBytes = 7_031_645, gated = false, note = "",
        sha256 = "c0382117ea329cdf097041132f6d735924b697924d6f6fc3945713e96ce87539",
    ).copy(
        metaUrl = null, // force the hash from config (as for models.json entries)
        // Saved under a model extension: the models list (inventory) only shows .litertlm / .task / .bin files.
        fileName = "e2e-test.task",
    )

    @Before fun setUp() {
        dir = File(ctx.getExternalFilesDir(null), "e2e-models").apply { deleteRecursively(); mkdirs() }
        assumeTrue("needs internet", online())
    }

    @After fun tearDown() { dir.deleteRecursively() }

    private fun online() = runCatching {
        (URL("https://huggingface.co").openConnection() as HttpURLConnection).run {
            connectTimeout = 5000; readTimeout = 5000; requestMethod = "HEAD"; responseCode in 200..399
        }
    }.getOrDefault(false)

    @Test fun fullLifecycle() {
        val d = ModelDownloader(dir, 0)

        // 1. Cancel after ~2 MB: only a .part is left, the model is not "installed".
        var seen = 0L
        val first = d.download(spec, null, onProgress = { done, _ -> seen = done }, isCancelled = { seen > 2_000_000 })
        assertTrue("$first", first is DownloadResult.Cancelled)
        assertTrue(d.partialBytes(spec) > 0)
        assertFalse(d.fileFor(spec).exists())
        assertEquals(ModelState.INCOMPLETE, d.inventory(listOf(spec)).single().state)

        // 2. Resume: finishes and is verified against the configured hash.
        val second = d.download(spec, null)
        assertTrue("$second", second is DownloadResult.Ready && !second.alreadyPresent)
        assertEquals(spec.approxBytes, d.fileFor(spec).length())
        assertEquals(ModelState.VERIFIED, d.inventory(listOf(spec)).single().state)

        // 3. Already present → returns at once.
        val third = d.download(spec, null)
        assertTrue("$third", third is DownloadResult.Ready && third.alreadyPresent)

        // 4. Flip one byte: re-verify catches it and the file is blocked from loading.
        RandomAccessFile(d.fileFor(spec), "rw").use { it.seek(1000); val b = it.read(); it.seek(1000); it.write(b xor 1) }
        assertTrue(d.verify(spec) is VerifyResult.Mismatch)
        assertEquals(ModelState.CORRUPT, d.inventory(listOf(spec)).single().state)
        assertNotNull(d.loadBlocker(d.fileFor(spec), spec))

        // 5. Delete removes the file and its markers.
        d.delete(spec)
        assertTrue(dir.listFiles().orEmpty().isEmpty())
    }
}
