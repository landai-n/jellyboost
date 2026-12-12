package dev.jellyboost.app

import coil3.Uri
import coil3.intercept.Interceptor
import coil3.request.ImageResult
import dev.jellyboost.core.network.model.SessionIdentity

/**
 * Files every network image under the account that loaded it, in both of the loader's caches. A
 * Jellyboost server can answer one image URL with different artwork per user (translated posters),
 * so a URL-only key would let an account switch draw the previous account's art.
 *
 * The scope is the server and user id only — never the session generation — so one account keeps
 * hitting its own entries across restarts. An explicit disk key (the trickplay tiles' token-stripped
 * one) is scoped rather than replaced; the URL is never the key when a caller chose one. With no
 * session (the sign-in screens) the request is left exactly as it came.
 */
internal class AccountScopedImageCacheInterceptor(
    private val account: () -> SessionIdentity?,
) : Interceptor {
    override suspend fun intercept(chain: Interceptor.Chain): ImageResult {
        val request = chain.request
        val url = networkUrlOf(request.data) ?: return chain.proceed()
        val identity = account() ?: return chain.proceed()
        val scope = accountScope(identity)
        return chain
            .withRequest(
                request
                    .newBuilder()
                    .memoryCacheKeyExtra(ACCOUNT_EXTRA, scope)
                    .diskCacheKey(scopedDiskKey(scope, request.diskCacheKey ?: url))
                    .build(),
            ).proceed()
    }

    companion object {
        const val ACCOUNT_EXTRA = "jellyboost.account"

        private val NETWORK_SCHEMES = listOf("https://", "http://")

        fun accountScope(identity: SessionIdentity): String = "${identity.serverId}/${identity.userId}"

        fun scopedDiskKey(
            scope: String,
            key: String,
        ): String = "$scope|$key"

        /** Only remote images are per account; a stored file or a resource is the same for everyone. */
        fun networkUrlOf(data: Any?): String? {
            val text =
                when (data) {
                    is String -> data
                    is Uri -> data.toString()
                    else -> return null
                }
            return text.takeIf { NETWORK_SCHEMES.any { scheme -> it.startsWith(scheme, ignoreCase = true) } }
        }
    }
}
