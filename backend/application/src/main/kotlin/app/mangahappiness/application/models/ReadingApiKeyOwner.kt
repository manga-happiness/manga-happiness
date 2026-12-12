package app.mangahappiness.application.models

import app.mangahappiness.domain.models.apikey.ReadingApiKey
import app.mangahappiness.domain.models.user.User

/** A stored reading API key with the current state of the user who owns it. */
class ReadingApiKeyOwner(
    val key: ReadingApiKey,
    val user: User,
) {
    override fun toString(): String = "ReadingApiKeyOwner(${key.id}, ${user.id})"
}
