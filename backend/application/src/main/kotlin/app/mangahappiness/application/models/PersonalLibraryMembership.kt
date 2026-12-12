package app.mangahappiness.application.models

data class PersonalLibraryMembership(
    val included: Boolean,
    val categoryIds: Set<String>,
)
