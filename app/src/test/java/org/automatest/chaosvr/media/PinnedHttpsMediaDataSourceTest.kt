// SPDX-License-Identifier: MIT
package org.automatest.chaosvr.media

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

class PinnedHttpsMediaDataSourceTest {
    @Test
    fun getSizeRetriesTransientHeadErrorsCachesAndFailsClosedOnSecurityException() {
        val sleeps = mutableListOf<Long>()
        val probeCalls = AtomicInteger(0)
        val store = SharedRangeChunkStore(
            prefetchAheadChunks = 0,
            maxRetries = 2,
            sleepFn = { sleeps += it },
            sizeProbe = {
                val n = probeCalls.incrementAndGet()
                if (n < 3) throw IOException("transient HEAD reset")
                4_194_304L
            },
            rangeFetcher = { _, _ -> null },
            knownSizeBytes = -1L,
        )
        assertEquals(4_194_304L, store.getSize())
        assertEquals(3, probeCalls.get())
        assertEquals(listOf(150L, 350L), sleeps)

        // Cached after first success — no additional HEAD request.
        assertEquals(4_194_304L, store.getSize())
        assertEquals(3, probeCalls.get())
        store.close()

        // Exhausted transient errors return -1L cleanly without escaping.
        val failStore = SharedRangeChunkStore(
            prefetchAheadChunks = 0,
            maxRetries = 1,
            sleepFn = {},
            sizeProbe = { throw IOException("offline") },
            rangeFetcher = { _, _ -> null },
        )
        assertEquals(-1L, failStore.getSize())
        failStore.close()

        // SecurityException must propagate immediately with 0 retries.
        val secCalls = AtomicInteger(0)
        val secStore = SharedRangeChunkStore(
            prefetchAheadChunks = 0,
            maxRetries = 2,
            sleepFn = { throw AssertionError("must not sleep on SecurityException") },
            sizeProbe = {
                secCalls.incrementAndGet()
                throw SecurityException("SPKI mismatch")
            },
            rangeFetcher = { _, _ -> null },
        )
        var caughtSec = false
        try {
            secStore.getSize()
        } catch (_: SecurityException) {
            caughtSec = true
        }
        assertTrue(caughtSec)
        assertEquals(1, secCalls.get())
        secStore.close()
    }

    @Test
    fun lruEvictsBeyond16ChunksAndDefaultsTo512KbX16() {
        assertEquals(512 * 1024, SharedRangeChunkStore.DEFAULT_CHUNK_SIZE)
        assertEquals(16, SharedRangeChunkStore.DEFAULT_MAX_CACHED_CHUNKS)
        assertEquals(2, SharedRangeChunkStore.DEFAULT_PREFETCH_AHEAD_CHUNKS)

        val chunkSize = 1024
        val totalChunks = 20
        val fetchCount = AtomicInteger(0)
        val store = SharedRangeChunkStore(
            chunkSize = chunkSize,
            maxCachedChunks = 16,
            prefetchAheadChunks = 0,
            sleepFn = {},
            sizeProbe = { (chunkSize * totalChunks).toLong() },
            rangeFetcher = { start, end ->
                fetchCount.incrementAndGet()
                val idx = (start / chunkSize).toByte()
                ByteArray((end - start + 1).toInt()) { idx }
            },
            knownSizeBytes = (chunkSize * totalChunks).toLong(),
        )

        val buf = ByteArray(16)
        // Read chunks 0..17 (18 distinct chunks -> evicts 0 and 1).
        for (i in 0 until 18) {
            val n = store.readAt(i.toLong() * chunkSize, buf, 0, buf.size)
            assertEquals(16, n)
            assertEquals(i.toByte(), buf[0])
        }
        assertEquals(16, store.cachedChunkCount())
        assertFalse(store.isChunkCached(0L))
        assertFalse(store.isChunkCached(1L))
        assertTrue(store.isChunkCached(2L))
        assertTrue(store.isChunkCached(17L))
        assertEquals(18, fetchCount.get())

        // Touch chunk 2 so it becomes MRU, then read chunk 18 -> evicts chunk 3, keeps chunk 2.
        assertEquals(16, store.readAt(2L * chunkSize, buf, 0, buf.size))
        assertEquals(18, fetchCount.get()) // cache hit
        assertEquals(16, store.readAt(18L * chunkSize, buf, 0, buf.size))
        assertTrue(store.isChunkCached(2L))
        assertFalse(store.isChunkCached(3L))
        assertTrue(store.isChunkCached(18L))
        store.close()
    }

    @Test
    fun lockFreeInFlightCoalescingFetchesChunkOnceWithoutBlockingCachedReads() {
        val chunkSize = 1024
        val chunk1Started = CountDownLatch(1)
        val releaseChunk1 = CountDownLatch(1)
        val chunk1Calls = AtomicInteger(0)

        val store = SharedRangeChunkStore(
            chunkSize = chunkSize,
            maxCachedChunks = 16,
            prefetchAheadChunks = 0,
            sleepFn = {},
            sizeProbe = { 4096L },
            rangeFetcher = { start, end ->
                val idx = start / chunkSize
                if (idx == 1L) {
                    chunk1Calls.incrementAndGet()
                    chunk1Started.countDown()
                    assertTrue(releaseChunk1.await(5, TimeUnit.SECONDS))
                }
                ByteArray((end - start + 1).toInt()) { (idx + 10).toByte() }
            },
            knownSizeBytes = 4096L,
        )

        // Pre-warm chunk 0.
        val warmBuf = ByteArray(8)
        assertEquals(8, store.readAt(0L, warmBuf, 0, 8))
        assertEquals(10.toByte(), warmBuf[0])

        val pool = Executors.newFixedThreadPool(3)
        try {
            val f1 = pool.submit<ByteArray> {
                val b = ByteArray(8)
                assertEquals(8, store.readAt(chunkSize.toLong(), b, 0, 8))
                b
            }
            assertTrue(chunk1Started.await(5, TimeUnit.SECONDS))

            // Second concurrent reader for chunk 1 coalesces onto the same in-flight future.
            val f2 = pool.submit<ByteArray> {
                val b = ByteArray(8)
                assertEquals(8, store.readAt(chunkSize.toLong(), b, 0, 8))
                b
            }

            // Meanwhile a read of cached chunk 0 MUST NOT be blocked by chunk 1's network I/O!
            val fCached = pool.submit<ByteArray> {
                val b = ByteArray(8)
                assertEquals(8, store.readAt(0L, b, 0, 8))
                b
            }
            val cachedBytes = fCached.get(2, TimeUnit.SECONDS)
            assertArrayEquals(ByteArray(8) { 10.toByte() }, cachedBytes)

            releaseChunk1.countDown()
            assertArrayEquals(ByteArray(8) { 11.toByte() }, f1.get(5, TimeUnit.SECONDS))
            assertArrayEquals(ByteArray(8) { 11.toByte() }, f2.get(5, TimeUnit.SECONDS))
            assertEquals(1, chunk1Calls.get())
        } finally {
            releaseChunk1.countDown()
            pool.shutdownNow()
            store.close()
        }
    }

    @Test
    fun backgroundPrefetchWarmsNextTwoChunksAndCloseCancelsCleanly() {
        val chunkSize = 1024
        val prefetchedLatch = CountDownLatch(2)
        val fetchesByChunk = AtomicInteger(0)

        // 3 chunks total (0, 1, 2): reading chunk 0 triggers background prefetch for chunks 1 and 2.
        val store = SharedRangeChunkStore(
            chunkSize = chunkSize,
            maxCachedChunks = 16,
            prefetchAheadChunks = 2,
            sleepFn = {},
            sizeProbe = { 3072L },
            rangeFetcher = { start, end ->
                fetchesByChunk.incrementAndGet()
                val idx = start / chunkSize
                if (idx == 1L || idx == 2L) {
                    prefetchedLatch.countDown()
                }
                ByteArray((end - start + 1).toInt()) { idx.toByte() }
            },
            knownSizeBytes = 3072L,
        )

        val buf = ByteArray(16)
        assertEquals(16, store.readAt(0L, buf, 0, 16))
        assertTrue("Expected chunks 1 and 2 to prefetch", prefetchedLatch.await(5, TimeUnit.SECONDS))

        // Subsequent reads of chunks 1 and 2 coalesce/hit cache with zero additional network fetches.
        assertEquals(16, store.readAt(chunkSize.toLong(), buf, 0, 16))
        assertEquals(1.toByte(), buf[0])
        assertEquals(16, store.readAt(2L * chunkSize, buf, 0, 16))
        assertEquals(2.toByte(), buf[0])
        assertEquals(3, fetchesByChunk.get())
        assertTrue(store.isChunkCached(1L))
        assertTrue(store.isChunkCached(2L))

        // Closing cancels background prefetch and rejects subsequent reads.
        store.close()
        assertTrue(store.isClosed())
        assertEquals(0, store.cachedChunkCount())
        assertEquals(-1, store.readAt(0L, buf, 0, 16))
        assertNull(store.fetchChunkWithRetry(0L, 3072L) { _, _ -> byteArrayOf(1) })
    }

    @Test
    fun sharedStoreAcrossForkedViewsIsRefCountedAndDeduplicatesReads() {
        val chunkSize = 1024
        val networkCalls = AtomicInteger(0)
        val store = SharedRangeChunkStore(
            chunkSize = chunkSize,
            maxCachedChunks = 16,
            prefetchAheadChunks = 0,
            sleepFn = {},
            sizeProbe = { 2048L },
            rangeFetcher = { start, end ->
                networkCalls.incrementAndGet()
                ByteArray((end - start + 1).toInt()) { ((start / chunkSize) + 42).toByte() }
            },
            knownSizeBytes = 2048L,
        )

        val videoView = PinnedHttpsMediaDataSource(store)
        val audioView = videoView.forkSharedView()
        assertEquals(2, store.activeHandles())

        val vBuf = ByteArray(12)
        val aBuf = ByteArray(12)
        assertEquals(12, videoView.readAt(0L, vBuf, 0, 12))
        assertEquals(12, audioView.readAt(0L, aBuf, 0, 12))
        assertArrayEquals(vBuf, aBuf)
        assertEquals(1, networkCalls.get())

        // Closing audio view (e.g., SurroundAudioDecoder fallback) must keep video view alive.
        audioView.close()
        audioView.close() // idempotent
        assertEquals(1, store.activeHandles())
        assertFalse(store.isClosed())
        assertEquals(-1, audioView.readAt(0L, aBuf, 0, 12))
        assertEquals(12, videoView.readAt(chunkSize.toLong(), vBuf, 0, 12))
        assertEquals(43.toByte(), vBuf[0])

        // Closing last view closes the underlying SharedRangeChunkStore.
        videoView.close()
        assertTrue(store.isClosed())
        assertEquals(0, store.activeHandles())
        assertEquals(-1L, videoView.getSize())
    }

    @Test
    fun pinnedDataSourceProbesHeadSizeAndFetchesHttpRangesOverClientWithRetry() {
        val pin = "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef"
        val token = "abcdef0123456789abcdef0123456789"
        val payload = ByteArray(4096) { i -> (i % 199).toByte() }
        val headCalls = AtomicInteger(0)
        val getCalls = AtomicInteger(0)

        val cfg = CompanionPairingConfig("192.168.100.25", 8765, pin, token)
        val client = CompanionLanClient(cfg).apply {
            sleepFn = {}
            connectionFactory = { url ->
                object : FakeHttpsURLConnection(url, statusCode = 200, bodyBytes = payload) {
                    override fun getResponseCode(): Int = when (requestMethod) {
                        "HEAD" -> if (headCalls.incrementAndGet() == 1) 503 else 200
                        else -> if (getCalls.incrementAndGet() == 1) 502 else 206
                    }

                    override fun getContentLengthLong(): Long = payload.size.toLong()

                    override fun getInputStream() = run {
                        val range = sentHeaders["Range"].orEmpty().removePrefix("bytes=")
                        val parts = range.split("-")
                        val start = parts.getOrNull(0)?.toIntOrNull() ?: 0
                        val end = parts.getOrNull(1)?.toIntOrNull()?.coerceAtMost(payload.lastIndex) ?: payload.lastIndex
                        payload.copyOfRange(start, end + 1).inputStream()
                    }
                }
            }
        }

        val ds = PinnedHttpsMediaDataSource(
            client = client,
            streamPath = "/api/v1/media/movies/demo.mp4",
            knownSizeBytes = -1L,
            maxRetries = 2,
            sleepFn = {},
        )
        assertEquals(4096L, ds.getSize())
        assertEquals(2, headCalls.get())

        val buf = ByteArray(32)
        assertEquals(0, ds.readAt(0L, buf, 0, 0))
        assertEquals(32, ds.readAt(128L, buf, 0, 32))
        assertArrayEquals(payload.copyOfRange(128, 160), buf)
        assertEquals(2, getCalls.get())
        ds.close()

        // Non-200/206 HEAD & Range responses cleanly return -1.
        val notFoundClient = CompanionLanClient(cfg).apply {
            connectionFactory = { url -> FakeHttpsURLConnection(url, statusCode = 404) }
        }
        val missingDs = PinnedHttpsMediaDataSource(
            client = notFoundClient,
            streamPath = "/api/v1/media/movies/missing.mp4",
            knownSizeBytes = -1L,
            maxRetries = 0,
            sleepFn = {},
        )
        assertEquals(-1L, missingDs.getSize())
        assertEquals(-1, missingDs.readAt(0L, buf, 0, 16))
        missingDs.close()
    }
}
