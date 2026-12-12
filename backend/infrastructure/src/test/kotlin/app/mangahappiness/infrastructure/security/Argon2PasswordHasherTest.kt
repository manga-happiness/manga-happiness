package app.mangahappiness.infrastructure.security

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.Timeout
import java.security.SecureRandom
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

@Timeout(60)
class Argon2PasswordHasherTest {
    /** Cheap parameters keep the behavior tests fast; the default ones are checked by their format. */
    private fun fast(
        concurrency: Int = 2,
        onCompute: () -> Unit = {},
    ) = Argon2PasswordHasher(64, 1, 1, concurrency, SecureRandom(), onCompute)

    @Test
    fun `hashes are salted Argon2id in PHC format with the OWASP parameters`() {
        val hasher = Argon2PasswordHasher()
        val hash = hasher.hash("123456")
        assertTrue(
            Regex("""^\${'$'}argon2id\${'$'}v=19\${'$'}m=19456,t=2,p=1\${'$'}[A-Za-z0-9+/]{22}\${'$'}[A-Za-z0-9+/]{43}$""").matches(hash),
            hash,
        )
        assertNotEquals(hash, hasher.hash("123456"))
        assertTrue(hasher.matches("123456", hash))
        assertFalse(hasher.matches("1234567", hash))
    }

    @Test
    fun `every one of 256 characters counts`() {
        val hasher = fast()
        val long = "p".repeat(255) + "1"
        val hash = hasher.hash(long)
        assertTrue(hasher.matches(long, hash))
        assertFalse(hasher.matches("p".repeat(255) + "2", hash))
    }

    @Test
    fun `hashes of other formats or out of bounds parameters never match`() {
        val hasher = fast()
        val valid = hasher.hash("secret")
        listOf(
            "",
            "\$2a\$12\$abcdefghijklmnopqrstuv",
            valid.replace("argon2id", "argon2i"),
            valid.replace("m=64", "m=99999999"),
            valid.replace("t=1", "t=0"),
            valid.dropLast(10),
            "$valid\$extra",
        ).forEach { assertFalse(hasher.matches("secret", it), it) }
    }

    @Test
    fun `a third concurrent computation waits for a permit`() {
        val entered = AtomicInteger()
        val twoInside = CountDownLatch(2)
        val release = CountDownLatch(1)
        val hasher =
            fast(concurrency = 2) {
                entered.incrementAndGet()
                twoInside.countDown()
                release.await(30, TimeUnit.SECONDS)
            }
        val pool = Executors.newFixedThreadPool(3)
        try {
            val results = (1..3).map { pool.submit<String> { hasher.hash("password-$it") } }
            assertTrue(twoInside.await(10, TimeUnit.SECONDS))
            Thread.sleep(200)
            assertEquals(2, entered.get(), "only two computations hold a permit")
            release.countDown()
            results.forEach { it.get(10, TimeUnit.SECONDS) }
            assertEquals(3, entered.get())
        } finally {
            release.countDown()
            pool.shutdownNow()
        }
    }
}
