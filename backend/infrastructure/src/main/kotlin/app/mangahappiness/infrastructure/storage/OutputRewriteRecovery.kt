package app.mangahappiness.infrastructure.storage

/**
 * What the startup recovery of interrupted output rewrites did: swaps and container conversions
 * [completed] (the new output put in place, or kept as the record names it while the original is
 * deleted) or [undone] (the original put back, or kept as the record names it while the new output
 * is deleted), work folders [discarded] (leftovers, or the outputs of a chapter deleted meanwhile),
 * and work folders [kept] untouched because they could not be settled safely, by downloaded chapter
 * id with a code.
 */
data class OutputRewriteRecovery(
    val completed: Int,
    val undone: Int,
    val discarded: Int,
    val kept: Map<String, String>,
)
