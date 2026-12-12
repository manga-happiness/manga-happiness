package app.mangahappiness.application

/** Typed failures of the Mihon backup import and export. */
class MihonFailure(
    val code: String,
) : RuntimeException("Mihon backup: $code") {
    companion object {
        const val INVALID_FILE = "MIHON_INVALID_FILE"
        const val LEGACY_JSON = "MIHON_LEGACY_JSON"
        const val FILE_TOO_LARGE = "MIHON_FILE_TOO_LARGE"
        const val SESSION_NOT_FOUND = "MIHON_SESSION_NOT_FOUND"
        const val SESSION_ACTIVE = "MIHON_SESSION_ACTIVE"
        const val INVALID_STATE = "MIHON_INVALID_STATE"
        const val WORK_NOT_FOUND = "MIHON_WORK_NOT_FOUND"
        const val TARGET_NOT_FOUND = "MIHON_TARGET_NOT_FOUND"
        const val UNRESOLVED_WORKS = "MIHON_UNRESOLVED_WORKS"
        const val OFFER_NOT_IN_SESSION = "MIHON_OFFER_NOT_IN_SESSION"
        const val CREDENTIAL_NOT_FOUND = "MIHON_CREDENTIAL_NOT_FOUND"
        const val CONVERSION_RUNNING = "MIHON_CONVERSION_RUNNING"
    }
}
