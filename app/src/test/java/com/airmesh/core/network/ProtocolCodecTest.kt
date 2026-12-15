package com.airmesh.core.network

import java.io.ByteArrayInputStream
import java.util.UUID
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class ProtocolCodecTest {

    private val sessionId: UUID = UUID.fromString("11111111-1111-1111-1111-111111111111")
    private val transferId: UUID = UUID.fromString("22222222-2222-2222-2222-222222222222")
    private val fileId: UUID = UUID.fromString("33333333-3333-3333-3333-333333333333")
    private val sha = "a".repeat(64)
    private val metadata = ProtocolFileMetadata(
        fileId = fileId,
        fileName = "report.pdf",
        mimeType = "application/pdf",
        fileSize = 123_456L,
        sha256 = sha,
        chunkSize = 65_536,
    )

    @Test
    fun `every message type round-trips through framed encoding`() {
        val messages: List<ProtocolMessage> = listOf(
            ProtocolMessage.Hello(sessionId, "Pixel", listOf("protocol-1"), 65_536),
            ProtocolMessage.HelloAck(sessionId, "Galaxy", listOf("protocol-1"), 65_536, true),
            ProtocolMessage.PairingRequired(sessionId, "Pair first"),
            ProtocolMessage.TransferOffer(sessionId, transferId, listOf(metadata), metadata.fileSize),
            ProtocolMessage.TransferAccept(sessionId, transferId, listOf(fileId)),
            ProtocolMessage.TransferReject(sessionId, transferId, "Not now"),
            ProtocolMessage.FileMetadataMessage(sessionId, transferId, metadata),
            ProtocolMessage.FileChunk(sessionId, transferId, fileId, 65_536L, byteArrayOf(1, 2, 3, 4)),
            ProtocolMessage.FileComplete(sessionId, transferId, fileId, sha),
            ProtocolMessage.TransferComplete(sessionId, transferId, 1, metadata.fileSize),
            ProtocolMessage.TransferCancel(sessionId, transferId, "Cancelled by sender"),
            ProtocolMessage.TransferErrorMessage(sessionId, transferId, "io_error", "Disk full"),
            ProtocolMessage.Ping(sessionId, 42L),
            ProtocolMessage.Pong(sessionId, 42L),
        )

        assertEquals(MessageType.entries.size, messages.size)
        messages.forEach { message ->
            val decoded = ProtocolCodec.read(ByteArrayInputStream(ProtocolCodec.encode(message)))
            assertEquals(message, decoded)
        }
    }

    @Test
    fun `clean EOF at a frame boundary returns null`() {
        assertNull(ProtocolCodec.read(ByteArrayInputStream(ByteArray(0))))
        val stream = ByteArrayInputStream(ProtocolCodec.encode(ProtocolMessage.Ping(sessionId, 7L)))
        assertEquals(ProtocolMessage.Ping(sessionId, 7L), ProtocolCodec.read(stream))
        assertNull(ProtocolCodec.read(stream))
    }

    @Test
    fun `bad magic version type and flags are rejected`() {
        val valid = ProtocolCodec.encode(ProtocolMessage.Ping(sessionId, 1L))

        val badMagic = valid.copyOf().also { it[0] = 'X'.code.toByte() }
        assertThrows(ProtocolException::class.java) {
            ProtocolCodec.read(ByteArrayInputStream(badMagic))
        }

        val badVersion = valid.copyOf().also { it[4] = 99 }
        val versionError = assertThrows(ProtocolException::class.java) {
            ProtocolCodec.read(ByteArrayInputStream(badVersion))
        }
        assertTrue(versionError.message!!.contains("Unsupported protocol version"))

        val badType = valid.copyOf().also { it[5] = 99 }
        assertThrows(ProtocolException::class.java) {
            ProtocolCodec.read(ByteArrayInputStream(badType))
        }

        val badFlags = valid.copyOf().also { it[6] = 1 }
        assertThrows(ProtocolException::class.java) {
            ProtocolCodec.read(ByteArrayInputStream(badFlags))
        }
    }

    @Test
    fun `oversized declared length is rejected from the header before payload allocation`() {
        val headerOnly = ProtocolCodec.encode(ProtocolMessage.Ping(sessionId, 1L))
            .copyOf(AirMeshProtocol.HEADER_SIZE)
        // Declare a ~2 GiB payload but provide no payload bytes at all. The
        // decoder must reject on length, not try to allocate/read it.
        headerOnly[39] = 0x7F
        headerOnly[40] = 0xFF.toByte()
        headerOnly[41] = 0xFF.toByte()
        headerOnly[42] = 0xFF.toByte()
        val error = assertThrows(ProtocolException::class.java) {
            ProtocolCodec.read(ByteArrayInputStream(headerOnly))
        }
        assertTrue(error.message!!.contains("exceeds maximum"))
    }

    @Test
    fun `truncated header and payload are rejected`() {
        val valid = ProtocolCodec.encode(ProtocolMessage.Ping(sessionId, 1L))
        assertThrows(ProtocolException::class.java) {
            ProtocolCodec.read(ByteArrayInputStream(valid.copyOf(10)))
        }
        assertThrows(ProtocolException::class.java) {
            ProtocolCodec.read(ByteArrayInputStream(valid.copyOf(valid.size - 1)))
        }
    }

    @Test
    fun `trailing payload bytes are rejected`() {
        val valid = ProtocolCodec.encode(ProtocolMessage.Ping(sessionId, 1L))
        val withTrailing = valid.copyOf(valid.size + 1)
        // Grow the declared payload by one byte to include the trailing byte.
        val payloadLength = valid.size - AirMeshProtocol.HEADER_SIZE + 1
        withTrailing[42] = payloadLength.toByte()
        val error = assertThrows(ProtocolException::class.java) {
            ProtocolCodec.read(ByteArrayInputStream(withTrailing))
        }
        assertTrue(error.message!!.contains("Trailing"))
    }

    @Test
    fun `semantically invalid offer total is rejected on decode`() {
        val offer = ProtocolMessage.TransferOffer(
            sessionId, transferId, listOf(metadata), metadata.fileSize,
        )
        val encoded = ProtocolCodec.encode(offer)
        // Corrupt the final totalBytes field.
        encoded[encoded.lastIndex] = (encoded[encoded.lastIndex] + 1).toByte()
        assertThrows(ProtocolException::class.java) {
            ProtocolCodec.read(ByteArrayInputStream(encoded))
        }
    }

    @Test
    fun `path traversal file names are rejected`() {
        assertThrows(IllegalArgumentException::class.java) {
            ProtocolFileMetadata(fileId, "../secret.txt", "text/plain", 1L, null, 1024)
        }
        assertThrows(IllegalArgumentException::class.java) {
            ProtocolFileMetadata(fileId, "a/b.txt", "text/plain", 1L, null, 1024)
        }
    }
}
