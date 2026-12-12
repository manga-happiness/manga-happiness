package app.mangahappiness.infrastructure.storage

import app.mangahappiness.application.models.Reading
import app.mangahappiness.application.stores.ReadingStore

/**
 * Readings, their verifications and pending operations, in memory only and bounded: entries expire
 * after their TTL without use, the oldest are dropped beyond [capacity], and a restart loses them all.
 */
class MemoryReadingStore(
    private val now: () -> Long = System::currentTimeMillis,
    private val capacity: Int = 4096,
) : ReadingStore {
    private class Timed<T>(
        val value: T,
        var expiresAt: Long,
    )

    private val lock = Any()
    private val readings = bounded<Timed<Reading>>()
    private val verifications = bounded<Timed<String>>()
    private val pending = bounded<Timed<String>>()

    override fun save(
        reading: Reading,
        ttlMillis: Long,
    ) {
        synchronized(lock) {
            purge()
            readings[reading.id] = Timed(reading, now() + ttlMillis)
        }
    }

    override fun reading(
        id: String,
        userId: String,
        ttlMillis: Long,
    ): Reading? =
        synchronized(lock) {
            purge()
            val entry = readings[id]?.takeIf { it.value.userId == userId } ?: return null
            entry.expiresAt = now() + ttlMillis
            entry.value
        }

    override fun rememberVerification(
        userId: String,
        verificationId: String,
        ttlMillis: Long,
    ) {
        synchronized(lock) {
            purge()
            verifications["$userId\u0000$verificationId"] = Timed(verificationId, now() + ttlMillis)
        }
    }

    override fun ownsVerification(
        userId: String,
        verificationId: String,
    ): Boolean =
        synchronized(lock) {
            purge()
            verifications.containsKey("$userId\u0000$verificationId")
        }

    override fun pendingOperation(key: String): String? =
        synchronized(lock) {
            purge()
            pending[key]?.value
        }

    override fun savePendingOperation(
        key: String,
        operationId: String,
        ttlMillis: Long,
    ) {
        synchronized(lock) {
            purge()
            pending[key] = Timed(operationId, now() + ttlMillis)
        }
    }

    override fun clearPendingOperation(
        key: String,
        operationId: String,
    ) {
        synchronized(lock) {
            if (pending[key]?.value == operationId) pending.remove(key)
        }
    }

    private fun purge() {
        val current = now()
        readings.values.removeIf { it.expiresAt <= current }
        verifications.values.removeIf { it.expiresAt <= current }
        pending.values.removeIf { it.expiresAt <= current }
    }

    private fun <T> bounded(): MutableMap<String, T> =
        object : LinkedHashMap<String, T>(16, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, T>?) = size > capacity
        }
}
