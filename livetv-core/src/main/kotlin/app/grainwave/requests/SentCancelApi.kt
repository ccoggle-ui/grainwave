// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.requests

import io.ktor.client.HttpClient
import io.ktor.client.request.HttpRequestBuilder
import io.ktor.client.request.get
import io.ktor.client.request.parameter
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import io.ktor.http.isSuccess
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import org.siloserver.silo.network.AuthScopeSnapshot
import org.siloserver.silo.network.authScope

private const val CANCEL_PLUGIN_ID = "ccoggle.myrequests"

/** How far the enabled plugin list is followed. */
private const val MAX_PLUGIN_PAGES = 5

internal sealed interface CancelCall<out T> {
    data class Ok<T>(val value: T) : CancelCall<T>

    data class Refused(
        val reason: CancelRefusal,
        val retryAfterSeconds: Int? = null,
    ) : CancelCall<Nothing>
}

/** The calls behind cancelling a sent request, each made as the identity in [AuthScopeSnapshot]. */
internal interface SentCancelApi {
    /** The plugin's installation number, or null when the server does not have it enabled. */
    suspend fun findPlugin(scope: AuthScopeSnapshot): CancelCall<String?>

    suspend fun canCancel(scope: AuthScopeSnapshot, installation: String): CancelCall<Boolean>

    suspend fun cancellations(scope: AuthScopeSnapshot, installation: String): CancelCall<List<Cancellation>>

    /** [CancellationState.Cancelled] when done at once, [CancellationState.Cancelling] otherwise. */
    suspend fun cancel(
        scope: AuthScopeSnapshot,
        installation: String,
        requestId: String,
    ): CancelCall<CancellationState>
}

/**
 * [client] must be a Silo client that does not resend on a connection failure. The plugin's errors
 * are not v2 problems, so nothing here goes through the v2 decoder.
 */
internal class HttpSentCancelApi(private val client: HttpClient) : SentCancelApi {
    private val json = Json { ignoreUnknownKeys = true }

    @Serializable
    private data class PluginPage(
        val items: List<Plugin>,
        /** Silo leaves it out of a list that is never split. */
        val page: Page? = null,
    )

    @Serializable
    private data class Plugin(
        val id: String,
        @SerialName("plugin_id") val pluginId: String,
    )

    @Serializable
    private data class Page(
        @SerialName("has_more") val hasMore: Boolean,
        @SerialName("next_cursor") val nextCursor: String? = null,
    )

    @Serializable
    private data class CancellationList(val cancellations: List<Cancellation>)

    override suspend fun findPlugin(scope: AuthScopeSnapshot): CancelCall<String?> {
        var cursor: String? = null
        repeat(MAX_PLUGIN_PAGES) {
            val result =
                call({
                    client.get("/api/v2/settings/plugins") {
                        authScope(scope)
                        cursor?.let { parameter("cursor", it) }
                    }
                }) { status, body ->
                    require(status == HttpStatusCode.OK)
                    json.decodeFromString<PluginPage>(body)
                }
            val page =
                when (result) {
                    is CancelCall.Ok -> result.value
                    is CancelCall.Refused -> return result
                }
            page.items.firstOrNull { it.pluginId == CANCEL_PLUGIN_ID }?.let { plugin ->
                // It goes into a path, so only a number will do.
                return if (plugin.id.toLongOrNull() != null) CancelCall.Ok(plugin.id) else unavailable()
            }
            val more = page.page?.takeIf { it.hasMore } ?: return CancelCall.Ok(null)
            cursor = more.nextCursor?.takeIf { it.isNotEmpty() } ?: return unavailable()
        }
        return unavailable()
    }

    override suspend fun canCancel(scope: AuthScopeSnapshot, installation: String): CancelCall<Boolean> =
        call({ client.get(pluginPath(installation, "capabilities")) { authScope(scope) } }) { status, body ->
            require(status == HttpStatusCode.OK)
            val cancel = json.parseToJsonElement(body).jsonObject["cancel"] as? JsonPrimitive
            requireNotNull(cancel?.takeUnless { it.isString }?.booleanOrNull)
        }

    override suspend fun cancellations(
        scope: AuthScopeSnapshot,
        installation: String,
    ): CancelCall<List<Cancellation>> =
        call({ client.get(pluginPath(installation, "cancellations")) { authScope(scope) } }) { status, body ->
            require(status == HttpStatusCode.OK)
            json.decodeFromString<CancellationList>(body).cancellations
        }

    override suspend fun cancel(
        scope: AuthScopeSnapshot,
        installation: String,
        requestId: String,
    ): CancelCall<CancellationState> =
        call({
            client.post(pluginPath(installation, "cancellations")) {
                authScope(scope)
                jsonBody(buildJsonObject { put("request_id", requestId) })
            }
        }) { status, _ ->
            when (status) {
                HttpStatusCode.OK -> CancellationState.Cancelled
                HttpStatusCode.Accepted -> CancellationState.Cancelling
                else -> throw IllegalStateException("Unexpected answer to a cancel")
            }
        }

    private fun HttpRequestBuilder.jsonBody(body: JsonObject) {
        contentType(ContentType.Application.Json)
        setBody(body)
    }

    private fun pluginPath(installation: String, route: String) =
        "/api/v2/plugin-content/plugins/$installation/api/$route"

    private fun unavailable() = CancelCall.Refused(CancelRefusal.Unavailable)

    /** Anything that is not a readable answer, [read] throwing included, is "unavailable". */
    private suspend fun <T> call(
        request: suspend () -> HttpResponse,
        read: (HttpStatusCode, String) -> T,
    ): CancelCall<T> =
        try {
            val response = request()
            val body = response.bodyAsText()
            if (response.status.isSuccess()) CancelCall.Ok(read(response.status, body)) else refusal(body)
        } catch (_: Exception) {
            // A timeout can surface as a cancellation; only a real one ends the caller.
            currentCoroutineContext().ensureActive()
            unavailable()
        }

    private fun refusal(body: String): CancelCall.Refused {
        val error = json.parseToJsonElement(body).jsonObject["error"]?.jsonObject
        val code = (error?.get("code") as? JsonPrimitive)?.takeIf { it.isString }?.content
        val reason =
            when (code) {
                "jellyseerr_request" -> CancelRefusal.JellyseerrRequest
                "already_delivered" -> CancelRefusal.AlreadyDelivered
                "other_seasons" -> CancelRefusal.OtherSeasons
                "already_closed", "not_found" -> CancelRefusal.Closed
                "not_supported" -> CancelRefusal.NotSupported
                "rate_limited" -> CancelRefusal.RateLimited
                else -> CancelRefusal.Unavailable
            }
        val retryAfter = (error?.get("retry_after_seconds") as? JsonPrimitive)?.content?.toIntOrNull()
        return CancelCall.Refused(reason, retryAfter)
    }
}
