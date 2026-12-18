package com.airmesh.data.discovery

import com.airmesh.core.common.DispatcherProvider
import com.airmesh.core.model.ConnectionState
import com.airmesh.core.model.Device
import com.airmesh.core.network.ConnectionStateMachine
import com.airmesh.core.network.PeerHelloInfo
import com.airmesh.core.network.SessionGeneration
import com.airmesh.data.network.PeerSessionManager
import com.airmesh.domain.repositories.DiscoveryRepository
import com.airmesh.domain.repositories.DiscoveryUiState
import com.airmesh.domain.repositories.PairingRequest
import com.airmesh.domain.repositories.SettingsRepository
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * Coordinates Wi-Fi Direct discovery/connection ([WifiDirectManager]) with
 * the framed-protocol session ([PeerSessionManager]) and exposes one honest
 * [DiscoveryUiState]: peers and group state come from the platform, socket
 * and handshake state from the real transport. Nothing is fabricated.
 */
@Singleton
class WifiDirectDiscoveryRepository @Inject constructor(
    private val wifiDirect: WifiDirectManager,
    private val sessions: PeerSessionManager,
    settings: SettingsRepository,
    dispatchers: DispatcherProvider,
) : DiscoveryRepository, WifiDirectManager.Listener, PeerSessionManager.Listener {

    private val scope = CoroutineScope(SupervisorJob() + dispatchers.io)
    private val generations = SessionGeneration()

    @Volatile private var activeGeneration: Long = -1L
    @Volatile private var discoveryRequested: Boolean = false
    @Volatile private var localDisplayName: String = ""

    private val _state = MutableStateFlow(
        DiscoveryUiState(
            wifiDirectSupported = wifiDirect.snapshot.value.supported,
            wifiEnabled = wifiDirect.snapshot.value.wifiEnabled,
        )
    )
    override val state: StateFlow<DiscoveryUiState> = _state.asStateFlow()

    init {
        wifiDirect.setListener(this)
        scope.launch {
            settings.settings.collect { localDisplayName = it.displayName }
        }
        scope.launch {
            wifiDirect.snapshot.collect { snapshot ->
                _state.update { current ->
                    val discoveryState = when {
                        current.isBusyConnecting || current.isConnected -> current.connectionState
                        discoveryRequested && snapshot.peers.isNotEmpty() ->
                            ConnectionState.DEVICE_FOUND
                        discoveryRequested -> ConnectionState.DISCOVERING
                        else -> current.connectionState
                    }
                    current.copy(
                        connectionState = discoveryState,
                        peers = snapshot.peers,
                        wifiDirectSupported = snapshot.supported,
                        wifiEnabled = snapshot.wifiEnabled,
                        localDeviceName = snapshot.localDeviceName,
                        isGroupOwner = if (current.isBusyConnecting || current.isConnected) {
                            current.isGroupOwner
                        } else {
                            snapshot.isGroupOwner
                        },
                        groupOwnerAddress = snapshot.groupOwnerAddress ?: current.groupOwnerAddress,
                    )
                }
            }
        }
    }

    override fun startDiscovery() {
        if (_state.value.isBusyConnecting || _state.value.isConnected) return
        discoveryRequested = true
        transitionTo(ConnectionState.DISCOVERING, errorMessage = null)
        wifiDirect.startDiscovery()
    }

    override fun stopDiscovery() {
        discoveryRequested = false
        wifiDirect.stopDiscovery()
        if (!_state.value.isBusyConnecting && !_state.value.isConnected) {
            transitionTo(
                if (_state.value.peers.isEmpty()) ConnectionState.IDLE
                else ConnectionState.DEVICE_FOUND,
                errorMessage = null,
            )
        }
    }

    override fun connect(device: Device) {
        if (_state.value.isBusyConnecting || _state.value.isConnected) return
        if (device.deviceAddress.isBlank()) {
            transitionTo(ConnectionState.FAILED, errorMessage = "That device reported no address.")
            return
        }
        val generation = generations.next()
        activeGeneration = generation
        discoveryRequested = false
        wifiDirect.stopDiscovery()
        _state.update {
            it.copy(
                selectedPeer = device,
                peerDisplayName = null,
                sessionId = null,
                pairingRequired = false,
                authenticated = false,
                pairingRequest = null,
                errorMessage = null,
            )
        }
        transitionTo(ConnectionState.CONNECTING, errorMessage = null)
        wifiDirect.connect(device, generation)
    }

    override fun disconnect() {
        val generation = activeGeneration
        activeGeneration = -1L
        generations.invalidate()
        if (_state.value.isBusyConnecting || _state.value.isConnected) {
            transitionTo(ConnectionState.DISCONNECTING, errorMessage = null)
        }
        sessions.stop()
        wifiDirect.disconnect()
        _state.update {
            it.copy(
                connectionState = ConnectionState.DISCONNECTED,
                selectedPeer = null,
                peerDisplayName = null,
                sessionId = null,
                isGroupOwner = false,
                groupOwnerAddress = null,
                pairingRequired = false,
                authenticated = false,
                pairingRequest = null,
                errorMessage = null,
            )
        }
        if (generation >= 0) {
            // Session/platform callbacks for the old generation are now stale.
        }
    }

    // WifiDirectManager.Listener

    override fun onDiscoveryError(generation: Long, message: String) {
        if (_state.value.isBusyConnecting || _state.value.isConnected) return
        discoveryRequested = false
        transitionTo(ConnectionState.FAILED, errorMessage = message)
    }

    override fun onConnectRequested(generation: Long) {
        // Platform accepted the request; still CONNECTING until a group forms.
        if (!isCurrent(generation)) return
        transitionTo(ConnectionState.CONNECTING, errorMessage = null)
    }

    override fun onConnectFailed(generation: Long, message: String) {
        if (!isCurrent(generation)) return
        fail(generation, message)
    }

    override fun onGroupFormed(generation: Long, isGroupOwner: Boolean, groupOwnerAddress: String?) {
        if (!isCurrent(generation)) return
        val current = _state.value.connectionState
        if (current != ConnectionState.CONNECTING && current != ConnectionState.GROUP_FORMED) return
        _state.update {
            it.copy(isGroupOwner = isGroupOwner, groupOwnerAddress = groupOwnerAddress)
        }
        transitionTo(ConnectionState.GROUP_FORMED, errorMessage = null)
        val displayName = localDisplayName.ifBlank {
            _state.value.localDeviceName ?: "AirMesh device"
        }
        if (isGroupOwner) {
            sessions.startAsGroupOwner(generation, displayName, this)
        } else if (groupOwnerAddress.isNullOrBlank()) {
            fail(generation, "The group formed without an owner address.")
        } else {
            sessions.startAsClient(generation, groupOwnerAddress, displayName, this)
        }
    }

    override fun onGroupLost(generation: Long) {
        if (!isCurrent(generation)) return
        // A not-formed report while still CONNECTING is normal negotiation.
        if (_state.value.connectionState == ConnectionState.CONNECTING) return
        fail(generation, "The Wi-Fi Direct group was lost.")
    }

    override fun onWifiDisabled(generation: Long) {
        if (!isCurrent(generation)) return
        fail(generation, "Wi-Fi was turned off during the connection.")
    }

    // PeerSessionManager.Listener

    override fun onState(generation: Long, state: ConnectionState, detail: String?) {
        if (!isCurrent(generation)) return
        transitionTo(state, errorMessage = detail)
    }

    override fun onConnected(
        generation: Long,
        sessionId: UUID,
        peer: PeerHelloInfo,
        authenticated: Boolean,
        pairingRequest: PairingRequest?,
    ) {
        if (!isCurrent(generation)) return
        _state.update {
            it.copy(
                sessionId = sessionId.toString(),
                peerDisplayName = peer.displayName,
                pairingRequired = !authenticated,
                authenticated = authenticated,
                pairingRequest = pairingRequest,
                errorMessage = null,
            )
        }
        transitionTo(ConnectionState.CONNECTED, errorMessage = null)
    }

    override fun onAuthenticated(generation: Long) {
        if (!isCurrent(generation)) return
        _state.update {
            it.copy(pairingRequired = false, authenticated = true, pairingRequest = null)
        }
    }

    override fun approvePairing() {
        if (_state.value.pairingRequest == null) return
        sessions.approvePairing()
    }

    override fun rejectPairing() {
        if (_state.value.pairingRequest == null) return
        _state.update { it.copy(pairingRequest = null) }
        sessions.rejectPairing()
    }

    override fun onDisconnected(generation: Long, reason: String?) {
        if (!isCurrent(generation)) return
        activeGeneration = -1L
        generations.invalidate()
        sessions.stop()
        wifiDirect.disconnect()
        _state.update {
            it.copy(
                connectionState = ConnectionState.DISCONNECTED,
                selectedPeer = null,
                peerDisplayName = null,
                sessionId = null,
                isGroupOwner = false,
                groupOwnerAddress = null,
                pairingRequired = false,
                authenticated = false,
                pairingRequest = null,
                errorMessage = reason,
            )
        }
    }

    override fun onFailed(generation: Long, message: String) {
        if (!isCurrent(generation)) return
        fail(generation, message)
    }

    private fun fail(generation: Long, message: String) {
        if (!isCurrent(generation)) return
        activeGeneration = -1L
        generations.invalidate()
        sessions.stop()
        wifiDirect.disconnect()
        _state.update {
            it.copy(
                connectionState = ConnectionState.FAILED,
                sessionId = null,
                peerDisplayName = null,
                pairingRequired = false,
                authenticated = false,
                pairingRequest = null,
                errorMessage = message,
            )
        }
    }

    private fun isCurrent(generation: Long): Boolean =
        generation == activeGeneration && generations.isCurrent(generation)

    private fun transitionTo(next: ConnectionState, errorMessage: String?) {
        _state.update { current ->
            current.copy(
                connectionState = ConnectionStateMachine.transition(current.connectionState, next),
                errorMessage = errorMessage,
            )
        }
    }
}
