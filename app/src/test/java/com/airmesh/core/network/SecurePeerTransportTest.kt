package com.airmesh.core.network

import com.airmesh.core.common.DispatcherProvider
import com.airmesh.core.security.DeviceIdentity
import com.airmesh.core.security.DeviceIdentityProvider
import com.airmesh.core.security.TlsContextFactory
import java.math.BigInteger
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.SecureRandom
import java.security.cert.X509Certificate
import java.security.spec.ECGenParameterSpec
import java.util.Date
import java.util.UUID
import javax.net.ssl.KeyManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.bouncycastle.asn1.x500.X500Name
import org.bouncycastle.cert.jcajce.JcaX509CertificateConverter
import org.bouncycastle.cert.jcajce.JcaX509v3CertificateBuilder
import org.bouncycastle.jce.provider.BouncyCastleProvider
import org.bouncycastle.operator.jcajce.JcaContentSignerBuilder
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Secure transport over real loopback sockets. Runs on a normal machine/CI;
 * the build VM intercepts Java TCP, so it cannot run there and is not
 * claimed from VM results.
 */
class SecurePeerTransportTest {

    private class TestIdentity(
        private val keyPair: KeyPair,
        private val certificate: X509Certificate,
    ) : DeviceIdentityProvider {
        override fun fingerprint(): String = DeviceIdentity.fingerprintOf(keyPair.public)
        override fun publicKeyEncoded(): ByteArray = keyPair.public.encoded.copyOf()
        override fun keyManagers(): Array<KeyManager> {
            val password = "test-only".toCharArray()
            val keyStore = KeyStore.getInstance("PKCS12").apply {
                load(null, password)
                setKeyEntry("identity", keyPair.private, password, arrayOf(certificate))
            }
            return TlsContextFactory.keyManagersFrom(keyStore, password)
        }
    }

    private fun newIdentity(): TestIdentity {
        val keyPair = KeyPairGenerator.getInstance("EC").apply {
            initialize(ECGenParameterSpec("secp256r1"))
        }.generateKeyPair()
        val now = System.currentTimeMillis()
        val builder = JcaX509v3CertificateBuilder(
            X500Name("CN=AirMesh device"),
            BigInteger(64, SecureRandom()).abs().add(BigInteger.ONE),
            Date(now - 60_000),
            Date(now + 10L * 365 * 24 * 60 * 60 * 1000),
            X500Name("CN=AirMesh device"),
            keyPair.public,
        )
        val signer = JcaContentSignerBuilder("SHA256withECDSA")
            .setProvider(BouncyCastleProvider())
            .build(keyPair.private)
        val certificate = JcaX509CertificateConverter()
            .setProvider(BouncyCastleProvider())
            .getCertificate(builder.build(signer))
        return TestIdentity(keyPair, certificate)
    }

    @Test
    fun `mutual tls over loopback authenticates both peers`() = runBlocking {
        val dispatchers = DispatcherProvider(
            io = Dispatchers.IO, default = Dispatchers.Default, main = Dispatchers.IO,
        )
        val alice = newIdentity()
        val bob = newIdentity()
        val bobTransport = SecurePeerTransport(bob, dispatchers)
        val aliceTransport = SecurePeerTransport(alice, dispatchers)
        val sessionId = UUID.randomUUID()
        val server = bobTransport.listen(0)
        try {
            val accepted = async { server.accept(sessionId) }
            val client = withTimeout(10_000) {
                aliceTransport.connect("127.0.0.1", server.port, sessionId)
            }
            val serverConnection = withTimeout(10_000) { accepted.await() }
            assertEquals(bob.fingerprint(), client.peerFingerprint)
            assertEquals(alice.fingerprint(), serverConnection.peerFingerprint)
            client.send(ProtocolMessage.Ping(sessionId, 42L))
            val received = withTimeout(10_000) { serverConnection.receive() }
            assertEquals(42L, (received as ProtocolMessage.Ping).nonce)
            client.close()
            serverConnection.close()
        } finally {
            server.close()
        }
    }
}
