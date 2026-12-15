package dev.jellyboost.core.common.trailers

/**
 * The library title's stored trailer, a route only a Jellyboost server answers. Nothing is sent unless the gate
 * says Jellyboost for the signed-in session.
 */
interface TrailerRepository {
    /**
     * Whether [itemId] (a movie or a series) has a trailer for the signed-in person, asked with one `HEAD`. Never
     * retried: a failure is [TrailerLookup.Unavailable] for this visit, and the next page open asks again.
     */
    suspend fun lookup(itemId: String): TrailerLookup
}

sealed interface TrailerLookup {
    /** 200 or 206: [source] plays. */
    data class Available(
        val source: TrailerSource,
    ) : TrailerLookup

    /**
     * Nothing to play, and asking again in this session gets the same answer: a stock server, no session, a
     * Jellyboost server answering 404 (no trailer stored for this person's language yet, or an item it does not
     * show them), or any other 4xx.
     */
    data object None : TrailerLookup

    /** No answer, a 5xx, 408 or 429: nothing for this visit, the next one may find it. */
    data object Unavailable : TrailerLookup
}

/**
 * The trailer's address on the signed-in server. No credential is part of it: whoever fetches it sends the session's
 * `Authorization` header. [toString] leaves the address out: it names the server.
 */
class TrailerSource(
    val itemId: String,
    val url: String,
) {
    override fun equals(other: Any?): Boolean = other is TrailerSource && other.itemId == itemId && other.url == url

    override fun hashCode(): Int = 31 * itemId.hashCode() + url.hashCode()

    override fun toString(): String = "TrailerSource(itemId=$itemId, url=<redacted>)"
}
