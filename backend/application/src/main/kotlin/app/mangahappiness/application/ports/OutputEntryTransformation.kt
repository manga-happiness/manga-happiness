package app.mangahappiness.application.ports

import app.mangahappiness.application.models.OutputRewriteDecision
import app.mangahappiness.application.models.OutputRewriteEntry
import java.nio.file.Path

/**
 * Decides, image by image and in manifest order, what an output rewrite does with each image of a
 * downloaded chapter's output.
 *
 * For every [entry], [input] is a private, readable copy of that image inside the rewrite's work
 * folder (never the served output; for a CBZ, the one entry extracted from the archive), and
 * [scratch] is an empty private folder on the same volume, emptied again after the call. A
 * replacement is written there (for example by `ImageEngine.render(input, scratch.resolve(…), …)`)
 * and returned as [OutputRewriteDecision.Replace]; returning [OutputRewriteDecision.Keep] leaves the
 * image as it is. The transformation never writes anywhere else, never changes [input], passes
 * [cancelled] to any long work and may throw to fail the whole rewrite, which then leaves the
 * original output untouched. It runs without the [DownloadedChapterGuard].
 */
fun interface OutputEntryTransformation {
    fun transform(
        entry: OutputRewriteEntry,
        input: Path,
        scratch: Path,
        cancelled: () -> Boolean,
    ): OutputRewriteDecision
}
