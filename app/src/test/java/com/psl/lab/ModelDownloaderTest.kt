package com.psl.lab

import com.psl.lab.ai.DownloadResult
import com.psl.lab.ai.ModelDownloader
import com.psl.lab.ai.ModelSpec
import com.psl.lab.ai.ModelState
import com.psl.lab.ai.VerifyResult
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.net.InetAddress
import java.net.ServerSocket
import java.nio.file.Files
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread
import kotlin.random.Random

class ModelDownloaderTest {
    private val body = Random(7).nextBytes(300_000)
    private val sha = MessageDigest.getInstance("SHA-256").digest(body).joinToString("") { "%02x".format(it) }
    private lateinit var server: ServerSocket
    private lateinit var dir: File
    private val fileHits = AtomicInteger()
    private var advertisedSha = sha
    private var requireToken = false
    private val cdnAuthHeaders = mutableListOf<String?>()
    private val ranges = mutableListOf<String?>()

    private class Resp(val code: Int, val body: ByteArray = ByteArray(0), val headers: Map<String, String> = emptyMap())

    /** Minimal HTTP/1.1 server (one request per connection); the JDK HttpServer isn't on the Android test classpath. */
    private fun startServer(handler: (path: String, headers: Map<String, String>) -> Resp) {
        server = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))
        thread(isDaemon = true) {
            while (!server.isClosed) {
                val sock = try { server.accept() } catch (e: Exception) { break }
                sock.use { s ->
                    val r = s.getInputStream().bufferedReader(Charsets.ISO_8859_1)
                    val path = r.readLine()?.split(' ')?.getOrNull(1) ?: return@use
                    val h = mutableMapOf<String, String>()
                    while (true) {
                        val line = r.readLine() ?: break
                        if (line.isEmpty()) break
                        h[line.substringBefore(':').trim().lowercase()] = line.substringAfter(':').trim()
                    }
                    val resp = handler(path, h)
                    val out = s.getOutputStream()
                    val head = StringBuilder("HTTP/1.1 ${resp.code} X\r\nContent-Length: ${resp.body.size}\r\nConnection: close\r\n")
                    resp.headers.forEach { (k, v) -> head.append("$k: $v\r\n") }
                    out.write(head.append("\r\n").toString().toByteArray(Charsets.ISO_8859_1))
                    out.write(resp.body); out.flush()
                }
            }
        }
    }

    private val port get() = server.localPort

    @Before fun setUp() {
        dir = Files.createTempDirectory("models").toFile()
        startServer { path, h ->
            val authed = !requireToken || h["authorization"] == "Bearer good"
            when {
                path.startsWith("/api") -> if (!authed) Resp(401) else
                    Resp(200, """[{"path":"m.task","size":${body.size},"lfs":{"oid":"$advertisedSha","size":${body.size}}}]""".toByteArray())
                // Redirect to a different host name (like HF -> CDN); the token must not follow.
                path.startsWith("/resolve") -> if (!authed) Resp(403) else Resp(302, headers = mapOf("Location" to "http://localhost:$port/cdn"))
                path.startsWith("/cdn") -> {
                    fileHits.incrementAndGet()
                    cdnAuthHeaders += h["authorization"]
                    val range = h["range"]; ranges += range
                    val from = range?.removePrefix("bytes=")?.removeSuffix("-")?.toInt() ?: 0
                    Resp(if (from > 0) 206 else 200, body.copyOfRange(from, body.size))
                }
                else -> Resp(404)
            }
        }
    }

    @After fun tearDown() { server.close(); dir.deleteRecursively() }
    private fun spec(gated: Boolean = false): ModelSpec {
        val base = "http://127.0.0.1:$port"
        return ModelSpec("t", "Test", "m.task", body.size.toLong(), gated, "", "$base/resolve/m.task", "$base/api", base)
    }

    @Test fun downloadsVerifiesThenSkipsWhenAlreadyPresent() {
        val d = ModelDownloader(dir, safetyMarginBytes = 0)
        val r1 = d.download(spec(), null)
        assertTrue(r1 is DownloadResult.Ready && !r1.alreadyPresent)
        assertArrayEquals(body, d.fileFor(spec()).readBytes())
        val r2 = d.download(spec(), null)
        assertTrue(r2 is DownloadResult.Ready && r2.alreadyPresent)
        assertEquals(1, fileHits.get())
    }

    @Test fun resumesFromPartialFile() {
        File(dir, "m.task.part").writeBytes(body.copyOfRange(0, 100_000))
        val r = ModelDownloader(dir, 0).download(spec(), null)
        assertTrue(r is DownloadResult.Ready)
        assertEquals(listOf<String?>("bytes=100000-"), ranges)
        assertArrayEquals(body, File(dir, "m.task").readBytes())
    }

    @Test fun checksumMismatchDeletesFile() {
        advertisedSha = "0".repeat(64)
        val d = ModelDownloader(dir, 0)
        val r = d.download(spec(), null)
        assertTrue(r is DownloadResult.Failed && r.reason.contains("checksum"))
        assertNull(d.installed(spec()))
        assertEquals(0L, d.partialBytes(spec()))
    }

    @Test fun gatedModelNeedsValidTokenAndTokenNeverReachesCdn() {
        requireToken = true
        val d = ModelDownloader(dir, 0)
        val bad = d.download(spec(gated = true), "wrong")
        assertTrue(bad is DownloadResult.Failed && bad.needsLicence)
        val ok = d.download(spec(gated = true), "good")
        assertTrue(ok is DownloadResult.Ready)
        assertEquals(listOf<String?>(null), cdnAuthHeaders)
    }

    @Test fun cancelKeepsPartialForResume() {
        val d = ModelDownloader(dir, 0)
        var calls = 0
        val r = d.download(spec(), null, isCancelled = { ++calls > 2 })
        assertEquals(DownloadResult.Cancelled, r)
        assertNull(d.installed(spec()))
        assertTrue(d.partialBytes(spec()) > 0)
        assertFalse(d.fileFor(spec()).exists())
    }

    @Test fun noServerGivesFriendlyError() {
        val s = spec(); server.close()
        val r = ModelDownloader(dir, 0).download(s, null)
        assertTrue(r is DownloadResult.Failed && r.reason.startsWith("No internet"))
    }

    // ---- stored files: inventory, offline verify, load guard ----

    private fun pushed(spec: ModelSpec, bytes: ByteArray = body) = File(dir, spec.fileName).apply { writeBytes(bytes) }

    @Test fun pushedCopyIsVerifiedOfflineAgainstConfigHash() {
        val d = ModelDownloader(dir, 0)
        val s = spec().copy(sha256 = sha)
        pushed(s)
        assertEquals(ModelState.SIZE_OK, d.inventory(listOf(s)).single().state)
        assertTrue(d.verify(s) is VerifyResult.Verified)
        assertEquals(ModelState.VERIFIED, d.inventory(listOf(s)).single().state)
        assertNull(d.loadBlocker(d.fileFor(s), s))
    }

    @Test fun sameSizeCorruptCopyIsCaughtAndBlocked() {
        val d = ModelDownloader(dir, 0)
        val s = spec().copy(sha256 = sha)
        pushed(s, body.copyOf().also { it[1234] = (it[1234] + 1).toByte() })
        assertTrue(d.verify(s) is VerifyResult.Mismatch)
        assertEquals(ModelState.CORRUPT, d.inventory(listOf(s)).single().state)
        assertNull(d.installed(s))
        assertTrue(d.loadBlocker(d.fileFor(s), s)!!.contains("checksum"))
        // A fresh download replaces it.
        assertTrue(d.download(s, null) is DownloadResult.Ready)
        assertEquals(ModelState.VERIFIED, d.inventory(listOf(s)).single().state)
    }

    @Test fun truncatedCopyIsBlockedBeforeLoad() {
        val d = ModelDownloader(dir, 0)
        val s = spec()
        pushed(s, body.copyOfRange(0, 1000))
        assertEquals(ModelState.WRONG_SIZE, d.inventory(listOf(s)).single().state)
        assertTrue(d.verify(s) is VerifyResult.WrongSize)
        assertTrue(d.loadBlocker(d.fileFor(s), s)!!.contains("incomplete"))
    }

    @Test fun inventoryShowsPartialAndUnlistedFiles() {
        val d = ModelDownloader(dir, 0)
        File(dir, "m.task.part").writeBytes(ByteArray(10))
        File(dir, "other.litertlm").writeBytes(ByteArray(5))
        File(dir, "notes.txt").writeText("ignored")
        val inv = d.inventory(listOf(spec())).associate { it.file.name to it.state }
        assertEquals(mapOf("m.task.part" to ModelState.INCOMPLETE, "other.litertlm" to ModelState.UNLISTED), inv)
        d.deleteFile(File(dir, "m.task.part"))
        assertFalse(File(dir, "m.task.part").exists())
    }

    @Test fun configHashIsUsedWhenServerHasNoMetadata() {
        val d = ModelDownloader(dir, 0)
        val noMeta = spec().copy(metaUrl = null, sha256 = "0".repeat(64))
        val r = d.download(noMeta, null)
        assertTrue(r is DownloadResult.Failed && r.reason.contains("checksum"))
    }
}
