package com.gabrielechi.nox.core.crypto

import com.gabrielechi.nox.core.json.InstantSerializer
import com.gabrielechi.nox.core.json.NoxJson
import com.gabrielechi.nox.core.json.toNString
import kotlinx.serialization.SerializationException
import kotlinx.serialization.Serializable
import java.io.Closeable
import java.io.EOFException
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.io.RandomAccessFile
import java.time.Instant
import java.util.UUID

/** Keys of one file of a transfer, derived from the root key of the exchange. Erase them after use. */
class FileKeys(val contentKey: ByteArray, val metadataKey: ByteArray) {
    fun wipe() = Bytes.wipe(contentKey, metadataKey)

    companion object {
        /** HKDF(root, "ZKT-FILE-CONTENT-KEY-V1:{id N}:{index}") and the same with "ZKT-FILE-METADATA-KEY-V1". */
        fun derive(rootKey: ByteArray, transferId: UUID, fileIndex: Int): FileKeys {
            require(rootKey.size == 32) { "Root key must be 32 bytes." }
            require(fileIndex >= 0) { "File index must be non-negative." }
            val id = transferId.toNString()
            return FileKeys(
                Hkdf.derive(rootKey, "ZKT-FILE-CONTENT-KEY-V1:$id:$fileIndex", 32),
                Hkdf.derive(rootKey, "ZKT-FILE-METADATA-KEY-V1:$id:$fileIndex", 32),
            )
        }
    }
}

/** Metadata of a transferred file, encrypted apart from the content (JSON, camelCase). */
@Serializable
data class FileMetadata(
    val originalFileName: String,
    val plaintextLength: Long,
    val contentType: String? = null,
    @Serializable(InstantSerializer::class) val lastModifiedUtc: Instant? = null,
) {
    fun protect(metadataKey: ByteArray): ByteArray {
        validate()
        require(metadataKey.size == 32) { "Metadata key must be 32 bytes." }
        return AesGcm.encrypt(NoxJson.encodeToString(serializer(), this).encodeToByteArray(), metadataKey)
    }

    private fun validate() {
        require(originalFileName.isNotBlank()) { "Original file name is required." }
        require(plaintextLength >= 0) { "Plaintext length must be non-negative." }
    }

    companion object {
        fun unprotect(blob: ByteArray, metadataKey: ByteArray): FileMetadata {
            require(metadataKey.size == 32) { "Metadata key must be 32 bytes." }
            val json = AesGcm.decrypt(blob, metadataKey).decodeToString()
            val metadata = try {
                NoxJson.decodeFromString(serializer(), json)
            } catch (e: SerializationException) {
                throw CryptoFailure("Invalid file metadata.", e)
            }
            metadata.validate()
            return metadata
        }
    }
}

/**
 * The ZKTF container of file content: a sequence of chunks, each
 * `"ZKTF" ‖ int32LE(1) ‖ int32LE(index) ‖ int32LE(length) ‖ AES-GCM(chunk ≤ 1 MiB)`.
 * The same content key encrypts every chunk, each with its own random nonce; chunk indices must be consecutive.
 */
object Zktf {
    const val CHUNK_SIZE = 1024 * 1024
    const val VERSION = 1
    private val MAGIC = "ZKTF".encodeToByteArray()
    internal const val HEADER_LENGTH = 16

    /** Every chunk but the last one takes this much of the container. */
    internal const val FULL_CHUNK_LENGTH = (HEADER_LENGTH + AesGcm.OVERHEAD + CHUNK_SIZE).toLong()

    /** Size of the container for a plaintext of [plaintextLength] bytes. */
    fun encryptedLength(plaintextLength: Long): Long {
        val chunks = (plaintextLength + CHUNK_SIZE - 1) / CHUNK_SIZE
        return plaintextLength + chunks * (HEADER_LENGTH + AesGcm.OVERHEAD)
    }

    /** Encrypts [input] to [output]; [onProgress] receives the plaintext bytes done so far. Returns the plaintext length. */
    fun encrypt(input: InputStream, output: OutputStream, contentKey: ByteArray, onProgress: (Long) -> Unit = {}): Long {
        require(contentKey.size == 32) { "File key must be 32 bytes." }
        val buffer = ByteArray(CHUNK_SIZE)
        var index = 0
        var total = 0L
        while (true) {
            val read = readFully(input, buffer)
            if (read == 0) break
            val chunk = AesGcm.encrypt(if (read == buffer.size) buffer else buffer.copyOf(read), contentKey)
            output.write(MAGIC)
            output.write(Bytes.int32Le(VERSION))
            output.write(Bytes.int32Le(index))
            output.write(Bytes.int32Le(chunk.size))
            output.write(chunk)
            index++
            total += read
            onProgress(total)
            if (read < buffer.size) break
        }
        buffer.fill(0)
        return total
    }

    /** Decrypts a container; fails with [CryptoFailure] on any alteration. Returns the plaintext length. */
    fun decrypt(input: InputStream, output: OutputStream, contentKey: ByteArray, onProgress: (Long) -> Unit = {}): Long {
        require(contentKey.size == 32) { "File key must be 32 bytes." }
        val header = ByteArray(HEADER_LENGTH)
        var expected = 0
        var total = 0L
        while (true) {
            val read = readFully(input, header)
            if (read == 0) break
            if (read != HEADER_LENGTH) throw CryptoFailure("Incomplete encrypted file chunk header.")
            val length = chunkLength(header, expected)
            val chunk = ByteArray(length)
            if (readFully(input, chunk) != length) throw CryptoFailure("Incomplete encrypted chunk.")
            val plain = AesGcm.decrypt(chunk, contentKey)
            output.write(plain)
            total += plain.size
            plain.fill(0)
            expected++
            onProgress(total)
        }
        return total
    }

    /** Checks the header of the chunk number [index]; returns the length of the encrypted chunk that follows. */
    internal fun chunkLength(header: ByteArray, index: Int): Int {
        if (!header.copyOfRange(0, 4).contentEquals(MAGIC)) throw CryptoFailure("Invalid encrypted file magic.")
        if (Bytes.readInt32Le(header, 4) != VERSION) throw CryptoFailure("Unsupported encrypted file version.")
        if (Bytes.readInt32Le(header, 8) != index) throw CryptoFailure("Unexpected encrypted file chunk index.")
        val length = Bytes.readInt32Le(header, 12)
        if (length <= AesGcm.OVERHEAD || length > CHUNK_SIZE + AesGcm.OVERHEAD) throw CryptoFailure("Invalid encrypted chunk length.")
        return length
    }

    private fun readFully(input: InputStream, buffer: ByteArray): Int {
        var total = 0
        while (total < buffer.size) {
            val read = try {
                input.read(buffer, total, buffer.size - total)
            } catch (e: EOFException) {
                -1
            }
            if (read < 0) break
            total += read
        }
        return total
    }
}

/**
 * Reads any part of a ZKTF container on disk, decrypting (and so checking) only the chunks it needs: a long video is
 * played without ever writing its clear text. The last few chunks stay in memory. Safe to call from any thread.
 */
class ZktfReader(file: File, contentKey: ByteArray, /** Length of the content in clear. */ val length: Long) : Closeable {
    private val input = RandomAccessFile(file, "r")
    private val key = contentKey.copyOf()
    private val chunks = LinkedHashMap<Int, ByteArray>(CACHED_CHUNKS * 2, 0.75f, true)

    init {
        if (input.length() != Zktf.encryptedLength(length)) {
            close()
            throw CryptoFailure("The encrypted file was cut.")
        }
    }

    /** Copies up to [size] bytes from [position] into [buffer]; returns how many, or -1 past the end. */
    @Synchronized
    fun read(position: Long, buffer: ByteArray, offset: Int, size: Int): Int {
        if (position < 0 || position >= length) return -1
        var done = 0
        while (done < size && position + done < length) {
            val at = position + done
            val chunk = chunk((at / Zktf.CHUNK_SIZE).toInt())
            val start = (at % Zktf.CHUNK_SIZE).toInt()
            val count = minOf(size - done, chunk.size - start)
            chunk.copyInto(buffer, offset + done, start, start + count)
            done += count
        }
        return done
    }

    private fun chunk(index: Int): ByteArray = chunks[index] ?: run {
        input.seek(index * Zktf.FULL_CHUNK_LENGTH)
        val header = ByteArray(Zktf.HEADER_LENGTH)
        input.readFully(header)
        val sealed = ByteArray(Zktf.chunkLength(header, index))
        input.readFully(sealed)
        val plain = AesGcm.decrypt(sealed, key)
        val expected = minOf(Zktf.CHUNK_SIZE.toLong(), length - index.toLong() * Zktf.CHUNK_SIZE)
        if (plain.size.toLong() != expected) throw CryptoFailure("Unexpected encrypted chunk length.")
        if (chunks.size >= CACHED_CHUNKS) chunks.entries.iterator().let { eldest ->
            eldest.next().value.fill(0)
            eldest.remove()
        }
        chunks[index] = plain
        plain
    }

    @Synchronized
    override fun close() {
        chunks.values.forEach { it.fill(0) }
        chunks.clear()
        Bytes.wipe(key)
        input.close()
    }

    private companion object {
        const val CACHED_CHUNKS = 4
    }
}
