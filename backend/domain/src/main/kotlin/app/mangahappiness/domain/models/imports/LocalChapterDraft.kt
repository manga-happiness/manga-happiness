package app.mangahappiness.domain.models.imports

/**
 * The local chapter an import item creates in its work when the source lists no chapter for it:
 * the [number] as it is displayed (null when it has none) and its [name]. Both start from what the
 * analysis recognized and the user may change them.
 */
data class LocalChapterDraft(
    val number: String?,
    val name: String,
) {
    init {
        require(name.isNotBlank() && name.length <= MAX_NAME) { "A local chapter has a name of up to $MAX_NAME characters" }
        require(number == null || (number.isNotBlank() && number.length <= MAX_NUMBER)) { "A local chapter number is short text" }
    }

    companion object {
        const val MAX_NAME = 512
        const val MAX_NUMBER = 32
    }
}
