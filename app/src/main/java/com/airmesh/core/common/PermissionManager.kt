package com.airmesh.core.common

import android.Manifest
import android.os.Build

/**
 * Version-aware runtime permission logic. Pure functions over SDK level so
 * the rules are unit-testable without a device.
 *
 * - API 33+: NEARBY_WIFI_DEVICES (declared neverForLocation) covers Wi-Fi
 *   Direct discovery; no location permission is requested.
 * - API 29–32: Wi-Fi Direct peer discovery results require ACCESS_FINE_LOCATION.
 * - API 33+: POST_NOTIFICATIONS is required to show transfer notifications.
 * Background location and unrestricted storage are never requested.
 */
object PermissionManager {

    fun discoveryPermissions(sdkInt: Int = Build.VERSION.SDK_INT): List<String> =
        if (sdkInt >= Build.VERSION_CODES.TIRAMISU) {
            listOf(Manifest.permission.NEARBY_WIFI_DEVICES)
        } else {
            listOf(Manifest.permission.ACCESS_FINE_LOCATION)
        }

    fun notificationPermissions(sdkInt: Int = Build.VERSION.SDK_INT): List<String> =
        if (sdkInt >= Build.VERSION_CODES.TIRAMISU) {
            listOf(Manifest.permission.POST_NOTIFICATIONS)
        } else {
            emptyList()
        }

    fun discoveryRationale(sdkInt: Int = Build.VERSION.SDK_INT): String =
        if (sdkInt >= Build.VERSION_CODES.TIRAMISU) {
            "AirMesh needs the Nearby Wi-Fi devices permission to discover " +
                "nearby devices over Wi-Fi Direct. It is never used for location."
        } else {
            "On this Android version, Wi-Fi Direct discovery requires the " +
                "location permission. AirMesh never tracks or stores your location."
        }

    fun notificationRationale(): String =
        "Notifications show real transfer progress and let you cancel a " +
            "transfer while AirMesh is in the background."
}
