package com.airmesh.core.security

import java.math.BigInteger
import java.nio.ByteBuffer
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.SecureRandom
import java.security.cert.X509Certificate
import java.security.spec.ECGenParameterSpec
import java.util.Date
import javax.net.ssl.KeyManager
import javax.net.ssl.SSLEngine
import javax.net.ssl.SSLEngineResult
import org.bouncycastle.asn1.x500.X500Name
import org.bouncycastle.cert.jcajce.JcaX509CertificateConverter
import org.bouncycastle.cert.jcajce.JcaX509v3CertificateBuilder
import org.bouncycastle.jce.provider.BouncyCastleProvider
import org.bouncycastle.operator.jcajce.JcaContentSignerBuilder
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Real mutual-TLS handshake over in-memory SSLEngine buffers (no sockets,
 * so it runs anywhere), using the production [TlsContextFactory] and
 * [PinnedTrustManager]. Certificates are generated the same shape as the
 * Android Keystore identity: EC P-256, self-signed, CN=AirMesh device.
 */
class MutualTlsTest {

    private class TestIdentity(
        val keyPair: KeyPair,
        val certificate: X509Certificate,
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

    /** Drives two engines through the handshake; returns app data received. */
    private fun handshake(
        client: SSLEngine,
        server: SSLEngine,
        clientData: ByteArray,
    ): ByteArray {
        client.beginHandshake()
        server.beginHandshake()
        val clientToServer = ByteBuffer.allocate(64 * 1024)
        val serverToClient = ByteBuffer.allocate(64 * 1024)
        val received = ByteBuffer.allocate(64 * 1024)
        var sent = false
        var rounds = 0
        while (rounds++ < 200) {
            var progressed = false
            // Client -> server
            clientToServer.clear()
            val clientPlain = if (!sent && client.handshakeStatus ==
                SSLEngineResult.HandshakeStatus.NOT_HANDSHAKING
            ) {
                sent = true
                ByteBuffer.wrap(clientData)
            } else {
                ByteBuffer.allocate(0)
            }
            var result = client.wrap(clientPlain, clientToServer)
            if (result.bytesProduced() > 0) progressed = true
            runDelegated(client)
            clientToServer.flip()
            if (clientToServer.hasRemaining()) {
                val serverPlain = ByteBuffer.allocate(64 * 1024)
                result = server.unwrap(clientToServer, serverPlain)
                runDelegated(server)
                serverPlain.flip()
                received.put(serverPlain)
                if (result.bytesConsumed() > 0) progressed = true
            }
            // Server -> client
            serverToClient.clear()
            result = server.wrap(ByteBuffer.allocate(0), serverToClient)
            if (result.bytesProduced() > 0) progressed = true
            runDelegated(server)
            serverToClient.flip()
            if (serverToClient.hasRemaining()) {
                val clientPlain = ByteBuffer.allocate(64 * 1024)
                result = client.unwrap(serverToClient, clientPlain)
                runDelegated(client)
                if (result.bytesConsumed() > 0) progressed = true
            }
            val done = client.handshakeStatus ==
                SSLEngineResult.HandshakeStatus.NOT_HANDSHAKING &&
                server.handshakeStatus ==
                SSLEngineResult.HandshakeStatus.NOT_HANDSHAKING && sent &&
                received.position() >= clientData.size
            if (done) break
            if (!progressed && rounds > 20) break
        }
        received.flip()
        val out = ByteArray(received.remaining())
        received.get(out)
        return out
    }

    private fun runDelegated(engine: SSLEngine) {
        while (engine.handshakeStatus == SSLEngineResult.HandshakeStatus.NEED_TASK) {
            engine.delegatedTask?.run() ?: break
        }
    }

    private fun engine(
        identity: TestIdentity,
        trustManager: PinnedTrustManager,
        clientMode: Boolean,
    ): SSLEngine {
        val context = TlsContextFactory.create(identity, trustManager)
        return context.createSSLEngine().apply {
            useClientMode = clientMode
            enabledProtocols = TlsContextFactory.ENABLED_PROTOCOLS
            if (!clientMode) needClientAuth = true
        }
    }

    @Test
    fun `mutual tls handshake authenticates both identities and carries data`() {
        val alice = newIdentity()
        val bob = newIdentity()
        val aliceTrust = PinnedTrustManager(expectedFingerprint = bob.fingerprint())
        val bobTrust = PinnedTrustManager(expectedFingerprint = alice.fingerprint())
        val payload = "airmesh framed bytes".toByteArray()
        val received = handshake(
            engine(alice, aliceTrust, clientMode = true),
            engine(bob, bobTrust, clientMode = false),
            payload,
        )
        assertArrayEquals(payload, received)
        assertEquals(bob.fingerprint(), aliceTrust.presentedFingerprint)
        assertEquals(alice.fingerprint(), bobTrust.presentedFingerprint)
        assertNotNull(aliceTrust.presentedPublicKeyEncoded)
    }

    @Test
    fun `pinned fingerprint mismatch aborts the handshake`() {
        val alice = newIdentity()
        val bob = newIdentity()
        val impostor = newIdentity()
        // Alice pinned Bob, but the impostor answers with a different key.
        val aliceTrust = PinnedTrustManager(expectedFingerprint = bob.fingerprint())
        val impostorTrust = PinnedTrustManager()
        assertThrows(Exception::class.java) {
            handshake(
                engine(alice, aliceTrust, clientMode = true),
                engine(impostor, impostorTrust, clientMode = false),
                "secret".toByteArray(),
            )
        }
        assertEquals(impostor.fingerprint(), aliceTrust.presentedFingerprint)
    }

    @Test
    fun `first contact captures identity without granting pin trust`() {
        val alice = newIdentity()
        val bob = newIdentity()
        val aliceTrust = PinnedTrustManager() // no pin yet: pairing decides
        val bobTrust = PinnedTrustManager()
        val received = handshake(
            engine(alice, aliceTrust, clientMode = true),
            engine(bob, bobTrust, clientMode = false),
            "hello".toByteArray(),
        )
        assertArrayEquals("hello".toByteArray(), received)
        // Identity is known exactly, so the pairing code can be derived and
        // verified before any payload is allowed.
        assertEquals(bob.fingerprint(), aliceTrust.presentedFingerprint)
        val codeAlice = PairingCode.derive(
            alice.publicKeyEncoded(), aliceTrust.presentedPublicKeyEncoded!!,
        )
        val codeBob = PairingCode.derive(
            bob.publicKeyEncoded(), bobTrust.presentedPublicKeyEncoded!!,
        )
        assertEquals(codeAlice, codeBob)
    }

    @Test
    fun `trust manager rejects empty and chained certificates`() {
        val identity = newIdentity()
        val trustManager = PinnedTrustManager()
        assertThrows(Exception::class.java) {
            trustManager.checkServerTrusted(emptyArray(), "ECDHE_ECDSA")
        }
        assertThrows(Exception::class.java) {
            trustManager.checkServerTrusted(
                arrayOf(identity.certificate, identity.certificate), "ECDHE_ECDSA",
            )
        }
        assertTrue(trustManager.acceptedIssuers.isEmpty())
    }

    @Test
    fun `only tls 1_2 and 1_3 are offered`() {
        assertEquals(
            listOf("TLSv1.3", "TLSv1.2"),
            TlsContextFactory.ENABLED_PROTOCOLS.toList(),
        )
    }
}
