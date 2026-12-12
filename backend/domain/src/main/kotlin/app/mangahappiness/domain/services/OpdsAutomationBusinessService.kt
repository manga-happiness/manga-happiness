package app.mangahappiness.domain.services

import app.mangahappiness.domain.models.apikey.OpdsAutomation
import app.mangahappiness.domain.models.user.UserRole

/**
 * Which OPDS automations a key owner may choose and which of the chosen ones apply now. Readahead
 * downloads need a curator; the automatic removal is open to every role (its own rules decide whom
 * it covers); each tracker item needs a current connection of the owner. Chosen items the role or the
 * connections no longer allow are ignored, never dropped, so they apply again when allowed.
 */
object OpdsAutomationBusinessService {
    /** The items offered to [role] with the owner's [connections] (ids), in display order. */
    fun offered(
        role: UserRole,
        connections: List<String>,
    ): List<OpdsAutomation> =
        buildList {
            if (role.includes(UserRole.CURATOR)) add(OpdsAutomation.Readahead)
            add(OpdsAutomation.Removal)
            connections.forEach { add(OpdsAutomation.Tracker(it)) }
        }

    /** The chosen items that apply now for [role] and [connections]. */
    fun effective(
        chosen: Set<OpdsAutomation>,
        role: UserRole,
        connections: List<String>,
    ): Set<OpdsAutomation> = chosen.intersect(offered(role, connections).toSet())

    /** The tracker connections among [automations], by id. */
    fun trackerConnections(automations: Set<OpdsAutomation>): Set<String> =
        automations.filterIsInstance<OpdsAutomation.Tracker>().mapTo(linkedSetOf()) { it.connectionId }
}
