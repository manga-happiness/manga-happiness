package app.mangahappiness.application.models

data class LanguagePreference(
    val language: String,
) {
    init {
        require(language in setOf("auto", "pt-br", "en-us")) { "Unsupported interface language" }
    }
}
