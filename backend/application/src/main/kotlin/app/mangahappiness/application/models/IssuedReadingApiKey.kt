package app.mangahappiness.application.models

import app.mangahappiness.domain.models.apikey.ReadingApiKey

/** A key just created and its [secret], which is returned only by this one response. */
class IssuedReadingApiKey(
    val key: ReadingApiKey,
    val secret: String,
) {
    override fun toString(): String = "IssuedReadingApiKey(${key.id}, redacted)"
}
