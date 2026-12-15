package com.airmesh.core.network

import com.airmesh.core.model.FileMetadata
import java.io.ByteArrayOutputStream
import java.io.EOFException
import java.io.InputStream
import java.io.OutputStream
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction
import java.nio.charset.StandardCharsets
import java.util.UUID

/**
 * AirMesh wire protocol, version 1.
 *
 * Frame layout (all integers big-endian):
 *   magic        4 bytes  "AMSH"
 *   version      1 byte   currently 1
 *   type         1 byte   [MessageType.code]
 *   flags        1 byte   reserved, must be zero in version 1
 *   session ID  16 bytes  UUID
 *   transfer ID 16 bytes  UUID, all zero when not transfer-scoped
 *   payload len  4 bytes  unsigned length, validated before allocation
 *   payload      N bytes  type-specific binary encoding
 *
 * Peer input is untrusted. The decoder validates the magic, version, type,
 * flags and declared length before allocating the payload buffer, then
 * validates every field while parsing. Java object serialization is never
 * used. This protocol version is not authenticated or encrypted by itself;
 * authenticated pairing and TLS wrap the transport in the security milestone,
 * and no file payload may move before that plus explicit receiver consent.
 */
object AirMeshProtocol {
    const val VERSION: Int = 1
    const val HEADER_SIZE: Int = 43
    const val MAX_PAYLOAD_SIZE: Int = 1024 * 1024
    const val MAX_CHUNK_SIZE: Int = 256 * 1024
    const val MAX_FILES_PER_OFFER: Int = 1_000
    const val MAX_CAPABILITIES: Int = 32

    internal val MAGIC = byteArrayOf('A'.code.toByte(), 'M'.code.toByte(), 'S'.code.toByte(), 'H'.code.toByte())
    internal val ZERO_UUID = UUID(0L, 0L)
}

enum class MessageType(val code: Int) {
    HELLO(1),
    HELLO_ACK(2),
    PAIRING_REQUIRED(3),
    TRANSFER_OFFER(4),
    TRANSFER_ACCEPT(5),
    TRANSFER_REJECT(6),
    FILE_METADATA(7),
    FILE_CHUNK(8),
    FILE_COMPLETE(9),
    TRANSFER_COMPLETE(10),
    TRANSFER_CANCEL(11),
    TRANSFER_ERROR(12),
    PING(13),
    PONG(14);

    companion object {
        fun fromCode(code: Int): MessageType =
            entries.firstOrNull { it.code == code }
                ?: throw ProtocolException("Unsupported message type: $code")
    }
}

class ProtocolException(message: String, cause: Throwable? = null) : Exception(message, cause)

/** Metadata carried by offers and FILE_METADATA frames. */
data class ProtocolFileMetadata(
    val fileId: UUID,
    val fileName: String,
    val mimeType: String,
    val fileSize: Long,
    val sha256: String?,
    val chunkSize: Int,
) {
    init {
        validate()
    }

    fun validate() {
        require(fileName.isNotBlank() && fileName.length <= 255) { "Invalid file name" }
        require('/' !in fileName && '\\' !in fileName && '\u0000' !in fileName) {
            "File name must not contain a path separator"
        }
        require(mimeType.isNotBlank() && mimeType.length <= 128) { "Invalid MIME type" }
        require(fileSize >= 0L) { "File size must not be negative" }
        require(chunkSize in 1..AirMeshProtocol.MAX_CHUNK_SIZE) { "Invalid chunk size" }
        require(sha256 == null || SHA256_HEX.matches(sha256)) { "Invalid SHA-256 digest" }
    }

    fun toDomain(): FileMetadata = FileMetadata(
        fileId = fileId.toString(),
        fileName = fileName,
        mimeType = mimeType,
        fileSize = fileSize,
        sha256 = sha256,
        chunkSize = chunkSize,
    )

    companion object {
        private val SHA256_HEX = Regex("[0-9a-fA-F]{64}")

        fun fromDomain(metadata: FileMetadata): ProtocolFileMetadata = ProtocolFileMetadata(
            fileId = UUID.fromString(metadata.fileId),
            fileName = metadata.fileName,
            mimeType = metadata.mimeType,
            fileSize = metadata.fileSize,
            sha256 = metadata.sha256,
            chunkSize = metadata.chunkSize,
        )
    }
}

sealed interface ProtocolMessage {
    val type: MessageType
    val sessionId: UUID
    val transferId: UUID?

    data class Hello(
        override val sessionId: UUID,
        val displayName: String,
        val capabilities: List<String>,
        val maxChunkSize: Int,
        val minProtocolVersion: Int = AirMeshProtocol.VERSION,
        val maxProtocolVersion: Int = AirMeshProtocol.VERSION,
    ) : ProtocolMessage {
        override val type = MessageType.HELLO
        override val transferId: UUID? = null
        init { validateHello(displayName, capabilities, maxChunkSize, minProtocolVersion, maxProtocolVersion) }
    }

    data class HelloAck(
        override val sessionId: UUID,
        val displayName: String,
        val capabilities: List<String>,
        val maxChunkSize: Int,
        val pairingRequired: Boolean,
        val selectedProtocolVersion: Int = AirMeshProtocol.VERSION,
    ) : ProtocolMessage {
        override val type = MessageType.HELLO_ACK
        override val transferId: UUID? = null
        init {
            validateHello(displayName, capabilities, maxChunkSize, selectedProtocolVersion, selectedProtocolVersion)
        }
    }

    data class PairingRequired(
        override val sessionId: UUID,
        val reason: String,
    ) : ProtocolMessage {
        override val type = MessageType.PAIRING_REQUIRED
        override val transferId: UUID? = null
        init { require(reason.length <= 512) { "Pairing reason is too long" } }
    }

    data class TransferOffer(
        override val sessionId: UUID,
        override val transferId: UUID,
        val files: List<ProtocolFileMetadata>,
        val totalBytes: Long,
    ) : ProtocolMessage {
        override val type = MessageType.TRANSFER_OFFER
        init {
            require(files.isNotEmpty() && files.size <= AirMeshProtocol.MAX_FILES_PER_OFFER) {
                "Transfer offer must contain 1..${AirMeshProtocol.MAX_FILES_PER_OFFER} files"
            }
            require(files.distinctBy { it.fileId }.size == files.size) { "Duplicate file ID in offer" }
            val sum = files.fold(0L) { acc, file ->
                try {
                    Math.addExact(acc, file.fileSize)
                } catch (e: ArithmeticException) {
                    throw IllegalArgumentException("Transfer size overflow", e)
                }
            }
            require(totalBytes == sum) { "Transfer total does not match file sizes" }
        }
    }

    data class TransferAccept(
        override val sessionId: UUID,
        override val transferId: UUID,
        val acceptedFileIds: List<UUID>,
    ) : ProtocolMessage {
        override val type = MessageType.TRANSFER_ACCEPT
        init {
            require(acceptedFileIds.size <= AirMeshProtocol.MAX_FILES_PER_OFFER) { "Too many accepted files" }
            require(acceptedFileIds.distinct().size == acceptedFileIds.size) { "Duplicate accepted file ID" }
        }
    }

    data class TransferReject(
        override val sessionId: UUID,
        override val transferId: UUID,
        val reason: String,
    ) : ProtocolMessage {
        override val type = MessageType.TRANSFER_REJECT
        init { require(reason.length <= 512) { "Reject reason is too long" } }
    }

    data class FileMetadataMessage(
        override val sessionId: UUID,
        override val transferId: UUID,
        val metadata: ProtocolFileMetadata,
    ) : ProtocolMessage {
        override val type = MessageType.FILE_METADATA
    }

    class FileChunk(
        override val sessionId: UUID,
        override val transferId: UUID,
        val fileId: UUID,
        val offset: Long,
        data: ByteArray,
    ) : ProtocolMessage {
        override val type = MessageType.FILE_CHUNK
        val data: ByteArray = data.copyOf()
        init {
            require(offset >= 0L) { "Chunk offset must not be negative" }
            require(this.data.size <= AirMeshProtocol.MAX_CHUNK_SIZE) { "Chunk exceeds maximum size" }
        }

        override fun equals(other: Any?): Boolean =
            other is FileChunk && sessionId == other.sessionId && transferId == other.transferId &&
                fileId == other.fileId && offset == other.offset && data.contentEquals(other.data)

        override fun hashCode(): Int {
            var result = sessionId.hashCode()
            result = 31 * result + transferId.hashCode()
            result = 31 * result + fileId.hashCode()
            result = 31 * result + offset.hashCode()
            result = 31 * result + data.contentHashCode()
            return result
        }

        override fun toString(): String =
            "FileChunk(sessionId=$sessionId, transferId=$transferId, fileId=$fileId, offset=$offset, bytes=${data.size})"
    }

    data class FileComplete(
        override val sessionId: UUID,
        override val transferId: UUID,
        val fileId: UUID,
        val sha256: String,
    ) : ProtocolMessage {
        override val type = MessageType.FILE_COMPLETE
        init { require(Regex("[0-9a-fA-F]{64}").matches(sha256)) { "Invalid SHA-256 digest" } }
    }

    data class TransferComplete(
        override val sessionId: UUID,
        override val transferId: UUID,
        val fileCount: Int,
        val totalBytes: Long,
    ) : ProtocolMessage {
        override val type = MessageType.TRANSFER_COMPLETE
        init {
            require(fileCount in 0..AirMeshProtocol.MAX_FILES_PER_OFFER) { "Invalid completed file count" }
            require(totalBytes >= 0L) { "Completed byte count must not be negative" }
        }
    }

    data class TransferCancel(
        override val sessionId: UUID,
        override val transferId: UUID,
        val reason: String,
    ) : ProtocolMessage {
        override val type = MessageType.TRANSFER_CANCEL
        init { require(reason.length <= 512) { "Cancel reason is too long" } }
    }

    data class TransferErrorMessage(
        override val sessionId: UUID,
        override val transferId: UUID?,
        val code: String,
        val message: String,
    ) : ProtocolMessage {
        override val type = MessageType.TRANSFER_ERROR
        init {
            require(code.isNotBlank() && code.length <= 64) { "Invalid error code" }
            require(message.length <= 512) { "Error message is too long" }
        }
    }

    data class Ping(
        override val sessionId: UUID,
        val nonce: Long,
    ) : ProtocolMessage {
        override val type = MessageType.PING
        override val transferId: UUID? = null
    }

    data class Pong(
        override val sessionId: UUID,
        val nonce: Long,
    ) : ProtocolMessage {
        override val type = MessageType.PONG
        override val transferId: UUID? = null
    }
}

private fun validateHello(
    displayName: String,
    capabilities: List<String>,
    maxChunkSize: Int,
    minVersion: Int,
    maxVersion: Int,
) {
    require(displayName.isNotBlank() && displayName.length <= 128) { "Invalid display name" }
    require(capabilities.size <= AirMeshProtocol.MAX_CAPABILITIES) { "Too many capabilities" }
    require(capabilities.all { it.isNotBlank() && it.length <= 64 }) { "Invalid capability" }
    require(capabilities.distinct().size == capabilities.size) { "Duplicate capability" }
    require(maxChunkSize in 1..AirMeshProtocol.MAX_CHUNK_SIZE) { "Invalid maximum chunk size" }
    require(minVersion >= 1 && maxVersion >= minVersion && maxVersion <= 255) {
        "Invalid protocol version range"
    }
}

object ProtocolCodec {

    fun encode(message: ProtocolMessage): ByteArray {
        val payload = PayloadWriter().apply { writePayload(message) }.toByteArray()
        require(payload.size <= AirMeshProtocol.MAX_PAYLOAD_SIZE) { "Payload exceeds maximum frame size" }
        val out = ByteArrayOutputStream(AirMeshProtocol.HEADER_SIZE + payload.size)
        out.write(AirMeshProtocol.MAGIC)
        out.write(AirMeshProtocol.VERSION)
        out.write(message.type.code)
        out.write(0) // flags
        out.writeUuid(message.sessionId)
        out.writeUuid(message.transferId ?: AirMeshProtocol.ZERO_UUID)
        out.writeInt(payload.size)
        out.write(payload)
        return out.toByteArray()
    }

    fun write(output: OutputStream, message: ProtocolMessage) {
        output.write(encode(message))
        output.flush()
    }

    /**
     * Reads one frame. Returns null only on a clean EOF exactly at a frame
     * boundary; a partial header or payload is a protocol error.
     */
    fun read(input: InputStream): ProtocolMessage? {
        val header = ByteArray(AirMeshProtocol.HEADER_SIZE)
        val first = input.read()
        if (first < 0) return null
        header[0] = first.toByte()
        readFully(input, header, offset = 1, length = header.size - 1, what = "frame header")

        if (!header.copyOfRange(0, 4).contentEquals(AirMeshProtocol.MAGIC)) {
            throw ProtocolException("Invalid frame magic")
        }
        val version = header[4].toInt() and 0xFF
        if (version != AirMeshProtocol.VERSION) {
            throw ProtocolException("Unsupported protocol version: $version")
        }
        val type = MessageType.fromCode(header[5].toInt() and 0xFF)
        val flags = header[6].toInt() and 0xFF
        if (flags != 0) throw ProtocolException("Unsupported frame flags: $flags")

        val sessionId = header.uuidAt(7)
        val transferId = header.uuidAt(23).takeUnless { it == AirMeshProtocol.ZERO_UUID }
        val payloadLength = ByteBuffer.wrap(header, 39, 4).int.toLong() and 0xFFFF_FFFFL
        if (payloadLength > AirMeshProtocol.MAX_PAYLOAD_SIZE) {
            // Rejected from the header alone, before allocating or reading a payload.
            throw ProtocolException(
                "Frame payload length $payloadLength exceeds maximum ${AirMeshProtocol.MAX_PAYLOAD_SIZE}"
            )
        }

        val payload = ByteArray(payloadLength.toInt())
        readFully(input, payload, offset = 0, length = payload.size, what = "frame payload")
        return try {
            val reader = PayloadReader(payload)
            val message = reader.readMessage(type, sessionId, transferId)
            reader.requireExhausted()
            message
        } catch (e: ProtocolException) {
            throw e
        } catch (e: IllegalArgumentException) {
            throw ProtocolException("Invalid ${type.name} payload: ${e.message}", e)
        }
    }

    private fun readFully(input: InputStream, buffer: ByteArray, offset: Int, length: Int, what: String) {
        var read = 0
        while (read < length) {
            val count = input.read(buffer, offset + read, length - read)
            if (count < 0) throw ProtocolException("Truncated $what", EOFException(what))
            if (count == 0) {
                val single = input.read()
                if (single < 0) throw ProtocolException("Truncated $what", EOFException(what))
                buffer[offset + read] = single.toByte()
                read++
            } else {
                read += count
            }
        }
    }

    private fun ByteArray.uuidAt(offset: Int): UUID {
        val buffer = ByteBuffer.wrap(this, offset, 16)
        return UUID(buffer.long, buffer.long)
    }

    private fun OutputStream.writeUuid(uuid: UUID) {
        writeLong(uuid.mostSignificantBits)
        writeLong(uuid.leastSignificantBits)
    }

    private fun OutputStream.writeInt(value: Int) {
        write(value ushr 24); write(value ushr 16); write(value ushr 8); write(value)
    }

    private fun OutputStream.writeLong(value: Long) {
        for (shift in 56 downTo 0 step 8) write((value ushr shift).toInt())
    }
}

private class PayloadWriter {
    private val out = ByteArrayOutputStream()

    fun toByteArray(): ByteArray = out.toByteArray()

    fun writePayload(message: ProtocolMessage) {
        when (message) {
            is ProtocolMessage.Hello -> {
                string(message.displayName)
                stringList(message.capabilities)
                int(message.maxChunkSize)
                byte(message.minProtocolVersion)
                byte(message.maxProtocolVersion)
            }
            is ProtocolMessage.HelloAck -> {
                string(message.displayName)
                stringList(message.capabilities)
                int(message.maxChunkSize)
                boolean(message.pairingRequired)
                byte(message.selectedProtocolVersion)
            }
            is ProtocolMessage.PairingRequired -> string(message.reason)
            is ProtocolMessage.TransferOffer -> {
                int(message.files.size)
                message.files.forEach { metadata(it) }
                long(message.totalBytes)
            }
            is ProtocolMessage.TransferAccept -> {
                int(message.acceptedFileIds.size)
                message.acceptedFileIds.forEach { uuid(it) }
            }
            is ProtocolMessage.TransferReject -> string(message.reason)
            is ProtocolMessage.FileMetadataMessage -> metadata(message.metadata)
            is ProtocolMessage.FileChunk -> {
                uuid(message.fileId)
                long(message.offset)
                bytes(message.data)
            }
            is ProtocolMessage.FileComplete -> {
                uuid(message.fileId)
                string(message.sha256)
            }
            is ProtocolMessage.TransferComplete -> {
                int(message.fileCount)
                long(message.totalBytes)
            }
            is ProtocolMessage.TransferCancel -> string(message.reason)
            is ProtocolMessage.TransferErrorMessage -> {
                string(message.code)
                string(message.message)
            }
            is ProtocolMessage.Ping -> long(message.nonce)
            is ProtocolMessage.Pong -> long(message.nonce)
        }
    }

    private fun metadata(metadata: ProtocolFileMetadata) {
        uuid(metadata.fileId)
        string(metadata.fileName)
        string(metadata.mimeType)
        long(metadata.fileSize)
        boolean(metadata.sha256 != null)
        metadata.sha256?.let { string(it) }
        int(metadata.chunkSize)
    }

    private fun byte(value: Int) = out.write(value)
    private fun boolean(value: Boolean) = out.write(if (value) 1 else 0)

    private fun int(value: Int) {
        for (shift in 24 downTo 0 step 8) out.write(value ushr shift)
    }

    private fun long(value: Long) {
        for (shift in 56 downTo 0 step 8) out.write((value ushr shift).toInt())
    }

    private fun uuid(uuid: UUID) {
        long(uuid.mostSignificantBits)
        long(uuid.leastSignificantBits)
    }

    private fun string(value: String) {
        val bytes = value.toByteArray(StandardCharsets.UTF_8)
        require(bytes.size <= 0xFFFF) { "String is too long to encode" }
        out.write(bytes.size ushr 8)
        out.write(bytes.size)
        out.write(bytes)
    }

    private fun stringList(values: List<String>) {
        int(values.size)
        values.forEach { string(it) }
    }

    private fun bytes(value: ByteArray) {
        int(value.size)
        out.write(value)
    }
}

private class PayloadReader(private val payload: ByteArray) {
    private var position = 0

    fun requireExhausted() {
        if (position != payload.size) {
            throw ProtocolException("Trailing bytes in frame payload")
        }
    }

    fun readMessage(type: MessageType, sessionId: UUID, transferId: UUID?): ProtocolMessage {
        fun requiredTransferId(): UUID =
            transferId ?: throw ProtocolException("${type.name} frame is missing a transfer ID")

        return when (type) {
            MessageType.HELLO -> ProtocolMessage.Hello(
                sessionId = sessionId,
                displayName = string(maxChars = 128),
                capabilities = stringList(),
                maxChunkSize = int(),
                minProtocolVersion = byte(),
                maxProtocolVersion = byte(),
            )
            MessageType.HELLO_ACK -> ProtocolMessage.HelloAck(
                sessionId = sessionId,
                displayName = string(maxChars = 128),
                capabilities = stringList(),
                maxChunkSize = int(),
                pairingRequired = boolean(),
                selectedProtocolVersion = byte(),
            )
            MessageType.PAIRING_REQUIRED -> ProtocolMessage.PairingRequired(sessionId, string(512))
            MessageType.TRANSFER_OFFER -> {
                val count = count(max = AirMeshProtocol.MAX_FILES_PER_OFFER, what = "offered files")
                val files = List(count) { metadata() }
                ProtocolMessage.TransferOffer(sessionId, requiredTransferId(), files, long())
            }
            MessageType.TRANSFER_ACCEPT -> {
                val count = count(max = AirMeshProtocol.MAX_FILES_PER_OFFER, what = "accepted files")
                ProtocolMessage.TransferAccept(sessionId, requiredTransferId(), List(count) { uuid() })
            }
            MessageType.TRANSFER_REJECT ->
                ProtocolMessage.TransferReject(sessionId, requiredTransferId(), string(512))
            MessageType.FILE_METADATA ->
                ProtocolMessage.FileMetadataMessage(sessionId, requiredTransferId(), metadata())
            MessageType.FILE_CHUNK -> ProtocolMessage.FileChunk(
                sessionId = sessionId,
                transferId = requiredTransferId(),
                fileId = uuid(),
                offset = long(),
                data = bytes(max = AirMeshProtocol.MAX_CHUNK_SIZE),
            )
            MessageType.FILE_COMPLETE -> ProtocolMessage.FileComplete(
                sessionId, requiredTransferId(), uuid(), string(64),
            )
            MessageType.TRANSFER_COMPLETE -> ProtocolMessage.TransferComplete(
                sessionId, requiredTransferId(), int(), long(),
            )
            MessageType.TRANSFER_CANCEL ->
                ProtocolMessage.TransferCancel(sessionId, requiredTransferId(), string(512))
            MessageType.TRANSFER_ERROR -> ProtocolMessage.TransferErrorMessage(
                sessionId, transferId, string(64), string(512),
            )
            MessageType.PING -> ProtocolMessage.Ping(sessionId, long())
            MessageType.PONG -> ProtocolMessage.Pong(sessionId, long())
        }
    }

    private fun metadata(): ProtocolFileMetadata = ProtocolFileMetadata(
        fileId = uuid(),
        fileName = string(maxChars = 255),
        mimeType = string(maxChars = 128),
        fileSize = long(),
        sha256 = if (boolean()) string(maxChars = 64) else null,
        chunkSize = int(),
    )

    private fun requireBytes(count: Int, what: String) {
        if (count < 0 || position > payload.size - count) {
            throw ProtocolException("Truncated $what in frame payload")
        }
    }

    private fun byte(): Int {
        requireBytes(1, "byte")
        return payload[position++].toInt() and 0xFF
    }

    private fun boolean(): Boolean = when (val value = byte()) {
        0 -> false
        1 -> true
        else -> throw ProtocolException("Invalid boolean value: $value")
    }

    private fun int(): Int {
        requireBytes(4, "integer")
        var value = 0
        repeat(4) { value = (value shl 8) or (payload[position++].toInt() and 0xFF) }
        return value
    }

    private fun long(): Long {
        requireBytes(8, "long")
        var value = 0L
        repeat(8) { value = (value shl 8) or (payload[position++].toLong() and 0xFF) }
        return value
    }

    private fun uuid(): UUID = UUID(long(), long())

    private fun count(max: Int, what: String): Int {
        val value = int()
        if (value < 0 || value > max) throw ProtocolException("Invalid $what count: $value")
        return value
    }

    private fun string(maxChars: Int): String {
        requireBytes(2, "string length")
        val length = ((payload[position].toInt() and 0xFF) shl 8) or
            (payload[position + 1].toInt() and 0xFF)
        position += 2
        if (length > maxChars * 4) throw ProtocolException("String field exceeds maximum length")
        requireBytes(length, "string")
        val bytes = payload.copyOfRange(position, position + length)
        position += length
        val decoded = try {
            StandardCharsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
                .decode(ByteBuffer.wrap(bytes))
                .toString()
        } catch (e: Exception) {
            throw ProtocolException("String field is not valid UTF-8", e)
        }
        if (decoded.length > maxChars) throw ProtocolException("String field exceeds maximum length")
        return decoded
    }

    private fun stringList(): List<String> {
        val count = count(max = AirMeshProtocol.MAX_CAPABILITIES, what = "capabilities")
        return List(count) { string(maxChars = 64) }
    }

    private fun bytes(max: Int): ByteArray {
        val length = int()
        if (length < 0 || length > max) {
            throw ProtocolException("Byte field length $length exceeds maximum $max")
        }
        requireBytes(length, "byte field")
        val value = payload.copyOfRange(position, position + length)
        position += length
        return value
    }
}
