// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.transfer

import io.ktor.client.HttpClient
import io.ktor.client.engine.okhttp.OkHttp
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.plugins.timeout
import io.ktor.client.request.delete
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsChannel
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.content.TextContent
import io.ktor.http.encodeURLPathPart
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable

/** `GET /v1/challenge` response: the Hashcash challenge to solve before creating a config. */
@Serializable
data class ChallengeResponse(
    val challenge: String,
    val difficulty: Int,
    val expiresAt: Long,
)

/** `POST /v1/configs` request. [salt]/[ciphertext] are standard Base64; never logged. */
@Serializable
data class CreateConfigRequest(
    val lookupId: String,
    val salt: String,
    val ciphertext: String,
    val kdfIterations: Int,
    val schemaVersion: Int,
    val ttlSeconds: Int,
    val maxRedemptions: Int,
    val challenge: String,
    val nonce: String,
) {
    override fun toString(): String = "CreateConfigRequest([REDACTED])"
}

/** `POST /v1/configs` (`201`) response. [deleteToken] authorizes exactly one future DELETE. */
@Serializable
data class CreateConfigResponse(
    val lookupId: String,
    val expiresAt: Long,
    val maxRedemptions: Int,
    val deleteToken: String,
) {
    override fun toString(): String = "CreateConfigResponse([REDACTED])"
}

/** `POST /v1/configs/{lookupId}/redeem` (`200`) response. One redemption is consumed by the call. */
@Serializable
data class RedeemResponse(
    val lookupId: String,
    val salt: String,
    val ciphertext: String,
    val kdfIterations: Int,
    val schemaVersion: Int,
    val remainingRedemptions: Int,
    val expiresAt: Long,
) {
    override fun toString(): String = "RedeemResponse([REDACTED])"
}

/**
 * Typed outcome of one transfer-service call. Variants carry no request material: a
 * [NetworkError] keeps only the exception type name, because exception messages routinely embed
 * the request URL — and with it the lookupId this client must never log.
 */
sealed interface ConfigTransferResult<out T> {
    data class Success<T>(val data: T) : ConfigTransferResult<T>

    /** `404`: unknown, expired or exhausted config (redeem/delete), or gone entirely. */
    data object NotFound : ConfigTransferResult<Nothing>

    /** `409`: the lookupId is already taken; the caller mints a new code and retries. */
    data object Collision : ConfigTransferResult<Nothing>

    /** `429`: rate limited (or locked out); [retryAfterSeconds] mirrors `Retry-After` when sent. */
    data class RateLimited(val retryAfterSeconds: Long? = null) : ConfigTransferResult<Nothing>

    /** `400`/`413`: the request itself was rejected as invalid or oversized. */
    data class InvalidRequest(val status: Int) : ConfigTransferResult<Nothing>

    /** `503` and any other unexpected/unreadable service response. */
    data object ServerUnavailable : ConfigTransferResult<Nothing>

    /** Transport failure (DNS, connect, timeout, TLS); [errorType] is the exception's simple name. */
    data class NetworkError(val errorType: String? = null) : ConfigTransferResult<Nothing>
}

/** The transfer relay at `https://codes.beaconops.io`. Redeem is always a POST, never a GET. */
interface ConfigTransferApi {
    suspend fun fetchChallenge(): ConfigTransferResult<ChallengeResponse>

    suspend fun createConfig(request: CreateConfigRequest): ConfigTransferResult<CreateConfigResponse>

    suspend fun redeemConfig(lookupId: String): ConfigTransferResult<RedeemResponse>

    suspend fun deleteConfig(
        lookupId: String,
        deleteToken: String,
    ): ConfigTransferResult<Unit>
}

/** Creates the OkHttp-backed client for [KtorConfigTransferApi]: 10 s connect, 20 s request. */
fun createConfigTransferHttpClient(): HttpClient = HttpClient(OkHttp) {
    install(HttpTimeout) {
        connectTimeoutMillis = CONNECT_TIMEOUT_MS
        requestTimeoutMillis = REQUEST_TIMEOUT_MS
        socketTimeoutMillis = REQUEST_TIMEOUT_MS
    }
    expectSuccess = false
    // Never follow redirects: a relay/plugin redirect could bounce a create/redeem POST
    // (and its lookupId/ciphertext) to an unexpected origin.
    followRedirects = false
}

private const val CONNECT_TIMEOUT_MS: Long = 10_000L
private const val REQUEST_TIMEOUT_MS: Long = 20_000L

/**
 * Ktor implementation of [ConfigTransferApi] against [DEFAULT_BASE_URL]. Bodies are serialized
 * and parsed by hand with [ConfigTransferJson] (strict: unknown keys ignored, defaults encoded)
 * so the injected [httpClient] needs no content-negotiation plugin — only the timeouts, which
 * are additionally pinned per request. Nothing in here is ever logged.
 */
class KtorConfigTransferApi(
    private val baseUrl: String = DEFAULT_BASE_URL,
    private val httpClient: HttpClient,
) : ConfigTransferApi {

    override suspend fun fetchChallenge(): ConfigTransferResult<ChallengeResponse> =
        execute(
            call = {
                httpClient.get(url("$pathV1/challenge")) { applyTimeouts() }
            },
            onSuccess = { response -> decodeOrNull(response, ChallengeResponse.serializer()) },
        )

    override suspend fun createConfig(request: CreateConfigRequest): ConfigTransferResult<CreateConfigResponse> =
        execute(
            call = {
                httpClient.post(url("$pathV1/configs")) {
                    applyTimeouts()
                    setBody(
                        TextContent(
                            ConfigTransferJson.encodeToString(CreateConfigRequest.serializer(), request),
                            ContentType.Application.Json,
                        ),
                    )
                }
            },
            onSuccess = { response -> decodeOrNull(response, CreateConfigResponse.serializer()) },
            collisionAware = true,
        )

    override suspend fun redeemConfig(lookupId: String): ConfigTransferResult<RedeemResponse> =
        execute(
            call = {
                // POST by contract: a GET redeem would let caches and logs consume a redemption.
                httpClient.post(url("$pathV1/configs/${lookupId.encodeURLPathPart()}/redeem")) {
                    applyTimeouts()
                }
            },
            onSuccess = { response -> decodeOrNull(response, RedeemResponse.serializer()) },
        )

    override suspend fun deleteConfig(
        lookupId: String,
        deleteToken: String,
    ): ConfigTransferResult<Unit> =
        execute(
            call = {
                httpClient.delete(url("$pathV1/configs/${lookupId.encodeURLPathPart()}")) {
                    applyTimeouts()
                    header(HttpHeaders.Authorization, "Bearer $deleteToken")
                }
            },
            onSuccess = { response ->
                discardResponse(response)
                ConfigTransferResult.Success(Unit)
            },
        )

    private fun url(path: String): String = baseUrl.trimEnd('/') + path

    private fun io.ktor.client.request.HttpRequestBuilder.applyTimeouts() {
        timeout {
            connectTimeoutMillis = CONNECT_TIMEOUT_MS
            requestTimeoutMillis = REQUEST_TIMEOUT_MS
            socketTimeoutMillis = REQUEST_TIMEOUT_MS
        }
    }

    private suspend fun <T> execute(
        call: suspend () -> HttpResponse,
        onSuccess: suspend (HttpResponse) -> ConfigTransferResult<T>?,
        collisionAware: Boolean = false,
    ): ConfigTransferResult<T> {
        val response = try {
            call()
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            return ConfigTransferResult.NetworkError(error::class.simpleName)
        }
        return when (response.status) {
            HttpStatusCode.OK, HttpStatusCode.Created, HttpStatusCode.NoContent ->
                onSuccess(response) ?: ConfigTransferResult.ServerUnavailable

            HttpStatusCode.NotFound -> {
                discardResponse(response)
                ConfigTransferResult.NotFound
            }

            HttpStatusCode.Conflict -> {
                discardResponse(response)
                if (collisionAware) ConfigTransferResult.Collision else ConfigTransferResult.ServerUnavailable
            }

            HttpStatusCode.TooManyRequests -> {
                val retryAfter = retryAfterSeconds(response)
                discardResponse(response)
                ConfigTransferResult.RateLimited(retryAfter)
            }

            HttpStatusCode.BadRequest, HttpStatusCode.PayloadTooLarge -> {
                discardResponse(response)
                ConfigTransferResult.InvalidRequest(response.status.value)
            }

            else -> {
                discardResponse(response)
                ConfigTransferResult.ServerUnavailable
            }
        }
    }

    private suspend fun discardResponse(response: HttpResponse) {
        try {
            response.bodyAsChannel().cancel(null)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Throwable) {
            // Best-effort close so OkHttp releases the connection back to the pool.
        }
    }

    private suspend fun <T> decodeOrNull(
        response: HttpResponse,
        serializer: KSerializer<T>,
    ): ConfigTransferResult<T>? =
        try {
            ConfigTransferResult.Success(ConfigTransferJson.decodeFromString(serializer, response.bodyAsText()))
        } catch (error: CancellationException) {
            throw error
        } catch (_: Exception) {
            null
        }

    private fun retryAfterSeconds(response: HttpResponse): Long? =
        response.headers[HttpHeaders.RetryAfter]?.trim()?.toLongOrNull()?.takeIf { it >= 0L }

    companion object {
        const val DEFAULT_BASE_URL: String = "https://codes.beaconops.io"

        private const val pathV1: String = "/v1"
    }
}
