package app.mangahappiness.server.routes.opds

import java.io.InputStreamReader
import java.util.Locale
import java.util.Properties

/**
 * The fixed labels of the OPDS feeds in `pt-br` and `en-us`, the only interface text the server
 * translates, because OPDS clients never pass through Angular. The language is the key owner's
 * preference; with `auto` it is the first `Accept-Language` range that names Portuguese or English,
 * else `en-us`. A key missing from a catalog falls back to `en-us`.
 */
internal object OpdsMessages {
    const val PORTUGUESE = "pt-br"
    const val ENGLISH = "en-us"
    val LANGUAGES = listOf(PORTUGUESE, ENGLISH)

    private val catalogs: Map<String, Map<String, String>> = LANGUAGES.associateWith(::load)

    /** The catalog of [language] as loaded, for the equivalence check. */
    fun catalog(language: String): Map<String, String> = catalogs.getValue(language)

    /** The language of the feeds for an owner preferring [preference] with a client sending [acceptLanguage]. */
    fun language(
        preference: String,
        acceptLanguage: String?,
    ): String {
        if (preference in LANGUAGES) return preference
        val ranges = runCatching { Locale.LanguageRange.parse(acceptLanguage.orEmpty()) }.getOrDefault(emptyList())
        for (range in ranges) {
            if (range.weight <= 0.0) continue
            val tag = range.range.lowercase(Locale.ROOT)
            if (tag == "pt" || tag.startsWith("pt-")) return PORTUGUESE
            if (tag == "en" || tag.startsWith("en-")) return ENGLISH
        }
        return ENGLISH
    }

    /** The label [key] in [language] with each `{name}` replaced by its value in [parameters]. */
    fun text(
        language: String,
        key: String,
        vararg parameters: Pair<String, Any>,
    ): String {
        val template = catalogs[language]?.get(key) ?: catalogs.getValue(ENGLISH)[key] ?: error("Unknown OPDS label $key")
        return parameters.fold(template) { text, (name, value) -> text.replace("{$name}", value.toString()) }
    }

    private fun load(language: String): Map<String, String> {
        val resource = "/opds/opds-messages_$language.properties"
        val stream = OpdsMessages::class.java.getResourceAsStream(resource) ?: error("Missing $resource")
        val properties = Properties()
        stream.use { InputStreamReader(it, Charsets.UTF_8).use(properties::load) }
        return properties.stringPropertyNames().associateWith(properties::getProperty)
    }
}
