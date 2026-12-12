package app.mangahappiness.application.models

/**
 * The administrator's choices for a restore: keep their own account when the file does not have it
 * (and, of the account groups the file contains, the ones whose rows of that account stay), keep the
 * current secrets of the restored rows when the file has no "Segredos internos", and uninstall the
 * installed sources the backup does not list.
 */
data class RestoreOptions(
    val keepAccount: Boolean = true,
    val keptAccountGroups: Set<String> = emptySet(),
    val keepSecrets: Boolean = false,
    val uninstallUnlisted: Boolean = false,
)
