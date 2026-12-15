package app.mangahappiness.server.routes.library

import app.mangahappiness.application.models.EligibleLibraryPage
import app.mangahappiness.application.models.EligibleLibraryWork
import app.mangahappiness.application.models.LibraryFilterScope
import app.mangahappiness.application.models.LibraryPage
import app.mangahappiness.application.models.PersonalLibraryMembership
import app.mangahappiness.application.models.PersonalLibrarySort
import app.mangahappiness.application.models.PersonalLibraryWork
import app.mangahappiness.application.services.PersonalLibraryService
import app.mangahappiness.server.http.InvalidRequest
import app.mangahappiness.server.http.blocking
import app.mangahappiness.server.http.chapterStatusFilter
import app.mangahappiness.server.http.components
import app.mangahappiness.server.http.pathParameter
import app.mangahappiness.server.http.query
import app.mangahappiness.server.http.queryBoolean
import app.mangahappiness.server.http.queryInt
import app.mangahappiness.server.http.queryList
import app.mangahappiness.server.http.receiveJson
import app.mangahappiness.server.http.respondFresh
import app.mangahappiness.server.http.respondJson
import app.mangahappiness.server.http.respondNoContent
import app.mangahappiness.server.http.session
import app.mangahappiness.server.payloads.CategoryIds
import app.mangahappiness.server.payloads.CategoryName
import app.mangahappiness.server.payloads.CategoryView
import app.mangahappiness.server.payloads.LibraryFiltersBody
import io.ktor.server.application.ApplicationCall
import io.ktor.server.routing.Route
import io.ktor.server.routing.application
import io.ktor.server.routing.delete
import io.ktor.server.routing.get
import io.ktor.server.routing.patch
import io.ktor.server.routing.post
import io.ktor.server.routing.put
import kotlinx.serialization.Serializable

/** Every role's own library and categories, chosen among the works of the server library. */
fun Route.personalLibraryRoutes() {
    val library = application.components.library.personalLibrary

    get("/api/me/library") {
        val owner = call.owner()
        val parameters = call.request.queryParameters
        if (listOf("q", "categories", "personalCategories", "page", "size", "statuses", "hideNsfw", "sort").none(parameters::contains)) {
            return@get call.respondFresh(call.blocking { library.works(owner) }.map(PersonalLibraryWorkBody::of))
        }
        val query = call.query("q") ?: ""
        val categories = call.queryList("categories").toSet()
        val personalCategories = call.queryList("personalCategories").toSet()
        val page = call.queryInt("page", 1)
        val size = call.queryInt("size", 24)
        val status = call.chapterStatusFilter()
        val hideNsfw = call.queryBoolean("hideNsfw", false)
        val sort =
            call.query("sort")?.let { value -> PersonalLibrarySort.entries.find { it.parameter == value } ?: throw InvalidRequest() }
                ?: PersonalLibrarySort.LATEST_RELEASE
        val result = call.blocking { library.worksPage(owner, query, categories, personalCategories, page, size, status, hideNsfw, sort) }
        call.respondFresh(PersonalLibraryPageBody.of(result))
    }
    get("/api/me/library/eligible") {
        val owner = call.owner()
        val query = call.query("q") ?: ""
        val categories = call.queryList("categories").toSet()
        val page = call.queryInt("page", 1)
        val size = call.queryInt("size", 24)
        val status = call.chapterStatusFilter()
        val hideNsfw = call.queryBoolean("hideNsfw", false)
        call.respondFresh(
            EligibleLibraryPageBody.of(call.blocking { library.eligible(owner, query, categories, page, size, status, hideNsfw) }),
        )
    }
    get("/api/library/entries/{id}/affected-accounts") {
        val id = call.pathParameter("id")
        call.respondFresh(AffectedAccounts(call.blocking { library.affectedAccounts(id) }))
    }
    get("/api/me/library/entries/{id}") {
        val owner = call.owner()
        val id = call.pathParameter("id")
        call.respondFresh(PersonalLibraryMembershipBody.of(call.blocking { library.membership(owner, id) }))
    }
    post("/api/me/library/entries") {
        val owner = call.owner()
        val body = call.receiveJson<PersonalLibrarySelection>()
        call.blocking { library.add(owner, body.libraryIds.toSet()) }
        call.respondNoContent()
    }
    delete("/api/me/library/entries/{id}") {
        val owner = call.owner()
        val id = call.pathParameter("id")
        call.blocking { library.remove(owner, id) }
        call.respondNoContent()
    }
    get("/api/me/categories") {
        val owner = call.owner()
        call.respondFresh(call.blocking { library.categories(owner) }.map(CategoryView::of))
    }
    post("/api/me/categories") {
        val owner = call.owner()
        val body = call.receiveJson<CategoryName>()
        call.respondJson(CategoryView.of(call.blocking { library.createCategory(owner, body.name) }))
    }
    put("/api/me/categories/{id}") {
        val owner = call.owner()
        val id = call.pathParameter("id")
        val body = call.receiveJson<CategoryName>()
        call.respondJson(CategoryView.of(call.blocking { library.renameCategory(owner, id, body.name) }))
    }
    delete("/api/me/categories/{id}") {
        val owner = call.owner()
        val id = call.pathParameter("id")
        call.blocking { library.removeCategory(owner, id) }
        call.respondNoContent()
    }
    put("/api/me/library/entries/{id}/categories") {
        val owner = call.owner()
        val id = call.pathParameter("id")
        val body = call.receiveJson<CategoryIds>()
        call.respondJson(CategoryIds(call.blocking { library.assign(owner, id, body.categoryIds.toSet()) }.sorted()))
    }
    get("/api/me/library/preferences") {
        val owner = call.owner()
        call.respondFresh(PersonalLibraryPreferences(call.blocking { library.autoAdd(owner) }))
    }
    get("/api/me/library/filters") {
        call.libraryFilters(library, LibraryFilterScope.PERSONAL)
    }
    patch("/api/me/library/filters") {
        call.saveLibraryFilters(library, LibraryFilterScope.PERSONAL)
    }
    get("/api/library/filters") {
        call.libraryFilters(library, LibraryFilterScope.SERVER)
    }
    patch("/api/library/filters") {
        call.saveLibraryFilters(library, LibraryFilterScope.SERVER)
    }
    put("/api/me/library/preferences") {
        val owner = call.owner()
        val body = call.receiveJson<PersonalLibraryPreferences>()
        call.blocking { library.setAutoAdd(owner, body.autoAdd) }
        call.respondJson(body)
    }
    get("/api/me/library/default-categories") {
        val owner = call.owner()
        call.respondFresh(CategoryIds(call.blocking { library.defaultCategories(owner) }.sorted()))
    }
    put("/api/me/library/default-categories") {
        val owner = call.owner()
        val body = call.receiveJson<CategoryIds>()
        call.respondFresh(CategoryIds(call.blocking { library.setDefaultCategories(owner, body.categoryIds.toSet()) }.sorted()))
    }
}

private fun ApplicationCall.owner(): String = session().user.id

private suspend fun ApplicationCall.libraryFilters(
    library: PersonalLibraryService,
    scope: LibraryFilterScope,
) {
    val owner = owner()
    respondFresh(LibraryFiltersBody.of(blocking { library.filters(owner, scope) }))
}

private suspend fun ApplicationCall.saveLibraryFilters(
    library: PersonalLibraryService,
    scope: LibraryFilterScope,
) {
    val owner = owner()
    val changes = receiveJson<LibraryFiltersBody>().changes(scope)
    respondFresh(LibraryFiltersBody.of(blocking { library.saveFilters(owner, scope, changes) }))
}

@Serializable
private data class PersonalLibrarySelection(
    val libraryIds: List<String>,
)

@Serializable
private data class PersonalLibraryPreferences(
    val autoAdd: Boolean,
)

@Serializable
private data class AffectedAccounts(
    val count: Long,
)

@Serializable
private data class PersonalLibraryWorkBody(
    val libraryId: String,
    val librarySourceId: String,
    val title: String,
    val coverUrl: String?,
    val serverCategoryIds: List<String>,
    val personalCategoryIds: List<String>,
) {
    companion object {
        fun of(value: PersonalLibraryWork) =
            PersonalLibraryWorkBody(
                value.libraryId,
                value.librarySourceId,
                value.title,
                value.coverUrl,
                value.serverCategoryIds.toList(),
                value.personalCategoryIds.toList(),
            )
    }
}

@Serializable
private data class PersonalLibraryPageBody(
    val items: List<PersonalLibraryWorkBody>,
    val hasMore: Boolean,
    val libraryEmpty: Boolean,
    val total: Int,
) {
    companion object {
        fun of(value: LibraryPage<PersonalLibraryWork>) =
            PersonalLibraryPageBody(value.items.map(PersonalLibraryWorkBody::of), value.hasMore, value.libraryEmpty, value.total)
    }
}

@Serializable
private data class EligibleLibraryWorkBody(
    val libraryId: String,
    val sourceId: String,
    val title: String,
    val coverUrl: String?,
) {
    companion object {
        fun of(value: EligibleLibraryWork) = EligibleLibraryWorkBody(value.libraryId, value.sourceId, value.title, value.coverUrl)
    }
}

@Serializable
private data class EligibleLibraryPageBody(
    val items: List<EligibleLibraryWorkBody>,
    val hasMore: Boolean,
    val serverEmpty: Boolean,
    val total: Int,
) {
    companion object {
        fun of(value: EligibleLibraryPage) =
            EligibleLibraryPageBody(value.items.map(EligibleLibraryWorkBody::of), value.hasMore, value.serverEmpty, value.total)
    }
}

@Serializable
private data class PersonalLibraryMembershipBody(
    val included: Boolean,
    val categoryIds: List<String>,
) {
    companion object {
        fun of(value: PersonalLibraryMembership) = PersonalLibraryMembershipBody(value.included, value.categoryIds.toList())
    }
}
