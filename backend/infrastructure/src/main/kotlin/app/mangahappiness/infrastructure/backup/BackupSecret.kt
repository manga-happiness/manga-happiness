package app.mangahappiness.infrastructure.backup

/**
 * A reversible secret leaving the database in a backup with "Segredos internos": its AAD [label]
 * (the row it belongs to) and its decrypted [value]. Never logged; [toString] hides the value.
 */
class BackupSecret(
    val label: String,
    val value: String,
) {
    override fun toString(): String = "BackupSecret($label)"
}
