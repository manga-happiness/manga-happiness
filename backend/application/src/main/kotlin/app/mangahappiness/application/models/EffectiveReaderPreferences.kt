package app.mangahappiness.application.models

import app.mangahappiness.domain.models.reader.ReaderOptions

/** The options a work opens with and whether they are that work's own customization. */
data class EffectiveReaderPreferences(
    val options: ReaderOptions,
    val customized: Boolean,
)
