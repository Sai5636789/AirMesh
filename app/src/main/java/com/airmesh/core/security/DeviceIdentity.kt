package com.airmesh.core.security

import com.airmesh.core.model.TrustedDevice
import java.net.URLDecoder
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.security.PublicKey

/**
 * Cryptographic device identity helpers.
 *
 * A device identity is an EC key pair held in the Android Keystore (see
 * AndroidDeviceIdentity); the private key never leaves the Keystore. The
 * public identity exchanged with peers is the SHA-256 fingerprint of the
 * X.509 SubjectPublicKeyInfo encoding. Display names, MAC addresses and
 * Wi-Fi Direct IDs are never identities.
 */
object DeviceIdentity {

    private val HEX = "0123456789abcdef".toCharArray()

    /** Lowercase hex SHA-256 of the encoded public key. */
    fun fingerprintOf(publicKey: PublicKey): String =
        fingerprintOfEncoded(publicKey.encoded)

    fun fingerprintOfEncoded(encodedPublicKey: ByteArray): String {
        require(encodedPublicKey.isNotEmpty()) { "Encoded public key must not be empty" }
        return toHex(MessageDigest.getInstance("SHA-256").digest(encodedPublicKey))
    }

    /** True when [value] is a well-formed fingerprint (64 lowercase hex). */
    fun isFingerprint(value: String): Boolean =
        value.length == 64 && value.all { it in '0'..'9' || it in 'a'..'f' }

    /** Human-readable grouping, e.g. "a1b2 c3d4 …" for verification screens. */
    fun formatFingerprint(fingerprint: String): String {
        require(isFingerprint(fingerprint)) { "Not a fingerprint: $fingerprint" }
        return fingerprint.chunked(4).joinToString(" ")
    }

    /** Constant-time fingerprint comparison for pin checks. */
    fun fingerprintsEqual(a: String, b: String): Boolean =
        MessageDigest.isEqual(
            a.toByteArray(StandardCharsets.US_ASCII),
            b.toByteArray(StandardCharsets.US_ASCII),
        )

    internal fun toHex(bytes: ByteArray): String {
        val out = StringBuilder(bytes.size * 2)
        for (byte in bytes) {
            val v = byte.toInt() and 0xFF
            out.append(HEX[v ushr 4]).append(HEX[v and 0x0F])
        }
        return out.toString()
    }
}

/**
 * Short authentication string (SAS) shown on both devices during pairing.
 *
 * The code is derived from both devices' public keys, so it is
 * cryptographically bound to the TLS session identities: a man-in-the-middle
 * presenting a different key to either side produces different codes on the
 * two screens, and the mismatch is visible before trust is granted. The two
 * keys are ordered canonically so both sides derive the identical code
 * regardless of who initiated the connection.
 */
object PairingCode {

    private const val DOMAIN = "airmesh-pairing-v1"

    /** 12 hex characters grouped as "xxxx-xxxx-xxxx" (48 bits). */
    fun derive(localPublicKeyEncoded: ByteArray, peerPublicKeyEncoded: ByteArray): String {
        require(localPublicKeyEncoded.isNotEmpty()) { "Local public key must not be empty" }
        require(peerPublicKeyEncoded.isNotEmpty()) { "Peer public key must not be empty" }
        require(!localPublicKeyEncoded.contentEquals(peerPublicKeyEncoded)) {
            "A device cannot pair with itself"
        }
        val (first, second) = if (compareUnsigned(localPublicKeyEncoded, peerPublicKeyEncoded) < 0) {
            localPublicKeyEncoded to peerPublicKeyEncoded
        } else {
            peerPublicKeyEncoded to localPublicKeyEncoded
        }
        val digest = MessageDigest.getInstance("SHA-256").apply {
            update(DOMAIN.toByteArray(StandardCharsets.US_ASCII))
            update(0)
            update(first)
            update(0)
            update(second)
        }.digest()
        return DeviceIdentity.toHex(digest.copyOf(6)).chunked(4).joinToString("-")
    }

    private fun compareUnsigned(a: ByteArray, b: ByteArray): Int {
        val shared = minOf(a.size, b.size)
        for (i in 0 until shared) {
            val diff = (a[i].toInt() and 0xFF) - (b[i].toInt() and 0xFF)
            if (diff != 0) return diff
        }
        return a.size - b.size
    }
}

/**
 * QR-assisted pairing payload: the fingerprint a scanning device should
 * expect from the TLS session. The payload carries no secret; its value is
 * that it travels out of band (camera), so a network attacker cannot forge
 * the expected fingerprint.
 */
object PairingPayload {

    private const val PREFIX = "airmesh://pair"
    private const val VERSION = "1"

    data class Decoded(val fingerprint: String, val displayName: String)

    fun encode(fingerprint: String, displayName: String): String {
        require(DeviceIdentity.isFingerprint(fingerprint)) { "Not a fingerprint" }
        val name = URLEncoder.encode(displayName.take(64), StandardCharsets.UTF_8.name())
        return "$PREFIX?v=$VERSION&fp=$fingerprint&name=$name"
    }

    /** Strict parse; returns null for anything malformed or unexpected. */
    fun decode(payload: String): Decoded? {
        if (!payload.startsWith("$PREFIX?")) return null
        val params = payload.removePrefix("$PREFIX?").split('&')
        if (params.size !in 2..3) return null
        val values = mutableMapOf<String, String>()
        for (param in params) {
            val eq = param.indexOf('=')
            if (eq <= 0) return null
            val key = param.substring(0, eq)
            if (key !in setOf("v", "fp", "name") || key in values) return null
            values[key] = param.substring(eq + 1)
        }
        if (values["v"] != VERSION) return null
        val fingerprint = values["fp"] ?: return null
        if (!DeviceIdentity.isFingerprint(fingerprint)) return null
        val name = values["name"]?.let {
            runCatching { URLDecoder.decode(it, StandardCharsets.UTF_8.name()) }.getOrNull()
        } ?: ""
        if (name.length > 64) return null
        return Decoded(fingerprint, name)
    }
}

/** Outcome of checking a presented peer identity against stored trust. */
sealed interface TrustEvaluation {
    /** Fingerprint is pinned; the session is authenticated. */
    data class Trusted(val device: TrustedDevice) : TrustEvaluation

    /** Never paired; explicit user approval with code comparison is required. */
    data object Unknown : TrustEvaluation

    /**
     * The peer claims a display name that belongs to a trusted device but
     * presents a different key. This is never accepted silently: the user
     * must re-pair explicitly, which replaces the old trust record.
     */
    data class IdentityChanged(val existing: TrustedDevice) : TrustEvaluation
}

object TrustEvaluator {

    fun evaluate(
        peerFingerprint: String,
        peerDisplayName: String,
        trustedDevices: List<TrustedDevice>,
    ): TrustEvaluation {
        require(DeviceIdentity.isFingerprint(peerFingerprint)) { "Not a fingerprint" }
        trustedDevices.firstOrNull {
            DeviceIdentity.fingerprintsEqual(it.fingerprint, peerFingerprint)
        }?.let { return TrustEvaluation.Trusted(it) }
        val claimedName = peerDisplayName.trim()
        if (claimedName.isNotEmpty()) {
            trustedDevices.firstOrNull {
                it.displayName.trim().equals(claimedName, ignoreCase = true)
            }?.let { return TrustEvaluation.IdentityChanged(it) }
        }
        return TrustEvaluation.Unknown
    }
}
