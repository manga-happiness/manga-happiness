package app.mangahappiness.application.services

import app.mangahappiness.application.AccountFailure
import java.util.concurrent.Semaphore

/**
 * Bounds the sign-in password checks of browsers no account knows: at most one of them runs at a
 * time, so one verification slot always stays free for known devices, and at most [waiting] more wait
 * for it. An attempt beyond that is refused at once with `TOO_MANY_ATTEMPTS`, without checking the
 * password, so a flood of sign-ins never builds an unbounded queue of slow hashes.
 */
class PasswordCheckGate(
    waiting: Int = WAITING,
) {
    private val admitted = Semaphore(waiting + 1)
    private val running = Semaphore(1, true)

    fun <T> check(
        knownDevice: Boolean,
        verification: () -> T,
    ): T {
        if (knownDevice) return verification()
        if (!admitted.tryAcquire()) throw AccountFailure(AccountFailure.TOO_MANY_ATTEMPTS, retryAfterSeconds = RETRY_SECONDS)
        try {
            running.acquire()
            try {
                return verification()
            } finally {
                running.release()
            }
        } finally {
            admitted.release()
        }
    }

    companion object {
        const val WAITING = 16
        const val RETRY_SECONDS = 5L
    }
}
