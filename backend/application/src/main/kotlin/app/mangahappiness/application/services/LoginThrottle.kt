package app.mangahappiness.application.services

import app.mangahappiness.application.AccountFailure

/**
 * In-memory counts of failed sign-ins. Each attempt names its keys: the account, or instead the
 * known device it comes from, the client address, and the separate counts of second-factor codes
 * ([accountKey], [deviceKey], [clientKey], [secondFactorAccountKey], [secondFactorDeviceKey]).
 *
 * A key allows its free attempts; after them each failure blocks it for a delay that doubles from
 * [BASE_DELAY_MS] up to [MAX_DELAY_MS]. [begin] reserves the attempt on every key at once, counting
 * the attempts still in flight, so a burst never evaluates more than the free attempts, and past them
 * only one attempt at a time. Attempts refused this way fail with `TOO_MANY_ATTEMPTS` and the
 * remaining wait without being evaluated. A success clears the keys it used. A restart clears every
 * key, which an attacker cannot trigger remotely.
 */
class LoginThrottle(
    private val clock: () -> Long = System::currentTimeMillis,
) {
    /** One count: [free] failures before a delay; the name is never logged. */
    class Key(
        val name: String,
        val free: Int,
    ) {
        override fun toString(): String = "Key(redacted)"
    }

    /** A reserved attempt; exactly one of [succeeded] or [failed] ends it, [abandoned] when neither applies. */
    inner class Attempt internal constructor(
        private val keys: List<Key>,
    ) {
        private var open = true

        fun succeeded() = finish { keys.forEach { entries.remove(it.name) } }

        fun failed() =
            finish {
                val now = clock()
                keys.forEach { key ->
                    val entry = entries.getOrPut(key.name) { Entry() }
                    if (now - entry.lastFailure >= FORGET_AFTER_MS) entry.failures = 0
                    entry.failures += 1
                    entry.lastFailure = now
                    entry.blockedUntil = now + delay(entry.failures, key.free)
                }
                if (entries.size >
                    MAX_KEYS
                ) {
                    entries.entries.removeIf { now - it.value.lastFailure >= FORGET_AFTER_MS && it.value.inFlight == 0 }
                }
            }

        /** Ends the attempt without counting it, for a failure that says nothing about the credentials. */
        fun abandoned() = finish {}

        private fun finish(action: () -> Unit) =
            synchronized(entries) {
                if (!open) return@synchronized
                open = false
                keys.forEach { key -> entries[key.name]?.let { it.inFlight -= 1 } }
                action()
                keys.forEach { key -> entries[key.name]?.takeIf { it.failures == 0 && it.inFlight <= 0 }?.let { entries.remove(key.name) } }
            }
    }

    private class Entry {
        var failures = 0
        var inFlight = 0
        var blockedUntil = 0L
        var lastFailure = 0L
    }

    private val entries = HashMap<String, Entry>()

    /**
     * Reserves an attempt on every one of [keys], or fails with `TOO_MANY_ATTEMPTS` when any of them
     * is blocked or has its free attempts already in flight.
     */
    fun begin(keys: List<Key>): Attempt =
        synchronized(entries) {
            val now = clock()
            var wait = 0L
            var busy = false
            for (key in keys) {
                val entry = entries[key.name] ?: continue
                if (now - entry.lastFailure >= FORGET_AFTER_MS && entry.inFlight == 0) {
                    entries.remove(key.name)
                    continue
                }
                wait = maxOf(wait, entry.blockedUntil - now)
                if (entry.failures + entry.inFlight >= key.free && entry.inFlight > 0) busy = true
            }
            if (wait > 0 || busy) {
                throw AccountFailure(AccountFailure.TOO_MANY_ATTEMPTS, retryAfterSeconds = maxOf(1, (wait + 999) / 1000))
            }
            keys.forEach { key -> entries.getOrPut(key.name) { Entry() }.inFlight += 1 }
            Attempt(keys)
        }

    companion object {
        const val FREE_FAILURES = 5
        const val CLIENT_FREE_FAILURES = 20
        const val BASE_DELAY_MS = 1_000L
        const val MAX_DELAY_MS = 5 * 60 * 1_000L

        /** Failures older than this no longer count as consecutive. */
        const val FORGET_AFTER_MS = 3 * MAX_DELAY_MS
        private const val MAX_KEYS = 10_000

        fun accountKey(username: String) = Key("user:$username", FREE_FAILURES)

        fun deviceKey(
            deviceHash: String,
            userId: String,
        ) = Key("device:$deviceHash:$userId", FREE_FAILURES)

        fun clientKey(address: String) = Key("client:$address", CLIENT_FREE_FAILURES)

        fun secondFactorAccountKey(userId: String) = Key("second:user:$userId", FREE_FAILURES)

        fun secondFactorDeviceKey(
            deviceHash: String,
            userId: String,
        ) = Key("second:device:$deviceHash:$userId", FREE_FAILURES)

        /** The block after [failures] consecutive failures of a key with [free] free ones. */
        fun delay(
            failures: Int,
            free: Int = FREE_FAILURES,
        ): Long = if (failures < free) 0 else minOf(MAX_DELAY_MS, BASE_DELAY_MS shl minOf(failures - free, 20))
    }
}
