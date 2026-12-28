// SPDX-License-Identifier: MIT
package org.automatest.chaosvr.media

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.InputStream
import java.net.URL
import java.nio.file.Files
import java.util.concurrent.atomic.AtomicLong

class DownloadProgressTest {
    private val pin = "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef"
    private val token = "abcdef0123456789abcdef0123456789"
    private val mib = 1024L * 1024L

    @Test
    fun throttlesAndFormatsKnownAndIndeterminateProgress() {
        assertTrue(DownloadProgressFormatter.shouldEmit(null, null, 0, 0L))
        assertTrue(DownloadProgressFormatter.shouldEmit(10, 100L, 10, 105L, isTerminal = true))
        assertTrue(DownloadProgressFormatter.shouldEmit(5, 100L, 0, 110L))
        assertTrue(DownloadProgressFormatter.shouldEmit(10, 100L, 11, 110L))
        assertFalse(DownloadProgressFormatter.shouldEmit(10, 100L, 10, 249L))
        assertTrue(DownloadProgressFormatter.shouldEmit(10, 100L, 10, 250L))
        assertFalse(DownloadProgressFormatter.shouldEmit(-1, 100L, -1, 200L))
        assertTrue(DownloadProgressFormatter.shouldEmit(-1, 100L, -1, 250L))

        assertEquals("0.0", DownloadProgressFormatter.formatMb(-50L))
        assertEquals("1.5", DownloadProgressFormatter.formatMb((1.5 * mib).toLong()))
        assertEquals("movies/demo.mp4", DownloadProgressFormatter.downloadKey("movies", "sub/demo.mp4"))
        assertEquals("experiences/demo.mp4", DownloadProgressFormatter.downloadKey("experiences", "demo.mp4"))
        assertEquals("media/demo.mp4", DownloadProgressFormatter.downloadKey("", "dir\\demo.mp4"))

        val known = DownloadProgressSnapshot(
            bytesDownloaded = (18.4 * mib).toLong(),
            totalBytes = 44L * mib,
            percent = 42,
            title = "Coral Reef",
            kind = "experiences",
        )
        assertFalse(known.isIndeterminate)
        assertFalse(known.isComplete)
        assertEquals("42% • 18.4 / 44.0 MB", DownloadProgressFormatter.formatLabel(known))

        val unknown = DownloadProgressSnapshot(
            bytesDownloaded = (18.4 * mib).toLong(),
            totalBytes = -1L,
            percent = 0,
            title = "Space Trip",
            kind = "movies",
        )
        assertTrue(unknown.isIndeterminate)
        assertFalse(unknown.isComplete)
        assertEquals("18.4 MB", DownloadProgressFormatter.formatLabel(unknown))

        val doneUnknown = unknown.copy(percent = 100)
        assertFalse(doneUnknown.isIndeterminate)
        assertTrue(doneUnknown.isComplete)
        assertEquals("100% • 18.4 MB", DownloadProgressFormatter.formatLabel(doneUnknown))

        assertNull(DownloadProgressFormatter.formatBanner(emptyMap()))
        assertNull(DownloadProgressFormatter.formatBanner(mapOf("done.mp4" to doneUnknown)))
        assertEquals(
            "Downloading Coral Reef • 42% • 18.4 / 44.0 MB",
            DownloadProgressFormatter.formatBanner(mapOf("reef.mp4" to known, "done.mp4" to doneUnknown)),
        )
        val multiKnown = mapOf(
            "a.mp4" to known.copy(bytesDownloaded = 10L * mib, totalBytes = 20L * mib, percent = 50),
            "b.mp4" to known.copy(bytesDownloaded = 15L * mib, totalBytes = 80L * mib, percent = 19),
        )
        assertEquals(
            "Downloading 2 items • 25% • 25.0 / 100.0 MB",
            DownloadProgressFormatter.formatBanner(multiKnown),
        )
        val multiMixed = mapOf("a.mp4" to known, "b.mp4" to unknown)
        assertNotNull(DownloadProgressFormatter.formatBanner(multiMixed))
        assertTrue(DownloadProgressFormatter.formatBanner(multiMixed)!!.startsWith("Downloading 2 items • "))
        val multiClamp = mapOf(
            "a.mp4" to known.copy(bytesDownloaded = 20L * mib, totalBytes = 20L * mib, percent = 99),
            "b.mp4" to known.copy(bytesDownloaded = 30L * mib, totalBytes = 30L * mib, percent = 99),
        )
        assertEquals(
            "Downloading 2 items • 99% • 50.0 / 50.0 MB",
            DownloadProgressFormatter.formatBanner(multiClamp),
        )
    }

    @Test
    fun downloadFileWithProgressEmitsStartThrottledTicksAndCompletionForKnownAndUnknownSize() {
        val dir = Files.createTempDirectory("chaosvr-prog-test").toFile()
        try {
            val clock = AtomicLong(1_000L)
            val cfg = CompanionPairingConfig("192.168.100.25", 8765, pin, token)
            var nextConn: (URL) -> FakeHttpsURLConnection = { url -> FakeHttpsURLConnection(url) }
            val client = CompanionLanClient(cfg).apply {
                clockMs = { clock.get() }
                connectionFactory = { url -> nextConn(url) }
            }

            val knownItem = CompanionMediaItem(
                id = "r1",
                filename = "reef.360.mp4",
                title = "Coral Reef",
                kind = "experiences",
                extension = "mp4",
                sizeBytes = 4000L,
                stereoMode = CinemaStereoMode.VR360_MONO,
                enhanced = false,
                audioChannels = 2,
                streamPath = "/api/v1/media/experiences/reef.360.mp4",
                downloadPath = "/api/v1/media/experiences/reef.360.mp4",
                sha256 = "",
            )
            nextConn = { url ->
                FakeHttpsURLConnection(
                    url,
                    statusCode = 200,
                    declaredContentLength = 4000L,
                    streamFactory = { chunkedStream(chunks = 4, chunkSize = 1000, clock = clock, stepMs = 10L) },
                )
            }
            val knownSnaps = mutableListOf<DownloadProgressSnapshot>()
            val savedKnown = client.downloadFileWithProgress(knownItem, dir) { knownSnaps += it }
            assertTrue(savedKnown.isFile)
            assertEquals(listOf(0, 25, 50, 75, 99, 100), knownSnaps.map { it.percent })
            assertEquals(0L, knownSnaps.first().bytesDownloaded)
            assertEquals("Coral Reef", knownSnaps.first().title)
            assertEquals("experiences", knownSnaps.first().kind)
            assertEquals(4000L, knownSnaps.last().bytesDownloaded)
            assertEquals(4000L, knownSnaps.last().totalBytes)

            clock.set(5_000L)
            val unknownItem = knownItem.copy(filename = "unknown.mp4", sizeBytes = -1L, title = "Mystery Movie", kind = "movies")
            nextConn = { url ->
                FakeHttpsURLConnection(
                    url,
                    statusCode = 200,
                    declaredContentLength = -1L,
                    streamFactory = { chunkedStream(chunks = 4, chunkSize = 1024, clock = clock, stepMs = 80L) },
                )
            }
            val unknownSnaps = mutableListOf<DownloadProgressSnapshot>()
            val savedUnknown = client.downloadFileWithProgress(unknownItem, dir) { unknownSnaps += it }
            assertTrue(savedUnknown.isFile)
            assertEquals(0, unknownSnaps.first().percent)
            assertTrue(unknownSnaps.first().isIndeterminate)
            assertEquals(100, unknownSnaps.last().percent)
            assertEquals(4096L, unknownSnaps.last().bytesDownloaded)
            assertEquals(4096L, unknownSnaps.last().totalBytes)
            assertEquals(4, unknownSnaps.size)
            assertEquals(2048L, unknownSnaps[1].bytesDownloaded)
            assertEquals(4096L, unknownSnaps[2].bytesDownloaded)

            // Backward-compatible Int callback wrapper: unknown-size emits only [100]; known-size deduplicates.
            val compatUnknown = mutableListOf<Int>()
            client.downloadFile(unknownItem.copy(filename = "compat_u.mp4"), dir) { compatUnknown += it }
            assertEquals(listOf(100), compatUnknown)

            val compatKnown = mutableListOf<Int>()
            val dedupSizes = intArrayOf(10, 10, 1980, 2000)
            nextConn = { url ->
                FakeHttpsURLConnection(
                    url,
                    statusCode = 200,
                    declaredContentLength = 4000L,
                    streamFactory = {
                        var idx = 0
                        object : InputStream() {
                            override fun read(): Int = -1
                            override fun read(b: ByteArray, off: Int, len: Int): Int {
                                if (idx >= dedupSizes.size) return -1
                                clock.addAndGet(200L)
                                val count = minOf(dedupSizes[idx++], len)
                                for (i in 0 until count) b[off + i] = 0x2A
                                return count
                            }
                        }
                    },
                )
            }
            client.downloadFile(knownItem.copy(filename = "compat_k.mp4"), dir) { compatKnown += it }
            assertEquals(listOf(0, 50, 99, 100), compatKnown)

            // Failures never emit percent == 100 and leave zero .part files behind.
            val failCases = listOf<Pair<CompanionMediaItem, (URL) -> FakeHttpsURLConnection>>(
                knownItem.copy(filename = "bad_sha.mp4", sha256 = "f".repeat(64)) to { url ->
                    FakeHttpsURLConnection(url, statusCode = 200, bodyBytes = ByteArray(4000) { 1 })
                },
                knownItem.copy(filename = "trunc.mp4", sizeBytes = 4000L) to { url ->
                    FakeHttpsURLConnection(url, statusCode = 200, bodyBytes = ByteArray(1000) { 1 }, declaredContentLength = 4000L)
                },
                knownItem.copy(filename = "over.mp4", sizeBytes = 4000L) to { url ->
                    FakeHttpsURLConnection(url, statusCode = 200, bodyBytes = ByteArray(5000) { 1 }, declaredContentLength = -1L)
                },
                knownItem.copy(filename = "empty.mp4", sizeBytes = -1L) to { url ->
                    FakeHttpsURLConnection(url, statusCode = 200, bodyBytes = ByteArray(0), declaredContentLength = -1L)
                },
                knownItem.copy(filename = "http404.mp4") to { url ->
                    FakeHttpsURLConnection(url, statusCode = 404)
                },
                knownItem.copy(filename = "hdr_mismatch.mp4", sizeBytes = 4000L) to { url ->
                    FakeHttpsURLConnection(url, statusCode = 200, bodyBytes = ByteArray(2000) { 1 }, declaredContentLength = 2000L)
                },
            )
            for ((failItem, factory) in failCases) {
                nextConn = factory
                val snaps = mutableListOf<DownloadProgressSnapshot>()
                var threw = false
                try {
                    client.downloadFileWithProgress(failItem, dir) { snaps += it }
                } catch (_: Throwable) {
                    threw = true
                }
                assertTrue("expected failure for ${failItem.filename}", threw)
                assertTrue("never emit 100% for ${failItem.filename}", snaps.none { it.percent == 100 })
                assertTrue("no .part files after ${failItem.filename}", dir.listFiles().orEmpty().none { it.name.endsWith(".part") })
            }

            // Fallback to declaredContentLength when catalog sizeBytes <= 0.
            nextConn = { url ->
                FakeHttpsURLConnection(url, statusCode = 200, bodyBytes = ByteArray(2048) { 2 }, declaredContentLength = 2048L)
            }
            val hdrSnaps = mutableListOf<DownloadProgressSnapshot>()
            client.downloadFileWithProgress(knownItem.copy(filename = "hdr_fallback.mp4", sizeBytes = -1L), dir) { hdrSnaps += it }
            assertEquals(2048L, hdrSnaps.first().totalBytes)
            assertEquals(0, hdrSnaps.first().percent)
            assertEquals(100, hdrSnaps.last().percent)
            assertEquals(2048L, hdrSnaps.last().bytesDownloaded)
        } finally {
            dir.deleteRecursively()
        }
    }

    private fun chunkedStream(chunks: Int, chunkSize: Int, clock: AtomicLong, stepMs: Long): InputStream =
        object : InputStream() {
            var remaining = chunks
            override fun read(): Int = -1
            override fun read(b: ByteArray, off: Int, len: Int): Int {
                if (remaining <= 0) return -1
                remaining--
                clock.addAndGet(stepMs)
                val count = minOf(chunkSize, len)
                for (i in 0 until count) b[off + i] = 0x2A
                return count
            }
        }
}
