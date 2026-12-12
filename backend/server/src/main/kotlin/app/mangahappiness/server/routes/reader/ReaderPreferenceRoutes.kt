package app.mangahappiness.server.routes.reader

import app.mangahappiness.application.models.EffectiveReaderPreferences
import app.mangahappiness.domain.models.reader.ReaderDirection
import app.mangahappiness.domain.models.reader.ReaderFit
import app.mangahappiness.domain.models.reader.ReaderMode
import app.mangahappiness.domain.models.reader.ReaderOptions
import app.mangahappiness.server.http.blocking
import app.mangahappiness.server.http.components
import app.mangahappiness.server.http.receiveJson
import app.mangahappiness.server.http.requiredQuery
import app.mangahappiness.server.http.respondFresh
import app.mangahappiness.server.http.session
import io.ktor.server.routing.Route
import io.ktor.server.routing.application
import io.ktor.server.routing.delete
import io.ktor.server.routing.get
import io.ktor.server.routing.put
import kotlinx.serialization.Serializable

/** The signed-in user's reader preferences: the default and the customization of each work. Never cached. */
fun Route.readerPreferenceRoutes() {
    val preferences = application.components.reading.readerPreferences

    get("/api/me/reader-preferences") {
        val user = call.session().user.id
        call.respondFresh(ReaderOptionsView.of(call.blocking { preferences.defaults(user) }))
    }

    put("/api/me/reader-preferences") {
        val value = call.receiveJson<ReaderOptionsView>()
        val user = call.session().user.id
        call.respondFresh(ReaderOptionsView.of(call.blocking { preferences.saveDefaults(user, value.options()) }))
    }

    get("/api/me/reader-preferences/effective") {
        val sourceId = call.requiredQuery("sourceId")
        val mangaId = call.requiredQuery("mangaId")
        val user = call.session().user.id
        call.respondFresh(EffectiveReaderPreferencesView.of(call.blocking { preferences.effective(user, sourceId, mangaId) }))
    }

    put("/api/me/reader-preferences/works") {
        val sourceId = call.requiredQuery("sourceId")
        val mangaId = call.requiredQuery("mangaId")
        val value = call.receiveJson<ReaderOptionsView>()
        val user = call.session().user.id
        call.respondFresh(
            EffectiveReaderPreferencesView.of(call.blocking { preferences.customize(user, sourceId, mangaId, value.options()) }),
        )
    }

    // Returns the work to the default and answers the options it now opens with.
    delete("/api/me/reader-preferences/works") {
        val sourceId = call.requiredQuery("sourceId")
        val mangaId = call.requiredQuery("mangaId")
        val user = call.session().user.id
        call.respondFresh(EffectiveReaderPreferencesView.of(call.blocking { preferences.useDefault(user, sourceId, mangaId) }))
    }

    delete("/api/me/reader-preferences/works/all") {
        val user = call.session().user.id
        call.respondFresh(DiscardedCustomizations(call.blocking { preferences.useDefaultEverywhere(user) }))
    }
}

/** Wire form of one reader option set; every field is required and validated by the domain. */
@Serializable
private data class ReaderOptionsView(
    val mode: String,
    val direction: String,
    val doublePage: Boolean,
    val doublePageStart: Int,
    val fit: String,
) {
    fun options() =
        ReaderOptions(
            ReaderMode.fromWire(mode),
            ReaderDirection.fromWire(direction),
            doublePage,
            doublePageStart,
            ReaderFit.fromWire(fit),
        )

    companion object {
        fun of(options: ReaderOptions) =
            ReaderOptionsView(options.mode.wire, options.direction.wire, options.doublePage, options.doublePageStart, options.fit.wire)
    }
}

@Serializable
private data class EffectiveReaderPreferencesView(
    val mode: String,
    val direction: String,
    val doublePage: Boolean,
    val doublePageStart: Int,
    val fit: String,
    val customized: Boolean,
) {
    companion object {
        fun of(value: EffectiveReaderPreferences): EffectiveReaderPreferencesView {
            val options = ReaderOptionsView.of(value.options)
            return EffectiveReaderPreferencesView(
                options.mode,
                options.direction,
                options.doublePage,
                options.doublePageStart,
                options.fit,
                value.customized,
            )
        }
    }
}

@Serializable
private data class DiscardedCustomizations(
    val deleted: Int,
)
