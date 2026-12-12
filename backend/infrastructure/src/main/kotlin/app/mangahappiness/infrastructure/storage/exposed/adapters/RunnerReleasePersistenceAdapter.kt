package app.mangahappiness.infrastructure.storage.exposed.adapters

import app.mangahappiness.application.models.RunnerReleaseRecord
import app.mangahappiness.application.stores.RunnerReleaseStore
import app.mangahappiness.domain.models.runner.RunnerReleaseState
import app.mangahappiness.infrastructure.storage.exposed.BusinessDatabase
import app.mangahappiness.infrastructure.storage.exposed.tables.RunnerReleasesTable
import org.jetbrains.exposed.v1.core.ResultRow
import org.jetbrains.exposed.v1.core.SortOrder
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.isNull
import org.jetbrains.exposed.v1.jdbc.insert
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.update

internal class RunnerReleasePersistenceAdapter(
    private val db: BusinessDatabase,
) : RunnerReleaseStore {
    override fun releases(): List<RunnerReleaseRecord> =
        db.read {
            RunnerReleasesTable.selectAll().orderBy(RunnerReleasesTable.id to SortOrder.ASC).map(::record)
        }

    override fun add(
        version: String,
        sha256: String,
        now: Long,
    ) = db.write {
        val exists = RunnerReleasesTable.selectAll().where { RunnerReleasesTable.sha256 eq sha256 }.any()
        if (!exists) {
            RunnerReleasesTable.insert {
                it[RunnerReleasesTable.version] = version
                it[RunnerReleasesTable.sha256] = sha256
                it[state] = RunnerReleaseState.AVAILABLE.name
                it[downloadedAt] = now
            }
        }
    }

    override fun activate(
        sha256: String?,
        now: Long,
    ) = db.write {
        val current =
            RunnerReleasesTable
                .selectAll()
                .where { RunnerReleasesTable.state eq RunnerReleaseState.ACTIVE.name }
                .singleOrNull()
                ?.get(RunnerReleasesTable.sha256)
        if (current == sha256) return@write
        if (current != null) {
            RunnerReleasesTable.update({ RunnerReleasesTable.sha256 eq current }) { it[state] = RunnerReleaseState.AVAILABLE.name }
        }
        if (sha256 != null) {
            val changed =
                RunnerReleasesTable.update({
                    (RunnerReleasesTable.sha256 eq sha256) and (RunnerReleasesTable.state eq RunnerReleaseState.AVAILABLE.name)
                }) {
                    it[state] = RunnerReleaseState.ACTIVE.name
                    it[activatedAt] = now
                    it[previousSha256] = current
                }
            check(changed == 1) { "Runner release is not available" }
        }
    }

    override fun markWorked(
        sha256: String,
        now: Long,
    ) = db.write {
        RunnerReleasesTable.update({ (RunnerReleasesTable.sha256 eq sha256) and RunnerReleasesTable.workedAt.isNull() }) {
            it[workedAt] = now
        }
        Unit
    }

    override fun reject(
        sha256: String,
        reason: String,
        now: Long,
    ) = db.write {
        RunnerReleasesTable.update({ RunnerReleasesTable.sha256 eq sha256 }) {
            it[state] = RunnerReleaseState.REJECTED.name
            it[rejectedAt] = now
            it[rejectionReason] = reason
        }
        Unit
    }

    private fun record(row: ResultRow) =
        RunnerReleaseRecord(
            version = row[RunnerReleasesTable.version],
            sha256 = row[RunnerReleasesTable.sha256],
            state = RunnerReleaseState.valueOf(row[RunnerReleasesTable.state]),
            downloadedAt = row[RunnerReleasesTable.downloadedAt],
            activatedAt = row[RunnerReleasesTable.activatedAt],
            previousSha256 = row[RunnerReleasesTable.previousSha256],
            workedAt = row[RunnerReleasesTable.workedAt],
            rejectedAt = row[RunnerReleasesTable.rejectedAt],
            rejectionReason = row[RunnerReleasesTable.rejectionReason],
        )
}
