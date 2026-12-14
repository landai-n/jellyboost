package dev.jellyboost.feature.detail.releases

import dev.jellyboost.core.common.releases.ReleasesItem
import dev.jellyboost.core.common.tracks.LanguageCodes

/*
 * The tier ladder the grab service ranks files on, ported rule for rule from the web fork's
 * `releases/{ladder,forYou,format}.ts` (pinned by their own test cases in `ReleasesLadderTest`):
 *   required  the original audio, and subtitles in the first subtitle language (a title in a dub language: its audio)
 *   wants     audio in each dub language but the original's, then subtitles in each other subtitle language
 *             (all of them for a title in a dub language)
 *   tier      1 + the missing wants read as a binary number, the first want weighing most: tiers 1..2^k;
 *             last (2^k + 1): audio in the first subtitle language without its subtitles; floor: below the ladder
 */

/** The languages of a file's audio and (non-forced) subtitle tracks, as ISO 639-1 codes. */
internal data class Tracks(
    val audio: List<String>,
    val subtitles: List<String>,
)

/**
 * The ladder of one title. [original] is the dub language the title is in (its tiers then need that audio), else
 * `null`: the standard ladder. [dubNone] means no dub exists in the dub languages, so their audio is out of reach.
 */
internal data class Ladder(
    val dubs: List<String>,
    val subs: List<String>,
    val original: String?,
    val dubNone: Boolean,
)

/** What a better version brings: audio or subtitles in a language, or the original audio. */
internal sealed interface Gain {
    data class Audio(
        val language: String,
    ) : Gain

    data class Subtitles(
        val language: String,
    ) : Gain

    data object Original : Gain
}

/** What a tier gives; [without] is set on the last tier: the subtitles it lacks. */
internal data class TierContents(
    val original: Boolean,
    val audio: List<String>,
    val subtitles: List<String>,
    val without: String? = null,
)

/** The better version as one person sees it: what it adds they can use, and their languages no search looks for. */
internal data class BetterForPerson(
    val gains: List<Gain>,
    val notSearched: List<String>,
)

private val DEFAULT_DUBS = listOf("fr")
private val DEFAULT_SUBS = listOf("en", "fr")

private fun codes(list: List<String>?): List<String> = LanguageCodes.distinctCodes(list.orEmpty())

internal fun ladderOf(item: ReleasesItem): Ladder {
    val subs = codes(item.subLanguages)
    val dubs = if (subs.isNotEmpty()) codes(item.dubLanguages) else DEFAULT_DUBS
    val original = if (item.ladder == "standard") null else LanguageCodes.code(item.ladderLanguage ?: item.ladder)
    return Ladder(
        dubs = dubs,
        subs = subs.ifEmpty { DEFAULT_SUBS },
        original = original,
        dubNone = original == null && item.files.isNotEmpty() && item.files.all { it.dubStatus == "none" },
    )
}

/** Most important first: [Gain.Audio] and [Gain.Subtitles] only. */
internal fun wantsOf(ladder: Ladder): List<Gain> =
    ladder.dubs.filter { it != ladder.original }.map(Gain::Audio) +
        (if (ladder.original != null) ladder.subs else ladder.subs.drop(1)).map(Gain::Subtitles)

internal fun lastTier(ladder: Ladder): Int = (1 shl wantsOf(ladder).size) + 1

/**
 * What a file at this tier has, in the ladder's order; `null` below the ladder or for an unknown tier. With no dub
 * to be had the audio wants count as met, so they are left out rather than promised.
 */
@Suppress("ReturnCount")
internal fun tierContents(
    ladder: Ladder,
    tier: Int,
): TierContents? {
    val wants = wantsOf(ladder)
    val last = lastTier(ladder)
    val reachable = if (ladder.dubNone) 1 shl wants.count { it is Gain.Subtitles } else last - 1
    val renumberedLast = ladder.dubNone && tier > reachable && tier < last
    if (ladder.original == null && (tier == last || renumberedLast)) {
        val first = ladder.subs.first()
        return TierContents(original = false, audio = listOf(first), subtitles = emptyList(), without = first)
    }
    if (tier < 1 || tier >= last) return null

    val missing = tier - 1
    val have =
        wants.filterIndexed { i, want ->
            (missing and (1 shl (wants.size - 1 - i))) == 0 && !(ladder.dubNone && want is Gain.Audio)
        }
    val audio = have.filterIsInstance<Gain.Audio>().map { it.language }
    val subtitles = have.filterIsInstance<Gain.Subtitles>().map { it.language }
    return TierContents(
        original = true,
        audio = ladder.original?.let { listOf(it) + audio } ?: audio,
        subtitles = if (ladder.original != null) subtitles else listOf(ladder.subs.first()) + subtitles,
    )
}

/**
 * What the file lacks to reach [tier], from its real tracks, in the ladder's order. Empty when nothing checkable is
 * missing (the difference is then the original audio); `null` when the tier has no contents to compare.
 */
internal fun missingFor(
    ladder: Ladder,
    tier: Int,
    tracks: Tracks,
): List<Gain>? {
    val contents = tierContents(ladder, tier)?.takeIf { it.original } ?: return null
    val audio = tracks.audio.map(LanguageCodes::code)
    val subtitles = tracks.subtitles.map(LanguageCodes::code)
    return contents.audio.filterNot { it in audio }.map(Gain::Audio) +
        contents.subtitles.filterNot { it in subtitles }.map(Gain::Subtitles)
}

/** Every language the ladder looks for. */
internal fun ladderLanguages(ladder: Ladder): List<String> =
    (ladder.dubs + ladder.subs + listOfNotNull(ladder.original)).distinct()

/**
 * What the better version at [tier] brings the person reading [languages], from the copy's real tracks; `null`
 * when the person's languages or the tier's contents are unknown.
 */
internal fun betterFor(
    ladder: Ladder,
    tier: Int,
    tracks: Tracks,
    languages: List<String>,
): BetterForPerson? {
    if (languages.isEmpty()) return null
    val missing = missingFor(ladder, tier, tracks) ?: return null
    val gains =
        if (missing.isNotEmpty() || ladder.original != null) {
            missing.filter { it.languageOrNull() in languages }
        } else {
            listOf(Gain.Original)
        }
    val searched = ladderLanguages(ladder)
    val has = (tracks.audio + tracks.subtitles).map(LanguageCodes::code)
    return BetterForPerson(gains, languages.filter { it !in searched && it !in has })
}

/**
 * What moving a file from tier [from] to tier [to] brings the person reading [languages], from the tiers' contents
 * alone (a file whose tracks are not known, or the episodes of a season). `null` when the person's languages or
 * either tier are unknown.
 */
@Suppress("ReturnCount")
internal fun tierGainsFor(
    ladder: Ladder,
    from: Int,
    to: Int,
    languages: List<String>,
): List<Gain>? {
    if (languages.isEmpty()) return null
    val target = tierContents(ladder, to) ?: return null
    val below = TierContents(original = false, audio = emptyList(), subtitles = emptyList())
    val current = tierContents(ladder, from) ?: (if (from > lastTier(ladder)) below else null) ?: return null
    return listOfNotNull(Gain.Original.takeIf { target.original && !current.original }) +
        target.audio.filter { it in languages && it !in current.audio }.map(Gain::Audio) +
        target.subtitles.filter { it in languages && it !in current.subtitles }.map(Gain::Subtitles)
}

/** The gains of several files, once each, in the order first met. */
internal fun mergeGains(lists: List<List<Gain>>): List<Gain> = lists.flatten().distinct()

internal fun Gain.languageOrNull(): String? =
    when (this) {
        is Gain.Audio -> language
        is Gain.Subtitles -> language
        Gain.Original -> null
    }

// ---- format.ts ----------------------------------------------------------------------------------------------------

/** How often the tiers are read again while a search runs. */
internal const val ACTIVE_POLL_MS = 3_000L

internal val ReleasesItem.isPreparing: Boolean get() = preparing != null

/** Whether a search runs (or gets its files ready), so the state moves by itself. */
internal val ReleasesItem.isRunning: Boolean get() = summary.activeWalks > 0 || isPreparing

/** Whether there is anything to say at all; a search that is getting ready always has. */
internal fun hasTiers(item: ReleasesItem?): Boolean =
    item != null && item.fileCount > 0 && (item.isPreparing || (item.source != "none" && item.files.isNotEmpty()))

/** The tier a single title has, to show on its own; `null` for folders or an unknown tier. */
internal fun singleTier(item: ReleasesItem): ReleasesItem.File? =
    item.files.singleOrNull()?.takeIf { it.effectiveTier != null }

/** The walk to show: the active one with the least progress, else the latest of the first title. */
internal fun shownWalk(item: ReleasesItem): ReleasesItem.Walk? {
    val walks = item.files.mapNotNull { it.walk }
    return walks.filter { it.active }.minByOrNull { it.progress ?: 0.0 } ?: walks.firstOrNull()
}

/** Download progress 0..100 of the running searches, or `null` when none is downloading. */
internal fun downloadProgress(item: ReleasesItem): Int? {
    val downloading = item.files.mapNotNull { it.walk }.filter { it.active && it.status == "downloading" }
    if (downloading.isEmpty()) return null
    return Math.round(downloading.sumOf { it.progress ?: 0.0 } / downloading.size).toInt()
}

/** What a walk's state is, in the words the section uses. */
internal enum class WalkOutcome { SEARCHING, DOWNLOADING, ALMOST, UPGRADED, NOTHING, CANCELLED, FAILED }

internal fun walkOutcome(walk: ReleasesItem.Walk): WalkOutcome =
    when (walk.status) {
        "queued", "searching" -> WalkOutcome.SEARCHING
        "downloading" -> WalkOutcome.DOWNLOADING
        "verifying", "importing" -> WalkOutcome.ALMOST
        "done", "exhausted" -> {
            val start = walk.startTier
            val current = walk.currentTier
            if (start != null && current != null && current < start) WalkOutcome.UPGRADED else WalkOutcome.NOTHING
        }
        "cancelled" -> WalkOutcome.CANCELLED
        else -> WalkOutcome.FAILED
    }
