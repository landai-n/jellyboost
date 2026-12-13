package dev.jellyboost.core.network.jellyboost

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import java.io.IOException
import java.util.Collections

/**
 * A server answering in-process: an OkHttp application interceptor that never calls `proceed`, so no socket
 * is opened. Put after [JellyboostAuthInterceptor] in a test client to see the headers it attached.
 */
internal abstract class FakeServer : Interceptor {
    val requests: MutableList<Request> = Collections.synchronizedList(mutableListOf())

    /** Runs on the calling thread just before the answer is built, e.g. to switch the session mid-call. */
    @Volatile
    var beforeAnswer: (Request) -> Unit = {}

    override fun intercept(chain: Interceptor.Chain): Response {
        val request = chain.request()
        requests += request
        beforeAnswer(request)
        val (code, body) = answer(request)
        return Response
            .Builder()
            .request(request)
            .protocol(Protocol.HTTP_1_1)
            .code(code)
            .message("HTTP $code")
            .body(body.toResponseBody(JSON))
            .build()
    }

    protected abstract fun answer(request: Request): Pair<Int, String>

    protected fun isForkRoute(request: Request) = request.url.encodedPath.startsWith("/Jellyboost/")

    companion object {
        val JSON = "application/json".toMediaType()

        /** The body ASP.NET's `NotFound()` writes on an unmodified Jellyfin server. */
        const val PROBLEM_NOT_FOUND =
            """{"type":"https://tools.ietf.org/html/rfc9110#section-15.5.5","title":"Not Found","status":404}"""
    }
}

/** An unmodified Jellyfin server: every route under the fork's prefix answers 404. */
internal class StockServerFake : FakeServer() {
    override fun answer(request: Request): Pair<Int, String> {
        check(isForkRoute(request)) { "StockServerFake only serves the fork's routes: ${request.url.encodedPath}" }
        return 404 to PROBLEM_NOT_FOUND
    }
}

/**
 * A Jellyboost server. Like a real one it answers 401 to a request without `Authorization`.
 * Answers queued with [enqueue] (a status and body) or [enqueueFailure] are served first,
 * in order; after that every known route answers with its default body.
 */
internal class JellyboostServerFake : FakeServer() {
    private val queued = ArrayDeque<Any>()

    var languagesBody: String =
        """{"metadataLanguage":"fr","understoodLanguages":["fr","en"],"libraryLanguages":["en"]}"""

    fun enqueue(
        code: Int,
        body: String = "",
    ) = synchronized(queued) { queued.addLast(code to body) }

    fun enqueueNetworkDown() = enqueueFailure(IOException("connection reset"))

    fun enqueueFailure(failure: IOException) = synchronized(queued) { queued.addLast(failure) }

    @Suppress("ReturnCount")
    override fun answer(request: Request): Pair<Int, String> {
        check(isForkRoute(request)) { "JellyboostServerFake only serves the fork's routes: ${request.url.encodedPath}" }
        if (request.header("Authorization") == null) return 401 to ""
        when (val next = synchronized(queued) { queued.removeFirstOrNull() }) {
            is IOException -> throw next
            is Pair<*, *> -> return (next.first as Int) to (next.second as String)
            else -> Unit
        }
        if (LANGUAGES.matches(request.url.encodedPath)) {
            if (request.method == "POST") saveLanguages(request)
            return 200 to languagesBody
        }
        return routes[request.method to request.url.encodedPath]?.invoke(request) ?: (404 to PROBLEM_NOT_FOUND)
    }

    /** Further routes this server answers, by method and encoded path; a route not listed answers 404. */
    val routes: MutableMap<
        Pair<String, String>,
        (
            Request,
        ) -> Pair<Int, String>,
    > = Collections.synchronizedMap(mutableMapOf())

    /** The body [request] carried, as sent. */
    fun bodyOf(request: Request): String {
        val buffer = okio.Buffer()
        request.body?.writeTo(buffer)
        return buffer.readUtf8()
    }

    /** Like the fork: the posted lists replace the stored ones; the library languages are the server's own. */
    private fun saveLanguages(request: Request) {
        val buffer = okio.Buffer()
        request.body?.writeTo(buffer)
        val posted = Json.parseToJsonElement(buffer.readUtf8()).jsonObject
        postedBodies += posted
        val stored = Json.parseToJsonElement(languagesBody).jsonObject
        languagesBody =
            JsonObject(
                mapOf(
                    "metadataLanguage" to (posted["MetadataLanguage"] ?: JsonNull),
                    "understoodLanguages" to (posted["UnderstoodLanguages"] ?: JsonArray(emptyList())),
                    "libraryLanguages" to (stored["libraryLanguages"] ?: JsonArray(emptyList())),
                ),
            ).toString()
    }

    /** Every `POST` body this server accepted, as sent. */
    val postedBodies: MutableList<JsonObject> = Collections.synchronizedList(mutableListOf())

    private companion object {
        val LANGUAGES = Regex("^/Jellyboost/Languages/Users/[0-9a-fA-F-]+$")
    }
}
