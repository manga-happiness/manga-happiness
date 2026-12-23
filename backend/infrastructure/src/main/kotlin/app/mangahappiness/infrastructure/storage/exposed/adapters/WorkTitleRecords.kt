package app.mangahappiness.infrastructure.storage.exposed.adapters

import app.mangahappiness.domain.models.library.WorkTitle
import app.mangahappiness.domain.models.library.WorkTitleOrigin
import app.mangahappiness.domain.services.WorkTitleBusinessService
import app.mangahappiness.infrastructure.storage.exposed.tables.ServerLibraryTitlesTable
import org.jetbrains.exposed.v1.core.ResultRow
import org.jetbrains.exposed.v1.core.SortOrder
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.inList
import org.jetbrains.exposed.v1.jdbc.batchInsert
import org.jetbrains.exposed.v1.jdbc.deleteWhere
import org.jetbrains.exposed.v1.jdbc.select
import org.jetbrains.exposed.v1.jdbc.selectAll

/** The alternative names of library works, read and written inside the library adapters' transactions. */
internal object WorkTitleRecords {
    private val titles = ServerLibraryTitlesTable

    fun load(libraryId: String): List<WorkTitle> =
        titles
            .selectAll()
            .where { titles.libraryId eq libraryId }
            .orderBy(titles.position to SortOrder.ASC)
            .map(::domain)

    fun loadAll(libraryIds: Collection<String>): Map<String, List<WorkTitle>> =
        libraryIds
            .chunked(400)
            .flatMap { chunk ->
                titles
                    .selectAll()
                    .where { titles.libraryId inList chunk }
                    .orderBy(titles.libraryId to SortOrder.ASC, titles.position to SortOrder.ASC)
                    .map { it[titles.libraryId] to domain(it) }
            }.groupBy({ it.first }, { it.second })

    /** The names searches match, already folded, of every work that has one. */
    fun searchable(): Map<String, List<String>> =
        titles
            .select(titles.libraryId, titles.folded)
            .where { titles.removed eq false }
            .groupBy({ it[titles.libraryId] }, { it[titles.folded] })

    /** Replaces the names of [libraryId] with [next]; answers whether anything changed. */
    fun save(
        libraryId: String,
        next: List<WorkTitle>,
    ): Boolean {
        if (load(libraryId) == next) return false
        titles.deleteWhere { titles.libraryId eq libraryId }
        ServerLibraryTitlesTable.batchInsert(next.withIndex(), shouldReturnGeneratedValues = false) { (index, value) ->
            this[ServerLibraryTitlesTable.libraryId] = libraryId
            this[ServerLibraryTitlesTable.title] = value.title
            this[ServerLibraryTitlesTable.folded] = WorkTitleBusinessService.folded(value.title)
            this[ServerLibraryTitlesTable.origin] = value.origin.name
            this[ServerLibraryTitlesTable.removed] = value.removed
            this[ServerLibraryTitlesTable.position] = index
        }
        return true
    }

    private fun domain(row: ResultRow) = WorkTitle(row[titles.title], WorkTitleOrigin.valueOf(row[titles.origin]), row[titles.removed])
}
