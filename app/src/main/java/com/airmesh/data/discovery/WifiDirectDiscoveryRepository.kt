package com.airmesh.data.discovery

import android.annotation.SuppressLint
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.net.wifi.WifiManager
import android.net.wifi.p2p.WifiP2pDevice
import android.net.wifi.p2p.WifiP2pManager
import android.os.Build
import android.os.Looper
import com.airmesh.core.model.ConnectionState
import com.airmesh.core.model.Device
import com.airmesh.domain.repositories.DiscoveryRepository
import com.airmesh.domain.repositories.DiscoveryUiState
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Real Wi-Fi Direct peer discovery via WifiP2pManager. Only devices the
 * platform actually reports are exposed; nothing is fabricated. Connection
 * establishment and transport build on this in the networking milestone.
 *
 * Uses the application context only — no Activity reference is retained.
 * The broadcast receiver is registered while discovery is active and
 * unregistered on stop.
 */
@Singleton
class WifiDirectDiscoveryRepository @Inject constructor(
    @ApplicationContext private val context: Context,
) : DiscoveryRepository {

    private val manager: WifiP2pManager? =
        context.getSystemService(Context.WIFI_P2P_SERVICE) as? WifiP2pManager
    private var channel: WifiP2pManager.Channel? = null
    private var receiver: BroadcastReceiver? = null

    private val _state = MutableStateFlow(
        DiscoveryUiState(
            wifiDirectSupported = context.packageManager
                .hasSystemFeature(PackageManager.FEATURE_WIFI_DIRECT),
            wifiEnabled = isWifiEnabled(),
        )
    )
    override val state: StateFlow<DiscoveryUiState> = _state.asStateFlow()

    private fun isWifiEnabled(): Boolean {
        val wifi = context.applicationContext
            .getSystemService(Context.WIFI_SERVICE) as? WifiManager
        return wifi?.isWifiEnabled == true
    }

    @SuppressLint("MissingPermission") // Caller gates on PermissionManager; SecurityException handled.
    override fun startDiscovery() {
        val p2p = manager
        if (p2p == null || !_state.value.wifiDirectSupported) {
            _state.update {
                it.copy(
                    connectionState = ConnectionState.FAILED,
                    errorMessage = "Wi-Fi Direct is not supported on this device.",
                )
            }
            return
        }
        if (!isWifiEnabled()) {
            _state.update {
                it.copy(
                    connectionState = ConnectionState.FAILED,
                    wifiEnabled = false,
                    errorMessage = "Wi-Fi is turned off. Turn Wi-Fi on to discover nearby devices.",
                )
            }
            return
        }
        ensureChannel(p2p)
        registerReceiver(p2p)
        _state.update {
            it.copy(connectionState = ConnectionState.DISCOVERING, errorMessage = null, wifiEnabled = true)
        }
        try {
            p2p.discoverPeers(channel, object : WifiP2pManager.ActionListener {
                override fun onSuccess() {
                    // Peers arrive via WIFI_P2P_PEERS_CHANGED_ACTION.
                }

                override fun onFailure(reason: Int) {
                    _state.update {
                        it.copy(
                            connectionState = ConnectionState.FAILED,
                            errorMessage = discoveryFailureMessage(reason),
                        )
                    }
                }
            })
        } catch (e: SecurityException) {
            _state.update {
                it.copy(
                    connectionState = ConnectionState.FAILED,
                    errorMessage = "Discovery permission was denied. Grant it to find nearby devices.",
                )
            }
        }
    }

    override fun stopDiscovery() {
        try {
            manager?.stopPeerDiscovery(channel, null)
        } catch (_: SecurityException) {
            // Permission revoked mid-discovery; state reset below still applies.
        }
        unregisterReceiver()
        _state.update {
            it.copy(
                connectionState = if (it.peers.isEmpty()) ConnectionState.IDLE
                else ConnectionState.DEVICE_FOUND,
                errorMessage = null,
            )
        }
    }

    private fun ensureChannel(p2p: WifiP2pManager) {
        if (channel == null) {
            channel = p2p.initialize(context, Looper.getMainLooper()) {
                // Channel disconnected (e.g. Wi-Fi toggled); next start re-initialises.
                channel = null
            }
        }
    }

    private fun registerReceiver(p2p: WifiP2pManager) {
        if (receiver != null) return
        val filter = IntentFilter().apply {
            addAction(WifiP2pManager.WIFI_P2P_STATE_CHANGED_ACTION)
            addAction(WifiP2pManager.WIFI_P2P_PEERS_CHANGED_ACTION)
            addAction(WifiP2pManager.WIFI_P2P_CONNECTION_CHANGED_ACTION)
            addAction(WifiP2pManager.WIFI_P2P_THIS_DEVICE_CHANGED_ACTION)
        }
        val r = object : BroadcastReceiver() {
            @SuppressLint("MissingPermission")
            override fun onReceive(ctx: Context, intent: Intent) {
                when (intent.action) {
                    WifiP2pManager.WIFI_P2P_STATE_CHANGED_ACTION -> {
                        val enabled = intent.getIntExtra(
                            WifiP2pManager.EXTRA_WIFI_STATE,
                            WifiP2pManager.WIFI_P2P_STATE_DISABLED,
                        ) == WifiP2pManager.WIFI_P2P_STATE_ENABLED
                        _state.update { it.copy(wifiEnabled = enabled) }
                        if (!enabled) {
                            _state.update {
                                it.copy(
                                    connectionState = ConnectionState.FAILED,
                                    peers = emptyList(),
                                    errorMessage = "Wi-Fi was turned off during discovery.",
                                )
                            }
                        }
                    }
                    WifiP2pManager.WIFI_P2P_PEERS_CHANGED_ACTION -> {
                        try {
                            p2p.requestPeers(channel) { peerList ->
                                val peers = peerList.deviceList
                                    .map { it.toDomain() }
                                    .distinctBy { it.deviceAddress }
                                    .sortedBy { it.deviceName.lowercase() }
                                _state.update {
                                    it.copy(
                                        peers = peers,
                                        connectionState = if (peers.isEmpty()) {
                                            ConnectionState.DISCOVERING
                                        } else {
                                            ConnectionState.DEVICE_FOUND
                                        },
                                    )
                                }
                            }
                        } catch (_: SecurityException) {
                            _state.update {
                                it.copy(
                                    connectionState = ConnectionState.FAILED,
                                    errorMessage = "Discovery permission was revoked.",
                                )
                            }
                        }
                    }
                }
            }
        }
        receiver = r
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            context.registerReceiver(r, filter, Context.RECEIVER_NOT_EXPORTED)
        } else {
            @Suppress("UnspecifiedRegisterReceiverFlag")
            context.registerReceiver(r, filter)
        }
    }

    private fun unregisterReceiver() {
        receiver?.let { runCatching { context.unregisterReceiver(it) } }
        receiver = null
    }

    private fun discoveryFailureMessage(reason: Int): String = when (reason) {
        WifiP2pManager.P2P_UNSUPPORTED -> "Wi-Fi Direct is not supported on this device."
        WifiP2pManager.BUSY -> "Wi-Fi Direct is busy. Wait a moment and scan again."
        WifiP2pManager.ERROR -> "Discovery failed. Check Wi-Fi and try again."
        else -> "Discovery failed (code $reason)."
    }

    private fun WifiP2pDevice.toDomain(): Device = Device(
        deviceAddress = deviceAddress ?: "",
        deviceName = deviceName?.takeIf { it.isNotBlank() } ?: "Unknown device",
        isGroupOwner = isGroupOwner,
        status = when (status) {
            WifiP2pDevice.AVAILABLE -> Device.DeviceStatus.AVAILABLE
            WifiP2pDevice.INVITED -> Device.DeviceStatus.INVITED
            WifiP2pDevice.CONNECTED -> Device.DeviceStatus.CONNECTED
            WifiP2pDevice.FAILED -> Device.DeviceStatus.FAILED
            else -> Device.DeviceStatus.UNAVAILABLE
        },
    )
}
