package app.mangahappiness.server.payloads

import app.mangahappiness.domain.models.library.Category
import app.mangahappiness.server.http.blocking
import app.mangahappiness.server.http.components
import app.mangahappiness.server.http.pathParameter
import app.mangahappiness.server.http.receiveJson
import app.mangahappiness.server.http.respondFresh
import app.mangahappiness.server.http.respondJson
import app.mangahappiness.server.http.respondNoContent
import io.ktor.server.routing.Route
import io.ktor.server.routing.application
import io.ktor.server.routing.delete
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.routing.put
import kotlinx.serialization.Serializable

@Serializable
data class CategoryView(
    val id: String,
    val name: String,
) {
    companion object {
        fun of(value: Category) = CategoryView(value.id, value.name)
    }
}
