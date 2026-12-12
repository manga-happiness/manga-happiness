package app.mangahappiness.domain.services

import app.mangahappiness.domain.models.library.LibraryEntry
import app.mangahappiness.domain.models.source.lifecycle.InstallationStatus
import app.mangahappiness.domain.models.source.lifecycle.SourceInstallation

object LibraryMigrationBusinessService {
    fun isEligibleTarget(
        entry: LibraryEntry,
        target: SourceInstallation,
    ): Boolean = target.status == InstallationStatus.READY && target.sourceId != entry.binding?.sourceId
}
