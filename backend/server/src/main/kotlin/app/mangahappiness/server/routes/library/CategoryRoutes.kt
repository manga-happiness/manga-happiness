package app.mangahappiness.server.routes.library

import app.mangahappiness.domain.models.library.Category
import app.mangahappiness.server.http.blocking
import app.mangahappiness.server.http.components
import app.mangahappiness.server.http.pathParameter
import app.mangahappiness.server.http.receiveJson
import app.mangahappiness.server.http.respondFresh
import app.mangahappiness.server.http.respondJson
import app.mangahappiness.server.http.respondNoContent
import app.mangahappiness.server.payloads.CategoryIds
import app.mangahappiness.server.payloads.CategoryName
import app.mangahappiness.server.payloads.CategoryView
import io.ktor.server.routing.Route
import io.ktor.server.routing.application
import io.ktor.server.routing.delete
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.routing.put
import kotlinx.serialization.Serializable

/** Categories every role reads; curators and administrators change them and assign works. */
fun Route.categoryRoutes() {
    val categories = application.components.library.categories

    get("/api/categories") {
        call.respondFresh(call.blocking { categories.categories() }.map(CategoryView::of))
    }
    post("/api/categories") {
        val body = call.receiveJson<CategoryName>()
        call.respondJson(CategoryView.of(call.blocking { categories.create(body.name) }))
    }
    put("/api/categories/{id}") {
        val id = call.pathParameter("id")
        val body = call.receiveJson<CategoryName>()
        call.respondJson(CategoryView.of(call.blocking { categories.rename(id, body.name) }))
    }
    delete("/api/categories/{id}") {
        val id = call.pathParameter("id")
        call.blocking { categories.remove(id) }
        call.respondNoContent()
    }
    put("/api/library/entries/{id}/categories") {
        val id = call.pathParameter("id")
        val body = call.receiveJson<CategoryIds>()
        call.respondJson(CategoryIds(call.blocking { categories.assign(id, body.categoryIds.toSet()) }.sorted()))
    }
}
