package com.airmesh.core.security

import java.security.KeyStore
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import javax.net.ssl.KeyManager
import javax.net.ssl.SSLContext
import javax.net.ssl.TrustManager
import javax.net.ssl.X509TrustManager

/**
 * Trust manager for peer-to-peer TLS with self-signed device certificates.
 *
 * AirMesh peers are not Web PKI hosts: there is no CA chain to validate.
 * Instead the leaf certificate's public key *is* the device identity, and
 * trust comes from pinning:
 *
 * - When [expectedFingerprint] is set (a previously paired device), the
 *   handshake fails unless the presented key matches the pin exactly.
 * - When it is not set (first contact), the presented fingerprint is
 *   captured in [presentedFingerprint] and the encrypted session is
 *   established, but no file payload may move until the user verifies the
 *   pairing code (derived from both public keys) or a QR fingerprint and
 *   explicitly approves. The session layer enforces that gate; this class
 *   never grants payload trust by itself.
 *
 * This is not a trust-all manager: malformed chains, missing certificates
 * and pin mismatches all abort the handshake, and there is no plaintext
 * fallback anywhere in the transport.
 */
class PinnedTrustManager(
    private val expectedFingerprint: String? = null,
) : X509TrustManager {

    init {
        require(expectedFingerprint == null || DeviceIdentity.isFingerprint(expectedFingerprint)) {
            "Expected fingerprint is malformed"
        }
    }

    /** Fingerprint the peer presented in the most recent handshake check. */
    @Volatile
    var presentedFingerprint: String? = null
        private set

    /** Encoded public key the peer presented, for pairing-code derivation. */
    @Volatile
    var presentedPublicKeyEncoded: ByteArray? = null
        private set

    override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) =
        verify(chain)

    override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) =
        verify(chain)

    override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()

    private fun verify(chain: Array<out X509Certificate>?) {
        val leaf = chain?.firstOrNull()
            ?: throw CertificateException("Peer presented no certificate")
        // Self-signed device certificates only: a longer chain means the
        // peer is not speaking the AirMesh identity scheme.
        if (chain.size != 1) {
            throw CertificateException("Unexpected certificate chain length ${chain.size}")
        }
        runCatching { leaf.checkValidity() }
            .onFailure { throw CertificateException("Peer certificate is not valid now", it) }
        val encoded = leaf.publicKey.encoded
            ?: throw CertificateException("Peer public key has no encoding")
        val fingerprint = DeviceIdentity.fingerprintOfEncoded(encoded)
        presentedFingerprint = fingerprint
        presentedPublicKeyEncoded = encoded.copyOf()
        val expected = expectedFingerprint
        if (expected != null && !DeviceIdentity.fingerprintsEqual(expected, fingerprint)) {
            throw CertificateException(
                "Peer identity does not match the pinned fingerprint"
            )
        }
    }
}

/**
 * Source of this device's TLS identity. On Android the key pair lives in the
 * Android Keystore and the private key is never exportable; tests supply an
 * in-memory equivalent with the same contract.
 */
interface DeviceIdentityProvider {
    /** SHA-256 fingerprint of this device's public key. */
    fun fingerprint(): String

    /** X.509 SubjectPublicKeyInfo encoding of this device's public key. */
    fun publicKeyEncoded(): ByteArray

    /** Key managers presenting this device's certificate during TLS. */
    fun keyManagers(): Array<KeyManager>
}

object TlsContextFactory {

    /** TLS 1.3 preferred; 1.2 is the floor. Nothing older is ever offered. */
    val ENABLED_PROTOCOLS: Array<String> = arrayOf("TLSv1.3", "TLSv1.2")

    fun create(
        identity: DeviceIdentityProvider,
        trustManager: PinnedTrustManager,
    ): SSLContext {
        val context = SSLContext.getInstance("TLS")
        context.init(
            identity.keyManagers(),
            arrayOf<TrustManager>(trustManager),
            null, // platform SecureRandom
        )
        return context
    }

    /** Key managers backed by an already-loaded [KeyStore]. */
    fun keyManagersFrom(keyStore: KeyStore, password: CharArray? = null): Array<KeyManager> {
        val factory = javax.net.ssl.KeyManagerFactory.getInstance(
            javax.net.ssl.KeyManagerFactory.getDefaultAlgorithm()
        )
        factory.init(keyStore, password)
        return factory.keyManagers
    }
}
