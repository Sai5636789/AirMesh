package com.airmesh.core

import android.Manifest
import com.airmesh.core.common.PermissionManager
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PermissionManagerTest {

    @Test
    fun `API 33 and above uses nearby wifi devices for discovery`() {
        assertEquals(
            listOf(Manifest.permission.NEARBY_WIFI_DEVICES),
            PermissionManager.discoveryPermissions(33),
        )
        assertEquals(
            listOf(Manifest.permission.NEARBY_WIFI_DEVICES),
            PermissionManager.discoveryPermissions(35),
        )
    }

    @Test
    fun `below API 33 discovery requires fine location`() {
        assertEquals(
            listOf(Manifest.permission.ACCESS_FINE_LOCATION),
            PermissionManager.discoveryPermissions(29),
        )
        assertEquals(
            listOf(Manifest.permission.ACCESS_FINE_LOCATION),
            PermissionManager.discoveryPermissions(32),
        )
    }

    @Test
    fun `notifications permission only from API 33`() {
        assertTrue(PermissionManager.notificationPermissions(32).isEmpty())
        assertEquals(
            listOf(Manifest.permission.POST_NOTIFICATIONS),
            PermissionManager.notificationPermissions(33),
        )
    }

    @Test
    fun `rationales explain the requirement`() {
        assertTrue(PermissionManager.discoveryRationale(35).contains("Nearby Wi-Fi"))
        assertTrue(PermissionManager.discoveryRationale(30).contains("location"))
        assertTrue(PermissionManager.notificationRationale().contains("progress"))
    }
}
