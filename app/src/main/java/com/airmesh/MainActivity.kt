package com.airmesh

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Surface
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import com.airmesh.core.designsystem.AirMeshTheme
import com.airmesh.core.designsystem.ThemePreference
import com.airmesh.domain.repositories.SettingsRepository
import com.airmesh.navigation.AirMeshApp
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.flow.map
import javax.inject.Inject

@AndroidEntryPoint
class MainActivity : ComponentActivity() {

    @Inject lateinit var settingsRepository: SettingsRepository

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            val theme by settingsRepository.settings
                .map { it.theme }
                .collectAsState(initial = ThemePreference.DARK)
            AirMeshTheme(preference = theme) {
                Surface(modifier = Modifier.fillMaxSize()) {
                    AirMeshApp()
                }
            }
        }
    }
}
