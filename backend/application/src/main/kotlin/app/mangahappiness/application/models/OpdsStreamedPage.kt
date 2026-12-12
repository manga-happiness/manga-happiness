package app.mangahappiness.application.models

/**
 * One image of the OPDS page stream, ready to send: [content] as the OPDS rule serves it, and
 * [record], to call once it is ready, which records it as reading progress when the key allows.
 */
class OpdsStreamedPage(
    val content: ReaderImageContent,
    val record: () -> Unit,
)
