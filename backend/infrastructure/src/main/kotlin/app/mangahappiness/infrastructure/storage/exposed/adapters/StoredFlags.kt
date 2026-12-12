package app.mangahappiness.infrastructure.storage.exposed.adapters

/** Flags are stored as 0 or 1, as the schema's CHECK constraints require. */
internal fun Boolean.bit(): Int = if (this) 1 else 0
