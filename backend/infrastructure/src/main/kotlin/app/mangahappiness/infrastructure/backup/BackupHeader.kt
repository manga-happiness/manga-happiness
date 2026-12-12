package app.mangahappiness.infrastructure.backup

import kotlinx.serialization.Serializable

/**
 * The open header of a `.mhbackup` file, readable without the password: the application and Flyway
 * schema versions it was created with, when and by whom, the groups it declares and, when a
 * password encrypts the body, the key derivation and stream parameters; without one, the body
 * SHA-256 that detects corruption.
 */
@Serializable
data class BackupHeader(
    val applicationVersion: String,
    val schemaVersion: String,
    val createdAt: Long,
    val origin: String,
    val groups: List<String>,
    val encrypted: Boolean,
    val bodySha256: String? = null,
    val kdf: BackupKdf? = null,
    val stream: BackupStreamParameters? = null,
)

/**
 * Argon2id parameters of an encrypted backup; [salt] is base64 and [keyCheck] a short digest of the
 * derived key that tells a wrong password apart from a damaged file.
 */
@Serializable
data class BackupKdf(
    val algorithm: String,
    val memoryKib: Int,
    val iterations: Int,
    val parallelism: Int,
    val salt: String,
    val keyCheck: String,
)

/** AES-256-GCM STREAM parameters: plaintext segment size and the base64 random nonce prefix. */
@Serializable
data class BackupStreamParameters(
    val algorithm: String,
    val segmentBytes: Int,
    val noncePrefix: String,
)
