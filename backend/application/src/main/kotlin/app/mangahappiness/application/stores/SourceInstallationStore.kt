package app.mangahappiness.application.stores

import app.mangahappiness.domain.models.source.lifecycle.SourceAdmissionBarrier
import app.mangahappiness.domain.models.source.lifecycle.SourceInstallation
import app.mangahappiness.domain.models.source.lifecycle.SourceJobCleanup
import app.mangahappiness.domain.models.source.lifecycle.SourceLifecycleOperation

interface SourceInstallationStore {
    /** Runs [block] in one read transaction: the reads of this store inside it see the same state. */
    fun <T> read(block: () -> T): T

    fun installations(): List<SourceInstallation>

    fun installation(sourceId: String): SourceInstallation?

    fun createInstallation(installation: SourceInstallation): Boolean

    fun replaceInstallation(
        installation: SourceInstallation,
        expectedRevision: String,
    ): Boolean

    fun removeInstallation(
        sourceId: String,
        expectedRevision: String,
    ): Boolean

    fun operations(): List<SourceLifecycleOperation>

    fun operation(id: String): SourceLifecycleOperation?

    /** Persists an exclusive source operation and its owned admission barrier atomically. */
    fun beginOperation(operation: SourceLifecycleOperation): Boolean

    /** A terminal transition releases only this operation's barrier in the same transaction. */
    fun saveOperation(
        operation: SourceLifecycleOperation,
        expectedRevision: Long,
    ): Boolean

    fun barrier(sourceId: String): SourceAdmissionBarrier?

    /** Every admission barrier, one per source with an unfinished operation. */
    fun barriers(): List<SourceAdmissionBarrier>

    fun cleanupJobs(operationId: String): List<SourceJobCleanup>

    fun saveCleanup(cleanup: SourceJobCleanup)

    fun completeRemoval(operation: SourceLifecycleOperation): Boolean

    /** Commits confirmed runtime activation and the terminal operation in one transaction. */
    fun completeActivation(
        operation: SourceLifecycleOperation,
        installation: SourceInstallation,
    ): Boolean
}
