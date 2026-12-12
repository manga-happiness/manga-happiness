package app.mangahappiness.infrastructure.trackers

import app.mangahappiness.application.TrackerFailure
import app.mangahappiness.application.TrackerProvider
import app.mangahappiness.application.models.TrackerAccount
import app.mangahappiness.application.models.TrackerAuthKind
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
import io.ktor.http.content.OutgoingContent
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import java.io.IOException
import java.security.MessageDigest
import java.time.LocalDate
import java.util.HexFormat
import java.util.concurrent.ConcurrentHashMap

/**
 * Kitsu's JSON:API (`kitsu.app/api/edge`). Kitsu offers only the OAuth password grant and no app
 * registration; its API documentation lets `client_id` and `client_secret` be omitted, so nothing is
 * configured on the server. The account's email and password are exchanged once and never kept; the
 * access and refresh tokens are. Progress is the library
 * entry's `progress`; a new entry starts as `current` and becomes `completed` once every chapter is
 * read. The account id each call needs is looked up once per token and kept in memory only.
 */
class KitsuTracker(
    private val apiBase: String = "https://kitsu.app/api/edge",
    private val tokenUrl: String = "https://kitsu.app/api/oauth/token",
    private val siteBase: String = "https://kitsu.app",
    private val http: OutboundClient = trackerHttpClient(),
    private val now: () -> Long = System::currentTimeMillis,
) : TrackerProvider {
    private val accounts = ConcurrentHashMap<String, String>()

    override val id = "kitsu"
    override val name = "Kitsu"
    override val authKind = TrackerAuthKind.PASSWORD
    override val available = true

    override fun signIn(
        username: String,
        password: String,
    ): TrackerCredentials =
        token(
            listOf("grant_type" to "password", "username" to username, "password" to password),
            refused = TrackerFailure.INVALID_CREDENTIALS,
        )

    override fun refresh(credentials: TrackerCredentials): TrackerCredentials {
        val refreshToken = credentials.refreshToken ?: throw TrackerFailure(TrackerFailure.AUTHENTICATION_REQUIRED)
        return token(listOf("grant_type" to "refresh_token", "refresh_token" to refreshToken), TrackerFailure.AUTHENTICATION_REQUIRED)
    }

    override fun account(credentials: TrackerCredentials): TrackerAccount {
        val user =
            get(credentials, api("users", "filter[self]" to "true"))
                .at("data")
                .items()
                .firstOrNull { it is JsonObject } ?: throw TrackerFailure(TrackerFailure.AUTHENTICATION_REQUIRED)
        val id = user.at("id").text("").ifBlank { throw TrackerFailure(TrackerFailure.UNAVAILABLE, true) }
        remember(credentials, id)
        return TrackerAccount(id, user.at("attributes").at("name").text(""))
    }

    override fun search(
        credentials: TrackerCredentials,
        query: String,
    ): List<TrackerWork> {
        val url =
            api("manga", "filter[text]" to query.take(MAX_QUERY), "page[limit]" to SEARCH_LIMIT.toString())
        return get(credentials, url)
            .at("data")
            .items()
            .filterIsInstance<JsonObject>()
            .filterNot { it.at("attributes").at("subtype").text("") == "novel" }
            .map { manga ->
                val remoteId = manga.at("id").text("")
                val attributes = manga.at("attributes")
                val title = attributes.at("canonicalTitle").text("")
                val slug = attributes.at("slug").text("").ifBlank { remoteId }
                TrackerWork(
                    remoteId,
                    title,
                    (attributes.at("titles").items() + attributes.at("abbreviatedTitles").items())
                        .mapNotNull { it.takeIf { value -> value.isText() }?.text("")?.takeIf(String::isNotBlank) }
                        .filter { it != title }
                        .distinct(),
                    attributes.at("subtype").text("").ifBlank { null },
                    attributes
                        .at("startDate")
                        .text("")
                        .take(4)
                        .toIntOrNull(),
                    attributes.at("chapterCount").int(0).takeIf { it > 0 },
                    attributes.at("volumeCount").int(0).takeIf { it > 0 },
                    attributes
                        .at("posterImage")
                        .at("small")
                        .text("")
                        .ifBlank { null },
                    "$siteBase/manga/$slug",
                )
            }
    }

    override fun progress(
        credentials: TrackerCredentials,
        remoteId: String,
    ): TrackerProgress? {
        val (listed, total) = listed(credentials, remoteId)
        val attributes = listed?.at("attributes") ?: return null
        return TrackerProgress(attributes.at("progress").int(0), attributes.at("status").text("").ifBlank { null }, total)
    }

    override fun updateProgress(
        credentials: TrackerCredentials,
        remoteId: String,
        chaptersRead: Int,
    ): TrackerProgress {
        val (listed, known) = listed(credentials, remoteId)
        val total = known ?: if (listed == null) totalChapters(credentials, remoteId) else null
        val chapters = total?.let { chaptersRead.coerceAtMost(it) } ?: chaptersRead
        val current = listed?.let { it.at("attributes").at("status").text("") }
        val attributes = linkedMapOf<String, JsonElement>("progress" to JsonPrimitive(chapters))
        when {
            total != null && chapters >= total -> attributes["status"] = JsonPrimitive("completed")
            current.isNullOrEmpty() || current == "planned" -> attributes["status"] = JsonPrimitive("current")
        }
        val saved = write(credentials, remoteId, listed, JsonObject(attributes)).at("data").at("attributes")
        return TrackerProgress(saved.at("progress").int(chapters), saved.at("status").text("").ifBlank { null }, total)
    }

    override fun entry(
        credentials: TrackerCredentials,
        remoteId: String,
    ): TrackerEntry? {
        val (listed, total) = listed(credentials, remoteId)
        return listed?.let { entry(it.at("attributes"), total) }
    }

    /**
     * Writes every edited field: re-reading is `current` with `reconsuming`, the score goes as
     * `ratingTwenty` (twice the 1 to 10 score, none clears it), and dates are sent only when set,
     * as for the other services.
     */
    override fun saveEntry(
        credentials: TrackerCredentials,
        remoteId: String,
        entry: TrackerEntry,
    ): TrackerEntry {
        val (listed, known) = listed(credentials, remoteId)
        val total = entry.totalChapters ?: known ?: totalChapters(credentials, remoteId)
        val chapters = total?.let { entry.chaptersRead.coerceAtMost(it) } ?: entry.chaptersRead
        val attributes =
            buildJsonObject {
                put("status", STATUSES.getValue(entry.status))
                put("reconsuming", entry.status == TrackerListStatus.REREADING)
                put("progress", chapters)
                put("ratingTwenty", entry.score?.let { it * 2 })
                entry.startDate?.let { put("startedAt", "${it}T00:00:00.000Z") }
                entry.finishDate?.let { put("finishedAt", "${it}T00:00:00.000Z") }
            }
        return entry(write(credentials, remoteId, listed, attributes).at("data").at("attributes"), total)
    }

    private fun entry(
        attributes: JsonElement?,
        total: Int?,
    ): TrackerEntry {
        val status =
            when {
                attributes.at("reconsuming").bool(false) -> {
                    TrackerListStatus.REREADING
                }

                else -> {
                    STATUSES.entries.firstOrNull { it.value == attributes.at("status").text("") }?.key
                        ?: TrackerListStatus.READING
                }
            }
        val read = attributes.at("progress").int(0).coerceAtLeast(0)
        val start = date(attributes.at("startedAt"))
        // A finish before the start cannot be edited back; it is shown as unset.
        val finish = date(attributes.at("finishedAt"))?.takeIf { start == null || it >= start }
        return TrackerEntry(
            status,
            total?.let { read.coerceAtMost(it) } ?: read,
            attributes
                .at("ratingTwenty")
                .int(0)
                .div(2)
                .takeIf { it in 1..10 },
            start,
            finish,
            total,
        )
    }

    /** The account's library entry for the work, if any, with the work's chapter count when Kitsu knows it. */
    private fun listed(
        credentials: TrackerCredentials,
        remoteId: String,
    ): Pair<JsonObject?, Int?> {
        val url =
            api(
                "library-entries",
                "filter[user_id]" to user(credentials),
                "filter[manga_id]" to validId(remoteId),
                "include" to "manga",
            )
        val answer = get(credentials, url)
        val listed =
            answer
                .at("data")
                .items()
                .firstOrNull { it is JsonObject }
                ?.asObject() ?: return null to null
        val total =
            answer
                .at("included")
                .items()
                .firstOrNull { it.at("type").text("") == "manga" && it.at("id").text("") == remoteId }
                ?.at("attributes")
                ?.at("chapterCount")
                ?.int(0)
                ?.takeIf { it > 0 }
        return listed to total
    }

    private fun totalChapters(
        credentials: TrackerCredentials,
        remoteId: String,
    ): Int? =
        get(credentials, api("manga/${validId(remoteId)}"))
            .at("data")
            .at("attributes")
            .at("chapterCount")
            .int(0)
            .takeIf { it > 0 }

    /** Creates the library entry when the work is not listed yet, else updates it. */
    private fun write(
        credentials: TrackerCredentials,
        remoteId: String,
        listed: JsonObject?,
        attributes: JsonObject,
    ): JsonObject {
        val authorization = mapOf("Authorization" to "Bearer ${credentials.accessToken}")
        return if (listed == null) {
            val data =
                buildJsonObject {
                    put("type", "libraryEntries")
                    put("attributes", attributes)
                    putJsonObject("relationships") {
                        putJsonObject("user") {
                            putJsonObject("data") {
                                put("type", "users")
                                put("id", user(credentials))
                            }
                        }
                        putJsonObject("media") {
                            putJsonObject("data") {
                                put("type", "manga")
                                put("id", validId(remoteId))
                            }
                        }
                    }
                }
            send(HttpMethod.Post, api("library-entries"), authorization, body(data), TrackerFailure.AUTHENTICATION_REQUIRED)
        } else {
            val entryId = listed.at("id").text("").ifBlank { throw TrackerFailure(TrackerFailure.UNAVAILABLE, true) }
            val data =
                buildJsonObject {
                    put("type", "libraryEntries")
                    put("attributes", attributes)
                    put("id", entryId)
                }
            send(
                HttpMethod.Patch,
                api("library-entries/${validId(entryId)}"),
                authorization,
                body(data),
                TrackerFailure.AUTHENTICATION_REQUIRED,
            )
        }
    }

    /** JSON:API forbids media type parameters, so the body goes as bytes: no `charset` is added. */
    private fun body(data: JsonObject) = ByteArrayContent(JsonValues.print(JsonObject(mapOf("data" to data))).toByteArray(), JSON_API)

    /** The account id of the credential, looked up once per token. */
    private fun user(credentials: TrackerCredentials): String = accounts[fingerprint(credentials)] ?: account(credentials).id

    private fun remember(
        credentials: TrackerCredentials,
        id: String,
    ) {
        if (accounts.size >= MAX_ACCOUNTS) accounts.clear()
        accounts[fingerprint(credentials)] = id
    }

    private fun fingerprint(credentials: TrackerCredentials): String =
        HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(credentials.accessToken.toByteArray()))

    private fun token(
        fields: List<Pair<String, String>>,
        refused: String,
    ): TrackerCredentials {
        val answer = send(HttpMethod.Post, tokenUrl, emptyMap(), formBody(fields), refused, tokenRequest = true)
        val access = answer.at("access_token").text("")
        if (access.isEmpty()) throw TrackerFailure(TrackerFailure.UNAVAILABLE, true)
        val lifetime = answer.at("expires_in").long(0)
        return TrackerCredentials(
            access,
            answer.at("refresh_token").text("").ifBlank { null },
            if (lifetime > 0) now() + lifetime * 1000 else null,
        )
    }

    private fun get(
        credentials: TrackerCredentials,
        url: String,
    ): JsonObject =
        send(
            HttpMethod.Get,
            url,
            mapOf("Authorization" to "Bearer ${credentials.accessToken}"),
            null,
            TrackerFailure.AUTHENTICATION_REQUIRED,
        )

    /** One request; statuses become typed failures and bodies are never logged or forwarded. */
    private fun send(
        method: HttpMethod,
        url: String,
        headers: Map<String, String>,
        body: OutgoingContent?,
        refused: String,
        tokenRequest: Boolean = false,
    ): JsonObject {
        try {
            val accept = if (tokenRequest) "application/json" else JSON_API_TYPE
            val response = http.exchange(method, url, headers + ("Accept" to accept), body, MAX_BYTES)
            val bytes = response.body
            when {
                response.code == 401 || (tokenRequest && response.code == 400) -> {
                    throw TrackerFailure(refused)
                }

                response.code == 429 -> {
                    throw TrackerFailure(TrackerFailure.RATE_LIMITED, true, response.retryAfter?.toLongOrNull())
                }

                response.code >= 500 -> {
                    throw TrackerFailure(TrackerFailure.UNAVAILABLE, true)
                }

                !response.isSuccessful -> {
                    throw TrackerFailure(TrackerFailure.REJECTED)
                }

                bytes.size > MAX_BYTES -> {
                    throw TrackerFailure(TrackerFailure.UNAVAILABLE, true)
                }
            }
            return parseObject(bytes) ?: throw TrackerFailure(TrackerFailure.UNAVAILABLE, true)
        } catch (_: IOException) {
            throw TrackerFailure(TrackerFailure.UNAVAILABLE, true)
        }
    }

    private fun api(
        path: String,
        vararg parameters: Pair<String, String>,
    ): String = urlWith("$apiBase/$path", *parameters)

    private fun validId(remoteId: String): String {
        if (!remoteId.matches(Regex("\\d{1,12}"))) throw TrackerFailure(TrackerFailure.REJECTED)
        return remoteId
    }

    /** The date part of Kitsu's timestamps. */
    private fun date(node: JsonElement?): LocalDate? =
        node.text("").takeIf { it.length >= 10 }?.let { runCatching { LocalDate.parse(it.take(10)) }.getOrNull() }

    private companion object {
        const val JSON_API_TYPE = "application/vnd.api+json"
        val JSON_API = ContentType.parse(JSON_API_TYPE)
        const val MAX_QUERY = 64
        const val SEARCH_LIMIT = 20
        const val MAX_ACCOUNTS = 1000
        const val MAX_BYTES = 2 * 1024 * 1024
        val STATUSES =
            mapOf(
                TrackerListStatus.READING to "current",
                TrackerListStatus.COMPLETED to "completed",
                TrackerListStatus.ON_HOLD to "on_hold",
                TrackerListStatus.DROPPED to "dropped",
                TrackerListStatus.PLANNED to "planned",
                TrackerListStatus.REREADING to "current",
            )
    }
}
