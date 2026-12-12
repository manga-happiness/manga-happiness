package app.mangahappiness.infrastructure.runtime.channel

import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** Listener that records everything a channel delivers, for assertions after [awaitEnd]. */
class RecordingListener : ProcessChannelListener {
    val messages = CopyOnWriteArrayList<ProcessMessage>()
    val violations = CopyOnWriteArrayList<Pair<String, List<ProcessContractViolation>>>()
    val ends = CopyOnWriteArrayList<ProcessChannelEndReason>()
    private val ended = CountDownLatch(1)

    override fun onMessage(message: ProcessMessage) {
        messages += message
    }

    override fun onViolation(
        type: String,
        violations: List<ProcessContractViolation>,
    ) {
        this.violations += type to violations
    }

    override fun onEnd(reason: ProcessChannelEndReason) {
        ends += reason
        ended.countDown()
    }

    fun awaitEnd(seconds: Long = 10): ProcessChannelEndReason {
        check(ended.await(seconds, TimeUnit.SECONDS)) { "channel did not end" }
        return ends.first()
    }
}
