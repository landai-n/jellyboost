package dev.jellyboost.feature.discover

import android.content.res.Resources
import androidx.annotation.PluralsRes
import androidx.annotation.StringRes
import dev.jellyboost.core.common.Separators
import dev.jellyboost.core.common.discover.DiscoverDownloadEntry
import dev.jellyboost.core.common.discover.DiscoverItem
import dev.jellyboost.core.common.discover.DiscoverMediaType
import dev.jellyboost.core.common.discover.DiscoverRequest
import dev.jellyboost.core.common.discover.DiscoverRequestState
import dev.jellyboost.core.common.discover.DiscoverRow
import dev.jellyboost.core.common.discover.DiscoverRowKind
import dev.jellyboost.core.common.discover.DiscoverSeason
import dev.jellyboost.core.common.discover.DiscoverSort
import dev.jellyboost.core.common.discover.DiscoverStatus
import java.math.RoundingMode
import java.text.NumberFormat
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.floor
import kotlin.math.roundToLong

/** The app's strings, behind an interface so the wording rules are unit-testable on the JVM. */
internal interface DiscoverStrings {
    fun get(
        @StringRes id: Int,
        vararg args: Any,
    ): String

    fun plural(
        @PluralsRes id: Int,
        count: Int,
        vararg args: Any,
    ): String
}

@Suppress("SpreadOperator")
internal class ResourceStrings(
    private val resources: Resources,
) : DiscoverStrings {
    override fun get(
        id: Int,
        vararg args: Any,
    ): String = if (args.isEmpty()) resources.getString(id) else resources.getString(id, *args)

    override fun plural(
        id: Int,
        count: Int,
        vararg args: Any,
    ): String = resources.getQuantityString(id, count, *args)
}

/**
 * How dates and times are written: a time of day, the same with a short weekday, a day and a month. Patterns come
 * from the platform's best pattern for the locale (`jmm`, `EEEjmm`, `MMMMd`).
 */
internal class DiscoverDates(
    val zone: ZoneId,
    private val time: DateTimeFormatter,
    private val weekdayTime: DateTimeFormatter,
    private val dayMonth: DateTimeFormatter,
) {
    fun time(at: Instant): String = time.format(at.atZone(zone))

    fun weekdayTime(at: Instant): String = weekdayTime.format(at.atZone(zone))

    fun dayMonth(date: LocalDate): String = dayMonth.format(date)

    fun dayMonth(at: Instant): String = dayMonth.format(at.atZone(zone))
}

/**
 * The web's Discover wording (`jellyboost/discover/format.ts`, `status.ts`), ported rule for rule: card lines,
 * download lines and estimates, season sets, request lines, row titles. [locale] writes numbers, percents and sizes.
 */
@Suppress("TooManyFunctions")
internal class DiscoverFormat(
    private val strings: DiscoverStrings,
    private val locale: Locale,
    private val dates: DiscoverDates,
    private val now: () -> Instant = Instant::now,
) {
    /** Decimal units, as download managers show them, written the way the language writes them: 1.8 GB, 1,8 Go. */
    fun bytes(bytes: Long): String = formatBytes(bytes, locale)

    /** "42%", "42 %" in French: floored. */
    fun percent(progress: Float): String = formatPercent(progress, locale)

    /** "12 min left, around 14:04", "1 h 32 left, around Fri 14:04", or "almost done" when the estimate is past. */
    fun eta(eta: Instant?): String? {
        val minutes = minutesUntil(eta, now()) ?: return null
        if (minutes <= 0) return strings.get(R.string.discover_dl_soon)
        val hours = minutes / MINUTES_PER_HOUR
        val left =
            when {
                hours >= DAYS_FROM_HOURS -> {
                    val days = (hours.toDouble() / HOURS_PER_DAY).roundToLong().toInt()
                    strings.plural(R.plurals.discover_dl_days, days, days)
                }
                hours > 0 ->
                    strings.get(
                        R.string.discover_dl_hours,
                        hours.toInt(),
                        (minutes % MINUTES_PER_HOUR).toString().padStart(2, '0'),
                    )
                else -> strings.get(R.string.discover_dl_minutes, minutes.toInt())
            }
        val end = requireNotNull(eta)
        val sameDay = end.atZone(dates.zone).toLocalDate() == now().atZone(dates.zone).toLocalDate()
        val at = if (sameDay) dates.time(end) else dates.weekdayTime(end)
        return strings.get(R.string.discover_dl_eta, left, at)
    }

    /** `downloading` is "Downloading", `paused` "Paused"… an unknown status is shown as it comes. */
    fun downloadStatus(status: String): String =
        when (status) {
            "downloading" -> strings.get(R.string.discover_dl_downloading)
            "paused" -> strings.get(R.string.discover_dl_paused)
            "queued", "delay" -> strings.get(R.string.discover_dl_queued)
            "completed" -> strings.get(R.string.discover_dl_importing)
            "warning" -> strings.get(R.string.discover_dl_stalled)
            "failed" -> strings.get(R.string.discover_dl_failed)
            else -> status
        }

    /** A card's or a badge's download line: "Downloading · 42%", or "Queued" / "Paused" alone while it waits. */
    fun downloadLabel(entry: DiscoverDownloadEntry): String =
        if (entry.waiting) downloadStatus(entry.status) else downloadHead(entry)

    /** The head of a download panel: the status and the floored percent, "Downloading · 42%". */
    fun downloadHead(entry: DiscoverDownloadEntry): String =
        downloadStatus(entry.status) + Separators.DOT + percent(entry.progress)

    /** The details under it: "1.2 GB of 2.8 GB · 12 min left, around 14:04"; empty when there are none. */
    fun downloadDetails(entry: DiscoverDownloadEntry): String =
        listOfNotNull(
            entry
                .takeIf {
                    it.size > 0
                }?.let { strings.get(R.string.discover_dl_of, bytes(it.size - it.sizeLeft), bytes(it.size)) },
            eta(entry.eta),
        ).joinToString(Separators.DOT)

    /** "Season 2, Season 3 · 12 episodes" for a download that covers seasons, else its title. */
    fun downloadEntryName(entry: DiscoverDownloadEntry): String {
        if (entry.seasons.isEmpty()) return entry.title.orEmpty()
        val seasons = entry.seasons.joinToString(", ") { strings.get(R.string.discover_season, it) }
        return if (entry.episodes > 0) {
            seasons + Separators.DOT + strings.plural(R.plurals.discover_episodes_count, entry.episodes, entry.episodes)
        } else {
            seasons
        }
    }

    /** "Season 3", "Season 2 and season 3", "Seasons 3 to 12", "Seasons 1, 3 and 5"; empty for none. */
    fun seasons(seasons: List<Int>): String =
        when (val span = seasonSpan(seasons)) {
            null -> ""
            is SeasonSpan.One -> strings.get(R.string.discover_season, span.season)
            is SeasonSpan.Pair -> strings.get(R.string.discover_season_pair, span.first, span.second)
            is SeasonSpan.Range -> strings.get(R.string.discover_season_range, span.from, span.to)
            is SeasonSpan.List ->
                strings.get(R.string.discover_season_list, span.head.joinToString(", ") { number(it) }, span.last)
        }

    /** "Season 2 and season 3 · Not found yet". */
    fun request(request: DiscoverRequest): String =
        listOf(seasons(request.seasons), requestState(request.state))
            .filter { it.isNotEmpty() }
            .joinToString(Separators.DOT)

    fun requestState(state: DiscoverRequestState): String =
        strings.get(
            when (state) {
                DiscoverRequestState.UNRELEASED -> R.string.discover_rq_unreleased
                DiscoverRequestState.SEARCHING -> R.string.discover_rq_searching
                DiscoverRequestState.NOT_FOUND -> R.string.discover_rq_not_found
            },
        )

    /** "Requested by Sam on October 3", or "Requested on October 3" when nobody asked through Discover. */
    fun requestedBy(request: DiscoverRequest): String? {
        val at = request.requestedAt ?: return null
        val day = dates.dayMonth(at)
        return request.requestedBy?.let { strings.get(R.string.discover_rq_by, it, day) }
            ?: strings.get(R.string.discover_rq_on, day)
    }

    /** What happens next for a request, under its head; `null` while it is searching. */
    fun requestHint(state: DiscoverRequestState): String? =
        when (state) {
            DiscoverRequestState.NOT_FOUND -> strings.get(R.string.discover_rq_not_found_hint)
            DiscoverRequestState.UNRELEASED -> strings.get(R.string.discover_rq_unreleased_hint)
            DiscoverRequestState.SEARCHING -> null
        }

    /** A row's title. Movies | Series already says the media type, so it is not repeated. */
    fun rowTitle(row: DiscoverRow): String =
        strings.get(
            when (row.kind) {
                DiscoverRowKind.TOP10 -> R.string.discover_row_top10
                DiscoverRowKind.NEW -> R.string.discover_row_new
                DiscoverRowKind.RECENT -> R.string.discover_row_recent
                DiscoverRowKind.POPULAR -> R.string.discover_row_popular
            },
            row.providerName,
        )

    /** "Week of December 8", under a Top 10. */
    fun weekOf(week: LocalDate): String = strings.get(R.string.discover_week_of, dates.dayMonth(week))

    fun mediaType(type: DiscoverMediaType): String =
        strings.get(if (type == DiscoverMediaType.TV) R.string.discover_tv else R.string.discover_movie)

    /**
     * One fact under a card's title: the download or request state, the title a recommendation comes from, or
     * "2024 · Movie".
     */
    fun cardSubtitle(item: DiscoverItem): String {
        val download = item.download
        val request = item.request
        val because = item.because
        return when {
            download != null -> downloadLabel(download.summary)
            request != null -> request(request)
            because != null ->
                strings.get(
                    if (item.becauseFavorite) R.string.discover_because_favorite else R.string.discover_because,
                    because,
                )
            else -> listOfNotNull(item.year?.toString(), mediaType(item.mediaType)).joinToString(Separators.DOT)
        }
    }

    /**
     * What the card says to a screen reader, everything its artwork shows: "Number 3 in the Top 10, title, subtitle,
     * In your library". The status is left out when missing, and when the subtitle already says it (a download or a
     * request).
     */
    fun cardLabel(item: DiscoverItem): String =
        listOfNotNull(
            item.rank?.let { strings.get(R.string.discover_rank, it) },
            item.title,
            cardSubtitle(item),
            status(item.status).takeIf {
                item.status != DiscoverStatus.MISSING && item.download == null && item.request == null
            },
        ).joinToString(", ")

    fun status(status: DiscoverStatus): String =
        strings.get(
            when (status) {
                DiscoverStatus.AVAILABLE -> R.string.discover_status_available
                DiscoverStatus.PARTIAL -> R.string.discover_status_partial
                DiscoverStatus.REQUESTED -> R.string.discover_status_requested
                DiscoverStatus.MISSING -> R.string.discover_status_missing
            },
        )

    /** "2017 · Series · 4 seasons", "2020 · Movie · 112 min". */
    fun facts(
        item: DiscoverItem,
        seasonCount: Int,
        runtime: Int?,
    ): String {
        val tv = item.mediaType == DiscoverMediaType.TV
        return listOfNotNull(
            item.year?.toString(),
            mediaType(item.mediaType),
            seasonCount.takeIf { tv && it > 0 }?.let { strings.plural(R.plurals.discover_seasons_count, it, it) },
            runtime.takeIf { !tv && it != null && it > 0 }?.let { strings.get(R.string.discover_runtime, it) },
        ).joinToString(Separators.DOT)
    }

    /** A checklist row's end: "6 episodes · In your library", or the season's download "Downloading 42%". */
    fun seasonHint(
        season: DiscoverSeason,
        entries: List<DiscoverDownloadEntry>,
    ): String {
        val parts = mutableListOf<String>()
        if (season.episodeCount > 0) {
            parts += strings.plural(R.plurals.discover_episodes_count, season.episodeCount, season.episodeCount)
        }
        val entry = entries.firstOrNull { season.seasonNumber in it.seasons }
        when {
            entry != null -> parts += "${downloadStatus(entry.status)} ${percent(entry.progress)}"
            season.status != DiscoverStatus.MISSING -> parts += status(season.status)
        }
        return parts.joinToString(Separators.DOT)
    }

    fun seasonName(season: DiscoverSeason): String =
        season.name?.takeIf { it.isNotBlank() } ?: strings.get(R.string.discover_season, season.seasonNumber)

    fun sort(sort: DiscoverSort): String =
        strings.get(
            when (sort) {
                DiscoverSort.POPULAR -> R.string.discover_sort_popular
                DiscoverSort.RECENT -> R.string.discover_sort_recent
                DiscoverSort.RATED -> R.string.discover_sort_rated
            },
        )

    private fun number(value: Int): String = NumberFormat.getIntegerInstance(locale).format(value)

    private companion object {
        const val MINUTES_PER_HOUR = 60L
        const val HOURS_PER_DAY = 24
        const val DAYS_FROM_HOURS = 48L
    }
}

/** Minutes left until [eta], rounded; `null` without one. */
internal fun minutesUntil(
    eta: Instant?,
    now: Instant,
): Long? {
    eta ?: return null
    val millis = eta.toEpochMilli() - now.toEpochMilli()
    return Math.round(millis / MILLIS_PER_MINUTE)
}

private const val MILLIS_PER_MINUTE = 60_000.0

/** "42%", "42 %" in French: floored, kept in 0..1. */
internal fun formatPercent(
    progress: Float,
    locale: Locale,
): String {
    val clamped = if (progress.isFinite()) progress.coerceIn(0f, 1f) else 0f
    val floored = floor(clamped * PERCENT + FLOAT_SLACK) / PERCENT
    return NumberFormat
        .getPercentInstance(locale)
        .apply { maximumFractionDigits = 0 }
        .format(floored)
}

private const val PERCENT = 100.0

/** `0.29f * 100` is `28.999…` in floating point: without the slack 29% would read 28%. */
private const val FLOAT_SLACK = 1e-4

/**
 * Decimal units, as download managers show them, with one decimal below 10 (bytes aside): 1.8 GB, 12 GB, 950 MB.
 * French writes octets: 1,8 Go, 950 Mo, 512 o.
 */
internal fun formatBytes(
    bytes: Long,
    locale: Locale,
): String {
    var value = bytes.coerceAtLeast(0).toDouble()
    var unit = 0
    val units = if (locale.language == "fr") FRENCH_UNITS else UNITS
    while (value >= BYTE_STEP && unit < units.lastIndex) {
        value /= BYTE_STEP
        unit++
    }
    val format =
        NumberFormat.getNumberInstance(locale).apply {
            maximumFractionDigits = if (value < SINGLE_DECIMAL_BELOW && unit > 0) 1 else 0
            minimumFractionDigits = 0
            roundingMode = RoundingMode.HALF_EVEN
        }
    return "${format.format(value)} ${units[unit]}"
}

private const val BYTE_STEP = 1000.0
private const val SINGLE_DECIMAL_BELOW = 10
private val UNITS = listOf("B", "kB", "MB", "GB", "TB")
private val FRENCH_UNITS = listOf("o", "ko", "Mo", "Go", "To")

/** How a set of seasons is said: one, two, a run ("3 to 12") or a list ("1, 3 and 5"). */
internal sealed interface SeasonSpan {
    data class One(
        val season: Int,
    ) : SeasonSpan

    data class Pair(
        val first: Int,
        val second: Int,
    ) : SeasonSpan

    data class Range(
        val from: Int,
        val to: Int,
    ) : SeasonSpan

    data class List(
        val head: kotlin.collections.List<Int>,
        val last: Int,
    ) : SeasonSpan
}

internal fun seasonSpan(seasons: List<Int>): SeasonSpan? {
    val sorted = seasons.distinct().sorted()
    return when {
        sorted.isEmpty() -> null
        sorted.size == 1 -> SeasonSpan.One(sorted[0])
        sorted.size == 2 -> SeasonSpan.Pair(sorted[0], sorted[1])
        sorted.last() - sorted.first() == sorted.size - 1 -> SeasonSpan.Range(sorted.first(), sorted.last())
        else -> SeasonSpan.List(sorted.dropLast(1), sorted.last())
    }
}
