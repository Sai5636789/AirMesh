package com.airmesh.domain

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.airmesh.core.designsystem.ThemePreference
import com.airmesh.data.repositories.DataStoreSettingsRepository
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class SettingsRepositoryTest {

    @Test
    fun `settings persist through DataStore`() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val repository = DataStoreSettingsRepository(context)

        repository.setDisplayName("Sai's Pixel")
        repository.setTheme(ThemePreference.LIGHT)
        repository.setNotificationsEnabled(false)
        repository.setDiscoveryEnabled(false)
        repository.setSaveToDownloads(false)

        val settings = repository.settings.first()
        assertEquals("Sai's Pixel", settings.displayName)
        assertEquals(ThemePreference.LIGHT, settings.theme)
        assertFalse(settings.notificationsEnabled)
        assertFalse(settings.discoveryEnabled)
        assertFalse(settings.saveToDownloads)
    }
}
