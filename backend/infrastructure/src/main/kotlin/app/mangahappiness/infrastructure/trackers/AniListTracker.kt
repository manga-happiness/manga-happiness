package app.mangahappiness.infrastructure.trackers

import app.mangahappiness.application.TrackerFailure
import app.mangahappiness.application.TrackerProvider
import app.mangahappiness.application.models.TrackerAccount
import app.mangahappiness.application.models.TrackerAuthKind
import app.mangahappiness.application.models.TrackerClient
import app.mangahappiness.application.models.TrackerCredentials
import app.mangahappiness.application.models.TrackerProgress
import app.mangahappiness.application.models.TrackerWork
import app.mangahappiness.domain.models.tracker.TrackerEntry
import app.mangahappiness.domain.models.tracker.TrackerListStatus
import app.mangahappiness.infrastructure.http.OutboundClient
import app.mangahappiness.infrastructure.json.JsonValues
import io.ktor.http.ContentType
import io.ktor.http.HttpMethod
import io.ktor.http.content.ByteArrayContent
import io.ktor.http.withCharset
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.io.IOException
import java.time.LocalDate

/**
 * AniList API v2 for the client administrators registered, read at every call so a changed client
 * applies at once. Authorization uses the code grant and the code is exchanged on the server with
 * the client secret; the token lasts a year and AniList offers no refresh, so an expired one needs a
 * new authorization. Search, progress and the list entry use GraphQL (`Page.media`,
 * `Media.mediaListEntry`, `SaveMediaListEntry`). Progress is the entry's `progress`; the status
 * becomes `CURRENT` for a new entry and `COMPLETED` once every chapter is read.
 */
class AniListTracker(
    private val client: () -> TrackerClient?,
    private val authBase: String = "https://anilist.co/api/v2/oauth",
    private val graphqlUrl: String = "https://graphql.anilist.co",
    private val http: OutboundClient = trackerHttpClient(),
    private val now: () -> Long = System::currentTimeMillis,
) : TrackerProvider {
    override val id = "anilist"
    override val name = "AniList"
    override val authKind = TrackerAuthKind.OAUTH
    override val available: Boolean get() = registered(client()) != null
    override val requiresClient = true

    /**
     * AniList has no endpoint for a client alone. A code exchange with a code that cannot be valid
     * tells them apart: an unknown client or a wrong secret answers `invalid_client`, a known one
     * fails later on the code itself.
     */
    override fun testClient(client: TrackerClient) {
        val registered = registered(client) ?: throw TrackerFailure(TrackerFailure.INVALID_CREDENTIALS)
        val body =
            buildJsonObject {
                put("grant_type", "authorization_code")
                put("client_id", registered.clientId)
                put("client_secret", registered.clientSecret)
                put("code", "manga-happiness-client-test")
            }
        try {
            val response = http.exchange(HttpMethod.Post, "$authBase/token", emptyMap(), json(body), MAX_BYTES - 1)
            val text = response.body.copyOf(minOf(response.body.size, MAX_BYTES)).toString(Charsets.UTF_8)
            val error = runCatching { JsonValues.parse(text).at("error").text("") }.getOrDefault("")
            when {
                response.code == 429 -> throw TrackerFailure(
                    TrackerFailure.RATE_LIMITED,
                    true,
                    response.retryAfter?.toLongOrNull(),
                )

                response.code >= 500 -> throw TrackerFailure(TrackerFailure.UNAVAILABLE, true)

                error == "invalid_client" || response.code == 401 -> throw TrackerFailure(TrackerFailure.INVALID_CREDENTIALS)

                response.code == 400 -> Unit

                else -> throw TrackerFailure(TrackerFailure.UNAVAILABLE, true)
            }
        } catch (_: IOException) {
            throw TrackerFailure(TrackerFailure.UNAVAILABLE, true)
        }
    }

    /** The code grant; AniList takes no PKCE, so [verifier] stays unused and [state] protects the flow. */
    override fun authorizationUrl(
        state: String,
        verifier: String,
        redirectUri: String,
    ): String =
        urlWith(
            "$authBase/authorize",
            "client_id" to required().clientId,
            "redirect_uri" to redirectUri,
            "response_type" to "code",
            "state" to state,
        )

    override fun exchange(
        code: String,
        verifier: String,
        redirectUri: String,
    ): TrackerCredentials {
        val registered = required()
        val body =
            buildJsonObject {
                put("grant_type", "authorization_code")
                put("client_id", registered.clientId)
                put("client_secret", registered.clientSecret)
                put("redirect_uri", redirectUri)
                put("code", code)
            }
        val answer = send("$authBase/token", emptyMap(), body, TrackerFailure.INVALID_CREDENTIALS, tokenRequest = true)
        val access = answer.at("access_token").text("")
        if (access.isEmpty()) throw TrackerFailure(TrackerFailure.UNAVAILABLE, true)
        val lifetime = answer.at("expires_in").long(0)
        return TrackerCredentials(access, null, if (lifetime > 0) now() + lifetime * 1000 else null)
    }

    override fun account(credentials: TrackerCredentials): TrackerAccount {
        val viewer = query(credentials, "query { Viewer { id name } }").at("Viewer")
        val id = viewer.at("id").takeIf { it.isNumber() }?.text("") ?: throw TrackerFailure(TrackerFailure.UNAVAILABLE, true)
        return TrackerAccount(id, viewer.at("name").text(""))
    }

    override fun search(
        credentials: TrackerCredentials,
        query: String,
    ): List<TrackerWork> {
        val variables = buildJsonObject { put("search", query.take(MAX_QUERY)) }
        return query(credentials, SEARCH, variables)
            .at("Page")
            .at("media")
            .items()
            .filterIsInstance<JsonObject>()
            .filterNot { it.at("format").text("") == "NOVEL" }
            .map { media ->
                val remoteId = media.at("id").text("")
                val titles = media.at("title")
                val title =
                    listOf("userPreferred", "romaji", "english", "native")
                        .firstNotNullOfOrNull {
                            titles
                                .at(it)
                                ?.takeIf { value -> value.isText() }
                                ?.text("")
                                ?.takeIf(String::isNotBlank)
                        }.orEmpty()
                TrackerWork(
                    remoteId,
                    title,
                    (listOf(titles.at("romaji"), titles.at("english"), titles.at("native")) + media.at("synonyms").items())
                        .mapNotNull { it.takeIf { value -> value.isText() }?.text("")?.takeIf(String::isNotBlank) }
                        .filter { it != title }
                        .distinct(),
                    media.at("format").text("").ifBlank { null },
                    media
                        .at("startDate")
                        .at("year")
                        .int(0)
                        .takeIf { it > 0 },
                    media.at("chapters").int(0).takeIf { it > 0 },
                    media.at("volumes").int(0).takeIf { it > 0 },
                    media
                        .at("coverImage")
                        .at("medium")
                        .text("")
                        .ifBlank { null },
                    media.at("siteUrl").text("").ifBlank { "https://anilist.co/manga/$remoteId" },
                )
            }
    }

    override fun progress(
        credentials: TrackerCredentials,
        remoteId: String,
    ): TrackerProgress? {
        val media = media(credentials, remoteId)
        val total = media.at("chapters").int(0).takeIf { it > 0 }
        val listed = media.at("mediaListEntry").asObject() ?: return null
        return TrackerProgress(listed.at("progress").int(0), listed.at("status").text("").ifBlank { null }, total)
    }

    override fun updateProgress(
        credentials: TrackerCredentials,
        remoteId: String,
        chaptersRead: Int,
    ): TrackerProgress {
        val current = progress(credentials, remoteId)
        val total = current?.totalChapters ?: media(credentials, remoteId).at("chapters").int(0).takeIf { it > 0 }
        val chapters = total?.let { chaptersRead.coerceAtMost(it) } ?: chaptersRead
        val arguments = linkedMapOf<String, Any>("mediaId" to validId(remoteId).toInt(), "progress" to chapters)
        when {
            total != null && chapters >= total -> arguments["status"] = Literal("COMPLETED")
            current?.status == null || current.status == "PLANNING" -> arguments["status"] = Literal("CURRENT")
        }
        val saved = save(credentials, arguments)
        return TrackerProgress(saved.at("progress").int(chapters), saved.at("status").text("").ifBlank { null }, total)
    }

    override fun entry(
        credentials: TrackerCredentials,
        remoteId: String,
    ): TrackerEntry? {
        val media = media(credentials, remoteId)
        val total = media.at("chapters").int(0).takeIf { it > 0 }
        val listed = media.at("mediaListEntry").asObject() ?: return null
        return entry(listed, total)
    }

    /**
     * Writes every edited field. The score goes as `scoreRaw` (0 to 100, 0 for none), so it holds
     * whatever scoring format the account uses; dates are sent only when set, as for MyAnimeList.
     */
    override fun saveEntry(
        credentials: TrackerCredentials,
        remoteId: String,
        entry: TrackerEntry,
    ): TrackerEntry {
        val total = entry.totalChapters ?: media(credentials, remoteId).at("chapters").int(0).takeIf { it > 0 }
        val chapters = total?.let { entry.chaptersRead.coerceAtMost(it) } ?: entry.chaptersRead
        val arguments =
            linkedMapOf<String, Any>(
                "mediaId" to validId(remoteId).toInt(),
                "status" to Literal(STATUSES.getValue(entry.status)),
                "progress" to chapters,
                "scoreRaw" to (entry.score ?: 0) * 10,
            )
        entry.startDate?.let { arguments["startedAt"] = Literal(fuzzy(it)) }
        entry.finishDate?.let { arguments["completedAt"] = Literal(fuzzy(it)) }
        return entry(save(credentials, arguments), total)
    }

    private fun entry(
        listed: JsonObject,
        total: Int?,
    ): TrackerEntry {
        val status = STATUSES.entries.firstOrNull { it.value == listed.at("status").text("") }?.key ?: TrackerListStatus.READING
        val read = listed.at("progress").int(0).coerceAtLeast(0)
        val start = date(listed.at("startedAt"))
        // A finish before the start cannot be edited back; it is shown as unset.
        val finish = date(listed.at("completedAt"))?.takeIf { start == null || it >= start }
        return TrackerEntry(
            status,
            total?.let { read.coerceAtMost(it) } ?: read,
            listed
                .at("score")
                .double(0.0)
                .toInt()
                .takeIf { it in 1..10 },
            start,
            finish,
            total,
        )
    }

    private fun media(
        credentials: TrackerCredentials,
        remoteId: String,
    ): JsonObject {
        val variables = buildJsonObject { put("id", validId(remoteId).toInt()) }
        return query(credentials, MEDIA, variables).at("Media").asObject()
            ?: throw TrackerFailure(TrackerFailure.REJECTED)
    }

    /** `SaveMediaListEntry` with only the given arguments, so nothing left out is cleared. */
    private fun save(
        credentials: TrackerCredentials,
        arguments: Map<String, Any>,
    ): JsonObject {
        val list = arguments.entries.joinToString(", ") { (key, value) -> "$key: ${if (value is Literal) value.text else value}" }
        return query(credentials, "mutation { SaveMediaListEntry($list) { $ENTRY_FIELDS } }")
            .at("SaveMediaListEntry")
            .asObject() ?: throw TrackerFailure(TrackerFailure.UNAVAILABLE, true)
    }

    private fun query(
        credentials: TrackerCredentials,
        query: String,
        variables: JsonObject = JsonObject(emptyMap()),
    ): JsonElement? {
        val body = JsonObject(mapOf("query" to JsonPrimitive(query), "variables" to variables))
        return send(graphqlUrl, mapOf("Authorization" to "Bearer ${credentials.accessToken}"), body, TrackerFailure.AUTHENTICATION_REQUIRED)
            .at("data")
    }

    private fun json(body: JsonObject) = ByteArrayContent(JsonValues.print(body).toByteArray(), JSON)

    /**
     * One request; statuses and GraphQL errors become typed failures and bodies are never logged or
     * forwarded. AniList answers an expired or revoked token with 400 `Invalid token` or 401.
     */
    private fun send(
        url: String,
        headers: Map<String, String>,
        payload: JsonObject,
        refused: String,
        tokenRequest: Boolean = false,
    ): JsonObject {
        try {
            val response = http.exchange(HttpMethod.Post, url, headers + ACCEPT, json(payload), MAX_BYTES)
            val bytes = response.body
            if (bytes.size > MAX_BYTES) throw TrackerFailure(TrackerFailure.UNAVAILABLE, true)
            val body = parseObject(bytes)
            val errors = (body?.get("errors") as? JsonArray)?.takeIf { it.isNotEmpty() }
            val invalidToken =
                errors?.any { error ->
                    error.at("status").int(0) == 401 ||
                        error.at("message").text("").contains("invalid token", ignoreCase = true)
                } == true
            when {
                response.code == 401 || invalidToken || (tokenRequest && response.code == 400) -> {
                    throw TrackerFailure(refused)
                }

                response.code == 429 -> {
                    throw TrackerFailure(TrackerFailure.RATE_LIMITED, true, response.retryAfter?.toLongOrNull())
                }

                response.code >= 500 -> {
                    throw TrackerFailure(TrackerFailure.UNAVAILABLE, true)
                }

                !response.isSuccessful || errors != null -> {
                    throw TrackerFailure(TrackerFailure.REJECTED)
                }
            }
            return body ?: throw TrackerFailure(TrackerFailure.UNAVAILABLE, true)
        } catch (_: IOException) {
            throw TrackerFailure(TrackerFailure.UNAVAILABLE, true)
        }
    }

    /** The registered client; the code grant needs its secret too. */
    private fun registered(value: TrackerClient?): TrackerClient? =
        value?.takeIf { it.clientId.isNotBlank() && !it.clientSecret.isNullOrBlank() }

    private fun required(): TrackerClient = registered(client()) ?: throw TrackerFailure(TrackerFailure.INVALID_CREDENTIALS)

    private fun validId(remoteId: String): String {
        if (!remoteId.matches(Regex("\\d{1,9}"))) throw TrackerFailure(TrackerFailure.REJECTED)
        return remoteId
    }

    /** Full dates only: AniList also keeps partial ones (a year alone), which are left unchanged. */
    private fun date(node: JsonElement?): LocalDate? {
        val year = node.at("year").int(0)
        val month = node.at("month").int(0)
        val day = node.at("day").int(0)
        if (year <= 0 || month <= 0 || day <= 0) return null
        return runCatching { LocalDate.of(year, month, day) }.getOrNull()
    }

    private fun fuzzy(date: LocalDate) = "{ year: ${date.year}, month: ${date.monthValue}, day: ${date.dayOfMonth} }"

    /** A GraphQL argument written as is: an enum value or an input object. */
    private class Literal(
        val text: String,
    )

    private companion object {
        val JSON = ContentType.Application.Json.withCharset(Charsets.UTF_8)
        val ACCEPT = mapOf("Accept" to "application/json")
        const val MAX_QUERY = 64
        const val MAX_BYTES = 2 * 1024 * 1024
        const val ENTRY_FIELDS =
            "status progress score(format: POINT_10) startedAt { year month day } completedAt { year month day }"
        const val SEARCH =
            "query (\$search: String) { Page(perPage: 20) { media(search: \$search, type: MANGA, sort: SEARCH_MATCH) { " +
                "id title { userPreferred romaji english native } synonyms format startDate { year } chapters volumes " +
                "coverImage { medium } siteUrl } } }"
        const val MEDIA =
            "query (\$id: Int) { Media(id: \$id, type: MANGA) { id chapters mediaListEntry { $ENTRY_FIELDS } } }"
        val STATUSES =
            mapOf(
                TrackerListStatus.READING to "CURRENT",
                TrackerListStatus.COMPLETED to "COMPLETED",
                TrackerListStatus.ON_HOLD to "PAUSED",
                TrackerListStatus.DROPPED to "DROPPED",
                TrackerListStatus.PLANNED to "PLANNING",
                TrackerListStatus.REREADING to "REPEATING",
            )
    }
}
