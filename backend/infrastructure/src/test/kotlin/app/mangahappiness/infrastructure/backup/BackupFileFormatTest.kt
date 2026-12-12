package app.mangahappiness.infrastructure.backup

import app.mangahappiness.application.BackupFailure
import app.mangahappiness.infrastructure.security.Argon2PasswordHasher
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import kotlin.random.Random

class BackupFileFormatTest {
    @TempDir lateinit var directory: Path

    private val hasher = Argon2PasswordHasher()

    /** Small parameters keep most tests fast; one test reads a file written with the defaults. */
    private val format = BackupFileFormat(hasher, memoryKib = 8_192, iterations = 1, parallelism = 1)

    private val header =
        BackupHeader(
            applicationVersion = "test",
            schemaVersion = "2",
            createdAt = 1,
            origin = "MANUAL",
            groups = listOf("users"),
            encrypted = false,
        )

    /** A body of three and a half segments. */
    private val body: ByteArray = Random(7).nextBytes(BackupFileFormat.SEGMENT_BYTES * 3 + BackupFileFormat.SEGMENT_BYTES / 2)

    private fun write(
        password: String?,
        bytes: ByteArray = body,
        with: BackupFileFormat = format,
    ): Path {
        val source = directory.resolve("body-${Random.nextInt()}.zip").also { Files.write(it, bytes) }
        return directory.resolve("backup-${Random.nextInt()}.mhbackup").also { with.write(it, header, source, password) }
    }

    private fun read(
        file: Path,
        password: String?,
        with: BackupFileFormat = format,
    ): ByteArray {
        val target = directory.resolve("out-${Random.nextInt()}.zip")
        with.body(file, password, target)
        return Files.readAllBytes(target)
    }

    private fun failure(
        file: Path,
        password: String?,
    ): String {
        val target = directory.resolve("failed-${Random.nextInt()}.zip")
        val code = assertThrows<BackupFailure> { format.body(file, password, target) }.code
        assertFalse(Files.exists(target), "nothing is left behind on failure")
        return code
    }

    /** Offset of the first encrypted segment: everything after the open header. */
    private fun bodyOffset(file: Path): Int {
        val bytes = Files.readAllBytes(file)
        return 8 + 1 + 4 +
            java.nio.ByteBuffer
                .wrap(bytes, 9, 4)
                .int
    }

    @Test
    fun `without a password the body round-trips and its hash detects corruption`() {
        val file = write(null)
        val opened = format.header(file)
        assertFalse(opened.encrypted)
        assertNotNull(opened.bodySha256)
        assertNull(opened.kdf)
        assertArrayEquals(body, read(file, null))
        val bytes = Files.readAllBytes(file)
        bytes[bodyOffset(file) + 100] = (bytes[bodyOffset(file) + 100] + 1).toByte()
        Files.write(file, bytes)
        assertEquals(BackupFailure.CORRUPTED, failure(file, null))
    }

    @Test
    fun `with a password the header stays readable and the body only opens with it`() {
        val file = write("correta")
        val opened = format.header(file)
        assertTrue(opened.encrypted)
        assertEquals(listOf("users"), opened.groups)
        assertEquals("2", opened.schemaVersion)
        assertNull(opened.bodySha256)
        assertEquals(8_192, opened.kdf?.memoryKib)
        assertArrayEquals(body, read(file, "correta"))
        assertEquals(BackupFailure.WRONG_PASSWORD, failure(file, "errada"))
        assertEquals(BackupFailure.PASSWORD_REQUIRED, failure(file, null))
        // The body never appears in clear text.
        assertFalse(Files.readAllBytes(file).toString(Charsets.ISO_8859_1).contains(body.copyOf(64).toString(Charsets.ISO_8859_1)))
    }

    @Test
    fun `empty and exact-segment bodies round-trip`() {
        assertArrayEquals(ByteArray(0), read(write("p", ByteArray(0)), "p"))
        val exact = Random(3).nextBytes(BackupFileFormat.SEGMENT_BYTES * 2)
        assertArrayEquals(exact, read(write("p", exact), "p"))
    }

    @Test
    fun `an altered, truncated or reordered encrypted file never opens`() {
        val sealed = BackupFileFormat.SEGMENT_BYTES + 16
        val file = write("p")
        val offset = bodyOffset(file)
        val original = Files.readAllBytes(file)

        val altered = original.copyOf().also { it[offset + sealed + 10] = (it[offset + sealed + 10] + 1).toByte() }
        assertEquals(BackupFailure.CORRUPTED, failure(directory.resolve("altered.mhbackup").also { Files.write(it, altered) }, "p"))

        val truncated = original.copyOf(offset + sealed * 3)
        assertEquals(BackupFailure.CORRUPTED, failure(directory.resolve("truncated.mhbackup").also { Files.write(it, truncated) }, "p"))

        val reordered = original.copyOf()
        System.arraycopy(original, offset + sealed, reordered, offset, sealed)
        System.arraycopy(original, offset, reordered, offset + sealed, sealed)
        assertEquals(BackupFailure.CORRUPTED, failure(directory.resolve("reordered.mhbackup").also { Files.write(it, reordered) }, "p"))

        // The header is authenticated too: changing a declared group breaks every segment.
        val text = original.toString(Charsets.ISO_8859_1).replaceFirst("\"users\"", "\"usera\"")
        val header = text.toByteArray(Charsets.ISO_8859_1)
        assertEquals(BackupFailure.CORRUPTED, failure(directory.resolve("header.mhbackup").also { Files.write(it, header) }, "p"))
    }

    @Test
    fun `a file written with other parameters is read with the ones in its header`() {
        val other = BackupFileFormat(hasher, memoryKib = 16_384, iterations = 2, parallelism = 2)
        val file = write("p", with = other)
        assertEquals(2, format.header(file).kdf?.parallelism)
        assertArrayEquals(body, read(file, "p", with = BackupFileFormat(hasher)))
    }

    @Test
    fun `the defaults follow the low-memory recommendation and files that are not backups are refused`() {
        val defaults = BackupFileFormat(hasher)
        val file = write("p", Random(1).nextBytes(1000), with = defaults)
        assertEquals(65_536, defaults.header(file).kdf?.memoryKib)
        assertEquals(3, defaults.header(file).kdf?.iterations)
        assertEquals(1, defaults.header(file).kdf?.parallelism)
        val junk = directory.resolve("junk.mhbackup").also { Files.writeString(it, "not a backup") }
        assertEquals(BackupFailure.INVALID_FILE, assertThrows<BackupFailure> { format.header(junk) }.code)
    }
}
