package dev.jellyboost.core.network.jellyboost

import dev.jellyboost.core.network.ApiClientProvider
import dev.jellyboost.core.network.isSameOrigin
import dev.jellyboost.core.network.jellyfinAuthorizationHeader
import dev.jellyboost.core.network.model.SessionIdentity
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Interceptor
import okhttp3.Response
import javax.inject.Inject
import javax.inject.Singleton

/**
 * What a seam request was built for: the session that made it and the server origin its URL was built from.
 * [toString] leaves the origin out: it names the server.
 */
internal data class SeamCall(
    val identity: SessionIdentity,
    val serverOrigin: HttpUrl,
) {
    override fun toString(): String = "SeamCall(identity=$identity, serverOrigin=<redacted>)"
}

/**
 * Attaches the session's `Authorization` header to a seam request only when all hold:
 * - the request goes to the origin it was built for ([isSameOrigin]: scheme, host and port), so a
 *   third-party host such as `image.tmdb.org` or a redirect off-server never sees the token;
 * - that origin is still the client's base URL. When the client moved to another address of the same
 *   server (LAN ↔ remote) after the URL was built, the request is refused with [AddressChangedException]
 *   rather than sent without auth, whose 401 would read as a refusal from the server;
 * - the [SessionIdentity] it was made for is still the one the client carries. The identity is read on both
 *   sides of the token read: `ApiClientProvider.useSession` clears it before swapping the token, so an
 *   unchanged identity after the read proves the token belongs to it.
 *
 * Every other request leaves with no `Authorization` header at all, including one a caller set itself.
 * Must stay a **network** interceptor so it runs on every redirect hop.
 */
@Singleton
internal class JellyboostAuthInterceptor
    @Inject
    constructor(
        private val apiClientProvider: ApiClientProvider,
    ) : Interceptor {
        override fun intercept(chain: Interceptor.Chain): Response {
            val request = chain.request()
            val call = request.tag(SeamCall::class.java)

            if (call == null || !request.url.isSameOrigin(call.serverOrigin)) {
                return chain.proceed(request.newBuilder().removeHeader(AUTHORIZATION).build())
            }

            if (apiClientProvider.sessionIdentity != call.identity) throw SessionChangedException()
            val apiClient = apiClientProvider.apiClient
            val serverUrl = apiClient.baseUrl?.toHttpUrlOrNull()
            if (serverUrl == null || !call.serverOrigin.isSameOrigin(serverUrl)) throw AddressChangedException()
            val header = jellyfinAuthorizationHeader(apiClient)
            if (apiClientProvider.sessionIdentity != call.identity) throw SessionChangedException()

            return chain.proceed(request.newBuilder().header(AUTHORIZATION, header).build())
        }

        private companion object {
            const val AUTHORIZATION = "Authorization"
        }
    }
