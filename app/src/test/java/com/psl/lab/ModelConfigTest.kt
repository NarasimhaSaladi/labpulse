package com.psl.lab

import com.psl.lab.ai.ModelConfig
import com.psl.lab.ai.Runtime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.File
import java.nio.file.Files

class ModelConfigTest {
    private val builtIn = File("src/main/assets/models.json").readText()

    @Test fun shippedConfigParsesAndDefaultsToQwen35OnLiteRtLm() {
        val c = ModelConfig.parse(builtIn, "built-in")
        val d = c.default!!
        assertEquals("qwen35-2b-gpu", d.id)
        assertEquals(Runtime.LITERT_LM, d.runtime)
        assertEquals(2_042_986_496L, d.approxBytes)
        assertEquals("https://huggingface.co/litert-community/Qwen3.5-2B/resolve/main/Qwen3.5-2B_int8_gpu_composite_v0200.litertlm", d.downloadUrl)
        assertEquals("cpu", c.byId("qwen35-2b-cpu")!!.backend)
        // Both runtimes are represented.
        assertTrue(c.models.any { it.runtime == Runtime.MEDIAPIPE })
        // Open models must carry size + hash so skip-if-present and offline Verify work.
        c.models.filter { !it.gated }.forEach {
            assertTrue("${it.id} needs bytes", it.approxBytes > 0)
            assertTrue("${it.id} needs sha256", it.sha256?.length == 64)
        }
    }

    @Test fun runtimeFollowsFileExtension() {
        assertEquals(Runtime.MEDIAPIPE, Runtime.forFileName("gemma3-1b-it-int4.task"))
        assertEquals(Runtime.MEDIAPIPE, Runtime.forFileName("x.BIN"))
        assertEquals(Runtime.LITERT_LM, Runtime.forFileName("Qwen3.5-2B_int8.litertlm"))
        assertNull(Runtime.forFileName("model.gguf"))
    }

    @Test fun directUrlEntryAndOptionalFields() {
        val c = ModelConfig.parse("""{"models":[{"id":"m","file":"m.litertlm","url":"https://example.com/m.litertlm"}]}""", "t")
        val m = c.default!!
        assertNull(c.defaultId)
        assertEquals("m", m.title)
        assertNull(m.metaUrl)
        assertEquals("gpu", m.backend)
        assertEquals(0L, m.approxBytes)
        assertNull(m.contextTokens)
        val tuned = ModelConfig.parse("""{"models":[{"id":"m","file":"m.task","repo":"a/b","contextTokens":2048,"cpuThreads":3}]}""", "t").default!!
        assertEquals(2048, tuned.contextTokens)
        assertEquals(3, tuned.cpuThreads)
    }

    @Test fun rejectsBadEntriesWithReadableReasons() {
        fun reason(json: String): String = try {
            ModelConfig.parse(json, "t"); fail("expected rejection"); ""
        } catch (e: IllegalArgumentException) { e.message!! }
        assertTrue(reason("{not json").contains("not valid JSON"))
        assertTrue(reason("""{"models":[]}""").contains("empty"))
        assertTrue(reason("""{"models":[{"id":"a","file":"a.gguf","repo":"r/x"}]}""").contains(".litertlm"))
        assertTrue(reason("""{"models":[{"id":"a","file":"a.task"}]}""").contains("repo"))
        assertTrue(reason("""{"models":[{"id":"a","file":"../a.task","repo":"r/x"}]}""").contains("file name"))
        assertTrue(reason("""{"models":[{"id":"a","file":"a.task","repo":"r/x","backend":"npu"}]}""").contains("backend"))
        assertTrue(reason("""{"models":[{"id":"a","file":"a.task","repo":"r/x","sha256":"abc"}]}""").contains("sha256"))
        assertTrue(reason("""{"models":[{"id":"a","file":"a.task","repo":"r/x","contextTokens":10}]}""").contains("contextTokens"))
        assertTrue(reason("""{"models":[{"id":"a","file":"a.task","repo":"r/x","cpuThreads":64}]}""").contains("cpuThreads"))
        assertTrue(reason("""{"models":[{"id":"a","file":"a.task","repo":"r/x"},{"id":"a","file":"b.task","repo":"r/x"}]}""").contains("duplicate"))
        assertTrue(reason("""{"default":"zz","models":[{"id":"a","file":"a.task","repo":"r/x"}]}""").contains("default"))
    }

    @Test fun phoneOverrideWinsButBrokenOverrideFallsBackToBuiltIn() {
        val dir = Files.createTempDirectory("cfg").toFile()
        val f = File(dir, ModelConfig.FILE_NAME)
        assertEquals("built-in", ModelConfig.load({ builtIn }, f).source)

        f.writeText("""{"default":"x","models":[{"id":"x","file":"x.litertlm","repo":"a/b"}]}""")
        val over = ModelConfig.load({ builtIn }, f)
        assertEquals(f.absolutePath, over.source)
        assertEquals(listOf("x"), over.models.map { it.id })

        f.writeText("""{"models": oops""")
        val fallback = ModelConfig.load({ builtIn }, f)
        assertEquals("built-in", fallback.source)
        assertNotNull(fallback.warning)
        assertEquals("qwen35-2b-gpu", fallback.default!!.id)
        dir.deleteRecursively()
    }
}
