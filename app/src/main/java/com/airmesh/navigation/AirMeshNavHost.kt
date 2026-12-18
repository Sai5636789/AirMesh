package com.airmesh.navigation

import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Radar
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.NavHostController
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import com.airmesh.presentation.devices.TrustedDevicesRoute
import com.airmesh.presentation.discovery.NearbyRoute
import com.airmesh.presentation.files.FileSelectionRoute
import com.airmesh.presentation.history.HistoryRoute
import com.airmesh.presentation.home.HomeRoute
import com.airmesh.presentation.settings.SettingsRoute
import com.airmesh.presentation.pairing.PairingHost
import com.airmesh.presentation.transfer.IncomingOfferHost
import com.airmesh.presentation.transfer.TransferRoute

object Routes {
    const val HOME = "home"
    const val NEARBY = "nearby"
    const val HISTORY = "history"
    const val SETTINGS = "settings"
    const val FILES = "files"
    const val TRUSTED_DEVICES = "trusted_devices"
    const val TRANSFER = "transfer/{transferId}"
    fun transfer(transferId: String) = "transfer/$transferId"
}

private data class Tab(val route: String, val label: String, val icon: ImageVector)

private val tabs = listOf(
    Tab(Routes.HOME, "Home", Icons.Filled.Home),
    Tab(Routes.NEARBY, "Nearby", Icons.Filled.Radar),
    Tab(Routes.HISTORY, "History", Icons.Filled.History),
    Tab(Routes.SETTINGS, "Settings", Icons.Filled.Settings),
)

@Composable
fun AirMeshApp(navController: NavHostController = rememberNavController()) {
    val backStackEntry by navController.currentBackStackEntryAsState()
    val currentRoute = backStackEntry?.destination?.route
    val showBottomBar = tabs.any { it.route == currentRoute }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        bottomBar = {
            if (showBottomBar) {
                NavigationBar(containerColor = MaterialTheme.colorScheme.surface) {
                    tabs.forEach { tab ->
                        NavigationBarItem(
                            selected = currentRoute == tab.route,
                            onClick = {
                                navController.navigate(tab.route) {
                                    popUpTo(navController.graph.findStartDestination().id) {
                                        saveState = true
                                    }
                                    launchSingleTop = true
                                    restoreState = true
                                }
                            },
                            icon = { Icon(tab.icon, contentDescription = tab.label) },
                            label = { Text(tab.label) },
                        )
                    }
                }
            }
        },
    ) { padding ->
        NavHost(
            navController = navController,
            startDestination = Routes.HOME,
            modifier = Modifier.padding(padding),
        ) {
            composable(Routes.HOME) {
                HomeRoute(
                    onSendFiles = { navController.navigate(Routes.FILES) },
                    onReceiveFiles = { navController.navigate(Routes.NEARBY) },
                    onOpenHistory = { navController.navigate(Routes.HISTORY) },
                    onOpenTransfer = { navController.navigate(Routes.transfer(it)) },
                )
            }
            composable(Routes.NEARBY) { NearbyRoute() }
            composable(Routes.HISTORY) {
                HistoryRoute(onOpenTransfer = { navController.navigate(Routes.transfer(it)) })
            }
            composable(Routes.SETTINGS) {
                SettingsRoute(
                    onOpenTrustedDevices = { navController.navigate(Routes.TRUSTED_DEVICES) },
                )
            }
            composable(Routes.FILES) {
                FileSelectionRoute(
                    onBack = { navController.popBackStack() },
                    onChooseDevice = { navController.navigate(Routes.NEARBY) },
                    onTransferStarted = { navController.navigate(Routes.transfer(it)) },
                )
            }
            composable(Routes.TRUSTED_DEVICES) {
                TrustedDevicesRoute(onBack = { navController.popBackStack() })
            }
            composable(
                Routes.TRANSFER,
                arguments = listOf(navArgument("transferId") { type = NavType.StringType }),
            ) {
                TransferRoute(onBack = { navController.popBackStack() })
            }
        }
    }

    // Pairing approval is global: a peer can connect on any tab.
    PairingHost()

    // Receiver consent is global: an incoming request can arrive on any tab.
    IncomingOfferHost(
        onAccepted = { transferId -> navController.navigate(Routes.transfer(transferId)) },
    )
}
