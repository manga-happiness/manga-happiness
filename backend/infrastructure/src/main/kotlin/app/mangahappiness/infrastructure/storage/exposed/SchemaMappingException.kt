package app.mangahappiness.infrastructure.storage.exposed

/** The Exposed mapping differs from the migrated business schema; startup must stop. */
class SchemaMappingException(
    val differences: List<String>,
) : IllegalStateException(
        "The business schema differs from its mapping (${differences.size}): " + differences.joinToString("; "),
    )
