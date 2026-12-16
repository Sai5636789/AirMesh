package com.airmesh.core.transfer

import java.io.ByteArrayInputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class Sha256Test {

    @Test
    fun `known digest vector`() {
        assertEquals(
            "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad",
            Sha256.ofBytes("abc".toByteArray()),
        )
        assertEquals(
            "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855",
            Sha256.ofBytes(ByteArray(0)),
        )
    }

    @Test
    fun `streaming digest matches in-memory digest for multi-buffer input`() {
        val data = ByteArray(200_000) { (it * 31 % 251).toByte() }
        assertEquals(
            Sha256.ofBytes(data),
            Sha256.ofStream(ByteArrayInputStream(data), bufferSize = 8 * 1024),
        )
    }

    @Test
    fun `digest comparison is case insensitive and length checked`() {
        val digest = Sha256.ofBytes("airmesh".toByteArray())
        assertTrue(Sha256.matches(digest, digest.uppercase()))
        assertFalse(Sha256.matches(digest, Sha256.ofBytes("other".toByteArray())))
        assertFalse(Sha256.matches(digest, "abcd"))
    }
}
