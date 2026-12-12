package app.mangahappiness.server.routes.opds

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** The fixed OPDS labels exist in both languages with the same parameters, and the language follows the owner, then the client. */
class OpdsMessagesTest {
    private val parameter = Regex("""\{([A-Za-z]+)}""")

    @Test
    fun `both catalogs have the same keys and parameters, without blank labels`() {
        val portuguese = OpdsMessages.catalog(OpdsMessages.PORTUGUESE)
        val english = OpdsMessages.catalog(OpdsMessages.ENGLISH)
        assertEquals(english.keys, portuguese.keys)
        english.forEach { (key, value) ->
            assertTrue(value.isNotBlank() && portuguese.getValue(key).isNotBlank(), key)
            assertEquals(parameters(value), parameters(portuguese.getValue(key)), key)
        }
    }

    @Test
    fun `a manual preference wins, auto follows the client and anything else is English`() {
        assertEquals("pt-br", OpdsMessages.language("pt-br", "en-US"))
        assertEquals("en-us", OpdsMessages.language("en-us", "pt-BR"))
        assertEquals("pt-br", OpdsMessages.language("auto", "fr-FR;q=0.9, pt;q=0.8"))
        assertEquals("en-us", OpdsMessages.language("auto", "fr-FR, de"))
        assertEquals("en-us", OpdsMessages.language("auto", null))
        assertEquals("en-us", OpdsMessages.language("auto", "not a header;;"))
        assertEquals("Página 2 de 9", OpdsMessages.text("pt-br", "chapter.progress", "page" to 2, "count" to 9))
    }

    private fun parameters(text: String) = parameter.findAll(text).map { it.groupValues[1] }.toSet()
}
