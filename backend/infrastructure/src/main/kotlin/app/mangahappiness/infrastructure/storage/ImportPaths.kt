package app.mangahappiness.infrastructure.storage

import app.mangahappiness.application.ChapterImportFailure
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction
import java.util.Locale

/**
 * The relative paths the chapter import receives, both the upload paths sent by the browser and the
 * entry names inside archives. A path is a list of `/`-separated segments. Only its structure is
 * refused (absolute, `.`, `..` or empty segments, too deep). A file or folder name is never refused
 * for its characters: [encode] turns it into a name every supported filesystem stores as is and
 * [decode] gives back exactly the name that was sent, so detection, display and ordering always see
 * the original. The encoding is injective, so two different names never share a file or a folder.
 * Nothing is ever resolved before it passes.
 */
internal object ImportPaths {
    const val MAX_LENGTH = 16 * 1024
    const val MAX_NAME_BYTES = 255
    const val MAX_DEPTH = 16

    val IMAGE_EXTENSIONS = setOf("jpg", "jpeg", "png", "webp", "gif", "avif")
    val ARCHIVE_EXTENSIONS = setOf("cbz", "zip")
    const val COMIC_INFO = "comicinfo.xml"
    const val MANIFEST = "manifest.json"

    /** Characters escaped wherever they are: those Windows forbids in names, and the escape itself. */
    private const val ESCAPED = "<>:\"/\\|?*%"
    private const val HEX = "0123456789ABCDEF"
    private val reserved =
        Regex("""^(?:con|prn|aux|nul|com[0-9¹²³]|lpt[0-9¹²³])(?:\..*)?$""", RegexOption.IGNORE_CASE)

    /**
     * The encoded segments of an upload path. Throws [ChapterImportFailure] `IMPORT_INVALID_PATH`
     * when its structure is unsafe, and `IMPORT_NAME_TOO_LONG` when an encoded name passes
     * [MAX_NAME_BYTES] UTF-8 bytes, the limit of the filesystems the server runs on.
     */
    fun upload(path: String): List<String> {
        val segments = structure(path) ?: throw ChapterImportFailure(ChapterImportFailure.INVALID_PATH)
        return segments.map { segment ->
            encode(segment).takeIf { bytes(it) <= MAX_NAME_BYTES }
                ?: throw ChapterImportFailure(ChapterImportFailure.NAME_TOO_LONG, MAX_NAME_BYTES.toLong())
        }
    }

    /** The encoded segments of a path listed by the import itself, or null when it could not have been stored. */
    fun stored(path: String): List<String>? =
        structure(path)?.map(::encode)?.takeIf { segments -> segments.all { bytes(it) <= MAX_NAME_BYTES } }

    /**
     * The name [segment] is stored under. Each code point is kept, except that its UTF-8 bytes are
     * written as `%XX` (upper-case hexadecimal) for: control characters, the characters of
     * [ESCAPED], a final `.` or space (which Windows drops) and the first letter of a Windows
     * device name such as `con.cbz`.
     */
    fun encode(segment: String): String {
        val encoded = StringBuilder(segment.length)
        val device = reserved.matches(segment)
        var index = 0
        while (index < segment.length) {
            val codePoint = segment.codePointAt(index)
            val next = index + Character.charCount(codePoint)
            val escape =
                control(codePoint) ||
                    (codePoint < 0x80 && ESCAPED.indexOf(codePoint.toChar()) >= 0) ||
                    (index == 0 && device) ||
                    (next == segment.length && (codePoint == '.'.code || codePoint == ' '.code))
            if (escape) {
                for (byte in String(Character.toChars(codePoint)).toByteArray(Charsets.UTF_8)) {
                    val value = byte.toInt() and 0xff
                    encoded.append('%').append(HEX[value shr 4]).append(HEX[value and 0x0f])
                }
            } else {
                encoded.appendCodePoint(codePoint)
            }
            index = next
        }
        return encoded.toString()
    }

    /**
     * The name a stored [name] was received as, or null when it is not exactly what [encode]
     * writes (a stray `%`, lower-case hexadecimal, an escape of a character kept as is or bytes
     * that are not UTF-8): such an entry was not written by the import and is ignored.
     */
    fun decode(name: String): String? {
        val decoded = StringBuilder(name.length)
        val pending = ByteBuffer.allocate(name.length)
        val decoder =
            Charsets.UTF_8
                .newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)

        fun flush(): Boolean {
            if (pending.position() == 0) return true
            pending.flip()
            val text =
                try {
                    decoder.reset().decode(pending)
                } catch (_: CharacterCodingException) {
                    return false
                }
            decoded.append(text)
            pending.clear()
            return true
        }

        var index = 0
        while (index < name.length) {
            val char = name[index]
            if (char == '%') {
                val high = HEX.indexOf(name.getOrNull(index + 1) ?: return null)
                val low = HEX.indexOf(name.getOrNull(index + 2) ?: return null)
                if (high < 0 || low < 0) return null
                pending.put(((high shl 4) or low).toByte())
                index += 3
            } else {
                if (!flush()) return null
                decoded.append(char)
                index += 1
            }
        }
        if (!flush()) return null
        val original = decoded.toString()
        return original.takeIf { wellFormed(it) && encode(it) == name }
    }

    /**
     * The segments of an archive entry name, with Windows separators read as `/`, or null when the
     * entry is absolute, leaves the archive or has an unsafe segment. Directory entries end with `/`.
     */
    fun entry(name: String): List<String>? {
        if (name.isEmpty() || name.length > MAX_LENGTH) return null
        val normalized = name.replace('\\', '/')
        if (normalized.startsWith("/") || Regex("^[A-Za-z]:").containsMatchIn(normalized)) return null
        val segments = normalized.removeSuffix("/").split('/')
        if (segments.size > MAX_DEPTH || segments.any { it.isEmpty() || it == "." || it == ".." }) return null
        if (segments.any { segment -> segment.any { it.code < 0x20 || it.code == 0x7f } }) return null
        return segments
    }

    fun extension(name: String): String = name.substringAfterLast('.', "").lowercase(Locale.ROOT)

    fun isImage(name: String): Boolean = extension(name) in IMAGE_EXTENSIONS

    fun isArchive(name: String): Boolean = extension(name) in ARCHIVE_EXTENSIONS

    fun isComicInfo(name: String): Boolean = name.lowercase(Locale.ROOT) == COMIC_INFO

    fun isManifest(name: String): Boolean = name.lowercase(Locale.ROOT) == MANIFEST

    /** Whether the import accepts a file of this name at all. */
    fun accepted(name: String): Boolean = isImage(name) || isArchive(name) || isComicInfo(name) || isManifest(name)

    /** The segments of a relative path, or null when it is empty, absolute, leaves its folder or is too deep. */
    private fun structure(path: String): List<String>? {
        if (path.isEmpty() || path.length > MAX_LENGTH) return null
        val segments = path.split('/')
        if (segments.size > MAX_DEPTH || segments.any { it.isEmpty() || it == "." || it == ".." || !wellFormed(it) }) return null
        return segments
    }

    private fun control(codePoint: Int): Boolean = codePoint < 0x20 || codePoint in 0x7f..0x9f

    /** Whether [text] has no unpaired surrogate, so it has a UTF-8 form. */
    private fun wellFormed(text: String): Boolean {
        var index = 0
        while (index < text.length) {
            val codePoint = text.codePointAt(index)
            if (codePoint in Char.MIN_SURROGATE.code..Char.MAX_SURROGATE.code) return false
            index += Character.charCount(codePoint)
        }
        return true
    }

    private fun bytes(text: String): Int = text.toByteArray(Charsets.UTF_8).size
}
