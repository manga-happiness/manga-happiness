package app.mangahappiness.domain.models.source.lifecycle

enum class SourceUpdateRejection {
    ORIGIN_CONFLICT,
    VERSION_NOT_NEWER,
}
