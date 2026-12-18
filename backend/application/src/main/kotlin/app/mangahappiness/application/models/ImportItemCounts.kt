package app.mangahappiness.application.models

import app.mangahappiness.domain.models.imports.ImportOutcome

/**
 * The items of one import session as lists show them: how many it has, how many are marked to be
 * imported (valid ones only), how many of those already have a result, the results by outcome, the
 * typed reasons of each outcome with their counts ([reasons]) and the library works its marked items
 * go into.
 */
data class ImportItemCounts(
    val items: Int = 0,
    val marked: Int = 0,
    val handled: Int = 0,
    val outcomes: Map<ImportOutcome, Int> = emptyMap(),
    val reasons: Map<ImportOutcome, Map<String, Int>> = emptyMap(),
    val libraryIds: List<String> = emptyList(),
)
