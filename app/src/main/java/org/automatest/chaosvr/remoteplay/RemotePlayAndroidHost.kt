// SPDX-License-Identifier: MIT
package org.automatest.chaosvr.remoteplay

import android.content.Context
import android.content.Intent
import android.graphics.SurfaceTexture
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionConfig
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.Surface
import org.automatest.chaosvr.media.RemotePlayPreflightReport
import org.automatest.chaosvr.media.RemotePlaySessionCoordinator
import org.automatest.chaosvr.media.RemotePlayTargetApp
import java.nio.ByteBuffer

/**
 * Android 14+ Single-App MediaProjection host (COPPA zero-mic ADR-019):
 * - Single VirtualDisplay per MediaProjection consent token (never double-creates!).
 * - Zero unprivileged VIRTUAL_DISPLAY_FLAG_TRUSTED requests.
 * - Zero blocked API 35 InputEvent.setDisplayId() reflection.
 * - Defaults to PXPlay (psplay.grill.com); warns on official PS Remote Play (FLAG_SECURE).
 * - Provides Rec.601 stride-aware RGBA luma-variance helper for FLAG_SECURE blackout detection (zero glReadPixels).
 */
class RemotePlayAndroidHost(private val context: Context) {
    companion object {
        const val STREAM_WIDTH = 1920
        const val STREAM_HEIGHT = 1080
        const val STREAM_DPI = 320
        const val REQ_MEDIA_PROJECTION = 4108

        /**
         * Rec.601 weighted luma variance respecting exact rowStride and pixelStride (zero glReadPixels).
         */
        fun computeRgbaLumaVariance(
            buffer: ByteBuffer,
            width: Int,
            height: Int,
            rowStride: Int,
            pixelStride: Int,
            sampleStep: Int = 2,
        ): Float {
            if (width <= 0 || height <= 0 || rowStride <= 0 || pixelStride < 3) return 0f
            val step = sampleStep.coerceAtLeast(1)
            val basePos = buffer.position()
            val limit = buffer.limit()
            var count = 0
            var sum = 0.0
            var sumSq = 0.0
            var y = 0
            while (y < height) {
                val rowStart = basePos + y * rowStride
                var x = 0
                while (x < width) {
                    val idx = rowStart + x * pixelStride
                    if (idx + 2 < limit) {
                        val r = buffer.get(idx).toInt() and 0xFF
                        val g = buffer.get(idx + 1).toInt() and 0xFF
                        val b = buffer.get(idx + 2).toInt() and 0xFF
                        val luma = (0.299 * r + 0.587 * g + 0.114 * b) / 255.0
                        sum += luma
                        sumSq += luma * luma
                        count++
                    }
                    x += step
                }
                y += step
            }
            if (count == 0) return 0f
            val mean = sum / count
            return (sumSq / count - mean * mean).coerceAtLeast(0.0).toFloat()
        }
    }

    var onProjectionStopped: (() -> Unit)? = null

    private var mediaProjection: MediaProjection? = null
    private var virtualDisplay: VirtualDisplay? = null
    private var streamSurface: Surface? = null
    private val mainHandler = Handler(Looper.getMainLooper())
    @Volatile private var releasingFromCallback = false

    val activeDisplayId: Int get() = virtualDisplay?.display?.displayId ?: -1
    val isProjectionActive: Boolean get() = mediaProjection != null

    fun installedRemotePlayPackages(): Set<String> =
        RemotePlayTargetApp.entries.map { it.packageName }
            .filter { context.packageManager.getLaunchIntentForPackage(it) != null }
            .toSet()

    fun queryEnabledAccessibilityServices(): String? = try {
        Settings.Secure.getString(context.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES)
    } catch (_: Throwable) {
        null
    }

    fun preferredStandaloneTarget(companionPaired: Boolean): RemotePlayTargetApp =
        RemotePlaySessionCoordinator.selectPreferredTarget(
            installed = installedRemotePlayPackages(),
            companionRelayPaired = companionPaired,
            preferred = RemotePlayTargetApp.PXPLAY,
        ) ?: if (companionPaired) RemotePlayTargetApp.ROG_COMPANION_RELAY else RemotePlayTargetApp.PXPLAY

    /**
     * Requests Android 14+ single-app capture consent (MediaProjectionConfig.createConfigForUserChoice).
     */
    fun createSingleAppCaptureIntent(): Intent {
        val mpm = context.getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            mpm.createScreenCaptureIntent(MediaProjectionConfig.createConfigForUserChoice())
        } else {
            mpm.createScreenCaptureIntent()
        }
    }

    /**
     * Starts unprivileged single-app MediaProjection capture using strictly ONE VirtualDisplay
     * per MediaProjection consent token (Android 14+ compliant).
     */
    fun startMediaProjectionCapture(
        resultCode: Int,
        data: Intent,
        oesTexture: SurfaceTexture,
    ): Boolean {
        release()
        val mpm = context.getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        val projection = mpm.getMediaProjection(resultCode, data) ?: return false
        mediaProjection = projection
        projection.registerCallback(object : MediaProjection.Callback() {
            override fun onStop() {
                if (releasingFromCallback) return
                releasingFromCallback = true
                try {
                    // Clear projection reference first so release() never calls stop() re-entrantly.
                    mediaProjection = null
                    releaseVirtualDisplayAndSurface()
                    onProjectionStopped?.invoke()
                } finally {
                    releasingFromCallback = false
                }
            }
        }, mainHandler)

        oesTexture.setDefaultBufferSize(STREAM_WIDTH, STREAM_HEIGHT)
        val surface = Surface(oesTexture).also { streamSurface = it }
        virtualDisplay = projection.createVirtualDisplay(
            "ChaosVR-SingleApp-Projection",
            STREAM_WIDTH,
            STREAM_HEIGHT,
            STREAM_DPI,
            DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
            surface,
            null,
            mainHandler,
        )
        if (virtualDisplay == null) {
            release()
            return false
        }
        return true
    }

    /**
     * Rebinds the active VirtualDisplay after an EGL context loss delivers a fresh SurfaceTexture.
     */
    fun rebindSurface(oesTexture: SurfaceTexture): Boolean {
        val vd = virtualDisplay ?: return false
        if (mediaProjection == null) return false
        oesTexture.setDefaultBufferSize(STREAM_WIDTH, STREAM_HEIGHT)
        val newSurface = Surface(oesTexture)
        return try {
            vd.surface = newSurface
            val old = streamSurface
            streamSurface = newSurface
            try {
                old?.release()
            } catch (_: Throwable) {
            }
            true
        } catch (_: Throwable) {
            try {
                newSurface.release()
            } catch (_: Throwable) {
            }
            false
        }
    }

    fun launchTargetApp(target: RemotePlayTargetApp): Boolean {
        val intent = context.packageManager.getLaunchIntentForPackage(target.packageName) ?: return false
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)
        context.startActivity(intent)
        return true
    }

    fun preflight(
        target: RemotePlayTargetApp,
        companionPaired: Boolean,
        parentWhitelisted: Boolean,
        controllerVid: Int,
        controllerPid: Int,
        usbOtg: Boolean,
        btHeadset: Boolean,
        wifi5Ghz: Boolean,
    ): RemotePlayPreflightReport = RemotePlaySessionCoordinator.evaluatePreflight(
        requestedTarget = target,
        installedPackages = installedRemotePlayPackages(),
        androidSdkInt = Build.VERSION.SDK_INT,
        shizukuBinderReady = false,
        companionRelayPaired = companionPaired,
        parentWhitelisted = parentWhitelisted,
        controllerVendorId = controllerVid,
        controllerProductId = controllerPid,
        usbOtgConnected = usbOtg,
        bluetoothHeadsetActive = btHeadset,
        wifi5GhzOr6Ghz = wifi5Ghz,
        enabledAccessibilityServices = queryEnabledAccessibilityServices(),
    )

    private fun releaseVirtualDisplayAndSurface() {
        try {
            virtualDisplay?.release()
        } catch (_: Throwable) {
        }
        virtualDisplay = null
        try {
            streamSurface?.release()
        } catch (_: Throwable) {
        }
        streamSurface = null
    }

    fun release() {
        releaseVirtualDisplayAndSurface()
        val proj = mediaProjection
        mediaProjection = null
        if (proj != null) {
            try {
                proj.stop()
            } catch (_: Throwable) {
            }
        }
    }
}
