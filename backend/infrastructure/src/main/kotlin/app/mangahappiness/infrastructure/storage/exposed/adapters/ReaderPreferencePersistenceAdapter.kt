package app.mangahappiness.infrastructure.storage.exposed.adapters

import app.mangahappiness.application.AccountFailure
import app.mangahappiness.application.stores.ReaderPreferenceStore
import app.mangahappiness.domain.models.reader.ReaderDirection
import app.mangahappiness.domain.models.reader.ReaderFit
import app.mangahappiness.domain.models.reader.ReaderMode
import app.mangahappiness.domain.models.reader.ReaderOptions
import app.mangahappiness.domain.models.reader.ReaderWorkKey
import app.mangahappiness.infrastructure.storage.exposed.BusinessDatabase
import app.mangahappiness.infrastructure.storage.exposed.tables.ReaderPreferencesTable
import app.mangahappiness.infrastructure.storage.exposed.tables.ReaderWorkPreferencesTable
import app.mangahappiness.infrastructure.storage.exposed.tables.UsersTable
import org.jetbrains.exposed.v1.core.ResultRow
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.isNull
import org.jetbrains.exposed.v1.jdbc.deleteWhere
import org.jetbrains.exposed.v1.jdbc.insert
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.update

/** Reader defaults and per-work customizations of each user; rows go away with their user. */
internal class ReaderPreferencePersistenceAdapter(
    private val db: BusinessDatabase,
    private val now: () -> Long = System::currentTimeMillis,
) : ReaderPreferenceStore {
    override fun defaults(userId: String): ReaderOptions? =
        db.read {
            ReaderPreferencesTable
                .selectAll()
                .where { ReaderPreferencesTable.userId eq user(userId) }
                .singleOrNull()
                ?.let(::defaultOptions)
        }

    override fun saveDefaults(
        userId: String,
        options: ReaderOptions,
    ) = db.write {
        val user = user(userId)
        val time = now()
        val existing = ReaderPreferencesTable.selectAll().where { ReaderPreferencesTable.userId eq user }.singleOrNull()
        if (existing == null) {
            ReaderPreferencesTable.insert {
                it[ReaderPreferencesTable.userId] = user
                it[mode] = options.mode.wire
                it[direction] = options.direction.wire
                it[doublePage] = options.doublePage.bit()
                it[doublePageStart] = options.doublePageStart
                it[fit] = options.fit.wire
                it[updatedAt] = time
            }
        } else {
            ReaderPreferencesTable.update({ ReaderPreferencesTable.id eq existing[ReaderPreferencesTable.id] }) {
                it[mode] = options.mode.wire
                it[direction] = options.direction.wire
                it[doublePage] = options.doublePage.bit()
                it[doublePageStart] = options.doublePageStart
                it[fit] = options.fit.wire
                it[updatedAt] = time
            }
        }
        Unit
    }

    override fun customization(
        userId: String,
        work: ReaderWorkKey,
    ): ReaderOptions? = db.read { find(user(userId), work)?.let(::workOptions) }

    override fun saveCustomization(
        userId: String,
        work: ReaderWorkKey,
        options: ReaderOptions,
    ) = db.write {
        val user = user(userId)
        val time = now()
        val existing = find(user, work)
        if (existing == null) {
            ReaderWorkPreferencesTable.insert {
                it[ReaderWorkPreferencesTable.userId] = user
                it[libraryId] = (work as? ReaderWorkKey.Library)?.libraryId
                it[sourceId] = (work as? ReaderWorkKey.Source)?.sourceId
                it[mangaId] = (work as? ReaderWorkKey.Source)?.mangaId
                it[mode] = options.mode.wire
                it[direction] = options.direction.wire
                it[doublePage] = options.doublePage.bit()
                it[doublePageStart] = options.doublePageStart
                it[fit] = options.fit.wire
                it[updatedAt] = time
            }
        } else {
            ReaderWorkPreferencesTable.update({ ReaderWorkPreferencesTable.id eq existing[ReaderWorkPreferencesTable.id] }) {
                it[mode] = options.mode.wire
                it[direction] = options.direction.wire
                it[doublePage] = options.doublePage.bit()
                it[doublePageStart] = options.doublePageStart
                it[fit] = options.fit.wire
                it[updatedAt] = time
            }
        }
        Unit
    }

    override fun deleteCustomization(
        userId: String,
        work: ReaderWorkKey,
    ): Boolean =
        db.write {
            val row = find(user(userId), work) ?: return@write false
            val id = row[ReaderWorkPreferencesTable.id]
            ReaderWorkPreferencesTable.deleteWhere { ReaderWorkPreferencesTable.id eq id }
            true
        }

    override fun deleteCustomizations(userId: String): Int =
        db.write {
            val user = user(userId)
            ReaderWorkPreferencesTable.deleteWhere { ReaderWorkPreferencesTable.userId eq user }
        }

    private fun find(
        user: Int,
        work: ReaderWorkKey,
    ): ResultRow? =
        when (work) {
            is ReaderWorkKey.Library -> {
                ReaderWorkPreferencesTable
                    .selectAll()
                    .where { (ReaderWorkPreferencesTable.userId eq user) and (ReaderWorkPreferencesTable.libraryId eq work.libraryId) }
                    .singleOrNull()
            }

            is ReaderWorkKey.Source -> {
                ReaderWorkPreferencesTable
                    .selectAll()
                    .where {
                        (ReaderWorkPreferencesTable.userId eq user) and ReaderWorkPreferencesTable.libraryId.isNull() and
                            (ReaderWorkPreferencesTable.sourceId eq work.sourceId) and (ReaderWorkPreferencesTable.mangaId eq work.mangaId)
                    }.singleOrNull()
            }
        }

    private fun user(publicId: String): Int =
        UsersTable
            .selectAll()
            .where { UsersTable.publicId eq publicId }
            .singleOrNull()
            ?.get(UsersTable.id) ?: throw AccountFailure(AccountFailure.USER_NOT_FOUND)

    private fun defaultOptions(row: ResultRow) =
        options(
            row[ReaderPreferencesTable.mode],
            row[ReaderPreferencesTable.direction],
            row[ReaderPreferencesTable.doublePage],
            row[ReaderPreferencesTable.doublePageStart],
            row[ReaderPreferencesTable.fit],
        )

    private fun workOptions(row: ResultRow) =
        options(
            row[ReaderWorkPreferencesTable.mode],
            row[ReaderWorkPreferencesTable.direction],
            row[ReaderWorkPreferencesTable.doublePage],
            row[ReaderWorkPreferencesTable.doublePageStart],
            row[ReaderWorkPreferencesTable.fit],
        )

    private fun options(
        mode: String,
        direction: String,
        doublePage: Int,
        doublePageStart: Int,
        fit: String,
    ) = ReaderOptions(
        ReaderMode.fromWire(mode),
        ReaderDirection.fromWire(direction),
        doublePage == 1,
        doublePageStart,
        ReaderFit.fromWire(fit),
    )
}
