/*
 * Name recognition adapted from Komikku's ChapterRecognition
 * (https://github.com/komikku-app/komikku/blob/290267dd4c99f5b46812240fb0e4bc6b3ee8c562/domain/src/main/java/tachiyomi/domain/chapter/service/ChapterRecognition.kt),
 * Copyright Komikku and Tachiyomi contributors, Apache License 2.0
 * (LICENSES/Komikku-Apache-2.0.txt).
 *
 * Modified for Manga Happiness: exact BigDecimal values instead of Double, comma or dot as the
 * decimal separator for numbers informed by the source, negative and sentinel numbers treated as
 * absent, Portuguese chapter and volume prefixes ("cap.", "capítulo", "vol.", "tomo") and a bounded
 * number of digits.
 */
package app.mangahappiness.domain.models.catalog

import java.math.BigDecimal
import java.util.Locale

/**
 * The canonical number of a chapter: a non-negative decimal without non-significant zeros, with at
 * most [MAX_DIGITS] integer and [MAX_DIGITS] fractional digits. It is the only interpretation of a
 * chapter number in the application; the number informed by the source stays the one displayed.
 */
class ChapterNumber private constructor(
    val value: BigDecimal,
) : Comparable<ChapterNumber> {
    /** The canonical text, such as `10.5` or `12`. */
    val text: String get() = value.toPlainString()

    /** The integer part, used by aggregated tracker counters. */
    val whole: Long get() = value.toBigInteger().toLong()

    val isWhole: Boolean get() = value.scale() <= 0

    override fun compareTo(other: ChapterNumber): Int = value.compareTo(other.value)

    override fun equals(other: Any?): Boolean = other is ChapterNumber && other.value.compareTo(value) == 0

    override fun hashCode(): Int = value.hashCode()

    override fun toString(): String = text

    companion object {
        const val MAX_DIGITS = 9

        private val plain = Regex("""\d{1,$MAX_DIGITS}(?:[.,]\d{1,$MAX_DIGITS})?""")
        private const val NUMBER_PATTERN = """([0-9]+)(\.[0-9]+)?(\.?[a-z]+)?"""

        /** `ch. 4`, `cap 4`, `capítulo 4`, `chapter 4`. */
        private val basic = Regex("""(?:\bch|\bcap|\bchapter|\bcapitulo|\bcapítulo|\bep|\bepisodio|\bepisódio)\.? *$NUMBER_PATTERN""")
        private val number = Regex(NUMBER_PATTERN)

        /** Volume, season and version tags: `vol. 3`, `v2`, `tomo 4`, `season 2`, `temporada 1`. */
        private val unwanted =
            Regex("""\b(?:v|ver|vol|version|volume|season|s|t|tomo|temporada)[^a-z0-9]? *[0-9]+""")
        private val unwantedWhiteSpace = Regex("""\s(?=extra|special|especial|omake)""")

        /** A number informed by the source, when it is a plain non-negative decimal. */
        fun ofSource(raw: String?): ChapterNumber? {
            val trimmed = raw?.trim() ?: return null
            if (!plain.matches(trimmed)) return null
            return of(BigDecimal(trimmed.replace(',', '.')))
        }

        /**
         * The canonical number from the number informed by the source or, failing that, recognized
         * from the chapter [name] after removing the work [title].
         */
        fun recognize(
            raw: String?,
            name: String,
            title: String? = null,
        ): ChapterNumber? = ofSource(raw) ?: fromName(name, title)

        /** The canonical number of [chapter]. */
        fun of(chapter: Chapter): ChapterNumber? = chapter.canonicalNumber ?: recognize(chapter.number, chapter.name)

        /** Parses canonical text written by [text], or null when it is not canonical. */
        fun parseCanonical(text: String?): ChapterNumber? = text?.let(::ofSource)

        private fun of(value: BigDecimal): ChapterNumber? {
            if (value.signum() < 0) return null
            val normalized = value.stripTrailingZeros().let { if (it.scale() < 0) it.setScale(0) else it }
            val integerDigits = normalized.precision() - normalized.scale()
            if (integerDigits > MAX_DIGITS || normalized.scale() > MAX_DIGITS) return null
            return ChapterNumber(normalized)
        }

        private fun fromName(
            name: String,
            title: String?,
        ): ChapterNumber? {
            var clean = name.lowercase(Locale.ROOT)
            if (!title.isNullOrBlank()) clean = clean.replace(title.lowercase(Locale.ROOT), "")
            clean =
                clean
                    .trim()
                    .replace(',', '.')
                    .replace('-', ' ')
                    .replace(unwantedWhiteSpace, "")
            val matches = number.findAll(clean).toList()
            if (matches.isEmpty()) return null
            if (matches.size > 1) {
                val withoutTags = unwanted.replace(clean, "")
                basic.find(withoutTags)?.let { return fromMatch(it) }
                number.find(withoutTags)?.let { return fromMatch(it) }
            }
            return fromMatch(matches.first())
        }

        private fun fromMatch(match: MatchResult): ChapterNumber? {
            val initial = match.groups[1]?.value ?: return null
            if (initial.length > MAX_DIGITS) return null
            val decimal = match.groups[2]?.value
            val alpha = match.groups[3]?.value
            val base = BigDecimal(initial)
            if (!decimal.isNullOrEmpty()) {
                val fraction = decimal.removePrefix(".")
                if (fraction.length > MAX_DIGITS) return null
                return of(BigDecimal("$initial.$fraction"))
            }
            return of(base + suffix(alpha))
        }

        private fun suffix(alpha: String?): BigDecimal {
            if (alpha.isNullOrEmpty()) return BigDecimal.ZERO
            if (alpha.contains("extra")) return BigDecimal("0.99")
            if (alpha.contains("omake")) return BigDecimal("0.98")
            if (alpha.contains("special") || alpha.contains("especial")) return BigDecimal("0.97")
            val trimmed = alpha.trimStart('.')
            if (trimmed.length == 1) {
                val position = trimmed[0].code - ('a'.code - 1)
                if (position in 1..9) return BigDecimal.valueOf(position.toLong(), 1)
            }
            return BigDecimal.ZERO
        }
    }
}
