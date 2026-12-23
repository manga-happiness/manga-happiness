package app.mangahappiness.infrastructure.backup

import app.mangahappiness.application.BackupFailure
import app.mangahappiness.domain.models.backup.BackupGroup
import app.mangahappiness.infrastructure.security.Argon2PasswordHasher
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import java.io.DataInputStream
import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.ByteBuffer
import java.nio.file.Files
import java.nio.file.Path
import java.security.GeneralSecurityException
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * The `.mhbackup` file: the magic bytes, the format version, the length of the open JSON header and
 * the header, then the body (a ZIP). Without a password the body is written as is and the header
 * holds its SHA-256. With one, the body is AES-256-GCM in [SEGMENT_BYTES] STREAM segments: each
 * nonce is a random 7-byte prefix, a 32-bit counter and a last-segment flag, and every segment
 * authenticates the whole header, so a changed, truncated or reordered file never decrypts. The key
 * is Argon2id of the password with the parameters in the header, derived through the password
 * hasher's limiter. A published format version never changes: [FORMAT_VERSION] holds business data
 * only and [COVERS_VERSION], written only for a backup with covers, may hold their files too.
 */
class BackupFileFormat(
    private val hasher: Argon2PasswordHasher,
    private val random: SecureRandom = SecureRandom(),
    /** Parameters of new files; reading always uses the ones in the header. */
    private val memoryKib: Int = MEMORY_KIB,
    private val iterations: Int = ITERATIONS,
    private val parallelism: Int = PARALLELISM,
) {
    /**
     * Writes [header] and the ZIP [body] to [target]; with [password] the body is encrypted and the
     * header gets the KDF and stream parameters, else the body hash.
     */
    fun write(
        target: Path,
        header: BackupHeader,
        body: Path,
        password: String?,
    ) {
        val complete =
            if (password == null) {
                header.copy(encrypted = false, bodySha256 = sha256(body), kdf = null, stream = null)
            } else {
                val salt = ByteArray(SALT_BYTES).also(random::nextBytes)
                val prefix = ByteArray(PREFIX_BYTES).also(random::nextBytes)
                header.copy(
                    encrypted = true,
                    bodySha256 = null,
                    kdf = BackupKdf(KDF, memoryKib, iterations, parallelism, encode(salt), ""),
                    stream = BackupStreamParameters(STREAM, SEGMENT_BYTES, encode(prefix)),
                )
            }
        val key = password?.let { derive(it, checkNotNull(complete.kdf)) }
        val sealedHeader = if (key == null) complete else complete.copy(kdf = complete.kdf?.copy(keyCheck = keyCheck(key)))
        val headerBytes = headerBytes(sealedHeader)
        Files.newOutputStream(target).buffered().use { output ->
            output.write(headerBytes)
            Files.newInputStream(body).use { input ->
                if (key == null) {
                    input.copyTo(output)
                } else {
                    seal(input, output, key, decode(checkNotNull(sealedHeader.stream).noncePrefix), headerBytes)
                }
            }
        }
    }

    /** The open header of [file]; `BACKUP_INVALID_FILE` when it is not a backup this version reads. */
    fun header(file: Path): BackupHeader = Files.newInputStream(file).use { readHeader(DataInputStream(it.buffered())).first }

    /**
     * Writes the verified body (the ZIP) of [file] to [target]. Typed failures: `BACKUP_PASSWORD_REQUIRED`
     * without a needed password, `BACKUP_WRONG_PASSWORD` when it does not open the file and
     * `BACKUP_CORRUPTED` for any changed, truncated or reordered content; [target] is removed then.
     */
    fun body(
        file: Path,
        password: String?,
        target: Path,
    ) {
        try {
            Files.newInputStream(file).use { raw ->
                val input = DataInputStream(raw.buffered())
                val (header, headerBytes) = readHeader(input)
                Files.newOutputStream(target).buffered().use { output ->
                    if (!header.encrypted) {
                        val digest = MessageDigest.getInstance("SHA-256")
                        val buffer = ByteArray(BUFFER)
                        while (true) {
                            val read = input.read(buffer)
                            if (read < 0) break
                            digest.update(buffer, 0, read)
                            output.write(buffer, 0, read)
                        }
                        if (hex(digest.digest()) != header.bodySha256) throw BackupFailure(BackupFailure.CORRUPTED)
                    } else {
                        if (password.isNullOrEmpty()) throw BackupFailure(BackupFailure.PASSWORD_REQUIRED)
                        val stream = header.stream ?: throw BackupFailure(BackupFailure.INVALID_FILE)
                        if (stream.algorithm != STREAM ||
                            stream.segmentBytes != SEGMENT_BYTES
                        ) {
                            throw BackupFailure(BackupFailure.INVALID_FILE)
                        }
                        open(input, output, key(password, header), decode(stream.noncePrefix), headerBytes)
                    }
                }
            }
        } catch (failure: Throwable) {
            Files.deleteIfExists(target)
            throw when (failure) {
                is BackupFailure -> failure
                is IOException -> BackupFailure(BackupFailure.CORRUPTED)
                else -> failure
            }
        }
    }

    /** The key of an existing file; a password whose key check differs is `BACKUP_WRONG_PASSWORD`. */
    private fun key(
        password: String,
        header: BackupHeader,
    ): SecretKeySpec {
        val kdf = header.kdf ?: throw BackupFailure(BackupFailure.INVALID_FILE)
        if (kdf.algorithm != KDF) throw BackupFailure(BackupFailure.INVALID_FILE)
        val key = derive(password, kdf)
        if (!MessageDigest.isEqual(keyCheck(key).encodeToByteArray(), kdf.keyCheck.encodeToByteArray())) {
            throw BackupFailure(BackupFailure.WRONG_PASSWORD)
        }
        return key
    }

    private fun derive(
        password: String,
        kdf: BackupKdf,
    ): SecretKeySpec {
        val bytes =
            try {
                hasher.deriveKey(password, decode(kdf.salt), kdf.memoryKib, kdf.iterations, kdf.parallelism, KEY_BYTES)
            } catch (_: IllegalArgumentException) {
                throw BackupFailure(BackupFailure.INVALID_FILE)
            }
        return SecretKeySpec(bytes, "AES")
    }

    /**
     * A short digest of the derived key, so a wrong password is told apart from a damaged file. It
     * reveals nothing a trial decryption of the first segment would not.
     */
    private fun keyCheck(key: SecretKeySpec): String {
        val digest = MessageDigest.getInstance("SHA-256")
        digest.update(KEY_CHECK_LABEL)
        digest.update(key.encoded)
        return encode(digest.digest().copyOf(KEY_CHECK_BYTES))
    }

    private fun seal(
        input: InputStream,
        output: OutputStream,
        key: SecretKeySpec,
        prefix: ByteArray,
        aad: ByteArray,
    ) {
        var counter = 0
        var current = readSegment(input)
        while (true) {
            val next = if (current.size == SEGMENT_BYTES) readSegment(input) else ByteArray(0)
            val last = next.isEmpty()
            output.write(cipher(Cipher.ENCRYPT_MODE, key, prefix, counter, last, aad).doFinal(current))
            if (last) return
            current = next
            counter = Math.addExact(counter, 1)
        }
    }

    private fun open(
        input: InputStream,
        output: OutputStream,
        key: SecretKeySpec,
        prefix: ByteArray,
        aad: ByteArray,
    ) {
        val sealedSize = SEGMENT_BYTES + TAG_BYTES
        var counter = 0
        var current = readFully(input, sealedSize)
        while (true) {
            if (current.size < TAG_BYTES) throw BackupFailure(BackupFailure.CORRUPTED)
            val next = if (current.size == sealedSize) readFully(input, sealedSize) else ByteArray(0)
            val last = next.isEmpty()
            val plain =
                try {
                    cipher(Cipher.DECRYPT_MODE, key, prefix, counter, last, aad).doFinal(current)
                } catch (_: GeneralSecurityException) {
                    throw BackupFailure(BackupFailure.CORRUPTED)
                }
            output.write(plain)
            if (last) return
            current = next
            counter = Math.addExact(counter, 1)
        }
    }

    private fun cipher(
        mode: Int,
        key: SecretKeySpec,
        prefix: ByteArray,
        counter: Int,
        last: Boolean,
        aad: ByteArray,
    ): Cipher {
        val nonce =
            ByteBuffer
                .allocate(NONCE_BYTES)
                .put(prefix)
                .putInt(counter)
                .put(if (last) 1 else 0)
                .array()
        return Cipher.getInstance("AES/GCM/NoPadding").apply {
            init(mode, key, GCMParameterSpec(TAG_BYTES * 8, nonce))
            updateAAD(aad)
        }
    }

    private fun readSegment(input: InputStream): ByteArray = readFully(input, SEGMENT_BYTES)

    /** Up to [size] bytes, fewer only at the end of [input]. */
    private fun readFully(
        input: InputStream,
        size: Int,
    ): ByteArray {
        val buffer = ByteArray(size)
        var filled = 0
        while (filled < size) {
            val read = input.read(buffer, filled, size - filled)
            if (read < 0) break
            filled += read
        }
        return if (filled == size) buffer else buffer.copyOf(filled)
    }

    private fun headerBytes(header: BackupHeader): ByteArray {
        val json = JSON.encodeToString(BackupHeader.serializer(), header).encodeToByteArray()
        check(json.size <= MAX_HEADER_BYTES)
        return ByteBuffer
            .allocate(MAGIC.size + 1 + 4 + json.size)
            .put(MAGIC)
            .put((if (holdsCovers(header)) COVERS_VERSION else FORMAT_VERSION).toByte())
            .putInt(json.size)
            .put(json)
            .array()
    }

    /** The header and its exact bytes (the AAD of every segment). */
    private fun readHeader(input: DataInputStream): Pair<BackupHeader, ByteArray> {
        try {
            val magic = ByteArray(MAGIC.size).also(input::readFully)
            if (!magic.contentEquals(MAGIC)) throw BackupFailure(BackupFailure.INVALID_FILE)
            val version = input.readUnsignedByte()
            if (version != FORMAT_VERSION && version != COVERS_VERSION) throw BackupFailure(BackupFailure.UNSUPPORTED_FORMAT)
            val length = input.readInt()
            if (length !in 2..MAX_HEADER_BYTES) throw BackupFailure(BackupFailure.INVALID_FILE)
            val json = ByteArray(length).also(input::readFully)
            val header =
                try {
                    JSON.decodeFromString(BackupHeader.serializer(), json.decodeToString())
                } catch (_: SerializationException) {
                    throw BackupFailure(BackupFailure.INVALID_FILE)
                } catch (_: IllegalArgumentException) {
                    throw BackupFailure(BackupFailure.INVALID_FILE)
                }
            if (holdsCovers(header) != (version == COVERS_VERSION)) throw BackupFailure(BackupFailure.INVALID_FILE)
            val bytes =
                ByteBuffer
                    .allocate(MAGIC.size + 1 + 4 + length)
                    .put(magic)
                    .put(version.toByte())
                    .putInt(length)
                    .put(json)
                    .array()
            return header to bytes
        } catch (_: EOFException) {
            throw BackupFailure(BackupFailure.INVALID_FILE)
        }
    }

    private fun holdsCovers(header: BackupHeader): Boolean = BackupGroup.COVERS.id in header.groups

    private fun sha256(file: Path): String {
        val digest = MessageDigest.getInstance("SHA-256")
        Files.newInputStream(file).use { input ->
            val buffer = ByteArray(BUFFER)
            while (true) {
                val read = input.read(buffer)
                if (read < 0) break
                digest.update(buffer, 0, read)
            }
        }
        return hex(digest.digest())
    }

    private fun hex(bytes: ByteArray): String = bytes.joinToString("") { "%02x".format(it) }

    private fun encode(bytes: ByteArray): String = Base64.getEncoder().encodeToString(bytes)

    private fun decode(text: String): ByteArray =
        try {
            Base64.getDecoder().decode(text)
        } catch (_: IllegalArgumentException) {
            throw BackupFailure(BackupFailure.INVALID_FILE)
        }

    companion object {
        const val FORMAT_VERSION = 1

        /** The format of a backup with covers, which servers from before it refuse as unsupported. */
        const val COVERS_VERSION = 2
        const val EXTENSION = ".mhbackup"
        const val KDF = "argon2id"
        const val STREAM = "aes-256-gcm-stream"
        const val SEGMENT_BYTES = 64 * 1024

        /** RFC 9106 low-memory recommendation: 64 MiB, 3 passes, 1 lane. */
        const val MEMORY_KIB = 65_536
        const val ITERATIONS = 3
        const val PARALLELISM = 1
        private val MAGIC = "MHBACKUP".encodeToByteArray()
        private val KEY_CHECK_LABEL = "mhbackup-key-check-v1".encodeToByteArray()
        private const val KEY_CHECK_BYTES = 16
        private const val SALT_BYTES = 16
        private const val PREFIX_BYTES = 7
        private const val NONCE_BYTES = 12
        private const val TAG_BYTES = 16
        private const val KEY_BYTES = 32
        private const val MAX_HEADER_BYTES = 64 * 1024
        private const val BUFFER = 64 * 1024
        private val JSON = Json { ignoreUnknownKeys = true }
    }
}
