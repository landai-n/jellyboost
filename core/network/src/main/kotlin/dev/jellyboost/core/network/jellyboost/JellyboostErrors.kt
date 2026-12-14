package dev.jellyboost.core.network.jellyboost

import dev.jellyboost.core.common.AppError
import dev.jellyboost.core.common.runCatchingUnlessCancelled
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.io.IOException

/**
 * A non-2xx answer to a seam call. [reason] is the stable code of the fork's `{reason, message}` body;
 * stock Jellyfin answers (ProblemDetails, an empty 404) leave it `null`.
 *
 * Neither the request URL nor [serverMessage] goes into [message]: the URL names the server, and the
 * server's message is user copy that may quote names.
 */
internal class JellyboostHttpException(
    val status: Int,
    val reason: String?,
    val serverMessage: String?,
) : Exception("Jellyboost route answered HTTP $status (reason=${reason ?: "none"})")

/**
 * Thrown when the session a call was bound to is no longer the one the client carries — before the token is
 * attached, or after the answer arrived. An [IOException] because OkHttp turns any other interceptor throw
 * into a crash of its dispatcher thread.
 */
internal class SessionChangedException : IOException("The session changed while a Jellyboost call was in flight")

/**
 * Thrown when the client moved to another address of the same server after a call's URL was built. Transient:
 * the next attempt builds its URL from the new address.
 */
internal class AddressChangedException : IOException("The server address changed under a Jellyboost call")

/**
 * A transport failure of a seam call. OkHttp's own messages name the server (`Failed to connect to
 * /host:port`), so neither the message nor the original exception is kept: only its type.
 */
internal class JellyboostTransportException(
    failure: IOException,
) : IOException("Jellyboost call failed in transport: ${failure::class.java.simpleName}")

/**
 * Reads the fork's `{reason, message}` body. ProblemDetails' `detail`/`title` stand in for a missing message,
 * and a bare JSON string (`BadRequest("…")`) is the message itself.
 */
internal fun parseJellyboostError(
    status: Int,
    body: String,
): JellyboostHttpException {
    val parsed = runCatchingUnlessCancelled { JellyboostJson.parseToJsonElement(body) }.getOrNull()
    val json = parsed as? JsonObject
    val reason = json?.stringField("reason")
    val message =
        MESSAGE_FIELDS.firstNotNullOfOrNull { json?.stringField(it) }
            ?: (parsed as? JsonPrimitive)?.takeIf { it.isString && it.content.isNotEmpty() }?.content
    return JellyboostHttpException(status = status, reason = reason, serverMessage = message)
}

/** ASP.NET honours the camelCase profile on success bodies; error bodies are read in either casing. */
private fun JsonObject.stringField(name: String): String? =
    sequenceOf(name, name.replaceFirstChar(Char::titlecaseChar))
        .mapNotNull { key -> (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.content }
        .firstOrNull { it.isNotEmpty() }

private val MESSAGE_FIELDS = listOf("message", "detail", "title")

/**
 * The sentence a Jellyboost server gave with a refusal (`{message}`, `{reason, message}`), to show as it is; `null`
 * when it gave none or the failure did not come from the server.
 */
internal fun AppError.jellyboostServerMessage(): String? {
    val cause =
        when (this) {
            is AppError.Server -> cause
            is AppError.Unauthorized -> cause
            else -> null
        }
    return (cause as? JellyboostHttpException)?.serverMessage?.takeIf { it.isNotBlank() }
}

/** The HTTP status a Jellyboost route answered with, when the failure came from one; `null` otherwise. */
internal fun AppError.jellyboostStatus(): Int? {
    val cause =
        when (this) {
            is AppError.Server -> cause
            is AppError.Unauthorized -> cause
            else -> null
        }
    return (cause as? JellyboostHttpException)?.status
}
