package app.mangahappiness.application

import app.mangahappiness.application.models.ReaderVerification

/**
 * Typed reader failures; [code] is a stable public code. [reason] says why a chapter cannot be read
 * and [verification] carries only the public id, state and expiry of a pending human verification.
 */
class ReaderFailure(
    val code: String,
    val reason: String? = null,
    val verification: ReaderVerification? = null,
) : RuntimeException("Reader: $code") {
    companion object {
        const val CHAPTER_UNAVAILABLE = "CHAPTER_UNAVAILABLE"
        const val READING_EXPIRED = "READING_EXPIRED"
        const val IMAGE_NOT_FOUND = "IMAGE_NOT_FOUND"
        const val INVALID_IMAGE = "INVALID_IMAGE"
        const val VERIFICATION_REQUIRED = "VERIFICATION_REQUIRED"
        const val VERIFICATION_NOT_FOUND = "VERIFICATION_NOT_FOUND"
    }
}
