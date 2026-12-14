package dev.jellyboost.feature.detail.missing

import androidx.compose.runtime.Immutable
import dev.jellyboost.core.common.missing.MissingInfo
import dev.jellyboost.core.common.missing.MissingState
import dev.jellyboost.core.common.model.JellyfinItem
import java.time.LocalDate

/** A real season or episode on the page: its item id and its number. */
internal data class Placed(
    val id: String,
    val number: Int,
)

/**
 * Where each placeholder goes among the real items, which are in number order: before the first real item with a
 * higher number, or at the end (`before = null`). Placeholders whose number a real item already has are dropped.
 * The web fork's `missing/place.ts`.
 */
internal fun <T> placeAmong(
    real: List<Placed>,
    placeholders: List<T>,
    numberOf: (T) -> Int,
): List<Pair<T, String?>> {
    val taken = real.map { it.number }.toSet()
    return placeholders
        .filterNot { numberOf(it) in taken }
        .sortedBy(numberOf)
        .map { placeholder -> placeholder to real.firstOrNull { it.number > numberOf(placeholder) }?.id }
}

/** The real items in their order with each placeholder slotted in before the item [placeAmong] names. */
internal fun <R, T> interleave(
    real: List<R>,
    idOf: (R) -> String,
    placed: List<Pair<T, String?>>,
): List<Either<R, T>> {
    val before = placed.groupBy({ it.second }, { it.first })
    return buildList {
        real.forEach { item ->
            before[idOf(item)].orEmpty().forEach { add(Either.Placeholder(it)) }
            add(Either.Real(item))
        }
        before[null].orEmpty().forEach { add(Either.Placeholder(it)) }
    }
}

internal sealed interface Either<out R, out T> {
    data class Real<R>(
        val item: R,
    ) : Either<R, Nothing>

    data class Placeholder<T>(
        val item: T,
    ) : Either<Nothing, T>
}

/** Whether a state moves by itself, so the page keeps reading it again. */
internal fun MissingState.isMoving(): Boolean = this == MissingState.REQUESTED || this == MissingState.DOWNLOADING

internal fun MissingInfo.isMoving(): Boolean =
    seasons.any { season -> season.state.isMoving() || season.episodes.orEmpty().any { it.state.isMoving() } }

/** The badge a season card or an episode row wears. */
@Immutable
internal sealed interface MissingBadge {
    data class Count(
        val missing: Int,
    ) : MissingBadge

    data object Missing : MissingBadge

    data object Requested : MissingBadge

    data object Upcoming : MissingBadge

    data class Downloading(
        val percent: Int,
    ) : MissingBadge
}

/**
 * Without acquisition features nothing was asked for from this app, so a requested or downloading title reads as
 * missing until it arrives, with no progress.
 */
internal fun badgeFor(
    state: MissingState,
    missingCount: Int?,
    progress: Float?,
    acquisition: Boolean,
): MissingBadge? =
    when (state) {
        MissingState.AVAILABLE -> null
        MissingState.PARTIAL -> missingCount?.takeIf { it > 0 }?.let(MissingBadge::Count)
        MissingState.MISSING -> MissingBadge.Missing
        MissingState.UPCOMING -> MissingBadge.Upcoming
        MissingState.REQUESTED -> if (acquisition) MissingBadge.Requested else MissingBadge.Missing
        MissingState.DOWNLOADING ->
            if (acquisition) MissingBadge.Downloading(percentOf(progress)) else MissingBadge.Missing
    }

internal fun percentOf(progress: Float?): Int = Math.round((progress ?: 0f) * PERCENT)

private const val PERCENT = 100

/** One card of the series page's Seasons row. */
internal sealed interface SeasonCard {
    val key: String

    /** A season the library has, with a badge when some of it is missing. */
    data class Real(
        val item: JellyfinItem,
        val badge: MissingBadge?,
    ) : SeasonCard {
        override val key: String get() = item.id
    }

    /**
     * A season the library does not have. [requestable]: a tap asks for it; otherwise the card says how many
     * episodes it has and a tap does nothing.
     */
    @Immutable
    data class Placeholder(
        val seasonNumber: Int,
        val name: String?,
        val episodeCount: Int,
        val badge: MissingBadge?,
        val requestable: Boolean,
        val inFlight: Boolean,
    ) : SeasonCard {
        override val key: String get() = "missing-season-$seasonNumber"
    }
}

/** Specials are never shown as missing. */
private const val SPECIALS = 0

/**
 * What the missing seasons add to the Seasons row, built from the real seasons' ids and numbers only: a badge per
 * real season id and the placeholders with the real season each goes before. Merged with the live items by
 * [seasonCards], so a download ticking on a real season does not rebuild it.
 */
@Immutable
internal data class SeasonPlan(
    val badges: Map<String, MissingBadge> = emptyMap(),
    val placed: List<Pair<SeasonCard.Placeholder, String?>> = emptyList(),
)

internal fun seasonPlan(
    seasons: List<RealRef>,
    info: MissingInfo?,
    acquisition: Boolean,
    inFlight: Set<RequestKey> = emptySet(),
): SeasonPlan {
    if (info == null) return SeasonPlan()
    val byNumber = info.seasons.filter { it.seasonNumber != SPECIALS }.associateBy { it.seasonNumber }
    val badges =
        seasons
            .mapNotNull { ref ->
                val missing = ref.number?.let(byNumber::get) ?: return@mapNotNull null
                badgeFor(missing.state, missing.missingCount, missing.progress, acquisition)?.let { ref.id to it }
            }.toMap()
    val placeholders =
        byNumber.values
            .filter { it.state != MissingState.AVAILABLE }
            .map { season ->
                SeasonCard.Placeholder(
                    seasonNumber = season.seasonNumber,
                    name = season.name,
                    episodeCount = season.episodeCount,
                    badge = badgeFor(season.state, season.missingCount, season.progress, acquisition),
                    requestable =
                        acquisition &&
                            info.canRequest &&
                            season.missingCount > 0 &&
                            season.state in REQUESTABLE_SEASON_STATES,
                    inFlight = RequestKey.Season(season.seasonNumber) in inFlight,
                )
            }
    return SeasonPlan(badges, placeAmong(seasons.placedOnly(), placeholders, SeasonCard.Placeholder::seasonNumber))
}

/** The live seasons with [plan]'s badges and placeholders slotted in. */
internal fun seasonCards(
    seasons: List<JellyfinItem>,
    plan: SeasonPlan,
): List<SeasonCard> {
    val real = seasons.map { SeasonCard.Real(it, plan.badges[it.id]) }
    return interleave(real, { it.item.id }, plan.placed).map { entry ->
        when (entry) {
            is Either.Real -> entry.item
            is Either.Placeholder -> entry.item
        }
    }
}

internal fun seasonCards(
    seasons: List<JellyfinItem>,
    info: MissingInfo?,
    acquisition: Boolean,
    inFlight: Set<RequestKey> = emptySet(),
): List<SeasonCard> = seasonCards(seasons, seasonPlan(seasons.map(::RealRef), info, acquisition, inFlight))

/** A real season or episode as placement needs it: its id and its number, nothing a download changes. */
internal data class RealRef(
    val id: String,
    val number: Int?,
) {
    constructor(item: JellyfinItem) : this(item.id, item.indexNumber)
}

private fun List<RealRef>.placedOnly(): List<Placed> = mapNotNull { ref -> ref.number?.let { Placed(ref.id, it) } }

private val REQUESTABLE_SEASON_STATES = setOf(MissingState.MISSING, MissingState.PARTIAL)

/** What a request is for, to keep its button disabled while it is in flight. */
internal sealed interface RequestKey {
    data class Season(
        val number: Int,
    ) : RequestKey

    data class Episode(
        val season: Int,
        val episode: Int,
    ) : RequestKey

    data object AllEpisodes : RequestKey
}

/** One row of the season page's episode list. */
internal sealed interface EpisodeEntry {
    val key: String

    data class Real(
        val item: JellyfinItem,
    ) : EpisodeEntry {
        override val key: String get() = item.id
    }

    /**
     * An episode the library does not have, greyed. [requestable]: it carries a Request button; else [badge].
     * [progress] draws a thin bar on the thumbnail while it downloads.
     */
    @Immutable
    data class Placeholder(
        val season: Int,
        val episode: Int,
        val name: String?,
        val airDate: LocalDate?,
        val upcoming: Boolean,
        val requestable: Boolean,
        val badge: MissingBadge?,
        val progress: Float?,
        val inFlight: Boolean,
    ) : EpisodeEntry {
        override val key: String get() = "missing-episode-$season-$episode"
    }
}

/** The bar above the episodes: [count] missing, and a button asking for all of them (or for the season). */
@Immutable
internal data class MissingHeader(
    val count: Int,
    val wholeSeason: Boolean,
    val inFlight: Boolean,
    /** The season [wholeSeason] asks for. */
    val seasonNumber: Int? = null,
)

private fun MissingInfo.Episode.placeholder(
    canAsk: Boolean,
    acquisition: Boolean,
    inFlight: Set<RequestKey>,
): EpisodeEntry.Placeholder {
    val requestable = canAsk && state == MissingState.MISSING
    return EpisodeEntry.Placeholder(
        season = season,
        episode = episode,
        name = name,
        airDate = airDate,
        upcoming = state == MissingState.UPCOMING,
        requestable = requestable,
        badge = if (requestable) null else badgeFor(state, null, progress, acquisition),
        progress = progress.takeIf { acquisition && state == MissingState.DOWNLOADING },
        inFlight = RequestKey.Episode(season, episode) in inFlight,
    )
}

internal data class EpisodeListUi(
    val entries: List<EpisodeEntry>,
    val header: MissingHeader?,
)

/** What the missing episodes add to the list, from the real episodes' ids and numbers only; see [SeasonPlan]. */
@Immutable
internal data class EpisodePlan(
    val placed: List<Pair<EpisodeEntry.Placeholder, String?>> = emptyList(),
    val header: MissingHeader? = null,
)

@Suppress("ReturnCount")
internal fun episodePlan(
    episodes: List<RealRef>,
    seasonNumber: Int?,
    info: MissingInfo?,
    acquisition: Boolean,
    inFlight: Set<RequestKey> = emptySet(),
): EpisodePlan {
    if (info == null || seasonNumber == null || seasonNumber == SPECIALS) return EpisodePlan()
    val season = info.seasons.firstOrNull { it.seasonNumber == seasonNumber } ?: return EpisodePlan()
    val canAsk = acquisition && info.canRequest

    if (!info.episodesKnown) {
        val header =
            MissingHeader(
                season.missingCount,
                wholeSeason = true,
                inFlight = RequestKey.Season(seasonNumber) in inFlight,
                seasonNumber = seasonNumber,
            ).takeIf { canAsk && season.missingCount > 0 }
        return EpisodePlan(header = header)
    }

    val placeholders =
        season.episodes
            .orEmpty()
            .filter { it.state != MissingState.AVAILABLE }
            .map { it.placeholder(canAsk, acquisition, inFlight) }
    val placed = placeAmong(episodes.placedOnly(), placeholders, EpisodeEntry.Placeholder::episode)
    val missing = placed.count { it.first.requestable }
    val header =
        MissingHeader(missing, wholeSeason = false, inFlight = RequestKey.AllEpisodes in inFlight)
            .takeIf { canAsk && missing > 1 }
    return EpisodePlan(placed, header)
}

/** The live episodes with [plan]'s placeholders slotted in. */
internal fun episodeList(
    episodes: List<JellyfinItem>,
    plan: EpisodePlan,
): EpisodeListUi {
    val entries =
        interleave(episodes.map(EpisodeEntry::Real), { it.item.id }, plan.placed).map { entry ->
            when (entry) {
                is Either.Real -> entry.item
                is Either.Placeholder -> entry.item
            }
        }
    return EpisodeListUi(entries, plan.header)
}

internal fun episodeList(
    episodes: List<JellyfinItem>,
    seasonNumber: Int?,
    info: MissingInfo?,
    acquisition: Boolean,
    inFlight: Set<RequestKey> = emptySet(),
): EpisodeListUi =
    episodeList(episodes, episodePlan(episodes.map(::RealRef), seasonNumber, info, acquisition, inFlight))
