package app.mangahappiness.application

/** A supplied repository could not be validated; message is safe diagnostic text, never an upstream body. */
class RepositoryTestFailure(
    val code: String,
    message: String,
    val httpStatus: Int? = null,
) : RuntimeException(message)
