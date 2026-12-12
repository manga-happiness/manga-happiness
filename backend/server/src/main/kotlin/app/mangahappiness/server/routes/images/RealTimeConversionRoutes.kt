package app.mangahappiness.server.routes.images

import app.mangahappiness.application.models.RealTimeConversionFailure
import app.mangahappiness.application.models.RealTimeConversionRuleEdit
import app.mangahappiness.application.models.RealTimeConversionRuleEntry
import app.mangahappiness.application.models.RealTimeConversionView
import app.mangahappiness.domain.models.image.ImageConsumer
import app.mangahappiness.domain.models.image.ImageConversionTarget
import app.mangahappiness.domain.models.image.ImageEncoding
import app.mangahappiness.domain.models.image.ImageEncodingRuleViolation
import app.mangahappiness.domain.models.image.ImageFormat
import app.mangahappiness.domain.models.image.ImageOriginScope
import app.mangahappiness.domain.models.image.RealTimeConversionRule
import app.mangahappiness.domain.models.image.RealTimeConversionRuleViolation
import app.mangahappiness.domain.models.image.RealTimeConversionTarget
import app.mangahappiness.server.http.ApiError
import app.mangahappiness.server.http.ApiErrors
import app.mangahappiness.server.http.CacheControls
import app.mangahappiness.server.http.InvalidRequest
import app.mangahappiness.server.http.blocking
import app.mangahappiness.server.http.components
import app.mangahappiness.server.http.receiveJson
import app.mangahappiness.server.http.respondFresh
import io.ktor.http.HttpStatusCode
import io.ktor.server.plugins.statuspages.StatusPagesConfig
import io.ktor.server.routing.Route
import io.ktor.server.routing.application
import io.ktor.server.routing.get
import io.ktor.server.routing.put
import io.ktor.server.routing.route
import kotlinx.serialization.Serializable

/** The "Imagens" tab of "Configurações do servidor": the real-time conversion rules and their limit. */
internal fun Route.realTimeConversionRoutes() {
    val administration = application.components.reading.conversionSettings
    route("/api/settings/real-time-conversion") {
        get { call.respondFresh(RealTimeConversionBody.from(call.blocking { administration.settings() })) }
        put {
            val request = call.receiveJson<RealTimeConversionRequest>()
            val revision = request.revision.conversionRevision()
            val rules = request.rules.map(RealTimeConversionRuleRequest::edit)
            call.respondFresh(
                RealTimeConversionBody.from(
                    call.blocking {
                        administration.replace(revision, rules, request.slots, request.convertOpdsArchives)
                    },
                ),
            )
        }
    }
}

/** A stale revision is 409; an unknown rule id, a rule or a limit out of the rules is a typed 422. */
internal fun StatusPagesConfig.realTimeConversionErrors() {
    exception<RealTimeConversionFailure> { call, error ->
        val status =
            if (error.code == RealTimeConversionFailure.STALE_REVISION) HttpStatusCode.Conflict else HttpStatusCode.UnprocessableEntity
        ApiErrors.respond(call, status, ApiError(error.code), CacheControls.NO_STORE)
    }
    exception<RealTimeConversionRuleViolation> { call, error ->
        ApiErrors.respond(call, HttpStatusCode.UnprocessableEntity, ApiError(error.code), CacheControls.NO_STORE)
    }
}

@Serializable
private data class RealTimeConversionRequest(
    val revision: String,
    val slots: Int,
    val rules: List<RealTimeConversionRuleRequest>,
    /** "Converter também as imagens dentro do CBZ"; absent keeps the saved choice. */
    val convertOpdsArchives: Boolean? = null,
)

/**
 * One rule of a save: [id] keeps a saved rule and null adds one. No [format] is "Não converter",
 * without quality or filter; `JPEG` and `WEBP` take a [quality] from 1 to 100, `PNG` none, and every
 * format a non-empty [sourceFormats] filter.
 */
@Serializable
private data class RealTimeConversionRuleRequest(
    val id: String? = null,
    val enabled: Boolean,
    val consumers: Set<ImageConsumer>,
    val origin: ImageOriginScope,
    val format: String? = null,
    val quality: Int? = null,
    val sourceFormats: List<String>? = null,
) {
    fun edit(): RealTimeConversionRuleEdit {
        val format =
            format?.let { name ->
                ImageFormat.entries.firstOrNull { it.name == name }
                    ?: throw ImageEncodingRuleViolation(ImageEncodingRuleViolation.INVALID_FORMAT)
            }
        val target = RealTimeConversionTarget.of(format, quality, sourceFormats?.let(ImageConversionTarget::sourcesOf))
        return RealTimeConversionRuleEdit(id, RealTimeConversionRule(enabled, consumers, origin, target))
    }
}

@Serializable
private data class RealTimeConversionBody(
    val revision: String,
    val slots: Int,
    val maxSlots: Int,
    val rules: List<RealTimeConversionRuleBody>,
    val convertOpdsArchives: Boolean,
) {
    companion object {
        fun from(view: RealTimeConversionView) =
            RealTimeConversionBody(
                view.settings.revision.toString(),
                view.settings.slots,
                view.maxSlots,
                view.settings.rules.map { RealTimeConversionRuleBody.from(it, it.id in view.unused) },
                view.settings.convertOpdsArchives,
            )
    }
}

@Serializable
private data class RealTimeConversionRuleBody(
    val id: String,
    val revision: String,
    val enabled: Boolean,
    val consumers: List<ImageConsumer>,
    val origin: ImageOriginScope,
    val format: String?,
    val quality: Int?,
    val sourceFormats: List<String>?,
    val unused: Boolean,
) {
    companion object {
        fun from(
            entry: RealTimeConversionRuleEntry,
            unused: Boolean,
        ): RealTimeConversionRuleBody {
            val rule = entry.rule
            val target = (rule.target as? RealTimeConversionTarget.Convert)?.target
            return RealTimeConversionRuleBody(
                entry.id,
                entry.revision.toString(),
                rule.enabled,
                ImageConsumer.entries.filter { it in rule.consumers },
                rule.origin,
                target?.encoding?.format?.name,
                when (val encoding = target?.encoding) {
                    is ImageEncoding.Jpeg -> encoding.quality
                    is ImageEncoding.Webp -> encoding.quality
                    else -> null
                },
                target?.let { ImageConversionTarget.sourceNames(it.sources) },
                unused,
            )
        }
    }
}

private fun String.conversionRevision(): Long = toLongOrNull()?.takeIf { it >= 0 } ?: throw InvalidRequest()
