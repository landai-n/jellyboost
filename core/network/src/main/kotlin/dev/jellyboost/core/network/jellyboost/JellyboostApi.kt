package dev.jellyboost.core.network.jellyboost

import dev.jellyboost.core.common.AppResult
import dev.jellyboost.core.network.ApiClientProvider
import dev.jellyboost.core.network.jellyboost.di.JellyboostHttpClient
import dev.jellyboost.core.network.model.SessionIdentity
import dev.jellyboost.core.network.runCatchingApi
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.serialization.DeserializationStrategy
import okhttp3.Call
import okhttp3.Callback
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.IOException
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * The one door to routes only a Jellyboost server answers. Nothing outside this package names a
 * `/Jellyboost/` route; callers outside `:core:network` reach these calls only through a capability-gated
 * repository.
 *
 * Every call is bound to the [SessionIdentity] it was made for: refused before sending when the client
 * already carries another session, sent with that session's token only ([JellyboostAuthInterceptor]), and
 * its answer dropped as [SessionChangedException] when the session changed while it was in flight — so a
 * response never lands on the account that replaced it. Failures come back through [runCatchingApi], with
 * the fork's `{reason, message}` body in [dev.jellyboost.core.common.AppError]'s `reason`.
 */
@Singleton
internal class JellyboostApi
    @Inject
    constructor(
        @JellyboostHttpClient private val client: OkHttpClient,
        private val apiClientProvider: ApiClientProvider,
    ) {
        suspend fun userLanguages(identity: SessionIdentity): AppResult<JellyboostUserLanguagesDto> =
            get(identity, "/Jellyboost/Languages/Users/${identity.userId}", JellyboostUserLanguagesDto.serializer())

        private suspend fun <T> get(
            identity: SessionIdentity,
            path: String,
            deserializer: DeserializationStrategy<T>,
        ): AppResult<T> =
            runCatchingApi {
                val answer = client.newCall(request(identity, path)).await()
                if (apiClientProvider.sessionIdentity != identity) throw SessionChangedException()
                if (answer.code !in HTTP_SUCCESS) throw parseJellyboostError(answer.code, answer.body)
                JellyboostJson.decodeFromString(deserializer, answer.body)
            }

        /** The URL comes from the client's base as it stands for [identity]; auth is added per hop, never here. */
        private fun request(
            identity: SessionIdentity,
            path: String,
        ): Request {
            if (apiClientProvider.sessionIdentity != identity) throw SessionChangedException()
            val url = apiClientProvider.apiClient.createUrl(path).toHttpUrl()
            if (apiClientProvider.sessionIdentity != identity) throw SessionChangedException()
            return Request
                .Builder()
                .url(url)
                .header("Accept", CAMEL_CASE_JSON)
                .tag(SeamCall::class.java, SeamCall(identity, url))
                .build()
        }

        private companion object {
            /** What jellyfin-web sends: the server's `CamelCaseJsonProfileFormatter` keys on the profile. */
            const val CAMEL_CASE_JSON = "application/json; profile=\"CamelCase\""
            val HTTP_SUCCESS = 200..299
        }
    }

private class RawAnswer(
    val code: Int,
    val body: String,
)

/** The seam's own exceptions pass through; any other transport failure loses its message, which names host:port. */
private fun IOException.redacted(): IOException =
    when (this) {
        is SessionChangedException, is AddressChangedException -> this
        else -> JellyboostTransportException(this)
    }

/** Cancelling the coroutine cancels the call. */
private suspend fun Call.await(): RawAnswer =
    suspendCancellableCoroutine { continuation ->
        continuation.invokeOnCancellation { cancel() }
        enqueue(
            object : Callback {
                override fun onFailure(
                    call: Call,
                    e: IOException,
                ) {
                    continuation.resumeWithException(e.redacted())
                }

                override fun onResponse(
                    call: Call,
                    response: Response,
                ) {
                    val answer =
                        try {
                            response.use { RawAnswer(it.code, it.body.string()) }
                        } catch (e: IOException) {
                            continuation.resumeWithException(e.redacted())
                            return
                        }
                    continuation.resume(answer)
                }
            },
        )
    }
