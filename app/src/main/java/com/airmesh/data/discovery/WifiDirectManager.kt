package com.airmesh.data.discovery

import android.annotation.SuppressLint
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.net.MacAddress
import android.net.wifi.WpsInfo
import android.net.wifi.WifiManager
import android.net.wifi.p2p.WifiP2pConfig
import android.net.wifi.p2p.WifiP2pDevice
import android.net.wifi.p2p.WifiP2pInfo
import android.net.wifi.p2p.WifiP2pManager
import android.os.Build
import android.os.Looper
import com.airmesh.core.model.Device
import com.airmesh.core.network.SessionGeneration
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

data class WifiDirectSnapshot(
    val supported: Boolean,
    val wifiEnabled: Boolean = false,
    val discovering: Boolean = false,
    val peers: List<Device> = emptyList(),
    val localDeviceName: String? = null,
    val groupFormed: Boolean = false,
    val isGroupOwner: Boolean = false,
    val groupOwnerAddress: String? = null,
)

/**
 * Dedicated Wi-Fi Direct platform manager: channel lifecycle, broadcast
 * handling, discovery, connection requests, group formation and teardown.
 *
 * Only platform-reported devices and group state are exposed. Device names
 * and hardware addresses are display/connection information, never
 * cryptographic identities. Uses the application context only; the receiver
 * is registered while discovery or a connection is active and always
 * unregistered on teardown. Every operation captures a generation so stale
 * platform callbacks cannot update a newer attempt.
 */
@Singleton
class WifiDirectManager @Inject constructor(
    @ApplicationContext private val context: Context,
) {
    interface Listener {
        fun onDiscoveryError(generation: Long, message: String)
        fun onConnectRequested(generation: Long)
        fun onConnectFailed(generation: Long, message: String)
        fun onGroupFormed(generation: Long, isGroupOwner: Boolean, groupOwnerAddress: String?)
        fun onGroupLost(generation: Long)
        fun onWifiDisabled(generation: Long)
    }

    private val manager: WifiP2pManager? =
        context.getSystemService(Context.WIFI_P2P_SERVICE) as? WifiP2pManager
    private var channel: WifiP2pManager.Channel? = null
    private var receiver: BroadcastReceiver? = null
    private val generations = SessionGeneration()

    @Volatile private var listener: Listener? = null
    @Volatile private var connectionGeneration: Long = -1L
    @Volatile private var discoveryActive: Boolean = false
    @Volatile private var connectionActive: Boolean = false

    private val _snapshot = MutableStateFlow(
        WifiDirectSnapshot(
            supported = manager != null && context.packageManager
                .hasSystemFeature(PackageManager.FEATURE_WIFI_DIRECT),
            wifiEnabled = isWifiEnabled(),
        )
    )
    val snapshot: StateFlow<WifiDirectSnapshot> = _snapshot.asStateFlow()

    fun setListener(listener: Listener?) {
        this.listener = listener
    }

    private fun isWifiEnabled(): Boolean {
        val wifi = context.applicationContext
            .getSystemService(Context.WIFI_SERVICE) as? WifiManager
        return wifi?.isWifiEnabled == true
    }

    @SuppressLint("MissingPermission") // Caller gates on PermissionManager; SecurityException handled.
    fun startDiscovery() {
        val generation = generations.next()
        val p2p = manager
        if (p2p == null || !_snapshot.value.supported) {
            listener?.onDiscoveryError(generation, "Wi-Fi Direct is not supported on this device.")
            return
        }
        if (!isWifiEnabled()) {
            _snapshot.update { it.copy(wifiEnabled = false, discovering = false) }
            listener?.onDiscoveryError(
                generation,
                "Wi-Fi is turned off. Turn Wi-Fi on to discover nearby devices.",
            )
            return
        }
        discoveryActive = true
        ensureChannel(p2p)
        registerReceiver(p2p)
        _snapshot.update { it.copy(wifiEnabled = true, discovering = true) }
        try {
            p2p.discoverPeers(channel, object : WifiP2pManager.ActionListener {
                override fun onSuccess() {
                    // Peers arrive via WIFI_P2P_PEERS_CHANGED_ACTION.
                }

                override fun onFailure(reason: Int) {
                    if (!generations.isCurrent(generation)) return
                    discoveryActive = false
                    _snapshot.update { it.copy(discovering = false) }
                    listener?.onDiscoveryError(generation, failureMessage("Discovery", reason))
                    maybeUnregisterReceiver()
                }
            })
        } catch (e: SecurityException) {
            discoveryActive = false
            _snapshot.update { it.copy(discovering = false) }
            listener?.onDiscoveryError(
                generation,
                "Discovery permission was denied. Grant it to find nearby devices.",
            )
            maybeUnregisterReceiver()
        }
    }

    fun stopDiscovery() {
        discoveryActive = false
        try {
            manager?.stopPeerDiscovery(channel, null)
        } catch (_: SecurityException) {
            // Permission revoked mid-discovery; local state reset still applies.
        }
        _snapshot.update { it.copy(discovering = false) }
        maybeUnregisterReceiver()
    }

    /**
     * Requests a real Wi-Fi Direct connection to [device]. Success here only
     * means the request was accepted by the platform; group formation is
     * reported separately through [Listener.onGroupFormed].
     */
    @SuppressLint("MissingPermission")
    fun connect(device: Device, generation: Long) {
        val p2p = manager
        if (p2p == null || !_snapshot.value.supported) {
            listener?.onConnectFailed(generation, "Wi-Fi Direct is not supported on this device.")
            return
        }
        if (!isWifiEnabled()) {
            _snapshot.update { it.copy(wifiEnabled = false) }
            listener?.onConnectFailed(generation, "Wi-Fi is turned off.")
            return
        }
        val address = try {
            MacAddress.fromString(device.deviceAddress)
        } catch (e: IllegalArgumentException) {
            listener?.onConnectFailed(generation, "That device reported an invalid address.")
            return
        }
        connectionActive = true
        connectionGeneration = generation
        ensureChannel(p2p)
        registerReceiver(p2p)
        val config = WifiP2pConfig.Builder()
            .setDeviceAddress(address)
            .build()
            .apply {
                groupOwnerIntent = WifiP2pConfig.GROUP_OWNER_INTENT_AUTO
                wps.setup = WpsInfo.PBC
            }
        try {
            p2p.connect(channel, config, object : WifiP2pManager.ActionListener {
                override fun onSuccess() {
                    if (connectionGeneration == generation) {
                        listener?.onConnectRequested(generation)
                    }
                }

                override fun onFailure(reason: Int) {
                    if (connectionGeneration != generation) return
                    connectionActive = false
                    listener?.onConnectFailed(generation, failureMessage("Connection", reason))
                    maybeUnregisterReceiver()
                }
            })
        } catch (e: SecurityException) {
            connectionActive = false
            listener?.onConnectFailed(
                generation,
                "Connection permission was denied. Grant it to connect.",
            )
            maybeUnregisterReceiver()
        }
    }

    /** Cancels a pending request and removes any formed group. */
    fun disconnect() {
        val wasActive = connectionActive
        connectionActive = false
        connectionGeneration = -1L
        if (wasActive) {
            try {
                manager?.cancelConnect(channel, null)
            } catch (_: SecurityException) {
                // Permission revoked; group removal below is still attempted.
            }
            try {
                manager?.removeGroup(channel, null)
            } catch (_: SecurityException) {
                // Nothing further can be done without the permission.
            }
        }
        _snapshot.update {
            it.copy(groupFormed = false, isGroupOwner = false, groupOwnerAddress = null)
        }
        maybeUnregisterReceiver()
    }

    @SuppressLint("MissingPermission")
    fun requestConnectionInfo(generation: Long) {
        val p2p = manager ?: return
        ensureChannel(p2p)
        try {
            p2p.requestConnectionInfo(channel) { info -> handleConnectionInfo(generation, info) }
        } catch (_: SecurityException) {
            if (connectionGeneration == generation) {
                listener?.onConnectFailed(generation, "Connection permission was revoked.")
            }
        }
    }

    private fun handleConnectionInfo(generation: Long, info: WifiP2pInfo?) {
        if (info == null) return
        _snapshot.update {
            it.copy(
                groupFormed = info.groupFormed,
                isGroupOwner = info.isGroupOwner,
                groupOwnerAddress = info.groupOwnerAddress?.hostAddress,
            )
        }
        if (connectionGeneration != generation) return
        if (info.groupFormed) {
            listener?.onGroupFormed(
                generation,
                isGroupOwner = info.isGroupOwner,
                groupOwnerAddress = info.groupOwnerAddress?.hostAddress,
            )
        } else if (connectionActive) {
            listener?.onGroupLost(generation)
        }
    }

    private fun ensureChannel(p2p: WifiP2pManager) {
        if (channel == null) {
            channel = p2p.initialize(context, Looper.getMainLooper()) {
                // Channel disconnected (e.g. Wi-Fi toggled); next use re-initialises.
                channel = null
                generations.invalidate()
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
            addAction(WifiP2pManager.WIFI_P2P_DISCOVERY_CHANGED_ACTION)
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
                        _snapshot.update {
                            it.copy(
                                wifiEnabled = enabled,
                                discovering = if (enabled) it.discovering else false,
                                peers = if (enabled) it.peers else emptyList(),
                                groupFormed = if (enabled) it.groupFormed else false,
                            )
                        }
                        if (!enabled) {
                            discoveryActive = false
                            val generation = connectionGeneration
                            if (connectionActive && generation >= 0) {
                                listener?.onWifiDisabled(generation)
                            }
                        }
                    }
                    WifiP2pManager.WIFI_P2P_PEERS_CHANGED_ACTION -> {
                        try {
                            p2p.requestPeers(channel) { peerList ->
                                val peers = peerList.deviceList
                                    .map { it.toDomain() }
                                    .filter { it.deviceAddress.isNotBlank() }
                                    .distinctBy { it.deviceAddress }
                                    .sortedBy { it.deviceName.lowercase() }
                                _snapshot.update { it.copy(peers = peers) }
                            }
                        } catch (_: SecurityException) {
                            val generation = generations.next()
                            listener?.onDiscoveryError(generation, "Discovery permission was revoked.")
                        }
                    }
                    WifiP2pManager.WIFI_P2P_CONNECTION_CHANGED_ACTION -> {
                        val generation = connectionGeneration
                        if (generation >= 0) requestConnectionInfo(generation)
                    }
                    WifiP2pManager.WIFI_P2P_THIS_DEVICE_CHANGED_ACTION -> {
                        @Suppress("DEPRECATION")
                        val device = intent.getParcelableExtra<WifiP2pDevice>(
                            WifiP2pManager.EXTRA_WIFI_P2P_DEVICE
                        )
                        val name = device?.deviceName?.takeIf { it.isNotBlank() }
                        if (name != null) {
                            _snapshot.update { it.copy(localDeviceName = name) }
                        }
                    }
                    WifiP2pManager.WIFI_P2P_DISCOVERY_CHANGED_ACTION -> {
                        val started = intent.getIntExtra(
                            WifiP2pManager.EXTRA_DISCOVERY_STATE,
                            WifiP2pManager.WIFI_P2P_DISCOVERY_STOPPED,
                        ) == WifiP2pManager.WIFI_P2P_DISCOVERY_STARTED
                        _snapshot.update { it.copy(discovering = started) }
                        if (!started) discoveryActive = false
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

    private fun maybeUnregisterReceiver() {
        if (discoveryActive || connectionActive) return
        receiver?.let { runCatching { context.unregisterReceiver(it) } }
        receiver = null
    }

    private fun failureMessage(action: String, reason: Int): String = when (reason) {
        WifiP2pManager.P2P_UNSUPPORTED -> "Wi-Fi Direct is not supported on this device."
        WifiP2pManager.BUSY -> "Wi-Fi Direct is busy. Wait a moment and try again."
        WifiP2pManager.ERROR -> "$action failed. Check Wi-Fi and try again."
        else -> "$action failed (code $reason)."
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
