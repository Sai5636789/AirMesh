package com.airmesh.data.security

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import com.airmesh.core.security.DeviceIdentity
import com.airmesh.core.security.DeviceIdentityProvider
import com.airmesh.core.security.TlsContextFactory
import java.math.BigInteger
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.SecureRandom
import java.security.cert.X509Certificate
import java.util.Calendar
import javax.inject.Inject
import javax.inject.Singleton
import javax.net.ssl.KeyManager
import javax.security.auth.x500.X500Principal

/**
 * This device's long-lived identity: an EC P-256 key pair generated inside
 * the Android Keystore with a self-signed certificate. The private key is
 * non-exportable by construction — it is used through Keystore-backed TLS
 * key managers and never read into app memory as key material.
 *
 * The identity is stable across sessions and app restarts. If the Keystore
 * entry is ever lost (factory reset, app data cleared on some devices), a
 * new identity is generated and peers will see an identity change that
 * requires explicit re-pairing; trust is never transferred silently.
 */
@Singleton
class AndroidDeviceIdentity @Inject constructor() : DeviceIdentityProvider {

    private val lock = Any()

    @Volatile
    private var cachedCertificate: X509Certificate? = null

    override fun fingerprint(): String =
        DeviceIdentity.fingerprintOf(certificate().publicKey)

    override fun publicKeyEncoded(): ByteArray =
        certificate().publicKey.encoded.copyOf()

    override fun keyManagers(): Array<KeyManager> {
        ensureIdentity()
        val keyStore = loadKeyStore()
        return TlsContextFactory.keyManagersFrom(keyStore)
    }

    private fun certificate(): X509Certificate {
        cachedCertificate?.let { return it }
        synchronized(lock) {
            cachedCertificate?.let { return it }
            ensureIdentityLocked()
            val cert = loadKeyStore().getCertificate(ALIAS) as? X509Certificate
                ?: throw IllegalStateException("Device identity certificate is missing")
            cachedCertificate = cert
            return cert
        }
    }

    private fun ensureIdentity() {
        synchronized(lock) { ensureIdentityLocked() }
    }

    private fun ensureIdentityLocked() {
        val keyStore = loadKeyStore()
        if (keyStore.containsAlias(ALIAS) && keyStore.getCertificate(ALIAS) != null) return
        generateIdentity()
        cachedCertificate = null
    }

    private fun loadKeyStore(): KeyStore =
        KeyStore.getInstance(KEYSTORE).apply { load(null) }

    private fun generateIdentity() {
        val now = Calendar.getInstance()
        val expiry = (now.clone() as Calendar).apply { add(Calendar.YEAR, VALIDITY_YEARS) }
        // Random serial from SecureRandom; the certificate is an identity
        // container, trust comes from the public-key fingerprint pin.
        val serial = BigInteger(64, SecureRandom()).abs().add(BigInteger.ONE)
        val spec = KeyGenParameterSpec.Builder(
            ALIAS,
            KeyProperties.PURPOSE_SIGN or KeyProperties.PURPOSE_VERIFY,
        )
            .setAlgorithmParameterSpec(
                java.security.spec.ECGenParameterSpec("secp256r1")
            )
            .setDigests(KeyProperties.DIGEST_SHA256, KeyProperties.DIGEST_SHA384)
            .setCertificateSubject(X500Principal("CN=AirMesh device"))
            .setCertificateSerialNumber(serial)
            .setCertificateNotBefore(now.time)
            .setCertificateNotAfter(expiry.time)
            .build()
        val generator = KeyPairGenerator.getInstance(
            KeyProperties.KEY_ALGORITHM_EC,
            KEYSTORE,
        )
        generator.initialize(spec)
        generator.generateKeyPair()
    }

    private companion object {
        const val KEYSTORE = "AndroidKeyStore"
        const val ALIAS = "airmesh-device-identity"
        const val VALIDITY_YEARS = 10
    }
}
