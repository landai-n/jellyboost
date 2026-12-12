package dev.jellyboost.core.network.jellyboost

import dev.jellyboost.core.network.ApiClientProvider
import dev.jellyboost.core.network.isSameOrigin
import dev.jellyboost.core.network.jellyfinAuthorizationHeader
import dev.jellyboost.core.network.model.SessionIdentity
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Interceptor
import okhttp3.Response
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Attaches the session's `Authorization` header to a seam request only when both hold:
 * - the request goes to the server's own origin ([isSameOrigin]: scheme, host and port), so a third-party
 *   host such as `image.tmdb.org` or a redirect off-server never sees the token;
 * - the [SessionIdentity] the request was tagged with is still the one the client carries. The identity is
 *   read on both sides of the token read: `ApiClientProvider.useSession` clears it before swapping the token,
 *   so an unchanged identity after the read proves the token belongs to it.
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
            val boundTo = request.tag(SessionIdentity::class.java)
            val apiClient = apiClientProvider.apiClient
            val serverUrl = apiClient.baseUrl?.toHttpUrlOrNull()

            if (boundTo == null || serverUrl == null || !request.url.isSameOrigin(serverUrl)) {
                return chain.proceed(request.newBuilder().removeHeader(AUTHORIZATION).build())
            }

            if (apiClientProvider.sessionIdentity != boundTo) throw SessionChangedException()
            val header = jellyfinAuthorizationHeader(apiClient)
            if (apiClientProvider.sessionIdentity != boundTo) throw SessionChangedException()

            return chain.proceed(request.newBuilder().header(AUTHORIZATION, header).build())
        }

        private companion object {
            const val AUTHORIZATION = "Authorization"
        }
    }
