// SPDX-License-Identifier: MIT
package org.automatest.chaosvr

object NativeBridge {
    private val loaded: Boolean = try {
        System.loadLibrary("chaosvr")
        true
    } catch (_: UnsatisfiedLinkError) {
        false
    }

    fun isLoaded(): Boolean = loaded

    fun engineVersion(): String = if (loaded) nativeGetVersion() else "host-unloaded"

    @JvmStatic
    private external fun nativeGetVersion(): String
}
