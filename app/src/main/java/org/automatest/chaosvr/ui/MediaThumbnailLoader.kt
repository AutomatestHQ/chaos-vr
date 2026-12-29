// SPDX-License-Identifier: MIT
package org.automatest.chaosvr.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import android.media.MediaMetadataRetriever
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.LruCache
import android.widget.ImageView
import org.automatest.chaosvr.R
import org.automatest.chaosvr.media.CinemaStereoMode
import org.automatest.chaosvr.media.CompanionLanClient
import org.automatest.chaosvr.media.CompanionMediaItem
import java.io.File
import java.io.FileOutputStream
import java.lang.ref.WeakReference
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException

/**
 * Async single-eye 16:9 thumbnail loader with memory LruCache, bounded disk cache under
 * `cacheDir/thumbs/`, negative failure cache, bounded bitmap decoding (anti-OOM),
 * authenticated Companion JPEG fetching (<= 512 KB cap), local MP4 frame extraction via
 * MediaMetadataRetriever (SBS left-half / OU top-half crop), and procedural Canvas poster art
 * for Experience #10 Emerald Sky Coaster.
 */
class MediaThumbnailLoader(context: Context) {
    private val appContext = context.applicationContext
    private val cacheDir = File(appContext.cacheDir, "thumbs").apply { mkdirs() }
    private val mainHandler = Handler(Looper.getMainLooper())
    private val pool = Executors.newFixedThreadPool(2)
    private val failedUntilMs = ConcurrentHashMap<String, Long>()
    private val memoryCache = object : LruCache<String, Bitmap>(6 * 1024 * 1024) {
        override fun sizeOf(key: String, value: Bitmap): Int = value.byteCount
    }

    fun loadProceduralCoasterPoster(imageView: ImageView) {
        val key = "procedural_10_emerald_sky_coaster"
        imageView.tag = key
        memoryCache.get(key)?.let {
            imageView.setImageBitmap(it)
            return
        }
        val bmp = renderProceduralCoasterPoster()
        memoryCache.put(key, bmp)
        imageView.setImageBitmap(bmp)
    }

    fun loadPlaceholderPoster(imageView: ImageView, label: String, stereoMode: CinemaStereoMode) {
        val key = "placeholder|$label|${stereoMode.name}"
        imageView.tag = key
        memoryCache.get(key)?.let {
            imageView.setImageBitmap(it)
            return
        }
        val bmp = renderPlaceholderPoster(label, stereoMode)
        memoryCache.put(key, bmp)
        imageView.setImageBitmap(bmp)
    }

    fun loadLocal(imageView: ImageView, file: File, stereoMode: CinemaStereoMode, fallbackLabel: String) {
        val cacheId = "local|${file.absolutePath}|${file.length()}|${file.lastModified()}|${stereoMode.name}"
        val key = CompanionLanClient.thumbCacheKey(cacheId)
        imageView.tag = key
        memoryCache.get(key)?.let {
            imageView.setImageBitmap(it)
            return
        }
        imageView.setImageBitmap(getOrCreatePlaceholder(fallbackLabel, stereoMode))
        if (isNegativeCached(key)) return
        val viewRef = WeakReference(imageView)
        submitTask {
            val bmp = readDiskBitmap(key) ?: extractLocalSingleEyeFrame(file, stereoMode)?.also {
                writeDiskBitmap(key, it)
            }
            if (bmp != null) {
                failedUntilMs.remove(key)
                memoryCache.put(key, bmp)
                mainHandler.post {
                    val v = viewRef.get()
                    if (v != null && v.tag == key) {
                        v.setImageBitmap(bmp)
                    }
                }
            } else {
                markNegativeCached(key)
            }
        }
    }

    fun loadRemote(
        imageView: ImageView,
        client: CompanionLanClient?,
        item: CompanionMediaItem,
        fallbackLabel: String,
    ) {
        if (client == null || !CompanionLanClient.isValidRemoteThumbPath(item.thumbPath)) {
            loadPlaceholderPoster(imageView, fallbackLabel, item.stereoMode)
            return
        }
        val cacheId = "remote|${client.config.spkiPinHex}|${item.thumbPath}|${item.sizeBytes}|${item.stereoMode.name}"
        val key = CompanionLanClient.thumbCacheKey(cacheId)
        imageView.tag = key
        memoryCache.get(key)?.let {
            imageView.setImageBitmap(it)
            return
        }
        imageView.setImageBitmap(getOrCreatePlaceholder(fallbackLabel, item.stereoMode))
        if (isNegativeCached(key)) return
        val viewRef = WeakReference(imageView)
        submitTask {
            val bmp = readDiskBitmap(key) ?: try {
                val raw = client.fetchThumbnailBytes(item.thumbPath)
                val decoded = decodeBoundedBitmap(raw)
                if (decoded != null) {
                    val fitted = fitTo16x9(decoded)
                    if (fitted !== decoded) decoded.recycle()
                    writeDiskBytes(key, raw)
                    fitted
                } else {
                    null
                }
            } catch (_: Throwable) {
                null
            }
            if (bmp != null) {
                failedUntilMs.remove(key)
                memoryCache.put(key, bmp)
                mainHandler.post {
                    val v = viewRef.get()
                    if (v != null && v.tag == key) {
                        v.setImageBitmap(bmp)
                    }
                }
            } else {
                markNegativeCached(key)
            }
        }
    }

    fun shutdown() {
        pool.shutdownNow()
    }

    private fun submitTask(block: () -> Unit) {
        if (pool.isShutdown) return
        try {
            pool.execute(block)
        } catch (_: RejectedExecutionException) {
            // Shutdown race: safely ignore pending thumbnail work.
        }
    }

    private fun isNegativeCached(key: String): Boolean {
        val until = failedUntilMs[key] ?: return false
        if (System.currentTimeMillis() < until) return true
        failedUntilMs.remove(key, until)
        return false
    }

    private fun markNegativeCached(key: String) {
        failedUntilMs[key] = System.currentTimeMillis() + NEGATIVE_CACHE_TTL_MS
        if (failedUntilMs.size > MAX_NEGATIVE_ENTRIES) {
            val now = System.currentTimeMillis()
            failedUntilMs.entries.removeIf { it.value <= now }
            if (failedUntilMs.size > MAX_NEGATIVE_ENTRIES) {
                failedUntilMs.clear()
            }
        }
    }

    private fun getOrCreatePlaceholder(label: String, stereoMode: CinemaStereoMode): Bitmap {
        val key = "placeholder|$label|${stereoMode.name}"
        return memoryCache.get(key) ?: renderPlaceholderPoster(label, stereoMode).also {
            memoryCache.put(key, it)
        }
    }

    private fun thumbFile(key: String): File = File(cacheDir, "$key.jpg")

    private fun computeSampleSize(outW: Int, outH: Int): Int {
        var sample = 1
        while ((outW / (sample * 2)) >= POSTER_W && (outH / (sample * 2)) >= POSTER_H) {
            sample *= 2
        }
        return sample
    }

    private fun decodeBoundedBitmap(bytes: ByteArray): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0 ||
            bounds.outWidth > MAX_DECODE_DIM || bounds.outHeight > MAX_DECODE_DIM
        ) {
            return null
        }
        val opts = BitmapFactory.Options().apply {
            inSampleSize = computeSampleSize(bounds.outWidth, bounds.outHeight)
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
    }

    private fun readDiskBitmap(key: String): Bitmap? {
        val f = thumbFile(key)
        if (!f.isFile || f.length() <= 0L || f.length() > CompanionLanClient.MAX_THUMB_BYTES.toLong()) return null
        return try {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(f.absolutePath, bounds)
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0 ||
                bounds.outWidth > MAX_DECODE_DIM || bounds.outHeight > MAX_DECODE_DIM
            ) {
                f.delete()
                return null
            }
            val opts = BitmapFactory.Options().apply {
                inSampleSize = computeSampleSize(bounds.outWidth, bounds.outHeight)
                inPreferredConfig = Bitmap.Config.ARGB_8888
            }
            BitmapFactory.decodeFile(f.absolutePath, opts)
        } catch (_: Throwable) {
            null
        }
    }

    private fun pruneDiskCache() {
        val files = cacheDir.listFiles { f -> f.isFile && f.name.endsWith(".jpg") } ?: return
        if (files.size <= MAX_CACHE_FILES) return
        files.sortBy { it.lastModified() }
        val excess = files.size - MAX_CACHE_FILES
        for (i in 0 until excess) {
            files[i].delete()
        }
    }

    private fun writeDiskBytes(key: String, bytes: ByteArray) {
        if (bytes.isEmpty() || bytes.size > CompanionLanClient.MAX_THUMB_BYTES) return
        val dest = thumbFile(key)
        val tmp = File(cacheDir, "$key.${System.nanoTime()}.tmp")
        try {
            FileOutputStream(tmp).use { it.write(bytes) }
            if (!tmp.renameTo(dest)) {
                tmp.copyTo(dest, overwrite = true)
                tmp.delete()
            }
            pruneDiskCache()
        } catch (_: Throwable) {
            tmp.delete()
        }
    }

    private fun writeDiskBitmap(key: String, bmp: Bitmap) {
        val dest = thumbFile(key)
        val tmp = File(cacheDir, "$key.${System.nanoTime()}.tmp")
        try {
            FileOutputStream(tmp).use { out ->
                bmp.compress(Bitmap.CompressFormat.JPEG, 84, out)
            }
            if (!tmp.renameTo(dest)) {
                tmp.copyTo(dest, overwrite = true)
                tmp.delete()
            }
            pruneDiskCache()
        } catch (_: Throwable) {
            tmp.delete()
        }
    }

    private fun extractLocalSingleEyeFrame(file: File, stereoMode: CinemaStereoMode): Bitmap? {
        if (!file.isFile) return null
        val retriever = MediaMetadataRetriever()
        return try {
            retriever.setDataSource(file.absolutePath)
            val durMs = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
            val seekUs = if (durMs > 2_000L) (durMs * 150L) else 1_000_000L // ~15% duration
            val scaledW = when (stereoMode) {
                CinemaStereoMode.VR360_SBS, CinemaStereoMode.VR180_SBS,
                CinemaStereoMode.HALF_SBS, CinemaStereoMode.FULL_SBS -> POSTER_W * 2
                else -> POSTER_W
            }
            val scaledH = when (stereoMode) {
                CinemaStereoMode.VR360_OU, CinemaStereoMode.HALF_OU, CinemaStereoMode.FULL_OU -> POSTER_H * 2
                else -> POSTER_H
            }
            val raw = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
                retriever.getScaledFrameAtTime(seekUs, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, scaledW, scaledH)
                    ?: retriever.getScaledFrameAtTime(0L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, scaledW, scaledH)
            } else {
                retriever.getFrameAtTime(seekUs, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                    ?: retriever.getFrameAtTime(0L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
            } ?: return null
            val b = CompanionLanClient.singleEyeCropBounds(raw.width, raw.height, stereoMode)
            val cropped = if (b[2] != raw.width || b[3] != raw.height) {
                Bitmap.createBitmap(raw, b[0], b[1], b[2], b[3])
            } else {
                raw
            }
            val scaled = fitTo16x9(cropped)
            if (cropped !== raw && cropped !== scaled) cropped.recycle()
            if (raw !== scaled) raw.recycle()
            scaled
        } catch (_: Throwable) {
            null
        } finally {
            try {
                retriever.release()
            } catch (_: Throwable) {
            }
        }
    }

    private fun fitTo16x9(src: Bitmap): Bitmap {
        val targetW = POSTER_W
        val targetH = POSTER_H
        if (src.width == targetW && src.height == targetH) return src
        val srcRatio = src.width.toFloat() / src.height.coerceAtLeast(1).toFloat()
        val dstRatio = targetW.toFloat() / targetH.toFloat()
        val cropW: Int
        val cropH: Int
        val cropX: Int
        val cropY: Int
        if (srcRatio > dstRatio) {
            cropH = src.height
            cropW = (src.height * dstRatio).toInt().coerceIn(1, src.width)
            cropX = (src.width - cropW) / 2
            cropY = 0
        } else {
            cropW = src.width
            cropH = (src.width / dstRatio).toInt().coerceIn(1, src.height)
            cropX = 0
            cropY = (src.height - cropH) / 2
        }
        val cropped = Bitmap.createBitmap(src, cropX, cropY, cropW, cropH)
        val scaled = Bitmap.createScaledBitmap(cropped, targetW, targetH, true)
        if (cropped !== src && cropped !== scaled) cropped.recycle()
        return scaled
    }

    private fun renderProceduralCoasterPoster(): Bitmap {
        val bmp = Bitmap.createBitmap(POSTER_W, POSTER_H, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG)

        // Bright sky-to-mint horizon gradient
        paint.shader = LinearGradient(
            0f, 0f, 0f, POSTER_H.toFloat(),
            intArrayOf(
                Color.parseColor("#1447B8"),
                Color.parseColor("#3894EB"),
                Color.parseColor("#C2F0E0"),
            ),
            floatArrayOf(0f, 0.58f, 1f),
            Shader.TileMode.CLAMP,
        )
        c.drawRect(0f, 0f, POSTER_W.toFloat(), POSTER_H.toFloat(), paint)
        paint.shader = null

        // Sun glow
        paint.color = Color.argb(120, 255, 250, 210)
        c.drawCircle(POSTER_W * 0.78f, POSTER_H * 0.25f, 34f, paint)
        paint.color = Color.argb(230, 255, 252, 232)
        c.drawCircle(POSTER_W * 0.78f, POSTER_H * 0.25f, 17f, paint)

        // Clouds
        paint.color = Color.argb(185, 255, 255, 255)
        c.drawRoundRect(RectF(28f, 28f, 108f, 46f), 9f, 9f, paint)
        c.drawRoundRect(RectF(172f, 22f, 234f, 36f), 7f, 7f, paint)

        // Floating voxel emerald sky islands
        paint.color = Color.parseColor("#475569")
        c.drawRect(22f, 128f, 102f, 154f, paint)
        c.drawRect(220f, 114f, 298f, 146f, paint)
        paint.color = appContext.getColor(R.color.voxel_emerald_primary)
        c.drawRect(18f, 118f, 106f, 132f, paint)
        c.drawRect(216f, 104f, 302f, 118f, paint)
        paint.color = appContext.getColor(R.color.voxel_emerald_luminous)
        c.drawRect(18f, 114f, 106f, 120f, paint)
        c.drawRect(216f, 100f, 302f, 106f, paint)

        // Coaster track swoop
        val track = Path().apply {
            moveTo(-6f, 122f)
            cubicTo(64f, 112f, 92f, 30f, 156f, 52f)
            cubicTo(208f, 70f, 224f, 150f, 326f, 88f)
        }
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = 10f
        paint.color = appContext.getColor(R.color.caliber_obsidian)
        c.drawPath(track, paint)
        paint.strokeWidth = 4.5f
        paint.color = appContext.getColor(R.color.voxel_emerald_luminous)
        c.drawPath(track, paint)

        // Emerald portal arch
        val archRect = RectF(132f, 28f, 180f, 82f)
        paint.strokeWidth = 5f
        paint.color = appContext.getColor(R.color.voxel_emerald_luminous)
        c.drawArc(archRect, 180f, 180f, false, paint)

        // Stylized cart
        paint.style = Paint.Style.FILL
        paint.color = appContext.getColor(R.color.caliber_canvas)
        c.drawRoundRect(RectF(110f, 44f, 138f, 60f), 4f, 4f, paint)
        paint.color = appContext.getColor(R.color.voxel_emerald_primary)
        c.drawRect(113f, 47f, 135f, 54f, paint)

        // Dark bottom scrim + badge
        paint.shader = LinearGradient(
            0f, POSTER_H * 0.65f, 0f, POSTER_H.toFloat(),
            Color.TRANSPARENT, Color.argb(215, 15, 23, 42), Shader.TileMode.CLAMP,
        )
        c.drawRect(0f, POSTER_H * 0.65f, POSTER_W.toFloat(), POSTER_H.toFloat(), paint)
        paint.shader = null
        paint.color = appContext.getColor(R.color.voxel_emerald_luminous)
        paint.textSize = 14f
        paint.isFakeBoldText = true
        c.drawText("#10 BUILT-IN 3D COASTER", 14f, POSTER_H - 14f, paint)
        return bmp
    }

    private fun renderPlaceholderPoster(label: String, stereoMode: CinemaStereoMode): Bitmap {
        val bmp = Bitmap.createBitmap(POSTER_W, POSTER_H, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        paint.shader = LinearGradient(
            0f, 0f, POSTER_W.toFloat(), POSTER_H.toFloat(),
            appContext.getColor(R.color.caliber_obsidian), appContext.getColor(R.color.caliber_surface), Shader.TileMode.CLAMP,
        )
        c.drawRect(0f, 0f, POSTER_W.toFloat(), POSTER_H.toFloat(), paint)
        paint.shader = null

        // Subtle emerald accent bar
        paint.color = appContext.getColor(R.color.voxel_emerald_primary)
        c.drawRect(0f, 0f, 8f, POSTER_H.toFloat(), paint)
        paint.color = appContext.getColor(R.color.voxel_emerald_luminous)
        c.drawCircle(POSTER_W * 0.5f, POSTER_H * 0.44f, 24f, paint)
        paint.color = appContext.getColor(R.color.caliber_obsidian)
        val play = Path().apply {
            moveTo(POSTER_W * 0.5f - 7f, POSTER_H * 0.44f - 10f)
            lineTo(POSTER_W * 0.5f + 11f, POSTER_H * 0.44f)
            lineTo(POSTER_W * 0.5f - 7f, POSTER_H * 0.44f + 10f)
            close()
        }
        c.drawPath(play, paint)

        paint.color = appContext.getColor(R.color.caliber_keyline)
        paint.textSize = 11f
        paint.textAlign = Paint.Align.CENTER
        paint.isFakeBoldText = true
        c.drawText(stereoMode.label, POSTER_W * 0.5f, POSTER_H * 0.78f, paint)
        paint.color = appContext.getColor(R.color.caliber_canvas)
        paint.textSize = 12.5f
        val maxTitleWidth = POSTER_W - 28f
        val trimmed = if (paint.measureText(label) <= maxTitleWidth) {
            label
        } else {
            val avail = (maxTitleWidth - paint.measureText("…")).coerceAtLeast(0f)
            var cut = paint.breakText(label, true, avail, null).coerceAtLeast(0)
            if (cut > 0 && label[cut - 1].isHighSurrogate()) cut -= 1
            label.take(cut) + "…"
        }
        c.drawText(trimmed, POSTER_W * 0.5f, POSTER_H * 0.90f, paint)
        return bmp
    }

    companion object {
        const val POSTER_W = 320
        const val POSTER_H = 180
        private const val MAX_DECODE_DIM = 4096
        private const val MAX_CACHE_FILES = 64
        private const val MAX_NEGATIVE_ENTRIES = 128
        private const val NEGATIVE_CACHE_TTL_MS = 60_000L
    }
}
