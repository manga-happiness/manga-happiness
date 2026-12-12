package app.mangahappiness.infrastructure.runtime.client

/** Who waits for an operation, as the contract names it. */
enum class RunnerWait(
    val wire: String,
) {
    /** A user waits on screen: bounded, served first, its images go through a memory/overflow buffer. */
    INTERACTIVE("interactive"),

    /** Asynchronous work (downloads, chapter checks): its images are written straight to staging. */
    BACKGROUND("background"),
}
