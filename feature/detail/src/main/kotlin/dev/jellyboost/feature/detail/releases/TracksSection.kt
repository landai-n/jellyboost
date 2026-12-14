package dev.jellyboost.feature.detail.releases

import dev.jellyboost.core.common.releases.ReleasesItem

/** How a language tag of the "Audio and subtitles" section is drawn. */
internal enum class TagStyle {
    /** The file has it: a plain tag. */
    HAS,

    /** A better version may add it: dashed, with "+". */
    OFFER,

    /** A search for it runs: dashed, without "+". */
    SEARCHING,

    /** A search just brought it: filled tonal. */
    GOT,
}

/** [language] is an ISO 639-1 code; `null` stands for the original audio. */
internal data class TrackTag(
    val language: String?,
    val style: TagStyle,
)

internal enum class RunStatus { PREPARING, SEARCHING, DOWNLOADING, ALMOST }

/** What the section heading carries beside "Audio and subtitles". */
internal sealed interface TracksHeading {
    data object None : TracksHeading

    /**
     * The Find pill. [generic] when the person's languages are unknown and the gains are the tier's own words;
     * [episodes] how many of [total] episodes would gain (season and series pages only).
     */
    data class Offer(
        val gains: List<Gain>,
        val generic: Boolean,
        val episodes: Int? = null,
        val total: Int? = null,
    ) : TracksHeading

    /** The status and its Stop button; [percent] while downloading. */
    data class Running(
        val status: RunStatus,
        val percent: Int?,
        val stopping: Boolean,
    ) : TracksHeading

    /** "✓ Updated": the search found a better copy. */
    data object Updated : TracksHeading
}

/**
 * The "Audio and subtitles" section. Its plain tags are the item's own tracks (stock data, any server, either
 * distribution, offline from the cached item); the dashed tags, the pill and the notes come from the better
 * version offer, which only a Jellyboost server makes and only the `oss` distribution asks for.
 *
 * @property subtitlesNone the file is known to have no subtitles: the row says "None".
 * @property countOnAudio / [countOnSubtitles] where the "3 of 10 episodes" note follows the dashed tags.
 */
internal data class TracksSectionUi(
    val visible: Boolean = false,
    val audio: List<TrackTag> = emptyList(),
    val subtitles: List<TrackTag> = emptyList(),
    val subtitlesNone: Boolean = false,
    val heading: TracksHeading = TracksHeading.None,
    val episodes: Int? = null,
    val totalEpisodes: Int? = null,
    val countOnAudio: Boolean = false,
    val countOnSubtitles: Boolean = false,
    val nothingFound: Boolean = false,
    val notSearched: List<String> = emptyList(),
    val failed: Boolean = false,
)

/**
 * Everything [tracksSection] needs.
 *
 * @property aggregate a season or a series page: counts instead of one file.
 * @property solid the tracks the page knows (the item's, or a season's episodes' together); `null` when unknown.
 * @property releases the server's answer; `null` on a stock server, in `play`, or when there is nothing to offer.
 * @property offered the gains the pill offered when it was tapped, to fill in once found.
 */
internal data class TracksInput(
    val aggregate: Boolean,
    val solid: Tracks?,
    val releases: ReleasesItem? = null,
    val personal: List<String> = emptyList(),
    val searchInFlight: Boolean = false,
    val stopInFlight: Boolean = false,
    val failed: Boolean = false,
    val nothingFound: Boolean = false,
    val offered: List<Gain> = emptyList(),
)

/** What the best version adds, for the person when their languages are known. */
private data class Could(
    val gains: List<Gain>,
    val generic: Boolean,
    val notSearched: List<String> = emptyList(),
    val useful: Int? = null,
)

@Suppress("CyclomaticComplexMethod")
internal fun tracksSection(input: TracksInput): TracksSectionUi {
    val releases = input.releases?.takeIf(::hasTiers)
    val solid = input.solid
    val running = releases?.isRunning == true || input.searchInFlight
    val walk = releases?.let(::shownWalk)
    val outcome = walk?.let(::walkOutcome)
    val best = releases?.betterTiers?.firstOrNull()
    val could =
        if (releases != null && best != null) {
            couldHave(releases, best, solid.takeUnless { input.aggregate }, input.personal)
        } else {
            null
        }
    val canImprove = releases != null && releases.summary.canImprove && could != null

    val heading: TracksHeading =
        when {
            running ->
                TracksHeading.Running(
                    runStatus(releases, outcome),
                    percentOf(releases, walk),
                    input.stopInFlight,
                )
            outcome == WalkOutcome.UPGRADED -> TracksHeading.Updated
            outcome == WalkOutcome.NOTHING || input.nothingFound -> TracksHeading.None
            canImprove && could != null -> offerOf(could, releases, best, input.aggregate)
            else -> TracksHeading.None
        }
    val nothingFound =
        !running && outcome != WalkOutcome.UPGRADED && (outcome == WalkOutcome.NOTHING || input.nothingFound)

    val dashed: List<Gain> =
        when (heading) {
            is TracksHeading.Offer -> heading.gains
            is TracksHeading.Running -> could?.gains ?: input.offered
            else -> emptyList()
        }
    val dashedStyle = if (heading is TracksHeading.Running) TagStyle.SEARCHING else TagStyle.OFFER
    val got = if (heading == TracksHeading.Updated) input.offered else emptyList()

    val audio = tagsFor(solid?.audio, dashed, got, dashedStyle, audio = true)
    val subtitles = tagsFor(solid?.subtitles, dashed, got, dashedStyle, audio = false)
    val offer = heading as? TracksHeading.Offer
    val hasDashedSubtitles = subtitles.any { it.style == TagStyle.OFFER }
    val visible = solid != null || heading != TracksHeading.None || nothingFound
    return TracksSectionUi(
        visible = visible,
        audio = audio,
        subtitles = subtitles,
        subtitlesNone = solid != null && solid.subtitles.isEmpty(),
        heading = heading,
        episodes = offer?.episodes,
        totalEpisodes = offer?.total,
        countOnAudio = offer?.episodes != null && !hasDashedSubtitles && audio.any { it.style == TagStyle.OFFER },
        countOnSubtitles = offer?.episodes != null && hasDashedSubtitles,
        nothingFound = nothingFound,
        notSearched = if (offer != null) could?.notSearched.orEmpty() else emptyList(),
        failed = input.failed,
    )
}

private fun offerOf(
    could: Could,
    releases: ReleasesItem,
    best: Int?,
    aggregate: Boolean,
): TracksHeading.Offer {
    if (!aggregate) return TracksHeading.Offer(could.gains, could.generic)
    val improvable =
        could.useful
            ?: releases.summary.byTier
                .filterKeys { best != null && it > best }
                .values
                .sum()
    return TracksHeading.Offer(could.gains, could.generic, episodes = improvable, total = releases.summary.known)
}

private fun runStatus(
    releases: ReleasesItem?,
    outcome: WalkOutcome?,
): RunStatus =
    when {
        releases?.isPreparing == true -> RunStatus.PREPARING
        outcome == WalkOutcome.DOWNLOADING -> RunStatus.DOWNLOADING
        outcome == WalkOutcome.ALMOST -> RunStatus.ALMOST
        else -> RunStatus.SEARCHING
    }

private fun percentOf(
    releases: ReleasesItem?,
    walk: ReleasesItem.Walk?,
): Int? {
    if (releases == null || walk == null || walkOutcome(walk) != WalkOutcome.DOWNLOADING) return null
    return downloadProgress(releases) ?: Math.round(walk.progress ?: 0.0).toInt()
}

/** The plain tags first (filled in when a search just brought them), then what the offer adds. */
private fun tagsFor(
    has: List<String>?,
    dashed: List<Gain>,
    got: List<Gain>,
    dashedStyle: TagStyle,
    audio: Boolean,
): List<TrackTag> {
    fun Gain.matches(): Boolean = if (audio) this is Gain.Audio || this == Gain.Original else this is Gain.Subtitles
    val gotLanguages = got.filter { it.matches() }.map { it.languageOrNull() }
    val plain =
        has.orEmpty().map { language ->
            TrackTag(language, if (language in gotLanguages) TagStyle.GOT else TagStyle.HAS)
        }
    val present = has.orEmpty().toSet()
    val arrived =
        got
            .filter { it.matches() && it.languageOrNull() !in present }
            .map { TrackTag(it.languageOrNull(), TagStyle.GOT) }
    val offered =
        dashed
            .filter { it.matches() && (it.languageOrNull() == null || it.languageOrNull() !in present) }
            .map { TrackTag(it.languageOrNull(), dashedStyle) }
    return (plain + arrived + offered).distinct()
}

/**
 * The web's `couldHaveLine`: for one file whose tracks are known, what it lacks that the person reads (nothing for
 * them hides the offer); else what the files gain from their tiers, for the person; else, the person's languages
 * unknown, the best tier's own languages.
 */
@Suppress("ReturnCount")
private fun couldHave(
    item: ReleasesItem,
    best: Int,
    tracks: Tracks?,
    personal: List<String>,
): Could? {
    val ladder = ladderOf(item)
    if (tracks != null && singleTier(item) != null) {
        val better = betterFor(ladder, best, tracks, personal)
        if (better != null) return better.gains.takeIf { it.isNotEmpty() }?.let { Could(it, false, better.notSearched) }
        val missing = missingFor(ladder, best, tracks)
        if (!missing.isNullOrEmpty()) return Could(missing, generic = false)
    }
    val perFile =
        item.files
            .mapNotNull { file -> file.effectiveTier?.let { tierGainsFor(ladder, it, best, personal) } }
            .takeIf { it.isNotEmpty() }
    if (perFile != null) {
        val merged = mergeGains(perFile).takeIf { it.isNotEmpty() } ?: return null
        val searched = ladderLanguages(ladder)
        val has = tracks?.let { it.audio + it.subtitles }.orEmpty()
        return Could(
            gains = merged,
            generic = false,
            notSearched = personal.filter { it !in searched && it !in has },
            useful = perFile.count { it.isNotEmpty() },
        )
    }
    val contents = tierContents(ladder, best) ?: return null
    val gains =
        contents.audio.filterNot { tracks?.audio?.contains(it) == true }.map(Gain::Audio) +
            contents.subtitles.filterNot { tracks?.subtitles?.contains(it) == true }.map(Gain::Subtitles)
    return Could(gains.ifEmpty { listOf(Gain.Original) }, generic = true)
}

/** The Find pill's and the Stop button's taps; inert where no offer is drawn. */
internal data class TracksHandlers(
    val onFind: () -> Unit,
    val onStop: () -> Unit,
) {
    companion object {
        val None = TracksHandlers(onFind = {}, onStop = {})
    }
}
