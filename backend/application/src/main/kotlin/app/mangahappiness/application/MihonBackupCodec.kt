package app.mangahappiness.application

import app.mangahappiness.application.models.MihonBackup
import java.io.InputStream
import java.io.OutputStream

/**
 * Reads and writes Mihon-compatible `.tachibk` backups (the protobuf of Mihon and its variants,
 * gzip-compressed or not). Unknown fields are ignored and counted; anything that is not a valid
 * protobuf backup, including legacy JSON backups, fails with [MihonFailure].
 */
interface MihonBackupCodec {
    /** Reads at most [maxBytes] decompressed bytes from [input]; larger files fail with `MIHON_FILE_TOO_LARGE`. */
    fun read(
        input: InputStream,
        maxBytes: Long,
    ): MihonBackup

    /** Writes [backup] gzip-compressed, without credentials or private preferences. */
    fun write(
        backup: MihonBackup,
        output: OutputStream,
    )
}
