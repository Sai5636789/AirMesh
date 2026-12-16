package com.airmesh.core.transfer

import java.io.InputStream
import java.security.MessageDigest

/**
 * Streaming SHA-256 helpers. Files are digested in bounded buffers, never
 * loaded into memory. A digest proves the received bytes match the offered
 * bytes; it does not authenticate the sender (that is pairing/TLS).
 */
object Sha256 {

    private const val BUFFER_SIZE = 64 * 1024

    fun newDigest(): MessageDigest = MessageDigest.getInstance("SHA-256")

    fun hex(digest: ByteArray): String =
        digest.joinToString("") { "%02x".format(it) }

    fun ofBytes(bytes: ByteArray): String = hex(newDigest().digest(bytes))

    /** Digests [input] to EOF. The caller keeps ownership of the stream. */
    fun ofStream(input: InputStream, bufferSize: Int = BUFFER_SIZE): String {
        val digest = newDigest()
        val buffer = ByteArray(bufferSize)
        while (true) {
            val read = input.read(buffer)
            if (read < 0) break
            if (read > 0) digest.update(buffer, 0, read)
        }
        return hex(digest.digest())
    }

    /** Constant-shape comparison of two hex digests (case-insensitive). */
    fun matches(expectedHex: String, actualHex: String): Boolean {
        if (expectedHex.length != 64 || actualHex.length != 64) return false
        var diff = 0
        for (i in expectedHex.indices) {
            diff = diff or (expectedHex[i].lowercaseChar().code xor actualHex[i].lowercaseChar().code)
        }
        return diff == 0
    }
}
