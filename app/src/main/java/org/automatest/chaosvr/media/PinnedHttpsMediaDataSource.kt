// SPDX-License-Identifier: MIT
package org.automatest.chaosvr.media

import android.media.MediaDataSource
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.IOException
import java.util.concurrent.CancellationException
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ExecutionException
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.min

/**
 * Shared, reference-counted HTTP Range chunk cache (512 KB x 16 chunks = 8 MB LRU) with
 * lock-free network I/O, per-chunk in-flight coalescing, transient HEAD/Range retries,
 * and bounded 1-2 chunk background read-ahead prefetch.
 *
 * One store is shared across both video (MediaPlayer) and audio (SurroundAudioDecoder)
 * extractors so identical byte ranges are fetched once over TLSv1.3.
 */
class SharedRangeChunkStore(
    internal val chunkSize: Int = DEFAULT_CHUNK_SIZE,
    internal val maxCachedChunks: Int = DEFAULT_MAX_CACHED_CHUNKS,
    private val prefetchAheadChunks: Int = DEFAULT_PREFETCH_AHEAD_CHUNKS,
    private val maxRetries: Int = 2,
    private val sleepFn: (Long) -> Unit = { ms -> Thread.sleep(ms) },
    private val sizeProbe: () -> Long,
    private val rangeFetcher: (start: Long, end: Long) -> ByteArray?,
    knownSizeBytes: Long = -1L,
) : Closeable {
    private val cacheLock = Any()
    private val sizeLock = Any()
    private val lifecycleLock = Any()
    private val cache = object : LinkedHashMap<Long, ByteArray>(maxCachedChunks, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Long, ByteArray>?): Boolean =
            size > maxCachedChunks
    }
    private val inFlight = ConcurrentHashMap<Long, CompletableFuture<ByteArray?>>()
    private val prefetchExecutorRef = AtomicReference<ExecutorService?>(null)
    private var refCount = 0

    @Volatile private var totalSize: Long = knownSizeBytes
    @Volatile private var closed = false

    fun retain(): Boolean = synchronized(lifecycleLock) {
        if (closed) return false
        refCount++
        true
    }

    fun releaseHandle() {
        val shouldClose = synchronized(lifecycleLock) {
            if (closed) return
            refCount--
            if (refCount <= 0) {
                refCount = 0
                closed = true
                true
            } else {
                false
            }
        }
        if (shouldClose) {
            closeResources()
        }
    }

    fun isClosed(): Boolean = closed

    internal fun activeHandles(): Int = synchronized(lifecycleLock) { refCount.coerceAtLeast(0) }

    internal fun cachedChunkCount(): Int = synchronized(cacheLock) { cache.size }

    internal fun isChunkCached(chunkIdx: Long): Boolean = synchronized(cacheLock) { cache.containsKey(chunkIdx) }

    fun getSize(): Long {
        val current = totalSize
        if (current > 0L) return current
        if (closed) return -1L
        synchronized(sizeLock) {
            val rechecked = totalSize
            if (rechecked > 0L) return rechecked
            if (closed) return -1L
            return try {
                val len = CompanionLanClient.withTransientRetry(maxRetries = maxRetries, sleepFn = sleepFn) {
                    if (closed) return@withTransientRetry -1L
                    sizeProbe()
                }
                if (len > 0L) {
                    totalSize = len
                    len
                } else {
                    -1L
                }
            } catch (sec: SecurityException) {
                throw sec
            } catch (_: Throwable) {
                -1L
            }
        }
    }

    fun readAt(position: Long, buffer: ByteArray, offset: Int, size: Int): Int {
        if (size <= 0) return 0
        if (closed || position < 0L || offset < 0 || offset > buffer.size) return -1
        val safeSize = min(size, buffer.size - offset)
        if (safeSize <= 0) return 0
        val fileLen = getSize()
        if (fileLen >= 0L && position >= fileLen) return -1
        val maxRead = if (fileLen > 0L) min(safeSize.toLong(), fileLen - position).toInt() else safeSize
        var copied = 0
        while (copied < maxRead && !closed) {
            val absPos = position + copied
            val chunkIdx = absPos / chunkSize
            val chunkOffset = (absPos % chunkSize).toInt()
            val chunk = getOrFetchChunk(chunkIdx, fileLen) ?: break
            val avail = chunk.size - chunkOffset
            if (avail <= 0) break
            val toCopy = min(avail, maxRead - copied)
            System.arraycopy(chunk, chunkOffset, buffer, offset + copied, toCopy)
            copied += toCopy
            if (chunk.size < chunkSize) break
        }
        return if (copied > 0) copied else -1
    }

    internal fun fetchChunkWithRetry(
        chunkIdx: Long,
        fileLen: Long,
        fetcher: (start: Long, end: Long) -> ByteArray?,
    ): ByteArray? {
        if (closed) return null
        val start = chunkIdx * chunkSize
        val end = if (fileLen > 0L) min(start + chunkSize - 1, fileLen - 1) else (start + chunkSize - 1)
        if (fileLen > 0L && start >= fileLen) return null
        return try {
            CompanionLanClient.withTransientRetry(maxRetries = maxRetries, sleepFn = sleepFn) {
                if (closed) return@withTransientRetry null
                fetcher(start, end)
            }
        } catch (sec: SecurityException) {
            throw sec
        } catch (_: Throwable) {
            null
        }
    }

    private fun getOrFetchChunk(chunkIdx: Long, fileLen: Long): ByteArray? {
        if (closed) return null
        synchronized(cacheLock) {
            cache[chunkIdx]
        }?.let { hit ->
            schedulePrefetch(chunkIdx, fileLen)
            return hit
        }

        val newFuture = CompletableFuture<ByteArray?>()
        val existing = inFlight.putIfAbsent(chunkIdx, newFuture)
        if (existing != null) {
            val result = awaitFuture(existing)
            if (result != null && !closed) {
                schedulePrefetch(chunkIdx, fileLen)
            }
            return result
        }

        val fetched = executeChunkFetch(chunkIdx, fileLen, newFuture, rethrowSecurity = true)
        if (fetched != null && !closed) {
            schedulePrefetch(chunkIdx, fileLen)
        }
        return fetched
    }

    private fun executeChunkFetch(
        chunkIdx: Long,
        fileLen: Long,
        future: CompletableFuture<ByteArray?>,
        rethrowSecurity: Boolean,
    ): ByteArray? {
        var result: ByteArray? = null
        var secFailure: SecurityException? = null
        try {
            if (!closed) {
                val bytes = fetchChunkWithRetry(chunkIdx, fileLen, rangeFetcher)
                if (!closed && bytes != null && bytes.isNotEmpty()) {
                    synchronized(cacheLock) {
                        if (!closed) {
                            cache[chunkIdx] = bytes
                        }
                    }
                    result = bytes
                }
            }
        } catch (sec: SecurityException) {
            secFailure = sec
        } catch (_: Throwable) {
            result = null
        } finally {
            inFlight.remove(chunkIdx, future)
            if (secFailure != null) {
                future.completeExceptionally(secFailure)
            } else {
                future.complete(result)
            }
        }
        if (secFailure != null && rethrowSecurity) {
            throw secFailure
        }
        return result
    }

    private fun awaitFuture(future: CompletableFuture<ByteArray?>): ByteArray? = try {
        future.get()
    } catch (e: ExecutionException) {
        val cause = e.cause
        if (cause is SecurityException) throw cause
        null
    } catch (_: CancellationException) {
        null
    } catch (_: InterruptedException) {
        Thread.currentThread().interrupt()
        null
    }

    private fun getOrCreatePrefetchExecutor(): ExecutorService? {
        if (closed || prefetchAheadChunks <= 0) return null
        prefetchExecutorRef.get()?.let { return it }
        val poolSize = prefetchAheadChunks.coerceIn(1, 2)
        val created = Executors.newFixedThreadPool(poolSize) { runnable ->
            Thread(runnable, "chaosvr-range-prefetch").apply { isDaemon = true }
        }
        if (prefetchExecutorRef.compareAndSet(null, created)) {
            if (closed) {
                prefetchExecutorRef.compareAndSet(created, null)
                created.shutdownNow()
                return null
            }
            return created
        }
        created.shutdownNow()
        return prefetchExecutorRef.get()
    }

    private fun schedulePrefetch(afterChunkIdx: Long, fileLen: Long) {
        if (closed || prefetchAheadChunks <= 0) return
        val exec = getOrCreatePrefetchExecutor() ?: return
        for (ahead in 1..prefetchAheadChunks) {
            if (closed) return
            val nextIdx = afterChunkIdx + ahead
            val nextStart = nextIdx * chunkSize
            if (fileLen > 0L && nextStart >= fileLen) break
            val alreadyCached = synchronized(cacheLock) { cache.containsKey(nextIdx) }
            if (alreadyCached || inFlight.containsKey(nextIdx)) continue
            val pfFuture = CompletableFuture<ByteArray?>()
            if (inFlight.putIfAbsent(nextIdx, pfFuture) != null) continue
            try {
                exec.execute {
                    executeChunkFetch(nextIdx, fileLen, pfFuture, rethrowSecurity = false)
                }
            } catch (_: RejectedExecutionException) {
                inFlight.remove(nextIdx, pfFuture)
                pfFuture.complete(null)
                return
            }
        }
    }

    override fun close() {
        val shouldClose = synchronized(lifecycleLock) {
            if (closed) return
            closed = true
            refCount = 0
            true
        }
        if (shouldClose) {
            closeResources()
        }
    }

    private fun closeResources() {
        prefetchExecutorRef.getAndSet(null)?.shutdownNow()
        val pending = inFlight.entries.toList()
        inFlight.clear()
        for ((_, future) in pending) {
            future.cancel(true)
        }
        synchronized(cacheLock) {
            cache.clear()
        }
    }

    companion object {
        const val DEFAULT_CHUNK_SIZE = 512 * 1024
        const val DEFAULT_MAX_CACHED_CHUNKS = 16
        const val DEFAULT_PREFETCH_AHEAD_CHUNKS = 2
    }
}

/**
 * HTTP Range-backed MediaDataSource running strictly over CompanionLanClient's pinned TLSv1.3
 * socket factory, backed by a shareable 512 KB x 16-chunk (8 MB) SharedRangeChunkStore.
 */
class PinnedHttpsMediaDataSource internal constructor(
    internal val store: SharedRangeChunkStore,
) : MediaDataSource() {
    private val handleClosed = AtomicBoolean(false)

    init {
        if (!store.retain()) {
            handleClosed.set(true)
        }
    }

    constructor(
        client: CompanionLanClient,
        streamPath: String,
        knownSizeBytes: Long,
        maxRetries: Int = 2,
        sleepFn: (Long) -> Unit = { ms -> Thread.sleep(ms) },
    ) : this(
        createStore(
            client = client,
            streamPath = streamPath,
            knownSizeBytes = knownSizeBytes,
            maxRetries = maxRetries,
            sleepFn = sleepFn,
        ),
    )

    /**
     * Returns a sibling MediaDataSource view sharing the same underlying SharedRangeChunkStore
     * (reference-counted so closing one view leaves the other active).
     */
    fun forkSharedView(): PinnedHttpsMediaDataSource = PinnedHttpsMediaDataSource(store)

    override fun getSize(): Long {
        if (handleClosed.get()) return -1L
        return store.getSize()
    }

    override fun readAt(position: Long, buffer: ByteArray, offset: Int, size: Int): Int {
        if (size <= 0) return 0
        if (handleClosed.get()) return -1
        return store.readAt(position, buffer, offset, size)
    }

    internal fun fetchChunkWithRetry(
        chunkIdx: Long,
        fileLen: Long,
        fetcher: (start: Long, end: Long) -> ByteArray?,
    ): ByteArray? = store.fetchChunkWithRetry(chunkIdx, fileLen, fetcher)

    override fun close() {
        if (handleClosed.compareAndSet(false, true)) {
            store.releaseHandle()
        }
    }

    companion object {
        private fun createStore(
            client: CompanionLanClient,
            streamPath: String,
            knownSizeBytes: Long,
            maxRetries: Int,
            sleepFn: (Long) -> Unit,
        ): SharedRangeChunkStore = SharedRangeChunkStore(
            maxRetries = maxRetries,
            sleepFn = sleepFn,
            knownSizeBytes = knownSizeBytes,
            sizeProbe = {
                val (conn, _) = client.openAuthenticatedConnection(streamPath, method = "HEAD")
                try {
                    val code = conn.responseCode
                    if (code in 500..599) {
                        throw IOException("Transient stream HEAD HTTP $code")
                    }
                    if (code != 200 && code != 206) {
                        -1L
                    } else {
                        conn.contentLengthLong
                    }
                } finally {
                    conn.disconnect()
                }
            },
            rangeFetcher = { start, end ->
                val (conn, _) = client.openAuthenticatedConnection(streamPath, rangeHeader = "bytes=$start-$end")
                try {
                    val code = conn.responseCode
                    if (code in 500..599) {
                        throw IOException("Transient stream HTTP $code")
                    }
                    if (code != 206 && code != 200) {
                        null
                    } else {
                        val expected = (end - start + 1).coerceIn(1L, SharedRangeChunkStore.DEFAULT_CHUNK_SIZE.toLong()).toInt()
                        val out = ByteArrayOutputStream(expected)
                        conn.inputStream.use { input ->
                            val tmp = ByteArray(32 * 1024)
                            while (!Thread.currentThread().isInterrupted) {
                                val n = input.read(tmp)
                                if (n <= 0) break
                                out.write(tmp, 0, n)
                            }
                        }
                        if (Thread.currentThread().isInterrupted) null else out.toByteArray()
                    }
                } finally {
                    conn.disconnect()
                }
            },
        )
    }
}
