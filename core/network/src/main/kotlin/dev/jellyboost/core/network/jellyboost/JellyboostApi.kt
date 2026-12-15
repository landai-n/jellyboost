package dev.jellyboost.core.network.jellyboost

import dev.jellyboost.core.common.AppResult
import dev.jellyboost.core.network.ApiClientProvider
import dev.jellyboost.core.network.jellyboost.di.JellyboostHttpClient
import dev.jellyboost.core.network.model.SessionIdentity
import dev.jellyboost.core.network.runCatchingApi
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.serialization.DeserializationStrategy
import kotlinx.serialization.builtins.ListSerializer
import okhttp3.Call
import okhttp3.Callback
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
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
@Suppress(
    // One method per fork route, so the seam's whole surface is read in one place (rule 7).
    "TooManyFunctions",
)
@Singleton
internal class JellyboostApi
    @Inject
    constructor(
        @JellyboostHttpClient private val client: OkHttpClient,
        private val apiClientProvider: ApiClientProvider,
    ) {
        suspend fun userLanguages(identity: SessionIdentity): AppResult<JellyboostUserLanguagesDto> =
            send(identity, { languagesPath(identity) }, body = null, JellyboostUserLanguagesDto.serializer())

        /**
         * Replaces the account's languages and answers them as saved. 400 is a language the server does not know
         * (a bare JSON string body, read as the error's message); the order of [understoodLanguages] is kept.
         */
        suspend fun setUserLanguages(
            identity: SessionIdentity,
            metadataLanguage: String?,
            understoodLanguages: List<String>,
        ): AppResult<JellyboostUserLanguagesDto> {
            val body =
                JellyboostRequestJson.encodeToString(
                    JellyboostUserLanguagesUpdateDto.serializer(),
                    JellyboostUserLanguagesUpdateDto(metadataLanguage, understoodLanguages),
                )
            return send(identity, { languagesPath(identity) }, body, JellyboostUserLanguagesDto.serializer())
        }

        private fun languagesPath(identity: SessionIdentity) = "/Jellyboost/Languages/Users/${identity.userId}"

        /** The titles leaving soon that the account can see, with whether it may keep titles at all. */
        suspend fun pruneNotices(identity: SessionIdentity): AppResult<JellyboostPruneNoticesDto> =
            send(identity, { "$PRUNE/Notices" }, body = null, JellyboostPruneNoticesDto.serializer())

        /** 403 may not keep; 404 no such notice; 409 no longer pending (a bare JSON string message). */
        suspend fun keepPruneNotice(
            identity: SessionIdentity,
            noticeId: String,
        ): AppResult<JellyboostPruneKeepResultDto> =
            send(
                identity,
                { "$PRUNE/Notices/${idSegment(noticeId)}/Keep" },
                body = EMPTY_BODY,
                JellyboostPruneKeepResultDto.serializer(),
            )

        /** 409 when the notice is not kept, or was kept too long ago. */
        suspend fun undoKeepPruneNotice(
            identity: SessionIdentity,
            noticeId: String,
        ): AppResult<JellyboostPruneNoticeDto> =
            send(
                identity,
                { "$PRUNE/Notices/${idSegment(noticeId)}/Keep" },
                body = null,
                JellyboostPruneNoticeDto.serializer(),
                method = Method.DELETE,
            )

        /** 404 is a title that is not a movie, series, season or episode the account can see. */
        suspend fun keepForeverState(
            identity: SessionIdentity,
            itemId: String,
        ): AppResult<JellyboostPruneKeepForeverStateDto> =
            send(
                identity,
                { "$PRUNE/KeepForever/${idSegment(itemId)}" },
                body = null,
                JellyboostPruneKeepForeverStateDto.serializer(),
            )

        /** [keep] `true` is a POST (403 may not keep), `false` a DELETE (409 not kept, or only through its series). */
        suspend fun setKeepForever(
            identity: SessionIdentity,
            itemId: String,
            keep: Boolean,
        ): AppResult<JellyboostPruneKeepForeverStateDto> =
            send(
                identity,
                { "$PRUNE/KeepForever/${idSegment(itemId)}" },
                body = if (keep) EMPTY_BODY else null,
                JellyboostPruneKeepForeverStateDto.serializer(),
                method = if (keep) Method.POST else Method.DELETE,
            )

        /** At most 500 [itemIds] (400 above that); the caller chunks. */
        suspend fun keepForeverStates(
            identity: SessionIdentity,
            itemIds: List<String>,
        ): AppResult<JellyboostPruneKeepForeverStatesDto> {
            val body =
                JellyboostRequestJson.encodeToString(
                    JellyboostPruneKeepForeverStatesRequestDto.serializer(),
                    JellyboostPruneKeepForeverStatesRequestDto(itemIds.mapNotNull(::idOrNull)),
                )
            return send(
                identity,
                { "$PRUNE/KeepForever/States" },
                body,
                JellyboostPruneKeepForeverStatesDto.serializer(),
            )
        }

        /** 403 not allowed to search; 404 an item the server does not rank; 503 the grab service not set up or down. */
        suspend fun releases(
            identity: SessionIdentity,
            itemId: String,
        ): AppResult<JellyboostReleasesItemDto> =
            send(identity, { "$RELEASES/${idSegment(itemId)}" }, body = null, JellyboostReleasesItemDto.serializer())

        /** 409 with reason `no-files` or `already-best`; otherwise as [releases]. */
        suspend fun searchRelease(
            identity: SessionIdentity,
            itemId: String,
        ): AppResult<JellyboostReleasesSearchDto> =
            send(
                identity,
                { "$RELEASES/${idSegment(itemId)}/Search" },
                body = EMPTY_BODY,
                JellyboostReleasesSearchDto.serializer(),
            )

        suspend fun cancelReleaseSearch(
            identity: SessionIdentity,
            itemId: String,
        ): AppResult<JellyboostReleasesCancelDto> =
            send(
                identity,
                { "$RELEASES/${idSegment(itemId)}/Search" },
                body = null,
                JellyboostReleasesCancelDto.serializer(),
                method = Method.DELETE,
            )

        /** Any signed-in account; 404 with reason `nothing-to-undo` when Jellyboost added nothing to the file. */
        suspend fun outOfSync(
            identity: SessionIdentity,
            itemId: String,
        ): AppResult<JellyboostReleasesRevertDto> =
            send(
                identity,
                { "$RELEASES/${idSegment(itemId)}/OutOfSync" },
                body = EMPTY_BODY,
                JellyboostReleasesRevertDto.serializer(),
            )

        /** A series or a season; 401/404/502/503 mean nothing to show. */
        suspend fun missing(
            identity: SessionIdentity,
            itemId: String,
        ): AppResult<JellyboostMissingDto> =
            send(identity, { "$MISSING/${idSegment(itemId)}" }, body = null, JellyboostMissingDto.serializer())

        /** 400 nothing to ask for; 403 may not request; 409 a sentence saying why not (the error's message). */
        suspend fun requestMissing(
            identity: SessionIdentity,
            itemId: String,
            request: JellyboostMissingRequestDto,
        ): AppResult<JellyboostMessageDto> =
            send(
                identity,
                { "$MISSING/${idSegment(itemId)}/Request" },
                body = JellyboostRequestJson.encodeToString(JellyboostMissingRequestDto.serializer(), request),
                JellyboostMessageDto.serializer(),
            )

        /** 404 is a server without Discover, 503 one where it is not set up: both read as no Discover. */
        suspend fun discoverRows(identity: SessionIdentity): AppResult<JellyboostDiscoverRowsDto> =
            send(identity, { "$DISCOVER/Rows" }, body = null, JellyboostDiscoverRowsDto.serializer())

        /** 404 is a row the server no longer has. [type] `movie` or `tv` keeps one media type. */
        suspend fun discoverRow(
            identity: SessionIdentity,
            rowId: String,
            page: Int,
            type: String?,
        ): AppResult<JellyboostDiscoverPageDto> =
            send(
                identity,
                { "$DISCOVER/Rows/${rowSegment(rowId)}" },
                body = null,
                JellyboostDiscoverPageDto.serializer(),
                query = mapOf("page" to page.toString(), "type" to type),
            )

        suspend fun discoverLive(identity: SessionIdentity): AppResult<JellyboostLiveDiscoverDto> =
            send(identity, { "$DISCOVER/Live" }, body = null, JellyboostLiveDiscoverDto.serializer())

        /** [page] 1 to 500; [genre] `null` for every genre. */
        @Suppress("LongParameterList")
        suspend fun discoverCatalog(
            identity: SessionIdentity,
            providerId: Int,
            type: String,
            sort: String,
            genre: Int?,
            page: Int,
        ): AppResult<JellyboostDiscoverPageDto> =
            send(
                identity,
                { "$DISCOVER/Catalog/$providerId" },
                body = null,
                JellyboostDiscoverPageDto.serializer(),
                query =
                    mapOf(
                        "type" to type,
                        "sort" to sort,
                        "genre" to genre?.toString(),
                        "page" to page.toString(),
                    ),
            )

        /** 400 for a [query] over 200 characters. The text goes in the query string, encoded, never in the path. */
        suspend fun discoverSearch(
            identity: SessionIdentity,
            query: String,
            type: String,
            page: Int,
        ): AppResult<JellyboostDiscoverPageDto> =
            send(
                identity,
                { "$DISCOVER/Search" },
                body = null,
                JellyboostDiscoverPageDto.serializer(),
                query = mapOf("query" to query, "type" to type, "page" to page.toString()),
            )

        suspend fun discoverGenres(
            identity: SessionIdentity,
            type: String,
        ): AppResult<List<JellyboostDiscoverGenreDto>> =
            send(
                identity,
                { "$DISCOVER/Genres/${mediaTypeSegment(type)}" },
                body = null,
                ListSerializer(JellyboostDiscoverGenreDto.serializer()),
            )

        /** 404 a title TMDB does not know. */
        suspend fun discoverDetails(
            identity: SessionIdentity,
            type: String,
            tmdbId: Int,
        ): AppResult<JellyboostDiscoverDetailsDto> =
            send(
                identity,
                { "$DISCOVER/Details/${mediaTypeSegment(type)}/$tmdbId" },
                body = null,
                JellyboostDiscoverDetailsDto.serializer(),
            )

        /** A title TMDB knows no trailer for answers `{}`, not 404. */
        suspend fun discoverTrailer(
            identity: SessionIdentity,
            type: String,
            tmdbId: Int,
        ): AppResult<JellyboostDiscoverTrailerDto> =
            send(
                identity,
                { "$DISCOVER/Trailer/${mediaTypeSegment(type)}/$tmdbId" },
                body = null,
                JellyboostDiscoverTrailerDto.serializer(),
            )

        /**
         * One `HEAD` for a movie's or a series' stored trailer: 200 or 206 answers the URL it plays from, which
         * carries no credential (the player's client sends the session's header). 404 is no trailer stored for the
         * person's language, or an item they cannot see.
         */
        suspend fun trailer(
            identity: SessionIdentity,
            itemId: String,
        ): AppResult<String> =
            runCatchingApi {
                val request =
                    request(identity, { "$TRAILERS/${idSegment(itemId)}" }, body = null, Method.HEAD, emptyMap())
                val answer = client.newCall(request).await()
                if (apiClientProvider.sessionIdentity != identity) throw SessionChangedException()
                if (answer.code !in HTTP_SUCCESS) throw parseJellyboostError(answer.code, answer.body)
                request.url.toString()
            }

        /** [type] `movie`, `tv` or `all`; [owned] titles of the library rather than titles not in it. One page. */
        suspend fun discoverRecommendations(
            identity: SessionIdentity,
            type: String,
            owned: Boolean,
        ): AppResult<JellyboostDiscoverPageDto> =
            send(
                identity,
                { "$DISCOVER/Recommendations" },
                body = null,
                JellyboostDiscoverPageDto.serializer(),
                query = mapOf("type" to type, "owned" to owned.toString()),
            )

        /** 403 may not request (a sentence in the message); 409 already there or asked for. */
        suspend fun discoverRequest(
            identity: SessionIdentity,
            request: JellyboostDiscoverRequestDto,
        ): AppResult<JellyboostMessageDto> =
            send(
                identity,
                { "$DISCOVER/Request" },
                body = JellyboostRequestJson.encodeToString(JellyboostDiscoverRequestDto.serializer(), request),
                JellyboostMessageDto.serializer(),
            )

        /** 409 a title or a season that is not waiting for a download. */
        suspend fun discoverSearchAgain(
            identity: SessionIdentity,
            request: JellyboostDiscoverRequestDto,
        ): AppResult<JellyboostMessageDto> =
            send(
                identity,
                { "$DISCOVER/Search" },
                body = JellyboostRequestJson.encodeToString(JellyboostDiscoverRequestDto.serializer(), request),
                JellyboostMessageDto.serializer(),
            )

        /**
         * The method defaults to `GET` when [body] is `null`, else `POST` of that JSON; a `DELETE` carries no body.
         */
        @Suppress(
            // The parts of one HTTP call; the two defaulted ones are absent from nearly every caller.
            "LongParameterList",
        )
        private suspend fun <T> send(
            identity: SessionIdentity,
            path: () -> String,
            body: String?,
            deserializer: DeserializationStrategy<T>,
            method: Method = if (body == null) Method.GET else Method.POST,
            query: Map<String, String?> = emptyMap(),
        ): AppResult<T> =
            runCatchingApi {
                val answer = client.newCall(request(identity, path, body, method, query)).await()
                if (apiClientProvider.sessionIdentity != identity) throw SessionChangedException()
                if (answer.code !in HTTP_SUCCESS) throw parseJellyboostError(answer.code, answer.body)
                JellyboostJson.decodeFromString(deserializer, answer.body)
            }

        /** The URL comes from the client's base as it stands for [identity]; auth is added per hop, never here. */
        private fun request(
            identity: SessionIdentity,
            path: () -> String,
            body: String?,
            method: Method,
            query: Map<String, String?>,
        ): Request {
            val relative = path()
            if (apiClientProvider.sessionIdentity != identity) throw SessionChangedException()
            val url =
                apiClientProvider.apiClient
                    .createUrl(relative)
                    .toHttpUrl()
                    .newBuilder()
                    .apply { query.forEach { (name, value) -> if (value != null) addQueryParameter(name, value) } }
                    .build()
            if (apiClientProvider.sessionIdentity != identity) throw SessionChangedException()
            val builder =
                Request
                    .Builder()
                    .url(url)
                    .header("Accept", CAMEL_CASE_JSON)
                    .tag(SeamCall::class.java, SeamCall(identity, url))
            when (method) {
                Method.GET -> Unit
                Method.POST -> builder.post((body ?: EMPTY_BODY).toRequestBody(JSON))
                Method.DELETE -> builder.delete()
                Method.HEAD -> builder.head()
            }
            return builder.build()
        }

        private enum class Method { GET, POST, DELETE, HEAD }

        private companion object {
            /** What jellyfin-web sends: the server's `CamelCaseJsonProfileFormatter` keys on the profile. */
            const val CAMEL_CASE_JSON = "application/json; profile=\"CamelCase\""
            const val PRUNE = "/Jellyboost/Prune"
            const val RELEASES = "/Jellyboost/Releases"
            const val MISSING = "/Jellyboost/Discover/Missing"
            const val DISCOVER = "/Jellyboost/Discover"
            const val TRAILERS = "/Jellyboost/Trailers"
            const val EMPTY_BODY = ""
            val JSON = "application/json".toMediaType()
            val HTTP_SUCCESS = 200..299
            val GUID = Regex("^[0-9a-fA-F]{32}$")

            /** A server-issued id as one path segment: anything but a GUID is refused before it can reshape a URL. */
            fun idSegment(id: String): String = requireNotNull(idOrNull(id)) { "Not an item or notice id" }

            fun idOrNull(id: String): String? = id.replace("-", "").takeIf(GUID::matches)?.lowercase()

            val ROW_ID = Regex("^[A-Za-z0-9_-]{1,64}$")

            /** A row id is the server's own (`top10-8-all`); anything else is refused before it can reshape a URL. */
            fun rowSegment(id: String): String = id.also { require(ROW_ID.matches(it)) { "Not a row id" } }

            fun mediaTypeSegment(type: String): String =
                type.also { require(it == "movie" || it == "tv") { "Not a media type" } }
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
