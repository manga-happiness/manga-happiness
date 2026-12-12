package app.mangahappiness.application.models

import app.mangahappiness.domain.models.apikey.OpdsKeyOptions
import app.mangahappiness.domain.models.user.User

/**
 * The account a reading API or OPDS request authenticated as, through its key [keyId]; never a session.
 * [opds] holds the key's OPDS options, with only the automations that apply now.
 */
class ReadingClient(
    val user: User,
    val keyId: String,
    val opds: OpdsKeyOptions = OpdsKeyOptions(),
) {
    override fun toString(): String = "ReadingClient(${user.id}, $keyId)"
}
