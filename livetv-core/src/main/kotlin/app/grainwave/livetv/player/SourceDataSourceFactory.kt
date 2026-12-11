// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.player

import app.grainwave.livetv.source.SourceConfig
import app.grainwave.livetv.source.SourceHttpClients
import app.grainwave.livetv.source.whitelistSourceHeaders
import androidx.media3.datasource.okhttp.OkHttpDataSource
import java.util.concurrent.TimeUnit
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.Response

/**
 * Adds ONLY whitelisted source headers (`User-Agent`, `Referer`, `Origin` —
 * canonically named, case-insensitive input) to each playback request and
 * drops `Authorization`/`Cookie` if a caller set them, so per-source
 * credentials can never leak to a stream CDN or across a redirect. Media3's
 * own transport headers (notably `Range`) are left untouched: this
 * interceptor adds the whitelist, it does not strip the request to it
 * (redirect hops are already header-stripped by `RedirectPolicyInterceptor`
 * on the shared client).
 */
class SourceHeaderWhitelistInterceptor(
    headers: Map<String, String>,
) : Interceptor {
    private val whitelisted: Map<String, String> = whitelistSourceHeaders(headers)

    override fun intercept(chain: Interceptor.Chain): Response {
        val builder = chain.request().newBuilder()
        builder.removeHeader("Authorization")
        builder.removeHeader("Cookie")
        for ((name, value) in whitelisted) {
            builder.header(name, value)
        }
        return chain.proceed(builder.build())
    }
}

/**
 * Per-source playback data sources over the SAME OkHttp client builder the
 * preflight/import fetcher uses (`SourceHttpClients.clientFor`): pinned-leaf
 * TLS and the `RedirectPolicyInterceptor` https→http downgrade gate are
 * inherited from that client, never re-implemented here. Playback derives its
 * client from it with connect 5 s / read 15 s and a
 * [SourceHeaderWhitelistInterceptor] carrying the whitelisted headers from
 * credentials then config (later wins, mirroring `OkHttpSourceFetcher`).
 *
 * Media3's default (non-OkHttp) data source appears nowhere in this path: it
 * cannot enforce redirect policy or certificate pins, which is exactly why
 * playback rides `OkHttpDataSource` over the shared per-source client.
 */
object SourceDataSourceFactory {
    /**
     * The playback [OkHttpDataSource.Factory] for [config]: [OkHttpDataSource]
     * over [playerClientFor] on top of the shared per-source client.
     * [baseClient] exists so tests can end the chain in a fake transport while
     * keeping the real interceptors and timeouts from `clientFor`.
     */
    fun factoryFor(
        config: SourceConfig,
        credentials: Map<String, String> = emptyMap(),
        baseClient: OkHttpClient = SourceHttpClients.clientFor(config, credentials),
    ): OkHttpDataSource.Factory = OkHttpDataSource.Factory(playerClientFor(config, credentials, baseClient))

    /**
     * The client behind [factoryFor]: derived from [baseClient] (the shared
     * `clientFor` client unless a test supplies its own, so pins, redirect
     * policy and the connection pool/dispatcher are the fetcher's own) with
     * playback timeouts and the header-whitelist interceptor applied.
     */
    internal fun playerClientFor(
        config: SourceConfig,
        credentials: Map<String, String>,
        baseClient: OkHttpClient,
    ): OkHttpClient {
        val effective = LinkedHashMap<String, String>()
        effective.putAll(whitelistSourceHeaders(credentials))
        effective.putAll(whitelistSourceHeaders(config.headers))
        return baseClient.newBuilder()
            .connectTimeout(CONNECT_TIMEOUT_SECONDS, TimeUnit.SECONDS)
            .readTimeout(READ_TIMEOUT_SECONDS, TimeUnit.SECONDS)
            .addInterceptor(SourceHeaderWhitelistInterceptor(effective))
            .build()
    }

    const val CONNECT_TIMEOUT_SECONDS: Long = 5L
    const val READ_TIMEOUT_SECONDS: Long = 15L
}
