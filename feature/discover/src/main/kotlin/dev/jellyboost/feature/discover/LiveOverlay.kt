package dev.jellyboost.feature.discover

import dev.jellyboost.core.common.discover.DiscoverDownload
import dev.jellyboost.core.common.discover.DiscoverItem
import dev.jellyboost.core.common.discover.DiscoverLive
import dev.jellyboost.core.common.discover.DiscoverRequest
import dev.jellyboost.core.common.discover.DiscoverStatus

/** What the server knows right now, indexed by [DiscoverItem.key] (the web's `LiveSnapshot`). */
internal data class LiveSnapshot(
    val downloadItems: List<DiscoverItem>,
    val downloads: Map<String, DiscoverDownload>,
    val requestItems: List<DiscoverItem>,
    val requests: Map<String, DiscoverRequest>,
    val statuses: Map<String, DiscoverStatus>,
) {
    companion object {
        val Empty = LiveSnapshot(emptyList(), emptyMap(), emptyList(), emptyMap(), emptyMap())

        fun of(live: DiscoverLive): LiveSnapshot =
            LiveSnapshot(
                downloadItems = live.downloads,
                downloads = live.downloads.mapNotNull { item -> item.download?.let { item.key to it } }.toMap(),
                requestItems = live.requests,
                requests = live.requests.mapNotNull { item -> item.request?.let { item.key to it } }.toMap(),
                statuses = live.statuses,
            )
    }
}

/** A status the user just caused (a request), at [atMillis] on the feed's clock. */
internal data class LocalStatus(
    val status: DiscoverStatus,
    val atMillis: Long,
)

/**
 * A status the user just caused wins over a snapshot computed before it; it is dropped once the server reports the
 * title as anything but missing, or after [maxAgeMillis].
 */
internal fun Map<String, LocalStatus>.pruned(
    snapshot: LiveSnapshot,
    nowMillis: Long,
    maxAgeMillis: Long = LOCAL_STATUS_MAX_AGE_MS,
): Map<String, LocalStatus> =
    filter { (key, value) ->
        key !in snapshot.statuses &&
            nowMillis - value.atMillis <= maxAgeMillis
    }

internal const val LOCAL_STATUS_MAX_AGE_MS = 60_000L

internal fun statusOf(
    key: String,
    snapshot: LiveSnapshot?,
    local: Map<String, LocalStatus>,
    fallback: DiscoverStatus = DiscoverStatus.MISSING,
): DiscoverStatus =
    local[key]?.status ?: snapshot?.statuses?.get(key) ?: if (snapshot != null) DiscoverStatus.MISSING else fallback

/**
 * An item from a (cached) page with the live status, download and request laid over it. Before the first snapshot
 * the page's own status stands; after it, a title absent from the snapshot is missing, whatever the page said.
 */
internal fun DiscoverItem.withLive(
    snapshot: LiveSnapshot?,
    local: Map<String, LocalStatus> = emptyMap(),
): DiscoverItem {
    if (snapshot == null) return local[key]?.let { copy(status = it.status) } ?: this
    return copy(
        status = statusOf(key, snapshot, local, status),
        download = snapshot.downloads[key],
        request = snapshot.requests[key] ?: request,
    )
}

internal enum class BadgeKind {
    AVAILABLE,
    PARTIAL,
    REQUESTED,
    DOWNLOADING,
    STALLED,
}

/**
 * @property progress 0 to 1, on downloading and stalled badges only.
 * @property waiting a paused or queued download: its ring is drawn muted.
 */
internal data class Badge(
    val kind: BadgeKind,
    val progress: Float? = null,
    val waiting: Boolean = false,
)

/**
 * The badge a poster shows. A download wins over the status; missing titles have none. [hideAvailable]: rows that
 * already say the titles are in the library ("Request other seasons", library recommendations).
 */
internal fun resolveBadge(
    item: DiscoverItem,
    hideAvailable: Boolean = false,
): Badge? {
    item.download?.summary?.let { download ->
        val progress = if (download.progress.isFinite()) download.progress.coerceIn(0f, 1f) else 0f
        return Badge(
            kind = if (download.stalled) BadgeKind.STALLED else BadgeKind.DOWNLOADING,
            progress = progress,
            waiting = download.waiting,
        )
    }
    val hide = hideAvailable || (item.because != null && item.jellyfinId != null)
    return when (item.status) {
        DiscoverStatus.AVAILABLE -> if (hide) null else Badge(BadgeKind.AVAILABLE)
        DiscoverStatus.PARTIAL -> Badge(BadgeKind.PARTIAL)
        DiscoverStatus.REQUESTED -> Badge(BadgeKind.REQUESTED)
        DiscoverStatus.MISSING -> null
    }
}

/**
 * Pages load one after the other and popularity shifts between them, so a title can come twice: the first
 * occurrence wins.
 */
internal fun List<DiscoverItem>.distinctTitles(seen: MutableSet<String> = mutableSetOf()): List<DiscoverItem> =
    filter { seen.add(it.key) }
