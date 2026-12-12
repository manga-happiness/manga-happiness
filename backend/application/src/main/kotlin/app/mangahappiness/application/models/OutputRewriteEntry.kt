package app.mangahappiness.application.models

/**
 * One image of an output being rewritten, as its manifest lists it: position [index] in `files`,
 * source [page], cut [part], file [name] (`NNNNNN__NNNNNN.<extension>`; the extension may not match
 * the real format), size and SHA-256 [checksum], and [count], how many images the output has (its
 * manifest's `outputFileCount`, every one of which the rewrite visits).
 */
data class OutputRewriteEntry(
    val index: Int,
    val page: Int,
    val part: Int,
    val name: String,
    val bytes: Long,
    val checksum: String,
    val count: Int,
) {
    /** The name without its extension (`NNNNNN__NNNNNN`), which a replacement keeps. */
    val stem: String get() = name.substringBeforeLast('.')
}
