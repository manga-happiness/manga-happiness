package app.mangahappiness.application.services

import app.mangahappiness.application.AccountFailure
import java.util.concurrent.ConcurrentHashMap

/**
 * In-memory sign-in throttling keyed by lower-cased username and by client address. After
 * [FREE_FAILURES] consecutive failures each further failure blocks the key for an exponentially
 * growing delay capped at [MAX_DELAY_MS]; attempts while blocked fail with `TOO_MANY_ATTEMPTS`
 * without being evaluated. A successful sign-in resets both keys. A restart clears every key,
 * which an attacker cannot trigger remotely.
 */
class LoginThrottle(
    private val clock: () -> Long = System::currentTimeMillis,
) {
    private class Entry(
        val failures: Int,
        val blockedUntil: Long,
        val lastFailure: Long,
    )

    private val entries = ConcurrentHashMap<String, Entry>()

    /** Fails with `TOO_MANY_ATTEMPTS` and the remaining wait while either key is blocked. */
    fun check(
        username: String,
        client: String,
    ) {
        val now = clock()
        val wait = keys(username, client).maxOf { key -> entries[key]?.let { it.blockedUntil - now } ?: 0 }
        if (wait > 0) throw AccountFailure(AccountFailure.TOO_MANY_ATTEMPTS, retryAfterSeconds = (wait + 999) / 1000)
    }

    fun failed(
        username: String,
        client: String,
    ) {
        val now = clock()
        keys(username, client).forEach { key ->
            entries.compute(key) { _, previous ->
                val consecutive = previous?.takeIf { now - it.lastFailure < FORGET_AFTER_MS }?.failures ?: 0
                val failures = consecutive + 1
                Entry(failures, now + delay(failures), now)
            }
        }
        if (entries.size > MAX_KEYS) entries.entries.removeIf { now - it.value.lastFailure >= FORGET_AFTER_MS }
    }

    fun succeeded(
        username: String,
        client: String,
    ) {
        keys(username, client).forEach(entries::remove)
    }

    private fun keys(
        username: String,
        client: String,
    ) = listOf("user:$username", "client:$client")

    companion object {
        const val FREE_FAILURES = 5
        const val BASE_DELAY_MS = 1_000L
        const val MAX_DELAY_MS = 5 * 60 * 1_000L

        /** Failures older than this no longer count as consecutive. */
        const val FORGET_AFTER_MS = 3 * MAX_DELAY_MS
        private const val MAX_KEYS = 10_000

        fun delay(failures: Int): Long =
            if (failures < FREE_FAILURES) 0 else minOf(MAX_DELAY_MS, BASE_DELAY_MS shl minOf(failures - FREE_FAILURES, 20))
    }
}
