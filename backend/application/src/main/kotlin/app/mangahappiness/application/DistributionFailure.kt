package app.mangahappiness.application

/** Diagnostic messages for distribution never include upstream URLs, bodies, or credentials. */
class DistributionFailure(
    val code: String,
    message: String,
    val httpStatus: Int? = null,
) : RuntimeException(message)
