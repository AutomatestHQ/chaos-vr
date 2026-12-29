// SPDX-License-Identifier: MIT
package org.automatest.chaosvr.media

import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.BaseDataSource
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import java.io.IOException
import java.io.InputStream
import javax.net.ssl.HttpsURLConnection

/**
 * Media3 DataSource running strictly over CompanionLanClient's pinned TLSv1.3 transport.
 * Supports:
 *  - Direct byte-range seekable streams backed by a shared SharedRangeChunkStore (8 MB LRU + prefetch).
 *  - Chunked sequential /api/v1/stream/...?mode=remux|transcode streams (C.LENGTH_UNSET, rejects offset > 0).
 */
@OptIn(UnstableApi::class)
class PinnedHttpsExoDataSource(
    private val client: CompanionLanClient,
    private val requestPath: String,
    private val knownSizeBytes: Long,
    private val mode: PlaybackStreamMode,
    private val sharedStore: SharedRangeChunkStore? = null,
) : BaseDataSource(/* isNetwork = */ true) {
    @Volatile private var activeUri: Uri? = null
    @Volatile private var opened: Boolean = false
    @Volatile private var ownStore: SharedRangeChunkStore? = null
    @Volatile private var activeConn: HttpsURLConnection? = null
    @Volatile private var activeStream: InputStream? = null

    private var readPosition: Long = 0L
    private var bytesRemaining: Long = C.LENGTH_UNSET.toLong()

    override fun open(dataSpec: DataSpec): Long {
        require(MediaPlaybackPolicy.isValidRemoteStreamPath(requestPath)) { "Invalid pinned stream path" }
        activeUri = dataSpec.uri
        transferInitializing(dataSpec)
        readPosition = dataSpec.position.coerceAtLeast(0L)

        if (mode == PlaybackStreamMode.DIRECT) {
            val store = sharedStore ?: PinnedHttpsMediaDataSource(
                client = client,
                streamPath = requestPath,
                knownSizeBytes = knownSizeBytes,
            ).also { ownStore = it.store }.store
            if (sharedStore != null) {
                if (!store.retain()) {
                    throw IOException("Shared stream cache already closed")
                }
                ownStore = store
            }
            val totalLen = try {
                store.getSize()
            } catch (err: Throwable) {
                close()
                throw err
            }
            if (totalLen <= 0L) {
                close()
                throw IOException("Pinned direct stream unavailable")
            }
            if (readPosition > totalLen) {
                close()
                throw IOException("Read position out of range: $readPosition > $totalLen")
            }
            bytesRemaining = if (dataSpec.length != C.LENGTH_UNSET.toLong()) {
                minOf(dataSpec.length, totalLen - readPosition)
            } else {
                totalLen - readPosition
            }
            opened = true
            transferStarted(dataSpec)
            return bytesRemaining
        }

        if (readPosition > 0L) {
            throw IOException("Sequential pinned stream does not support byte offset seek: $readPosition")
        }
        val (conn, stream) = client.openPinnedStream(requestPath)
        activeConn = conn
        activeStream = stream
        bytesRemaining = C.LENGTH_UNSET.toLong()
        opened = true
        transferStarted(dataSpec)
        return C.LENGTH_UNSET.toLong()
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (length == 0) return 0
        if (!opened) return C.RESULT_END_OF_INPUT
        if (mode == PlaybackStreamMode.DIRECT) {
            if (bytesRemaining == 0L) return C.RESULT_END_OF_INPUT
            val store = ownStore ?: return C.RESULT_END_OF_INPUT
            val toRead = if (bytesRemaining == C.LENGTH_UNSET.toLong()) {
                length
            } else {
                minOf(length.toLong(), bytesRemaining).toInt()
            }
            val read = store.readAt(readPosition, buffer, offset, toRead)
            if (read <= 0) return C.RESULT_END_OF_INPUT
            readPosition += read
            if (bytesRemaining != C.LENGTH_UNSET.toLong()) {
                bytesRemaining -= read
            }
            bytesTransferred(read)
            return read
        }

        val stream = activeStream ?: return C.RESULT_END_OF_INPUT
        val read = stream.read(buffer, offset, length)
        if (read <= 0) return C.RESULT_END_OF_INPUT
        bytesTransferred(read)
        return read
    }

    override fun getUri(): Uri? = activeUri

    override fun close() {
        val wasOpened = opened
        opened = false
        activeUri = null
        val conn = activeConn
        activeConn = null
        val stream = activeStream
        activeStream = null
        // Disconnect socket first to promptly unblock any concurrent read().
        try {
            conn?.disconnect()
        } catch (_: Throwable) {
        }
        try {
            stream?.close()
        } catch (_: Throwable) {
        }
        val store = ownStore
        ownStore = null
        store?.releaseHandle()
        if (wasOpened) {
            transferEnded()
        }
    }

    class Factory(
        private val client: CompanionLanClient,
        private val requestPath: String,
        private val knownSizeBytes: Long,
        private val mode: PlaybackStreamMode,
        private val sharedStore: SharedRangeChunkStore? = null,
    ) : DataSource.Factory {
        override fun createDataSource(): DataSource = PinnedHttpsExoDataSource(
            client = client,
            requestPath = requestPath,
            knownSizeBytes = knownSizeBytes,
            mode = mode,
            sharedStore = sharedStore,
        )
    }
}

/**
 * Adapter wrapping an existing android.media.MediaDataSource (used by openAndPlayStream callers)
 * so legacy factory signatures keep working seamlessly on Media3 ExoPlayer.
 */
@OptIn(UnstableApi::class)
class LegacyMediaDataSourceAdapter(
    private val dataSourceFactory: () -> android.media.MediaDataSource,
) : BaseDataSource(/* isNetwork = */ true) {
    @Volatile private var activeUri: Uri? = null
    @Volatile private var delegate: android.media.MediaDataSource? = null
    @Volatile private var opened: Boolean = false
    private var pos: Long = 0L
    private var remaining: Long = C.LENGTH_UNSET.toLong()

    override fun open(dataSpec: DataSpec): Long {
        activeUri = dataSpec.uri
        transferInitializing(dataSpec)
        val ds = dataSourceFactory()
        delegate = ds
        pos = dataSpec.position.coerceAtLeast(0L)
        val size = ds.size
        remaining = if (size > 0L) {
            if (dataSpec.length != C.LENGTH_UNSET.toLong()) minOf(dataSpec.length, (size - pos).coerceAtLeast(0L))
            else (size - pos).coerceAtLeast(0L)
        } else {
            C.LENGTH_UNSET.toLong()
        }
        opened = true
        transferStarted(dataSpec)
        return remaining
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (length == 0) return 0
        if (remaining == 0L) return C.RESULT_END_OF_INPUT
        val ds = delegate ?: return C.RESULT_END_OF_INPUT
        val max = if (remaining == C.LENGTH_UNSET.toLong()) length else minOf(length.toLong(), remaining).toInt()
        val n = ds.readAt(pos, buffer, offset, max)
        if (n <= 0) return C.RESULT_END_OF_INPUT
        pos += n
        if (remaining != C.LENGTH_UNSET.toLong()) remaining -= n
        bytesTransferred(n)
        return n
    }

    override fun getUri(): Uri? = activeUri

    override fun close() {
        val wasOpened = opened
        opened = false
        activeUri = null
        val ds = delegate
        delegate = null
        try {
            ds?.close()
        } catch (_: Throwable) {
        }
        if (wasOpened) {
            transferEnded()
        }
    }

    class Factory(
        private val dataSourceFactory: () -> android.media.MediaDataSource,
    ) : DataSource.Factory {
        override fun createDataSource(): DataSource = LegacyMediaDataSourceAdapter(dataSourceFactory)
    }
}
