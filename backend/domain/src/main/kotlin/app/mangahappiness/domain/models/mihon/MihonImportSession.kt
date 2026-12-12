package app.mangahappiness.domain.models.mihon

/**
 * A durable Mihon import of one account ([owner], the user's public id). Its [kind] is fixed at
 * creation by the server; [ignored] counts the backup data without an equivalent by kind.
 */
data class MihonImportSession(
    val id: String,
    val owner: String,
    val kind: MihonImportKind,
    val state: MihonImportState,
    val createdAt: Long,
    val updatedAt: Long,
    val expiresAt: Long,
    val ignored: Map<String, Int> = emptyMap(),
    val sources: List<MihonSourceResolution> = emptyList(),
    val revision: Long = 1,
) {
    init {
        require(id.isNotBlank() && owner.isNotBlank())
    }
}
