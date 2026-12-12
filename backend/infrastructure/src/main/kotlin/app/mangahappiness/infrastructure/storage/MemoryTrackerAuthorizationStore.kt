package app.mangahappiness.infrastructure.storage

import app.mangahappiness.application.models.TrackerAuthorization
import app.mangahappiness.application.stores.TrackerAuthorizationStore
import java.util.concurrent.ConcurrentHashMap

/**
 * Pending OAuth authorizations in memory: a restart ends them and the user starts again. Expired
 * ones are dropped on every write, and at most [capacity] are kept.
 */
class MemoryTrackerAuthorizationStore(
    private val now: () -> Long = System::currentTimeMillis,
    private val capacity: Int = 1024,
) : TrackerAuthorizationStore {
    private val pending = ConcurrentHashMap<String, TrackerAuthorization>()

    override fun save(authorization: TrackerAuthorization) {
        val time = now()
        pending.values.removeIf { it.expiresAt <= time }
        if (pending.size >= capacity) pending.values.minByOrNull { it.expiresAt }?.let { pending.remove(it.state) }
        pending[authorization.state] = authorization
    }

    override fun take(state: String): TrackerAuthorization? = pending.remove(state)
}
