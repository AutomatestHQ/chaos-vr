// SPDX-License-Identifier: MIT
package org.automatest.chaosvr.media

import java.util.Locale
import kotlin.math.abs

/**
 * Structured snapshot emitted while downloading a media item from the Companion server.
 */
data class DownloadProgressSnapshot(
    val bytesDownloaded: Long,
    val totalBytes: Long,
    val percent: Int,
    val title: String,
    val kind: String,
) {
    val isIndeterminate: Boolean
        get() = totalBytes <= 0L && percent < 100

    val isComplete: Boolean
        get() = percent >= 100
}

/**
 * Pure formatting and callback-throttling helpers for live download progress UI.
 */
object DownloadProgressFormatter {
    const val MIN_CALLBACK_INTERVAL_MS = 150L
    private const val BYTES_PER_MIB = 1024.0 * 1024.0

    fun shouldEmit(
        lastPercent: Int?,
        lastEmitMs: Long?,
        nextPercent: Int,
        nowMs: Long,
        isTerminal: Boolean = false,
    ): Boolean {
        if (lastEmitMs == null || isTerminal) return true
        if (nextPercent == 0 && lastPercent != 0) return true
        if (nextPercent >= 0 && lastPercent != null && lastPercent >= 0 && abs(nextPercent - lastPercent) >= 1) {
            return true
        }
        return nowMs - lastEmitMs >= MIN_CALLBACK_INTERVAL_MS
    }

    fun formatMb(bytes: Long): String {
        val safe = bytes.coerceAtLeast(0L)
        return String.format(Locale.US, "%.1f", safe.toDouble() / BYTES_PER_MIB)
    }

    fun formatLabel(snapshot: DownloadProgressSnapshot): String {
        val doneMb = formatMb(snapshot.bytesDownloaded)
        return when {
            snapshot.totalBytes > 0L -> {
                val pct = snapshot.percent.coerceIn(0, 100)
                "$pct% • $doneMb / ${formatMb(snapshot.totalBytes)} MB"
            }
            snapshot.percent >= 100 -> "100% • $doneMb MB"
            else -> "$doneMb MB"
        }
    }

    fun formatBanner(downloads: Map<String, DownloadProgressSnapshot>): String? {
        val active = downloads.values.filter { it.percent < 100 }
        if (active.isEmpty()) return null
        if (active.size == 1) {
            val single = active[0]
            return "Downloading ${single.title} • ${formatLabel(single)}"
        }
        val totalDone = active.sumOf { it.bytesDownloaded.coerceAtLeast(0L) }
        return if (active.all { it.totalBytes > 0L }) {
            val totalSize = active.sumOf { it.totalBytes }
            val pct = ((totalDone * 100L) / totalSize).toInt().coerceIn(0, 99)
            "Downloading ${active.size} items • $pct% • ${formatMb(totalDone)} / ${formatMb(totalSize)} MB"
        } else {
            "Downloading ${active.size} items • ${formatMb(totalDone)} MB"
        }
    }
}
