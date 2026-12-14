package com.airmesh.core.model

/**
 * Domain models for AirMesh. Peer-provided values (names, sizes, MIME types,
 * hashes) are untrusted until validated; see FileMetadataValidator.
 */

enum class ConnectionState {
    IDLE, DISCOVERING, DEVICE_FOUND, CONNECTING, GROUP_FORMED,
    SOCKET_CONNECTING, AUTHENTICATING, CONNECTED, DISCONNECTING,
    DISCONNECTED, FAILED
}

enum class TransferState {
    CREATED, WAITING_FOR_ACCEPTANCE, ACCEPTED, PREPARING, TRANSFERRING,
    PAUSED, VERIFYING, COMPLETED, REJECTED, CANCELLED, FAILED;

    val isTerminal: Boolean
        get() = this == COMPLETED || this == REJECTED || this == CANCELLED || this == FAILED
}

enum class TransferDirection { SENT, RECEIVED }

enum class IntegrityStatus { NOT_VERIFIED, VERIFIED, FAILED }

/** A nearby device as reported by Wi-Fi Direct discovery. Display/connection
 * information only — never a cryptographic identity. */
data class Device(
    val deviceAddress: String,
    val deviceName: String,
    val isGroupOwner: Boolean = false,
    val status: DeviceStatus = DeviceStatus.AVAILABLE,
    val isTrusted: Boolean = false,
) {
    enum class DeviceStatus { AVAILABLE, INVITED, CONNECTED, FAILED, UNAVAILABLE }
}

/** Cryptographic identity of a peer, established through authenticated
 * pairing. The fingerprint is the SHA-256 of the peer's public key. */
data class PeerIdentity(
    val fingerprint: String,
    val displayName: String,
)

data class TrustedDevice(
    val fingerprint: String,
    val displayName: String,
    val pairedAtEpochMillis: Long,
    val lastConnectedAtEpochMillis: Long?,
)

data class ConnectionSession(
    val sessionId: String,
    val peer: Device?,
    val state: ConnectionState,
    val isGroupOwner: Boolean = false,
    val groupOwnerAddress: String? = null,
    val error: TransferError? = null,
)

data class FileMetadata(
    val fileId: String,
    val fileName: String,
    val mimeType: String,
    val fileSize: Long,
    val sha256: String? = null,
    val chunkSize: Int = DEFAULT_CHUNK_SIZE,
    val sourceUri: String? = null,
) {
    companion object { const val DEFAULT_CHUNK_SIZE = 64 * 1024 }
}

data class FileChunk(
    val fileId: String,
    val offset: Long,
    val length: Int,
)

data class TransferProgress(
    val bytesTransferred: Long,
    val totalBytes: Long,
    val bytesPerSecond: Double = 0.0,
    val etaSeconds: Long? = null,
) {
    val fraction: Float
        get() = if (totalBytes <= 0L) 0f
        else (bytesTransferred.toDouble() / totalBytes.toDouble()).coerceIn(0.0, 1.0).toFloat()
    val percent: Int get() = (fraction * 100).toInt()
}

data class TransferSession(
    val transferId: String,
    val direction: TransferDirection,
    val peerName: String,
    val peerFingerprint: String? = null,
    val state: TransferState,
    val files: List<FileMetadata> = emptyList(),
    val bytesTransferred: Long = 0L,
    val totalBytes: Long = 0L,
    val startedAtEpochMillis: Long,
    val completedAtEpochMillis: Long? = null,
    val integrityStatus: IntegrityStatus = IntegrityStatus.NOT_VERIFIED,
    val errorMessage: String? = null,
) {
    val progress: TransferProgress get() = TransferProgress(bytesTransferred, totalBytes)
    val durationMillis: Long?
        get() = completedAtEpochMillis?.let { it - startedAtEpochMillis }
}

data class TransferResult(
    val transferId: String,
    val state: TransferState,
    val integrityStatus: IntegrityStatus,
    val error: TransferError? = null,
)

sealed class TransferError(val message: String) {
    class PermissionDenied(detail: String) : TransferError(detail)
    class WifiDirectUnavailable(detail: String) : TransferError(detail)
    class ConnectionFailed(detail: String) : TransferError(detail)
    class AuthenticationFailed(detail: String) : TransferError(detail)
    class IntegrityFailed(detail: String) : TransferError(detail)
    class StorageError(detail: String) : TransferError(detail)
    class ProtocolError(detail: String) : TransferError(detail)
    class Cancelled : TransferError("Transfer cancelled")
    class Unknown(detail: String) : TransferError(detail)
}
