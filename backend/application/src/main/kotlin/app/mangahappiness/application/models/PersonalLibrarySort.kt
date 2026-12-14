package app.mangahappiness.application.models

enum class PersonalLibrarySort(
    val parameter: String,
) {
    LATEST_RELEASE("latest-release"),
    TITLE_ASC("title-asc"),
    TITLE_DESC("title-desc"),
}
