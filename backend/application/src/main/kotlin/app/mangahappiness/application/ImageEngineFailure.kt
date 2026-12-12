package app.mangahappiness.application

/** Typed failures of the image engine; [code] never carries paths or the engine's own messages. */
class ImageEngineFailure(
    val code: String,
) : RuntimeException("Image engine: $code") {
    companion object {
        /** The engine command could not be started. */
        const val UNAVAILABLE = "IMAGE_ENGINE_UNAVAILABLE"

        /** The engine ended with an error (an unreadable image, a missing codec, a full disk). */
        const val FAILED = "IMAGE_ENGINE_FAILED"

        /** The engine did not finish within its deadline and was stopped. */
        const val TIMEOUT = "IMAGE_ENGINE_TIMEOUT"

        /** The caller cancelled the operation and the engine was stopped. */
        const val CANCELLED = "CANCELLED"

        /** The file's header announces no supported image format. */
        const val UNSUPPORTED_FORMAT = "UNSUPPORTED_IMAGE_FORMAT"

        /** The engine answered something that is not the expected description of the image. */
        const val INVALID_ANSWER = "IMAGE_ENGINE_INVALID_ANSWER"
    }
}
