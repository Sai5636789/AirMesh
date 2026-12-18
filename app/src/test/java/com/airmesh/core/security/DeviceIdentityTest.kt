package com.airmesh.core.security

import com.airmesh.core.model.TrustedDevice
import java.security.KeyPairGenerator
import java.security.spec.ECGenParameterSpec
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class DeviceIdentityTest {

    private fun ecKeyPair() = KeyPairGenerator.getInstance("EC").apply {
        initialize(ECGenParameterSpec("secp256r1"))
    }.generateKeyPair()

    @Test
    fun `fingerprint is stable sha256 hex of the public key`() {
        val keyPair = ecKeyPair()
        val fingerprint = DeviceIdentity.fingerprintOf(keyPair.public)
        assertEquals(64, fingerprint.length)
        assertTrue(DeviceIdentity.isFingerprint(fingerprint))
        assertEquals(fingerprint, DeviceIdentity.fingerprintOf(keyPair.public))
        assertNotEquals(fingerprint, DeviceIdentity.fingerprintOf(ecKeyPair().public))
        assertEquals(
            fingerprint.chunked(4).joinToString(" "),
            DeviceIdentity.formatFingerprint(fingerprint),
        )
    }

    @Test
    fun `pairing code matches on both sides regardless of initiator`() {
        val a = ecKeyPair().public.encoded
        val b = ecKeyPair().public.encoded
        assertEquals(PairingCode.derive(a, b), PairingCode.derive(b, a))
        assertTrue(PairingCode.derive(a, b).matches(Regex("[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}")))
    }

    @Test
    fun `pairing code changes when a middleman substitutes a key`() {
        val alice = ecKeyPair().public.encoded
        val bob = ecKeyPair().public.encoded
        val attacker = ecKeyPair().public.encoded
        // Alice sees the attacker's key, Bob sees the attacker's key: the
        // codes on their screens must differ.
        assertNotEquals(PairingCode.derive(alice, attacker), PairingCode.derive(bob, attacker))
        assertNotEquals(PairingCode.derive(alice, bob), PairingCode.derive(alice, attacker))
    }

    @Test
    fun `pairing code refuses self-pairing`() {
        val key = ecKeyPair().public.encoded
        assertThrows(IllegalArgumentException::class.java) { PairingCode.derive(key, key) }
    }

    @Test
    fun `qr payload round trips and rejects malformed input`() {
        val fingerprint = DeviceIdentity.fingerprintOf(ecKeyPair().public)
        val payload = PairingPayload.encode(fingerprint, "Sai's Pixel 9")
        val decoded = PairingPayload.decode(payload)
        assertEquals(fingerprint, decoded?.fingerprint)
        assertEquals("Sai's Pixel 9", decoded?.displayName)

        assertNull(PairingPayload.decode("https://example.com/pair?fp=$fingerprint"))
        assertNull(PairingPayload.decode("airmesh://pair?v=2&fp=$fingerprint"))
        assertNull(PairingPayload.decode("airmesh://pair?v=1&fp=not-a-fingerprint"))
        assertNull(PairingPayload.decode("airmesh://pair?v=1&fp=$fingerprint&admin=true"))
        assertNull(PairingPayload.decode("airmesh://pair?v=1"))
        assertNull(PairingPayload.decode(""))
    }

    @Test
    fun `trust evaluation pins by fingerprint and flags changed identity`() {
        val trusted = TrustedDevice(
            fingerprint = "a".repeat(64),
            displayName = "Pixel 9",
            pairedAtEpochMillis = 1L,
            lastConnectedAtEpochMillis = 2L,
        )
        assertTrue(
            TrustEvaluator.evaluate("a".repeat(64), "Anything", listOf(trusted))
                is TrustEvaluation.Trusted
        )
        assertEquals(
            TrustEvaluation.Unknown,
            TrustEvaluator.evaluate("b".repeat(64), "Galaxy", listOf(trusted)),
        )
        val changed = TrustEvaluator.evaluate("b".repeat(64), "pixel 9", listOf(trusted))
        assertTrue(changed is TrustEvaluation.IdentityChanged)
        assertEquals(trusted, (changed as TrustEvaluation.IdentityChanged).existing)
        assertThrows(IllegalArgumentException::class.java) {
            TrustEvaluator.evaluate("nope", "Pixel 9", listOf(trusted))
        }
    }
}
