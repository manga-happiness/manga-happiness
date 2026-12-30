package app.mangahappiness.infrastructure.runtime.channel

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject

/**
 * What each contract level added to messages that already existed. A field a level adds never travels
 * at an earlier level: whoever writes there drops it, stored chapter references included, and never
 * asks for a method that level lacks.
 */
object ContractLevels {
    /** Chapter thumbnails (`thumbnailUrl`, `getChapterThumbnail`), automatic browsers and `browserAutomation`. */
    const val LEVEL_1_2 = "1.2"

    /** The language a solver's browser opens in (`language` of `open-browser`). */
    const val LEVEL_1_3 = "1.3"

    /**
     * Several challenge solvers (`exclude` of `need-solver`, `solver` of its answers, `endpoint` of `solve`) and pages
     * delivered by one of them (`need-page`, `page-ready`, `deliver-page`, `pageDeliverySources`).
     */
    const val LEVEL_1_4 = "1.4"

    /**
     * Automatic browsers of a challenge solver, in which a source passes a check of its site (`siteCheck` of
     * `open-browser`, `solver` and `userAgent` of its answers, the `pass` action and `service` of the solver's browser).
     */
    const val LEVEL_1_5 = "1.5"

    /** Methods a level added after `1.0`, by the level that added them. */
    private val METHOD_LEVELS = mapOf("getChapterThumbnail" to LEVEL_1_2)

    fun atLeast(
        level: String,
        minimum: String,
    ): Boolean = ProcessContract.levelOrder(level) >= ProcessContract.levelOrder(minimum)

    /** Whether [level] declares [method]. */
    fun declaresMethod(
        level: String,
        method: String,
    ): Boolean = METHOD_LEVELS[method]?.let { atLeast(level, it) } ?: true

    /**
     * The input of an operation as [level] knows it: before 1.2 its chapters (`chapter`, `chapters` and
     * the chapters of upstream identity works) lose `thumbnailUrl`. Source metadata is never touched.
     */
    fun input(
        input: JsonElement,
        level: String,
    ): JsonElement {
        if (atLeast(level, LEVEL_1_2) || input !is JsonObject) return input
        return JsonObject(
            input.mapValues { (key, value) ->
                when (key) {
                    "chapter" -> chapter(value)
                    "chapters" -> chapters(value)
                    "works" -> (value as? JsonArray)?.let { works -> JsonArray(works.map(::work)) } ?: value
                    else -> value
                }
            },
        )
    }

    /** A revision manifest as [level] knows it: before 1.2 no source declares `browserAutomation`. */
    fun manifest(
        manifest: JsonObject,
        level: String,
    ): JsonObject {
        val capabilities = manifest["capabilities"] as? JsonObject
        if (atLeast(level, LEVEL_1_2) || capabilities == null || "browserAutomation" !in capabilities) return manifest
        return JsonObject(manifest + ("capabilities" to JsonObject(capabilities - "browserAutomation")))
    }

    /** A solver browser session as [level] knows it: before 1.3 it names no `language`. */
    fun browserSession(
        session: JsonObject,
        level: String,
    ): JsonObject = if (atLeast(level, LEVEL_1_3)) session else JsonObject(session - "language")

    private fun work(value: JsonElement): JsonElement =
        (value as? JsonObject)?.let { work -> work["chapters"]?.let { JsonObject(work + ("chapters" to chapters(it))) } } ?: value

    private fun chapters(value: JsonElement): JsonElement = (value as? JsonArray)?.let { list -> JsonArray(list.map(::chapter)) } ?: value

    private fun chapter(value: JsonElement): JsonElement = (value as? JsonObject)?.let { JsonObject(it - "thumbnailUrl") } ?: value
}
