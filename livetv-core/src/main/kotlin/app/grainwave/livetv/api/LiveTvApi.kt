// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.api

import app.grainwave.livetv.session.SiloSessionProvider
import io.ktor.client.HttpClient
import io.ktor.client.call.body
import io.ktor.client.engine.okhttp.OkHttp
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.plugins.contentnegotiation.ContentNegotiation
import io.ktor.client.plugins.timeout
import io.ktor.client.request.HttpRequestBuilder
import io.ktor.client.request.delete
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.put
import io.ktor.client.request.setBody
import io.ktor.client.request.url
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsChannel
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.appendPathSegments
import io.ktor.http.contentType
import io.ktor.http.isSuccess
import io.ktor.http.takeFrom
import io.ktor.serialization.kotlinx.json.json
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json

/** Lenient JSON configuration shared by the Live TV gateway client and tests. */
val LiveTvJson: Json = Json {
    ignoreUnknownKeys = true
    isLenient = true
    explicitNulls = false
    coerceInputValues = true
}

/** Result wrapper for calls against the Live TV gateway API. */
sealed interface GatewayResult<out T> {
    data class Success<T>(val data: T, val etag: String? = null) : GatewayResult<T>
    data object NotModified : GatewayResult<Nothing>
    data class Problem(
        val status: Int,
        val code: String,
        val title: String = "",
        val detail: String = "",
    ) : GatewayResult<Nothing>

    data class NetworkError(val cause: Throwable) : GatewayResult<Nothing>
}

/** Creates the OkHttp-backed Ktor client used for Live TV gateway requests. */
fun createLiveTvHttpClient(): HttpClient = HttpClient(OkHttp) {
    install(ContentNegotiation) {
        json(LiveTvJson)
    }
    install(HttpTimeout) {
        connectTimeoutMillis = 5_000L
        requestTimeoutMillis = 15_000L
        socketTimeoutMillis = 15_000L
    }
}

/**
 * HTTP client for the Grainwave Live TV gateway (`/livetv/api/v1`).
 *
 * Attaches the Silo bearer token from [sessionProvider], refreshes once on 401 and retries
 * once, and reports `403 livetv_not_enabled` via [onNotEnabled].
 */
class LiveTvApi(
    private val httpClient: HttpClient,
    private val sessionProvider: SiloSessionProvider,
    private val baseUrlProvider: () -> String?,
    private val onNotEnabled: () -> Unit = {},
) {
    /** Probes `{gatewayBaseUrl}/healthz` with a bounded [timeoutMs] deadline. */
    suspend fun healthz(
        gatewayBaseUrl: String,
        timeoutMs: Long = DEFAULT_HEALTH_TIMEOUT_MS,
    ): GatewayResult<HealthDto> = executePublic {
        val response = withTimeoutOrNull(timeoutMs) {
            httpClient.get {
                url {
                    takeFrom(gatewayBaseUrl.trimEnd('/'))
                    appendPathSegments("healthz")
                }
                timeout {
                    connectTimeoutMillis = timeoutMs
                    requestTimeoutMillis = timeoutMs
                    socketTimeoutMillis = timeoutMs
                }
            }
        } ?: return@executePublic GatewayResult.NetworkError(
            IllegalStateException("Health probe timed out after ${timeoutMs}ms"),
        )
        handleResponse(response) { it.body() }
    }

    /** Fetches public gateway metadata from `GET {gatewayBaseUrl}/api/v1/info`. */
    suspend fun info(gatewayBaseUrl: String): GatewayResult<GatewayInfoDto> = executePublic {
        val response = httpClient.get {
            url {
                takeFrom(gatewayBaseUrl.trimEnd('/'))
                appendPathSegments("api", "v1", "info")
            }
        }
        handleResponse(response) { it.body() }
    }

    /** Fetches the authenticated caller status from `GET /api/v1/me`. */
    suspend fun me(gatewayBaseUrl: String? = null): GatewayResult<MeDto> =
        executeAuthenticated(
            explicitBaseUrl = gatewayBaseUrl,
            buildRequest = { base, authorization ->
                httpClient.get {
                    header(HttpHeaders.Authorization, authorization)
                    applyGatewayUrl(base, "api", "v1", "me")
                }
            },
            parseSuccess = { it.body() },
        )

    /** Fetches the channel catalog and groups, supporting `If-None-Match` 304 responses. */
    suspend fun channels(ifNoneMatch: String? = null): GatewayResult<ChannelsResponse> =
        executeAuthenticated(
            buildRequest = { base, authorization ->
                httpClient.get {
                    header(HttpHeaders.Authorization, authorization)
                    applyGatewayUrl(base, "api", "v1", "channels")
                    applyIfNoneMatch(ifNoneMatch)
                }
            },
            parseSuccess = { it.body() },
        )

    /** Fetches windowed guide programmes for [channelIds] between [start] and [end]. */
    suspend fun guide(
        start: String? = null,
        end: String? = null,
        channelIds: List<Int>? = null,
        ifNoneMatch: String? = null,
    ): GatewayResult<GuideResponse> =
        executeAuthenticated(
            buildRequest = { base, authorization ->
                httpClient.get {
                    header(HttpHeaders.Authorization, authorization)
                    applyGatewayUrl(base, "api", "v1", "guide") {
                        start?.let { parameters.append("start", it) }
                        end?.let { parameters.append("end", it) }
                        channelIds?.takeIf { it.isNotEmpty() }?.let { ids ->
                            parameters.append("channelIds", ids.joinToString(","))
                        }
                    }
                    applyIfNoneMatch(ifNoneMatch)
                }
            },
            parseSuccess = { it.body() },
        )

    /** Fetches current and next programmes for all or selected [channelIds]. */
    suspend fun now(channelIds: List<Int>? = null): GatewayResult<NowResponse> =
        executeAuthenticated(
            buildRequest = { base, authorization ->
                httpClient.get {
                    header(HttpHeaders.Authorization, authorization)
                    applyGatewayUrl(base, "api", "v1", "now") {
                        channelIds?.takeIf { it.isNotEmpty() }?.let { ids ->
                            parameters.append("channelIds", ids.joinToString(","))
                        }
                    }
                }
            },
            parseSuccess = { it.body() },
        )

    /** Searches channels and upcoming programmes matching [query]. */
    suspend fun search(query: String, limit: Int? = null): GatewayResult<SearchResponse> =
        executeAuthenticated(
            buildRequest = { base, authorization ->
                httpClient.get {
                    header(HttpHeaders.Authorization, authorization)
                    applyGatewayUrl(base, "api", "v1", "search") {
                        parameters.append("q", query)
                        limit?.let { parameters.append("limit", it.toString()) }
                    }
                }
            },
            parseSuccess = { it.body() },
        )

    /**
     * Issues a short-lived signed MPEG-TS stream URL for [channelId].
     *
     * A [variant] other than `source` asks for a transcoded version; a gateway that does
     * not know the name, or has none mapped, answers with the source and says so in
     * [StreamIssuanceDto.variant]. With [hls] the URL is an HLS playlist session that lasts
     * hours, for a receiver that cannot play progressive MPEG-TS (a Google Cast device) or
     * for live pause; a gateway without the `stream_hls` feature ignores the flag and
     * answers with a `.ts` URL, which the caller can tell from the path. Passing [replaces]
     * with the signed token from an active `.ts` stream hands that stream's slot over to
     * the new HLS session without counting as a second stream.
     */
    suspend fun stream(
        channelId: Int,
        variant: String? = null,
        hls: Boolean = false,
        replaces: String? = null,
    ): GatewayResult<StreamIssuanceDto> =
        executeAuthenticated(
            buildRequest = { base, authorization ->
                httpClient.post {
                    header(HttpHeaders.Authorization, authorization)
                    applyGatewayUrl(base, "api", "v1", "streams", channelId.toString()) {
                        if (variant != null && variant != "source") parameters.append("variant", variant)
                        if (hls) parameters.append("format", "hls")
                    }
                    if (!replaces.isNullOrBlank()) {
                        contentType(ContentType.Application.Json)
                        setBody(StreamHandoverRequest(replaces = replaces))
                    }
                }
            },
            parseSuccess = { it.body() },
        )

    /**
     * Tells the gateway the HLS session behind [sessionUrl] is paused (`POST /hls/{token}/pause`),
     * so the gateway keeps the upstream playlist alive and suspends its idle timer. The signed
     * token in the URL is the credential.
     */
    suspend fun pauseHlsSession(sessionUrl: String): GatewayResult<Unit> = executePublic {
        val response = httpClient.post { url("${hlsSessionBaseUrl(sessionUrl)}/pause") }
        handleResponse(response) { discardResponse(it) }
    }

    /**
     * Tells the gateway the HLS session behind [sessionUrl] has resumed (`POST /hls/{token}/resume`),
     * restarting the normal idle rule. The signed token in the URL is the credential.
     */
    suspend fun resumeHlsSession(sessionUrl: String): GatewayResult<Unit> = executePublic {
        val response = httpClient.post { url("${hlsSessionBaseUrl(sessionUrl)}/resume") }
        handleResponse(response) { discardResponse(it) }
    }

    /**
     * Ends the HLS session behind [sessionUrl] (a URL from [stream] with `hls = true`) so its stream slot is free
     * at once. The URL is its own credential. Failures are ignored: a gateway without the route,
     * or a session that already expired, has nothing left to free.
     */
    suspend fun endHlsSession(sessionUrl: String) {
        try {
            val response = httpClient.delete { url(sessionUrl) }
            discardResponse(response)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
        }
    }

    /** Reads the caller's ordered favorite channel IDs. */
    suspend fun getFavorites(ifNoneMatch: String? = null): GatewayResult<FavoritesResponse> =
        executeAuthenticated(
            buildRequest = { base, authorization ->
                httpClient.get {
                    header(HttpHeaders.Authorization, authorization)
                    applyGatewayUrl(base, "api", "v1", "me", "favorites")
                    applyIfNoneMatch(ifNoneMatch)
                }
            },
            parseSuccess = { it.body() },
        )

    /** Replaces the caller's ordered favorite channel IDs with optional [ifMatch] ETag check. */
    suspend fun putFavorites(
        channelIds: List<String>,
        ifMatch: String? = null,
    ): GatewayResult<FavoritesResponse> =
        executeAuthenticated(
            buildRequest = { base, authorization ->
                httpClient.put {
                    header(HttpHeaders.Authorization, authorization)
                    applyGatewayUrl(base, "api", "v1", "me", "favorites")
                    applyIfMatch(ifMatch)
                    contentType(ContentType.Application.Json)
                    setBody(SyncChannelIdsRequest(channelIds))
                }
            },
            parseSuccess = { it.body() },
        )

    /** Reads the caller's custom channel order. */
    suspend fun getChannelOrder(ifNoneMatch: String? = null): GatewayResult<ChannelOrderResponse> =
        executeAuthenticated(
            buildRequest = { base, authorization ->
                httpClient.get {
                    header(HttpHeaders.Authorization, authorization)
                    applyGatewayUrl(base, "api", "v1", "me", "channel-order")
                    applyIfNoneMatch(ifNoneMatch)
                }
            },
            parseSuccess = { it.body() },
        )

    /** Replaces the caller's custom channel order with optional [ifMatch] ETag check. */
    suspend fun putChannelOrder(
        channelIds: List<String>,
        ifMatch: String? = null,
    ): GatewayResult<ChannelOrderResponse> =
        executeAuthenticated(
            buildRequest = { base, authorization ->
                httpClient.put {
                    header(HttpHeaders.Authorization, authorization)
                    applyGatewayUrl(base, "api", "v1", "me", "channel-order")
                    applyIfMatch(ifMatch)
                    contentType(ContentType.Application.Json)
                    setBody(SyncChannelIdsRequest(channelIds))
                }
            },
            parseSuccess = { it.body() },
        )

    /** Reads the caller's followed sports teams. */
    suspend fun getFollows(ifNoneMatch: String? = null): GatewayResult<FollowsResponse> =
        executeAuthenticated(
            buildRequest = { base, authorization ->
                httpClient.get {
                    header(HttpHeaders.Authorization, authorization)
                    applyGatewayUrl(base, "api", "v1", "me", "follows")
                    applyIfNoneMatch(ifNoneMatch)
                }
            },
            parseSuccess = { it.body() },
        )

    /** Adds or updates a followed sports team. */
    suspend fun addFollow(
        teamKey: String,
        league: String,
        ifMatch: String? = null,
    ): GatewayResult<FollowsResponse> =
        executeAuthenticated(
            buildRequest = { base, authorization ->
                httpClient.post {
                    header(HttpHeaders.Authorization, authorization)
                    applyGatewayUrl(base, "api", "v1", "me", "follows")
                    applyIfMatch(ifMatch)
                    contentType(ContentType.Application.Json)
                    setBody(FollowRequest(teamKey = teamKey, league = league))
                }
            },
            parseSuccess = { it.body() },
        )

    /** Removes a followed sports team. */
    suspend fun deleteFollow(
        teamKey: String,
        league: String,
        ifMatch: String? = null,
    ): GatewayResult<FollowsResponse> =
        executeAuthenticated(
            buildRequest = { base, authorization ->
                httpClient.delete {
                    header(HttpHeaders.Authorization, authorization)
                    applyGatewayUrl(base, "api", "v1", "me", "follows") {
                        parameters.append("teamKey", teamKey)
                        parameters.append("league", league)
                    }
                    applyIfMatch(ifMatch)
                }
            },
            parseSuccess = { it.body() },
        )

    /** Reads the caller's synced programme and game reminders. */
    suspend fun getReminders(ifNoneMatch: String? = null): GatewayResult<RemindersResponse> =
        executeAuthenticated(
            buildRequest = { base, authorization ->
                httpClient.get {
                    header(HttpHeaders.Authorization, authorization)
                    applyGatewayUrl(base, "api", "v1", "me", "reminders")
                    applyIfNoneMatch(ifNoneMatch)
                }
            },
            parseSuccess = { it.body() },
        )

    /** Creates or updates a programme or game reminder. */
    suspend fun addReminder(
        request: ReminderRequest,
        ifMatch: String? = null,
    ): GatewayResult<RemindersResponse> =
        executeAuthenticated(
            buildRequest = { base, authorization ->
                httpClient.post {
                    header(HttpHeaders.Authorization, authorization)
                    applyGatewayUrl(base, "api", "v1", "me", "reminders")
                    applyIfMatch(ifMatch)
                    contentType(ContentType.Application.Json)
                    setBody(request)
                }
            },
            parseSuccess = { it.body() },
        )

    /** Removes a reminder identified by [kind] and [refId]. */
    suspend fun deleteReminder(
        kind: String,
        refId: String,
        ifMatch: String? = null,
    ): GatewayResult<RemindersResponse> =
        executeAuthenticated(
            buildRequest = { base, authorization ->
                httpClient.delete {
                    header(HttpHeaders.Authorization, authorization)
                    applyGatewayUrl(base, "api", "v1", "me", "reminders") {
                        parameters.append("kind", kind)
                        parameters.append("refId", refId)
                    }
                    applyIfMatch(ifMatch)
                }
            },
            parseSuccess = { it.body() },
        )

    /** Fetches the v2 sports schedule for a date or multi-day window. */
    suspend fun sportsSchedule(
        date: String? = null,
        from: String? = null,
        days: Int? = null,
        tz: String? = null,
        league: String? = null,
        ifNoneMatch: String? = null,
    ): GatewayResult<SportsScheduleResponse> =
        executeAuthenticated(
            buildRequest = { base, authorization ->
                httpClient.get {
                    header(HttpHeaders.Authorization, authorization)
                    applyGatewayUrl(base, "api", "v1", "sports", "schedule") {
                        date?.let { parameters.append("date", it) }
                        from?.let { parameters.append("from", it) }
                        days?.let { parameters.append("days", it.toString()) }
                        tz?.let { parameters.append("tz", it) }
                        league?.let { parameters.append("league", it) }
                    }
                    applyIfNoneMatch(ifNoneMatch)
                }
            },
            parseSuccess = { it.body() },
        )

    /** Fetches demand-driven live sports scores and statuses. */
    suspend fun sportsLive(
        tz: String? = null,
        ifNoneMatch: String? = null,
    ): GatewayResult<SportsLiveResponse> =
        executeAuthenticated(
            buildRequest = { base, authorization ->
                httpClient.get {
                    header(HttpHeaders.Authorization, authorization)
                    applyGatewayUrl(base, "api", "v1", "sports", "live") {
                        tz?.let { parameters.append("tz", it) }
                    }
                    applyIfNoneMatch(ifNoneMatch)
                }
            },
            parseSuccess = { it.body() },
        )

    /** Fetches channel-first game detail for [gameId]. */
    suspend fun sportsGame(
        gameId: String,
        tz: String? = null,
        ifNoneMatch: String? = null,
    ): GatewayResult<GameDetailResponse> =
        executeAuthenticated(
            buildRequest = { base, authorization ->
                httpClient.get {
                    header(HttpHeaders.Authorization, authorization)
                    applyGatewayUrl(base, "api", "v1", "sports", "games", gameId) {
                        tz?.let { parameters.append("tz", it) }
                    }
                    applyIfNoneMatch(ifNoneMatch)
                }
            },
            parseSuccess = { it.body() },
        )

    /** Fetches ESPN injuries and odds enrichment for [gameId]. */
    suspend fun sportsGameEnrichment(
        gameId: String,
        ifNoneMatch: String? = null,
    ): GatewayResult<GameEnrichmentResponse> =
        executeAuthenticated(
            buildRequest = { base, authorization ->
                httpClient.get {
                    header(HttpHeaders.Authorization, authorization)
                    applyGatewayUrl(base, "api", "v1", "sports", "games", gameId, "enrichment")
                    applyIfNoneMatch(ifNoneMatch)
                }
            },
            parseSuccess = { it.body() },
        )

    /** Fetches the team catalogue, grouped by league. */
    suspend fun sportsTeams(ifNoneMatch: String? = null): GatewayResult<SportsTeamsResponse> =
        executeAuthenticated(
            buildRequest = { base, authorization ->
                httpClient.get {
                    header(HttpHeaders.Authorization, authorization)
                    applyGatewayUrl(base, "api", "v1", "sports", "teams")
                    applyIfNoneMatch(ifNoneMatch)
                }
            },
            parseSuccess = { it.body() },
        )

    /** Fetches one team with its channels and its games in the schedule window. */
    suspend fun sportsTeam(
        league: String,
        teamId: String,
        tz: String? = null,
        ifNoneMatch: String? = null,
    ): GatewayResult<SportsTeamPageResponse> =
        executeAuthenticated(
            buildRequest = { base, authorization ->
                httpClient.get {
                    header(HttpHeaders.Authorization, authorization)
                    applyGatewayUrl(base, "api", "v1", "sports", "teams", league, teamId) {
                        tz?.let { parameters.append("tz", it) }
                    }
                    applyIfNoneMatch(ifNoneMatch)
                }
            },
            parseSuccess = { it.body() },
        )

    /** Fetches per-day game counts between [from] and [to] inclusive. */
    suspend fun sportsCalendar(
        from: String,
        to: String,
        tz: String? = null,
    ): GatewayResult<SportsCalendarResponse> =
        executeAuthenticated(
            buildRequest = { base, authorization ->
                httpClient.get {
                    header(HttpHeaders.Authorization, authorization)
                    applyGatewayUrl(base, "api", "v1", "sports", "calendar") {
                        parameters.append("from", from)
                        parameters.append("to", to)
                        tz?.let { parameters.append("tz", it) }
                    }
                }
            },
            parseSuccess = { it.body() },
        )

    /** Lists recordings owned by the active caller. */
    suspend fun recordings(): GatewayResult<RecordingsListResponse> =
        executeAuthenticated(
            buildRequest = { base, authorization ->
                httpClient.get {
                    header(HttpHeaders.Authorization, authorization)
                    applyGatewayUrl(base, "api", "v1", "recordings")
                }
            },
            parseSuccess = { it.body() },
        )

    /** Schedules or starts a new DVR recording. */
    suspend fun createRecording(request: CreateRecordingRequest): GatewayResult<RecordingDto> =
        executeAuthenticated(
            buildRequest = { base, authorization ->
                httpClient.post {
                    header(HttpHeaders.Authorization, authorization)
                    applyGatewayUrl(base, "api", "v1", "recordings")
                    contentType(ContentType.Application.Json)
                    setBody(request)
                }
            },
            parseSuccess = { it.body() },
        )

    /** Deletes a recording owned by the active caller. */
    suspend fun deleteRecording(recordingId: String): GatewayResult<Unit> =
        executeAuthenticated(
            buildRequest = { base, authorization ->
                httpClient.delete {
                    header(HttpHeaders.Authorization, authorization)
                    applyGatewayUrl(base, "api", "v1", "recordings", recordingId)
                }
            },
            parseSuccess = { response -> discardResponse(response) },
        )

    /** Stops an in-progress recording owned by the active caller, keeping what was captured. */
    suspend fun stopRecording(recordingId: String): GatewayResult<RecordingDto> =
        executeAuthenticated(
            buildRequest = { base, authorization ->
                httpClient.post {
                    header(HttpHeaders.Authorization, authorization)
                    applyGatewayUrl(base, "api", "v1", "recordings", recordingId, "stop")
                }
            },
            parseSuccess = { it.body() },
        )

    /** Requests a signed playback token and URL for [recordingId]. */
    suspend fun playRecording(recordingId: String): GatewayResult<RecordingPlayResponse> =
        executeAuthenticated(
            buildRequest = { base, authorization ->
                httpClient.post {
                    header(HttpHeaders.Authorization, authorization)
                    applyGatewayUrl(base, "api", "v1", "recordings", recordingId, "play")
                }
            },
            parseSuccess = { it.body() },
        )

    private suspend inline fun <T> executePublic(
        crossinline block: suspend () -> GatewayResult<T>,
    ): GatewayResult<T> = try {
        block()
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (error: Throwable) {
        GatewayResult.NetworkError(error)
    }

    /**
     * Runs one authenticated exchange: [buildRequest] must send its own request, because Ktor's
     * `get`/`post`/`put`/`delete` helpers create a fresh request builder — a header set on a
     * caller-side [HttpRequestBuilder] never reaches the wire. The bearer token is therefore
     * handed to [buildRequest] as its second argument.
     */
    private suspend fun <T> executeAuthenticated(
        explicitBaseUrl: String? = null,
        buildRequest: suspend (baseUrl: String, authorization: String) -> HttpResponse,
        parseSuccess: suspend (HttpResponse) -> T,
    ): GatewayResult<T> {
        val baseUrl = (explicitBaseUrl ?: baseUrlProvider())?.trim()?.trimEnd('/')
            ?.takeIf { it.isNotEmpty() }
            ?: return GatewayResult.Problem(
                status = 0,
                code = PROBLEM_NO_GATEWAY,
                title = "No gateway configured",
                detail = "No reachable Live TV gateway base URL is available.",
            )

        val initialToken = sessionProvider.currentAccessToken()
            ?.takeIf { it.isNotBlank() }
            ?: return GatewayResult.Problem(
                status = HttpStatusCode.Unauthorized.value,
                code = GatewayProblemCodes.AUTHENTICATION_REQUIRED,
                title = "Authentication required",
                detail = "No active Silo access token is available.",
            )

        return try {
            val firstResponse = buildRequest(baseUrl, "Bearer $initialToken")

            val finalResponse = if (firstResponse.status == HttpStatusCode.Unauthorized) {
                val refreshedToken = sessionProvider.refreshAccessToken(initialToken)
                if (!refreshedToken.isNullOrBlank()) {
                    discardResponse(firstResponse)
                    buildRequest(baseUrl, "Bearer $refreshedToken")
                } else {
                    firstResponse
                }
            } else {
                firstResponse
            }

            handleResponse(finalResponse, parseSuccess)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Throwable) {
            GatewayResult.NetworkError(error)
        }
    }

    private suspend fun <T> handleResponse(
        response: HttpResponse,
        parseSuccess: suspend (HttpResponse) -> T,
    ): GatewayResult<T> {
        if (response.status == HttpStatusCode.NotModified) {
            discardResponse(response)
            return GatewayResult.NotModified
        }

        if (response.status.isSuccess()) {
            val etag = response.headers[HttpHeaders.ETag]?.let(::normalizeEtag)
            return GatewayResult.Success(parseSuccess(response), etag)
        }

        val problem = parseProblem(response)
        if (response.status == HttpStatusCode.Forbidden &&
            problem.code == GatewayProblemCodes.LIVETV_NOT_ENABLED
        ) {
            onNotEnabled()
        }
        return problem
    }

    private suspend fun discardResponse(response: HttpResponse) {
        try {
            response.bodyAsChannel().cancel(null)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Throwable) {
            // Best-effort close so the underlying engine releases the connection.
        }
    }

    private suspend fun parseProblem(response: HttpResponse): GatewayResult.Problem {
        val status = response.status.value
        val bodyText = runCatching { response.bodyAsText() }.getOrNull().orEmpty()
        if (bodyText.isNotBlank()) {
            val gatewayProblem = runCatching {
                LiveTvJson.decodeFromString(GatewayProblemDto.serializer(), bodyText)
            }.getOrNull()
            if (gatewayProblem != null && gatewayProblem.code.isNotBlank()) {
                return GatewayResult.Problem(
                    status = if (gatewayProblem.status != 0) gatewayProblem.status else status,
                    code = gatewayProblem.code,
                    title = gatewayProblem.title,
                    detail = gatewayProblem.detail,
                )
            }

            val relayError = runCatching {
                LiveTvJson.decodeFromString(StreamRelayErrorDto.serializer(), bodyText)
            }.getOrNull()
            if (relayError != null && relayError.reason.isNotBlank()) {
                return GatewayResult.Problem(
                    status = status,
                    code = relayError.reason,
                    title = response.status.description,
                )
            }
        }

        return GatewayResult.Problem(
            status = status,
            code = "http_$status",
            title = response.status.description,
        )
    }

    private inline fun HttpRequestBuilder.applyGatewayUrl(
        baseUrl: String,
        vararg segments: String,
        // `crossinline`: the lambda runs inside `url { }`, which is not inline, so a
        // non-local return from it cannot be compiled.
        crossinline configureUrl: io.ktor.http.URLBuilder.() -> Unit = {},
    ) {
        url {
            takeFrom(baseUrl)
            appendPathSegments(*segments)
            configureUrl()
        }
    }

    private fun HttpRequestBuilder.applyIfNoneMatch(etag: String?) {
        formatHeaderETag(etag)?.let { header(HttpHeaders.IfNoneMatch, it) }
    }

    private fun HttpRequestBuilder.applyIfMatch(etag: String?) {
        formatHeaderETag(etag)?.let { header(HttpHeaders.IfMatch, it) }
    }

    companion object {
        const val DEFAULT_HEALTH_TIMEOUT_MS: Long = 1_500L
        const val PROBLEM_NO_GATEWAY: String = "no_gateway"

        /**
         * Strips the playlist filename (e.g. `/index.m3u8`), query, and fragment from an HLS
         * session URL so control routes target `<base>/hls/{token}` as required by the gateway.
         */
        internal fun hlsSessionBaseUrl(sessionUrl: String): String {
            val cut = sessionUrl.indexOfFirst { it == '?' || it == '#' }.takeIf { it >= 0 } ?: sessionUrl.length
            val withoutQuery = sessionUrl.substring(0, cut).trimEnd('/')
            val lastSlash = withoutQuery.lastIndexOf('/')
            if (lastSlash > 0) {
                val lastSegment = withoutQuery.substring(lastSlash + 1)
                if (lastSegment.endsWith(".m3u8", ignoreCase = true)) {
                    return withoutQuery.substring(0, lastSlash)
                }
            }
            return withoutQuery
        }

        /**
         * Extracts the signed stream token from a gateway `.ts` URL (`.../stream/{token}.ts`),
         * or null when [url] does not follow that path shape.
         */
        internal fun extractTsStreamToken(url: String): String? {
            val cut = url.indexOfFirst { it == '?' || it == '#' }.takeIf { it >= 0 } ?: url.length
            val path = url.substring(0, cut)
            val marker = "/stream/"
            val start = path.lastIndexOf(marker)
            if (start < 0) return null
            val filename = path.substring(start + marker.length)
            if (!filename.endsWith(".ts", ignoreCase = true) || filename.contains('/')) return null
            return filename.dropLast(3).takeIf { it.isNotEmpty() }
        }

        private fun normalizeEtag(raw: String): String? {
            var tag = raw.trim()
            if (tag.startsWith("W/", ignoreCase = true)) {
                tag = tag.substring(2).trimStart()
            }
            if (tag.length >= 2 && tag.startsWith('"') && tag.endsWith('"')) {
                tag = tag.substring(1, tag.length - 1)
            }
            return tag.takeIf { it.isNotEmpty() }
        }

        private fun formatHeaderETag(raw: String?): String? {
            val trimmed = raw?.trim()?.takeIf { it.isNotEmpty() } ?: return null
            if (trimmed == "*" || (trimmed.startsWith('"') && trimmed.endsWith('"'))) {
                return trimmed
            }
            return "\"${normalizeEtag(trimmed) ?: trimmed}\""
        }
    }
}
