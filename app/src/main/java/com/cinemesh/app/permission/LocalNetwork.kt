package com.cinemesh.app.permission

import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.content.ContextCompat

/**
 * The local-network gate of Android 16 and later (`ACCESS_LOCAL_NETWORK`).
 *
 * It is a runtime permission, denied by default, and while it is denied every outbound connection
 * to a private address fails with a socket timeout — which is indistinguishable from a router that
 * isolates its clients. Measured on an API 37 emulator: `granted=false`, and a join that should
 * have taken a second timed out after five. So it is asked for when the app opens, not when a join
 * has already failed.
 *
 * Before API 36 the platform has no such gate; [needed] is false there rather than making the app
 * ask for a permission the system does not know.
 */
object LocalNetwork {

    /**
     * `android.permission.ACCESS_LOCAL_NETWORK`, spelled out because this build compiles against
     * API 36, where `Manifest.permission` does not carry the constant yet. The manifest declares the
     * same string by hand, so the two have to be kept in step.
     */
    const val PERMISSION: String = "android.permission.ACCESS_LOCAL_NETWORK"

    /** Whether the platform is gating local traffic and this app has not been allowed through. */
    fun needed(context: Context): Boolean = Build.VERSION.SDK_INT >= ANDROID_16 && !granted(context)

    fun granted(context: Context): Boolean =
        ContextCompat.checkSelfPermission(context, PERMISSION) == PackageManager.PERMISSION_GRANTED

    /** API level 36, the release that introduced the gate. */
    private const val ANDROID_16 = 36
}
