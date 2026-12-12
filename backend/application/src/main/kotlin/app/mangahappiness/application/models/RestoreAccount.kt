package app.mangahappiness.application.models

/**
 * The restoring administrator's account ([publicId]) against the file: whether the file has it and
 * whether another account of the file has its username, which makes keeping it impossible.
 */
data class RestoreAccount(
    val publicId: String,
    val inFile: Boolean,
    val conflict: Boolean,
)
