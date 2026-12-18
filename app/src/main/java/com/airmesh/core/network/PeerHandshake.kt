package com.airmesh.core.network

import java.util.UUID
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.withTimeout

data class PeerHelloInfo(
    val displayName: String,
    val capabilities: List<String>,
    val maxChunkSize: Int,
    val pairingRequired: Boolean,
)

/**
 * Protocol negotiation over an established connection.
 *
 * The connecting side sends HELLO; the listening side answers HELLO_ACK.
 * This runs inside the mutually-authenticated TLS session, but a completed
 * handshake alone still does not mean "trusted peer": the session layer
 * evaluates the TLS-presented fingerprint against pinned trust (or explicit
 * pairing approval) before any file payload may move, and receiver consent
 * is still required per transfer.
 */
object PeerHandshake {

    val LOCAL_CAPABILITIES: List<String> = listOf(
        "protocol-1",
        "framed-messages",
        "chunked-transfer",
        "sha256-integrity",
        "tls-mutual-auth",
        "pairing-sas",
    )

    suspend fun asClient(
        connection: PeerConnection,
        localDisplayName: String,
        timeoutMillis: Long = 10_000,
    ): PeerHelloInfo {
        connection.send(
            ProtocolMessage.Hello(
                sessionId = connection.sessionId,
                displayName = localDisplayName.ifBlank { "AirMesh device" },
                capabilities = LOCAL_CAPABILITIES,
                maxChunkSize = AirMeshProtocol.MAX_CHUNK_SIZE,
            )
        )
        val ack = receiveWithin(connection, timeoutMillis, "HELLO_ACK")
        if (ack !is ProtocolMessage.HelloAck) {
            throw ProtocolException("Expected HELLO_ACK, received ${ack.type.name}")
        }
        if (ack.selectedProtocolVersion != AirMeshProtocol.VERSION) {
            throw ProtocolException(
                "Peer selected unsupported protocol version ${ack.selectedProtocolVersion}"
            )
        }
        if (ack.pairingRequired) {
            val pairing = receiveWithin(connection, timeoutMillis, "PAIRING_REQUIRED")
            if (pairing !is ProtocolMessage.PairingRequired) {
                throw ProtocolException("Expected PAIRING_REQUIRED, received ${pairing.type.name}")
            }
        }
        return PeerHelloInfo(
            displayName = ack.displayName,
            capabilities = ack.capabilities,
            maxChunkSize = ack.maxChunkSize,
            pairingRequired = ack.pairingRequired,
        )
    }

    suspend fun asServer(
        connection: PeerConnection,
        localDisplayName: String,
        pairingRequired: Boolean = false,
        timeoutMillis: Long = 10_000,
    ): PeerHelloInfo {
        val hello = receiveWithin(connection, timeoutMillis, "HELLO")
        if (hello !is ProtocolMessage.Hello) {
            throw ProtocolException("Expected HELLO, received ${hello.type.name}")
        }
        if (AirMeshProtocol.VERSION !in hello.minProtocolVersion..hello.maxProtocolVersion) {
            connection.send(
                ProtocolMessage.TransferErrorMessage(
                    sessionId = connection.sessionId,
                    transferId = null,
                    code = "unsupported_version",
                    message = "This device speaks protocol version ${AirMeshProtocol.VERSION}.",
                )
            )
            throw ProtocolException(
                "Peer supports protocol ${hello.minProtocolVersion}..${hello.maxProtocolVersion}, " +
                    "this device requires ${AirMeshProtocol.VERSION}"
            )
        }
        connection.send(
            ProtocolMessage.HelloAck(
                sessionId = connection.sessionId,
                displayName = localDisplayName.ifBlank { "AirMesh device" },
                capabilities = LOCAL_CAPABILITIES,
                maxChunkSize = AirMeshProtocol.MAX_CHUNK_SIZE,
                pairingRequired = pairingRequired,
            )
        )
        if (pairingRequired) {
            connection.send(
                ProtocolMessage.PairingRequired(
                    sessionId = connection.sessionId,
                    reason = "Authenticated pairing is required before files can transfer.",
                )
            )
        }
        return PeerHelloInfo(
            displayName = hello.displayName,
            capabilities = hello.capabilities,
            maxChunkSize = hello.maxChunkSize,
            pairingRequired = pairingRequired,
        )
    }

    private suspend fun receiveWithin(
        connection: PeerConnection,
        timeoutMillis: Long,
        expected: String,
    ): ProtocolMessage = try {
        withTimeout(timeoutMillis) {
            connection.receive()
                ?: throw TransportException("Peer closed the connection during handshake")
        }
    } catch (e: TimeoutCancellationException) {
        throw TransportException("Timed out waiting for $expected", e)
    }
}

/** Session IDs are random UUIDs; they identify a session, never a device. */
fun newSessionId(): UUID = UUID.randomUUID()
