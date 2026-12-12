package app.mangahappiness.infrastructure.security

import app.mangahappiness.application.PasswordHasher
import org.bouncycastle.crypto.generators.Argon2BytesGenerator
import org.bouncycastle.crypto.params.Argon2Parameters
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import java.util.concurrent.Semaphore

/**
 * Argon2id in PHC format (`$argon2id$v=19$m=19456,t=2,p=1$salt$hash`), with a random 16-byte salt
 * per password. The whole password counts (no pre-hash). At most [concurrency] computations run at
 * once, so concurrent sign-ins cannot exhaust a small heap with 19 MiB each. Backup keys
 * ([deriveKey]) use the same limiter but take every permit, so their larger memory cost never adds
 * up with password hashes or another derivation.
 */
class Argon2PasswordHasher internal constructor(
    private val memoryKib: Int,
    private val iterations: Int,
    private val parallelism: Int,
    concurrency: Int,
    private val random: SecureRandom,
    /** Runs while a computation holds its permit; tests use it to observe the limit. */
    private val onCompute: () -> Unit,
) : PasswordHasher {
    constructor() : this(MEMORY_KIB, ITERATIONS, PARALLELISM, CONCURRENCY, SecureRandom(), {})

    private val concurrency = concurrency
    private val permits = Semaphore(concurrency, true)

    /**
     * An Argon2id key of [length] bytes for [password] and [salt], computed alone: it waits for every
     * running hash or derivation to finish and blocks new ones while it runs. Parameters beyond the
     * bounds a reduced heap supports are refused with [IllegalArgumentException] before allocating.
     */
    fun deriveKey(
        password: String,
        salt: ByteArray,
        memoryKib: Int,
        iterations: Int,
        parallelism: Int,
        length: Int,
    ): ByteArray {
        require(memoryKib in MIN_KEY_MEMORY_KIB..MAX_KEY_MEMORY_KIB && iterations in 1..MAX_ITERATIONS && parallelism in 1..MAX_PARALLELISM)
        require(salt.size >= SALT_BYTES && length in 16..64)
        permits.acquire(concurrency)
        try {
            onCompute()
            return generate(password, salt, memoryKib, iterations, parallelism, length)
        } finally {
            permits.release(concurrency)
        }
    }

    override fun hash(password: String): String {
        val salt = ByteArray(SALT_BYTES).also(random::nextBytes)
        val hash = compute(password, salt, memoryKib, iterations, parallelism, HASH_BYTES)
        return "\$argon2id\$v=$VERSION\$m=$memoryKib,t=$iterations,p=$parallelism\$${encode(salt)}\$${encode(hash)}"
    }

    override fun matches(
        password: String,
        hash: String,
    ): Boolean {
        val stored = parse(hash) ?: return false
        val computed = compute(password, stored.salt, stored.memoryKib, stored.iterations, stored.parallelism, stored.hash.size)
        return MessageDigest.isEqual(computed, stored.hash)
    }

    private fun compute(
        password: String,
        salt: ByteArray,
        memory: Int,
        rounds: Int,
        lanes: Int,
        length: Int,
    ): ByteArray {
        permits.acquire()
        try {
            onCompute()
            return generate(password, salt, memory, rounds, lanes, length)
        } finally {
            permits.release()
        }
    }

    private fun generate(
        password: String,
        salt: ByteArray,
        memory: Int,
        rounds: Int,
        lanes: Int,
        length: Int,
    ): ByteArray {
        val generator = Argon2BytesGenerator()
        generator.init(
            Argon2Parameters
                .Builder(Argon2Parameters.ARGON2_id)
                .withVersion(Argon2Parameters.ARGON2_VERSION_13)
                .withMemoryAsKB(memory)
                .withIterations(rounds)
                .withParallelism(lanes)
                .withSalt(salt)
                .build(),
        )
        return ByteArray(length).also { generator.generateBytes(password.toByteArray(Charsets.UTF_8), it) }
    }

    private class Stored(
        val memoryKib: Int,
        val iterations: Int,
        val parallelism: Int,
        val salt: ByteArray,
        val hash: ByteArray,
    )

    /** Parses a hash this class wrote; parameters outside sane bounds are refused rather than computed. */
    private fun parse(value: String): Stored? {
        val parts = value.split('$')
        if (parts.size != 6 || parts[0].isNotEmpty() || parts[1] != "argon2id" || parts[2] != "v=$VERSION") return null
        val parameters =
            parts[3].split(',').associate { entry ->
                val pair = entry.split('=', limit = 2)
                if (pair.size != 2) return null
                pair[0] to (pair[1].toIntOrNull() ?: return null)
            }
        val memory = parameters["m"]?.takeIf { it in 8..MAX_MEMORY_KIB } ?: return null
        val rounds = parameters["t"]?.takeIf { it in 1..MAX_ITERATIONS } ?: return null
        val lanes = parameters["p"]?.takeIf { it in 1..MAX_PARALLELISM } ?: return null
        val salt = decode(parts[4])?.takeIf { it.size >= 8 } ?: return null
        val hash = decode(parts[5])?.takeIf { it.size in 16..64 } ?: return null
        return Stored(memory, rounds, lanes, salt, hash)
    }

    private fun encode(bytes: ByteArray): String = Base64.getEncoder().withoutPadding().encodeToString(bytes)

    private fun decode(text: String): ByteArray? =
        try {
            Base64.getDecoder().decode(text)
        } catch (_: IllegalArgumentException) {
            null
        }

    internal companion object {
        const val MEMORY_KIB = 19_456
        const val ITERATIONS = 2
        const val PARALLELISM = 1
        const val CONCURRENCY = 2
        const val SALT_BYTES = 16
        const val HASH_BYTES = 32
        const val VERSION = 19
        const val MAX_MEMORY_KIB = 262_144
        const val MAX_ITERATIONS = 10
        const val MAX_PARALLELISM = 4

        /** Backup key memory bounds: at least 8 MiB, at most what the 128 MiB Compose heap can hold. */
        const val MIN_KEY_MEMORY_KIB = 8_192
        const val MAX_KEY_MEMORY_KIB = 98_304
    }
}
