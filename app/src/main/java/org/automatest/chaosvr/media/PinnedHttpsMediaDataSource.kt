// SPDX-License-Identifier: MIT
package org.automatest.chaosvr.media

import android.media.MediaDataSource
import java.io.ByteArrayOutputStream
import kotlin.math.min

/**
 * HTTP Range-backed MediaDataSource running strictly over CompanionLanClient's pinned TLSv1.3
 * socket factory with an 8-chunk LRU cache (~2 MB) for smooth seekable VR streaming.
 */
class PinnedHttpsMediaDataSource(
    private val client: CompanionLanClient,
    private val streamPath: String,
    private val knownSizeBytes: Long,
) : MediaDataSource() {
    private val chunkSize = 256 * 1024
    private val maxCachedChunks = 8
    private val cache = object : LinkedHashMap<Long, ByteArray>(maxCachedChunks, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Long, ByteArray>?): Boolean =
            size > maxCachedChunks
    }
    @Volatile private var totalSize: Long = knownSizeBytes
    @Volatile private var closed = false

    override fun getSize(): Long {
        if (totalSize > 0L) return totalSize
        val (conn, _) = client.openAuthenticatedConnection(streamPath, method = "HEAD")
        return try {
            val len = conn.contentLengthLong
            if (len > 0L) totalSize = len
            totalSize
        } catch (_: Throwable) {
            -1L
        } finally {
            conn.disconnect()
        }
    }

    override fun readAt(position: Long, buffer: ByteArray, offset: Int, size: Int): Int {
        if (closed || size <= 0) return 0
        val fileLen = getSize()
        if (fileLen in 0L..position) return -1
        val maxRead = if (fileLen > 0L) min(size.toLong(), fileLen - position).toInt() else size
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

    @Synchronized
    private fun getOrFetchChunk(chunkIdx: Long, fileLen: Long): ByteArray? {
        cache[chunkIdx]?.let { return it }
        val start = chunkIdx * chunkSize
        val end = if (fileLen > 0L) min(start + chunkSize - 1, fileLen - 1) else (start + chunkSize - 1)
        val (conn, _) = client.openAuthenticatedConnection(streamPath, rangeHeader = "bytes=$start-$end")
        return try {
            val code = conn.responseCode
            if (code != 206 && code != 200) return null
            val out = ByteArrayOutputStream(chunkSize)
            conn.inputStream.use { input ->
                val tmp = ByteArray(32 * 1024)
                while (true) {
                    val n = input.read(tmp)
                    if (n <= 0) break
                    out.write(tmp, 0, n)
                }
            }
            val bytes = out.toByteArray()
            if (bytes.isNotEmpty()) {
                cache[chunkIdx] = bytes
            }
            bytes
        } catch (_: Throwable) {
            null
        } finally {
            conn.disconnect()
        }
    }

    @Synchronized
    override fun close() {
        closed = true
        cache.clear()
    }
}
