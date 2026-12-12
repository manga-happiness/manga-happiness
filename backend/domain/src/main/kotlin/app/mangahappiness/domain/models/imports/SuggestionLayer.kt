package app.mangahappiness.domain.models.imports

/** Where the analysis found what identifies or suggests an item, in the order it tries them. */
enum class SuggestionLayer {
    /** A Manga Happiness manifest with the chapter identity and valid checksums. */
    MANIFEST,

    /** `Series` and `Number` of a `ComicInfo.xml`. */
    COMIC_INFO,

    /** The `<Source (LANG)>/<Title>/<chapter>` layout of Mihon downloads. */
    MIHON,

    /** The name of the archive or folder. */
    NAME,
}
