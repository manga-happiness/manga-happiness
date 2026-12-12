package app.mangahappiness.server.routes.web

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.nio.file.Files
import java.nio.file.Path

class SpaRoutesTest {
    private val frontend = Path.of("../../frontend/src/app")

    @Test
    fun `every Angular page answers its index on a direct link`() {
        val routes = angularPaths()
        assertTrue(routes.size > 10, "read only $routes from app.routes.ts")
        // Parameter names may differ; a path matches when its shape does.
        val served = SPA_PATHS.map(::shape).toSet()
        val missing = routes.filterNot { route -> shape(route) in served }
        assertEquals(emptyList<String>(), missing, "add these Angular routes to SPA_PATHS")
    }

    /** The page paths of `app.routes.ts`, literal or named by an exported `*_PATH` constant, in the server's `{name}` form. */
    private fun angularPaths(): List<String> {
        val constants =
            Files.walk(frontend).use { files ->
                files
                    .filter { it.toString().endsWith(".ts") }
                    .toList()
                    .flatMap { file -> CONSTANT.findAll(Files.readString(file)).map { it.groupValues[1] to it.groupValues[2] }.toList() }
                    .toMap()
            }
        val source = Files.readString(frontend.resolve("app.routes.ts"))
        return ROUTE_PATH
            .findAll(source)
            .map { match -> match.groups[1]?.value ?: constants.getValue(match.groupValues[2]) }
            .filter { it.isNotEmpty() && it != "**" }
            .map { path -> "/" + path.split('/').joinToString("/") { if (it.startsWith(':')) "{${it.drop(1)}}" else it } }
            .distinct()
            .toList()
    }

    private fun shape(path: String): String = path.replace(Regex("""\{[^}]+}"""), "{}")

    private companion object {
        val ROUTE_PATH = Regex("""\bpath:\s*(?:'([^']*)'|([A-Z_]+_PATH))""")
        val CONSTANT = Regex("""export const ([A-Z_]+_PATH) = '([^']*)'""")
    }
}
