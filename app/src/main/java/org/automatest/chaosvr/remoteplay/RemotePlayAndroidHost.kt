// SPDX-License-Identifier: MIT
package org.automatest.chaosvr.remoteplay

import android.annotation.SuppressLint
import android.app.ActivityOptions
import android.content.Context
import android.content.Intent
import android.graphics.SurfaceTexture
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.provider.Settings
import android.view.InputEvent
import android.view.Surface
import org.automatest.chaosvr.media.RemotePlayPreflightReport
import org.automatest.chaosvr.media.RemotePlaySessionCoordinator
import org.automatest.chaosvr.media.RemotePlayTargetApp

class RemotePlayAndroidHost(private val context: Context) {
  companion object {
    const val STREAM_WIDTH = 1920; const val STREAM_HEIGHT = 1080; const val STREAM_DPI = 320
    const val VIRTUAL_DISPLAY_FLAG_TRUSTED = 1 shl 10
    const val PRIVILEGED_VD_FLAGS =
      DisplayManager.VIRTUAL_DISPLAY_FLAG_PUBLIC or DisplayManager.VIRTUAL_DISPLAY_FLAG_OWN_CONTENT_ONLY or VIRTUAL_DISPLAY_FLAG_TRUSTED
  }
  private var virtualDisplay: VirtualDisplay? = null
  private var streamSurface: Surface? = null
  val activeDisplayId: Int get() = virtualDisplay?.display?.displayId ?: -1

  fun installedRemotePlayPackages(): Set<String> =
    RemotePlayTargetApp.entries.map { it.packageName }.filter { context.packageManager.getLaunchIntentForPackage(it) != null }.toSet()

  fun queryEnabledAccessibilityServices(): String? = try {
    Settings.Secure.getString(context.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES)
  } catch (_: Throwable) { null }

  @SuppressLint("WrongConstant") // Privileged Shizuku TRUSTED flag (1 << 10) fails closed on SecurityException.
  fun attachOesSurfaceTexture(oesTexture: SurfaceTexture, privilegedFlags: Boolean): Int {
    release()
    oesTexture.setDefaultBufferSize(STREAM_WIDTH, STREAM_HEIGHT)
    val surface = Surface(oesTexture).also { streamSurface = it }
    val dm = context.getSystemService(Context.DISPLAY_SERVICE) as DisplayManager
    val flags = if (privilegedFlags) PRIVILEGED_VD_FLAGS else DisplayManager.VIRTUAL_DISPLAY_FLAG_OWN_CONTENT_ONLY
    virtualDisplay = try {
      dm.createVirtualDisplay("ChaosVR-RemotePlay", STREAM_WIDTH, STREAM_HEIGHT, STREAM_DPI, surface, flags)
    } catch (_: SecurityException) {
      release()
      return -1
    }
    if (virtualDisplay == null) {
      release()
      return -1
    }
    return activeDisplayId
  }

  fun launchTargetOnVirtualDisplay(target: RemotePlayTargetApp): Boolean {
    val displayId = activeDisplayId
    if (displayId <= 0) return false
    val intent = context.packageManager.getLaunchIntentForPackage(target.packageName) ?: return false
    intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)
    val opts = ActivityOptions.makeBasic().apply { launchDisplayId = displayId }
    context.startActivity(intent, opts.toBundle()); return true
  }

  fun bindEventToVirtualDisplay(event: InputEvent, targetDisplayId: Int = activeDisplayId): Boolean =
    if (targetDisplayId <= 0) false else try {
      InputEvent::class.java.getMethod("setDisplayId", Int::class.javaPrimitiveType).invoke(event, targetDisplayId); true
    } catch (_: Throwable) { false }

  fun preflight(
    target: RemotePlayTargetApp, shizukuReady: Boolean, companionPaired: Boolean, parentWhitelisted: Boolean,
    controllerVid: Int, controllerPid: Int, usbOtg: Boolean, btHeadset: Boolean, wifi5Ghz: Boolean,
  ): RemotePlayPreflightReport = RemotePlaySessionCoordinator.evaluatePreflight(
    target, installedRemotePlayPackages(), android.os.Build.VERSION.SDK_INT, shizukuReady, companionPaired,
    parentWhitelisted, controllerVid, controllerPid, usbOtg, btHeadset, wifi5Ghz, queryEnabledAccessibilityServices(),
  )

  fun release() {
    try { virtualDisplay?.release() } catch (_: Throwable) {}; virtualDisplay = null
    try { streamSurface?.release() } catch (_: Throwable) {}; streamSurface = null
  }
}
