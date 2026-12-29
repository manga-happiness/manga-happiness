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
import io.ktor.http.HttpMethod
import io.ktor.http.content.OutgoingContent
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import java.io.IOException
import java.time.LocalDate

/**
 * MyAnimeList API v2 for the client administrators registered, read at every call so a changed
 * client applies at once. Authorization uses the code grant with PKCE `plain` (the only method MAL
 * accepts) and the code is exchanged on the server with the client secret when the client has one. Progress is the list's `num_chapters_read`; the list
 * status becomes `reading` for a new entry and `completed` once every chapter is read.
 */
class MyAnimeListTracker(
    private val client: () -> TrackerClient?,
    private val authBase: String = "https://myanimelist.net/v1/oauth2",
    private val apiBase: String = "https://api.myanimelist.net/v2",
    private val http: OutboundClient = trackerHttpClient(),
    private val now: () -> Long = System::currentTimeMillis,
) : TrackerProvider {
    override val id = "myanimelist"
    override val name = "MyAnimeList"
    override val authKind = TrackerAuthKind.OAUTH
    override val available: Boolean get() = client()?.clientId?.isNotBlank() == true
    override val requiresClient = true

    /**
     * A public search with the client id alone, as MAL allows for data that needs no user. MAL
     * answers an unknown id with `400 Invalid client id` and a missing one with `403`.
     */
    override fun testClient(client: TrackerClient) {
        call(
            HttpMethod.Get,
            api("manga", "q" to "one", "limit" to "1"),
            mapOf("X-MAL-CLIENT-ID" to client.clientId),
            refused = TrackerFailure.INVALID_CREDENTIALS,
            clientCheck = true,
        )
    }

    override fun authorizationUrl(
        state: String,
        verifier: String,
        redirectUri: String,
    ): String =
        urlWith(
            "$authBase/authorize",
            "response_type" to "code",
            "client_id" to registered().clientId,
            "code_challenge" to verifier,
            "code_challenge_method" to "plain",
            "state" to state,
            "redirect_uri" to redirectUri,
        )

    /**
     * MAL answers its authorization page with `401 invalid_client` and a Basic challenge, which a
     * browser shows as a password prompt, when the client is unknown or [redirectUri] is not exactly
     * one of its registered addresses. The page is asked without a user and with throwaway values.
     */
    override fun checkRedirect(redirectUri: String) {
        val url = authorizationUrl("manga-happiness-redirect-check", "x".repeat(MIN_VERIFIER), redirectUri)
        val status =
            try {
                http.exchange(HttpMethod.Get, url, emptyMap(), limit = MAX_BYTES).code
            } catch (_: IOException) {
                return
            }
        if (status == 401) throw TrackerFailure(TrackerFailure.REDIRECT_REFUSED, redirectUri = redirectUri)
    }

    override fun exchange(
        code: String,
        verifier: String,
        redirectUri: String,
    ): TrackerCredentials =
        token(
            listOf("grant_type" to "authorization_code", "code" to code, "code_verifier" to verifier, "redirect_uri" to redirectUri),
            refused = TrackerFailure.INVALID_CREDENTIALS,
        )

    override fun refresh(credentials: TrackerCredentials): TrackerCredentials {
        val refreshToken = credentials.refreshToken ?: throw TrackerFailure(TrackerFailure.AUTHENTICATION_REQUIRED)
        return token(
            listOf("grant_type" to "refresh_token", "refresh_token" to refreshToken),
            refused = TrackerFailure.AUTHENTICATION_REQUIRED,
        )
    }

    override fun account(credentials: TrackerCredentials): TrackerAccount {
        val user = get(credentials, api("users/@me"))
        val id = user.at("id").takeIf { it.isNumber() || it.isText() }?.text("") ?: throw TrackerFailure(TrackerFailure.UNAVAILABLE, true)
        return TrackerAccount(id, user.at("name").text(""))
    }

    override fun search(
        credentials: TrackerCredentials,
        query: String,
    ): List<TrackerWork> {
        val url =
            api(
                "manga",
                "q" to query.take(MAX_QUERY),
                "limit" to SEARCH_LIMIT.toString(),
                "nsfw" to "true",
                "fields" to "id,title,alternative_titles,media_type,start_date,num_chapters,num_volumes,main_picture",
            )
        return get(credentials, url)
            .at("data")
            .items()
            .mapNotNull { it.at("node").asObject() }
            .filterNot { it.at("media_type").text("").contains("novel") }
            .map { node ->
                val remoteId = node.at("id").text("")
                TrackerWork(
                    remoteId,
                    node.at("title").text(""),
                    alternativeTitles(node.at("alternative_titles")),
                    node.at("media_type").text("").ifBlank { null },
                    node
                        .at("start_date")
                        .text("")
                        .take(4)
                        .toIntOrNull(),
                    node.at("num_chapters").int(0).takeIf { it > 0 },
                    node.at("num_volumes").int(0).takeIf { it > 0 },
                    node
                        .at("main_picture")
                        .at("medium")
                        .text("")
                        .ifBlank { null },
                    "https://myanimelist.net/manga/$remoteId",
                )
            }
    }

    override fun progress(
        credentials: TrackerCredentials,
        remoteId: String,
    ): TrackerProgress? {
        val work = get(credentials, api("manga/${validId(remoteId)}", "fields" to "num_chapters,my_list_status"))
        val total = work.at("num_chapters").int(0).takeIf { it > 0 }
        val status = work.at("my_list_status").asObject() ?: return null
        return TrackerProgress(status.at("num_chapters_read").int(0), status.at("status").text("").ifBlank { null }, total)
    }

    override fun updateProgress(
        credentials: TrackerCredentials,
        remoteId: String,
        chaptersRead: Int,
    ): TrackerProgress {
        val current = progress(credentials, remoteId)
        val total = current?.totalChapters ?: totalChapters(credentials, remoteId)
        val chapters = total?.let { chaptersRead.coerceAtMost(it) } ?: chaptersRead
        val form = mutableListOf("num_chapters_read" to chapters.toString())
        when {
            total != null && chapters >= total -> form.add("status" to "completed")
            current?.status == null || current.status == "plan_to_read" -> form.add("status" to "reading")
        }
        val saved = put(credentials, api("manga/${validId(remoteId)}/my_list_status"), form)
        return TrackerProgress(saved.at("num_chapters_read").int(chapters), saved.at("status").text("").ifBlank { null }, total)
    }

    override fun entry(
        credentials: TrackerCredentials,
        remoteId: String,
    ): TrackerEntry? {
        val url = api("manga/${validId(remoteId)}", "fields" to "num_chapters,my_list_status{start_date,finish_date}")
        val work = get(credentials, url)
        val total = work.at("num_chapters").int(0).takeIf { it > 0 }
        val listed = work.at("my_list_status").asObject() ?: return null
        return entry(listed, total)
    }

    /**
     * Writes every edited field, as Komikku does: re-reading is `reading` with `is_rereading`, a
     * missing score is 0, and dates are sent only when set, since MAL keeps a date once given.
     */
    override fun saveEntry(
        credentials: TrackerCredentials,
        remoteId: String,
        entry: TrackerEntry,
    ): TrackerEntry {
        val total = entry.totalChapters ?: totalChapters(credentials, remoteId)
        val chapters = total?.let { entry.chaptersRead.coerceAtMost(it) } ?: entry.chaptersRead
        val form =
            mutableListOf(
                "status" to STATUSES.getValue(entry.status),
                "is_rereading" to (entry.status == TrackerListStatus.REREADING).toString(),
                "score" to (entry.score ?: 0).toString(),
                "num_chapters_read" to chapters.toString(),
            )
        entry.startDate?.let { form.add("start_date" to it.toString()) }
        entry.finishDate?.let { form.add("finish_date" to it.toString()) }
        return entry(put(credentials, api("manga/${validId(remoteId)}/my_list_status"), form), total)
    }

    private fun entry(
        listed: JsonObject,
        total: Int?,
    ): TrackerEntry {
        val status =
            when {
                listed.at("is_rereading").bool(false) -> TrackerListStatus.REREADING
                else -> STATUSES.entries.firstOrNull { it.value == listed.at("status").text("") }?.key ?: TrackerListStatus.READING
            }
        val read = listed.at("num_chapters_read").int(0).coerceAtLeast(0)
        val start = date(listed.at("start_date"))
        // A finish before the start cannot be edited back; it is shown as unset.
        val finish = date(listed.at("finish_date"))?.takeIf { start == null || it >= start }
        return TrackerEntry(
            status,
            total?.let { read.coerceAtMost(it) } ?: read,
            listed.at("score").int(0).takeIf { it in 1..10 },
            start,
            finish,
            total,
        )
    }

    /** Full dates only: MAL also keeps partial ones (`2021-05`), which are left unchanged. */
    private fun date(node: JsonElement?): LocalDate? =
        node.text("").takeIf { it.length == 10 }?.let { runCatching { LocalDate.parse(it) }.getOrNull() }

    private fun totalChapters(
        credentials: TrackerCredentials,
        remoteId: String,
    ): Int? =
        get(credentials, api("manga/${validId(remoteId)}", "fields" to "num_chapters"))
            .at("num_chapters")
            .int(0)
            .takeIf { it > 0 }

    private fun token(
        fields: List<Pair<String, String>>,
        refused: String,
    ): TrackerCredentials {
        val registered = registered()
        val form = mutableListOf("client_id" to registered.clientId)
        registered.clientSecret?.takeIf(String::isNotBlank)?.let { form.add("client_secret" to it) }
        form.addAll(fields)
        val body = call(HttpMethod.Post, "$authBase/token", emptyMap(), formBody(form), refused, tokenRequest = true)
        val access = body.at("access_token").text("")
        if (access.isEmpty()) throw TrackerFailure(TrackerFailure.UNAVAILABLE, true)
        val lifetime = body.at("expires_in").long(0)
        return TrackerCredentials(
            access,
            body.at("refresh_token").text("").ifBlank { null },
            if (lifetime > 0) now() + lifetime * 1000 else null,
        )
    }

    private fun get(
        credentials: TrackerCredentials,
        url: String,
    ): JsonObject = call(HttpMethod.Get, url, bearer(credentials), refused = TrackerFailure.AUTHENTICATION_REQUIRED)

    private fun put(
        credentials: TrackerCredentials,
        url: String,
        form: List<Pair<String, String>>,
    ): JsonObject = call(HttpMethod.Put, url, bearer(credentials), formBody(form), TrackerFailure.AUTHENTICATION_REQUIRED)

    private fun bearer(credentials: TrackerCredentials) = mapOf("Authorization" to "Bearer ${credentials.accessToken}")

    /** One request; statuses become typed failures and bodies are never logged or forwarded. */
    private fun call(
        method: HttpMethod,
        url: String,
        headers: Map<String, String>,
        body: OutgoingContent? = null,
        refused: String,
        tokenRequest: Boolean = false,
        clientCheck: Boolean = false,
    ): JsonObject {
        try {
            val response = http.exchange(method, url, headers + ("Accept" to "application/json"), body, MAX_BYTES)
            val bytes = response.body
            when {
                response.code == 401 || (tokenRequest && response.code == 400) || (clientCheck && response.code in CLIENT_REFUSED) -> {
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

    /** The registered client; without one the provider is unavailable and nothing is sent. */
    private fun registered(): TrackerClient =
        client()?.takeIf { it.clientId.isNotBlank() } ?: throw TrackerFailure(TrackerFailure.INVALID_CREDENTIALS)

    private fun api(
        path: String,
        vararg parameters: Pair<String, String>,
    ): String = urlWith("$apiBase/$path", *parameters)

    private fun validId(remoteId: String): String {
        if (!remoteId.matches(Regex("\\d{1,12}"))) throw TrackerFailure(TrackerFailure.REJECTED)
        return remoteId
    }

    private fun alternativeTitles(node: JsonElement?): List<String> =
        (listOf(node.at("en"), node.at("ja")) + node.at("synonyms").items())
            .mapNotNull { it.takeIf { value -> value.isText() }?.text("")?.takeIf(String::isNotBlank) }
            .distinct()

    private companion object {
        const val MAX_QUERY = 64

        /** The shortest PKCE verifier (RFC 7636). */
        const val MIN_VERIFIER = 43
        val CLIENT_REFUSED = setOf(400, 403)
        val STATUSES =
            mapOf(
                TrackerListStatus.READING to "reading",
                TrackerListStatus.COMPLETED to "completed",
                TrackerListStatus.ON_HOLD to "on_hold",
                TrackerListStatus.DROPPED to "dropped",
                TrackerListStatus.PLANNED to "plan_to_read",
                TrackerListStatus.REREADING to "reading",
            )
        const val SEARCH_LIMIT = 20
        const val MAX_BYTES = 2 * 1024 * 1024
    }
}
