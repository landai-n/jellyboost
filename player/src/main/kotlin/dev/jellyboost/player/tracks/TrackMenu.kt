package dev.jellyboost.player.tracks

/**
 * The audio and subtitle menus in plain words: one entry per language, forced subtitles never listed (they are
 * what "Off" plays when the audio has one). Pure: no Android, no locale; [TrackEntry.label] takes the namer.
 *
 * Kept rule for rule with the web fork's `playback/trackMenu.ts` and the server's `TrackRules.ForcedFor`, so the
 * three clients agree on which stream stands for a language. One deliberate difference: a stream whose language is
 * unknown keeps its own entry instead of sharing one with every other unknown stream, because on an untagged file
 * that collapse would leave no way to reach the second track.
 */
internal enum class StreamType { AUDIO, SUBTITLE, OTHER }

/** The parts of a Jellyfin `MediaStream` the menus read; [isDefault] is the container's flag, not the server's pick. */
internal data class MenuStream(
    val index: Int,
    val type: StreamType? = null,
    val language: String? = null,
    val title: String? = null,
    val displayTitle: String? = null,
    val codec: String? = null,
    val isDefault: Boolean = false,
    val isExternal: Boolean = false,
    val isForced: Boolean = false,
    val isHearingImpaired: Boolean = false,
    val isTextSubtitleStream: Boolean = false,
    val channels: Int? = null,
)

internal sealed interface EntryQualifier {
    data object None : EntryQualifier

    /** The SDH half of a language that has both plain and SDH subtitles. */
    data object HearingImpaired : EntryQualifier

    /** A commentary or audio description, named after its title. */
    data class Titled(
        val title: String,
    ) : EntryQualifier
}

/**
 * @property index the stream it plays; [NO_SUBTITLES] for "Off" with no forced track to play.
 * @property indexes every stream it stands for: it shows as selected while any of them plays.
 * @property language ISO 639-1, with a region only where the menu tells two apart ("fr-CA"); `null` when unknown.
 * @property forcedLanguage on the "Off" entry, the language of the forced track it plays, if any.
 */
internal data class TrackEntry(
    val index: Int,
    val indexes: List<Int>,
    val language: String?,
    val fallbackName: String,
    val qualifier: EntryQualifier = EntryQualifier.None,
    val off: Boolean = false,
    val forcedLanguage: String? = null,
) {
    /** [nameOf] turns a language code into its name in the interface language. */
    fun label(
        nameOf: (String) -> String,
        offLabel: String,
    ): String {
        if (off) return offLabel
        val name = language?.let(nameOf) ?: fallbackName
        return when (qualifier) {
            EntryQualifier.None -> name
            EntryQualifier.HearingImpaired -> "$name [CC]"
            is EntryQualifier.Titled -> "$name – ${qualifier.title}"
        }
    }
}

internal const val NO_SUBTITLES = -1

private val TEXT_CODECS =
    setOf("subrip", "srt", "ass", "ssa", "webvtt", "vtt", "mov_text", "text", "ttml", "smi", "sami")
private val IMAGE_CODECS =
    setOf("pgs", "pgssub", "hdmv_pgs_subtitle", "dvdsub", "dvd_subtitle", "vobsub", "dvbsub", "dvb_subtitle", "xsub")

private val ALIASES =
    mapOf(
        "en" to "en",
        "eng" to "en",
        "english" to "en",
        "fr" to "fr",
        "fre" to "fr",
        "fra" to "fr",
        "french" to "fr",
        "fr-fr" to "fr",
        "fr-ca" to "fr",
        "fr-be" to "fr",
        "vff" to "fr",
        "vfq" to "fr",
        "de" to "de",
        "ger" to "de",
        "deu" to "de",
        "german" to "de",
        "es" to "es",
        "spa" to "es",
        "spanish" to "es",
        "it" to "it",
        "ita" to "it",
        "italian" to "it",
        "ja" to "ja",
        "jpn" to "ja",
        "japanese" to "ja",
        "ko" to "ko",
        "kor" to "ko",
        "korean" to "ko",
        // "in" is the withdrawn ISO 639-1 code some older files still carry.
        "id" to "id",
        "in" to "id",
        "ind" to "id",
        "indonesian" to "id",
        "bahasa indonesia" to "id",
    )

private val ISO_639_2 =
    mapOf(
        "eng" to "en",
        "fre" to "fr",
        "fra" to "fr",
        "ger" to "de",
        "deu" to "de",
        "spa" to "es",
        "ita" to "it",
        "jpn" to "ja",
        "kor" to "ko",
        "por" to "pt",
        "dut" to "nl",
        "nld" to "nl",
        "chi" to "zh",
        "zho" to "zh",
        "rus" to "ru",
        "rum" to "ro",
        "ron" to "ro",
        "tha" to "th",
        "hin" to "hi",
        "swe" to "sv",
        "dan" to "da",
        "nor" to "no",
        "nob" to "nb",
        "fin" to "fi",
        "pol" to "pl",
        "tur" to "tr",
        "ara" to "ar",
        "heb" to "he",
        "gre" to "el",
        "ell" to "el",
        "cze" to "cs",
        "ces" to "cs",
        "hun" to "hu",
        "ukr" to "uk",
        "vie" to "vi",
        "ind" to "id",
        "per" to "fa",
        "fas" to "fa",
        "ice" to "is",
        "isl" to "is",
        "may" to "ms",
        "msa" to "ms",
    )

private val UNKNOWN_LANGUAGES = setOf("und", "unknown", "mul", "zxx")

private val FORCED_TITLE = Regex("forc", RegexOption.IGNORE_CASE)
private val HEARING_IMPAIRED_TITLE = Regex("""\b(sdh|cc|hi)\b|hearing|malentendant|sourds""", RegexOption.IGNORE_CASE)
private val QUEBEC = Regex("""\bvfq\b|canad|qu[ée]b""", RegexOption.IGNORE_CASE)
private val FRANCE = Regex("""\bvff\b|\bvf2\b|truefrench|\(france\)""", RegexOption.IGNORE_CASE)
private val QUEBEC_CODE = Regex("""^(fr[-_]ca|vfq)$""", RegexOption.IGNORE_CASE)
private val FRANCE_CODE = Regex("""^(fr[-_]fr|vff)$""", RegexOption.IGNORE_CASE)
private val COMMENTARY = Regex("comment", RegexOption.IGNORE_CASE)
private val DESCRIPTION = Regex("""audio.?descri|descripti|visually.impaired|malvoyant""", RegexOption.IGNORE_CASE)
private val DESCRIPTION_SHORT = Regex("""\bAD\b""")

/** "eng", "English", "fre", "fr-CA" → "en", "en", "fr", "fr"; `null` for none or undetermined. */
internal fun languageCode(language: String?): String? {
    val key = language?.trim()?.lowercase().orEmpty()
    if (key.isEmpty() || key in UNKNOWN_LANGUAGES) return null
    val code = ALIASES[key] ?: key
    val base = code.split('-', '_').first()
    return ALIASES[base] ?: ISO_639_2[base] ?: base
}

/** Flagged so, or titled so ("FR Forced", "Forcés"): the server counts both. */
internal fun MenuStream.isForcedTrack(): Boolean = isForced || FORCED_TITLE.containsMatchIn(title.orEmpty())

internal fun MenuStream.isHearingImpairedTrack(): Boolean =
    isHearingImpaired || HEARING_IMPAIRED_TITLE.containsMatchIn(title.orEmpty())

private fun MenuStream.normalizedCodec(): String = codec?.trim()?.lowercase().orEmpty()

/** Image subtitles (PGS, VobSub) cannot be side-loaded, so text always ranks first. */
private fun MenuStream.isText(): Boolean {
    val codec = normalizedCodec()
    return when (codec) {
        in TEXT_CODECS -> true
        in IMAGE_CODECS -> false
        else -> isTextSubtitleStream
    }
}

/** ASS keeps the styling and sign placement, then SRT, then other text formats. */
private fun MenuStream.formatRank(): Int =
    when (normalizedCodec()) {
        "ass", "ssa" -> 0
        "subrip", "srt" -> 1
        else -> 2
    }

private val subtitleOrder: Comparator<MenuStream> =
    compareBy<MenuStream> { !it.isText() }
        .thenBy { !it.isDefault }
        .thenBy { it.formatRank() }
        .thenBy { it.isExternal }
        .thenBy { it.index }

private val audioOrder: Comparator<MenuStream> =
    compareBy<MenuStream> { !it.isDefault }
        .thenByDescending { it.channels ?: 0 }
        .thenBy { it.index }

internal enum class Variant { QUEBEC, FRANCE }

/** The regional variant a track names, read as the server reads it; `null` when it names none. */
internal fun MenuStream?.variant(): Variant? {
    if (this == null) return null
    val code = language?.trim().orEmpty()
    val name = title.orEmpty()
    return when {
        QUEBEC_CODE.matches(code) || QUEBEC.containsMatchIn(name) -> Variant.QUEBEC
        FRANCE_CODE.matches(code) || FRANCE.containsMatchIn(name) -> Variant.FRANCE
        else -> null
    }
}

/** An audio reference known only by its language code. */
internal fun audioInLanguage(language: String?): MenuStream =
    MenuStream(index = NO_SUBTITLES, type = StreamType.AUDIO, language = language)

private fun List<MenuStream>.subtitles(): List<MenuStream> =
    filter { it.type == StreamType.SUBTITLE || it.type == null }

/**
 * The forced subtitle for [audio]: the one in its language (same variant first, then text before image, embedded
 * before external, the release's order), else the single forced track with no language; `null` when there is none.
 */
internal fun forcedFor(
    streams: List<MenuStream>,
    audio: MenuStream?,
): MenuStream? {
    val forced = streams.subtitles().filter { it.isForcedTrack() }
    val code = languageCode(audio?.language)
    val variant = audio.variant()
    val same = if (code != null) forced.filter { languageCode(it.language) == code } else emptyList()
    if (same.isNotEmpty()) {
        return same.minWith(
            compareBy<MenuStream> { variant == null || it.variant() != variant }
                .thenBy { !it.isText() }
                .thenBy { it.isExternal }
                .thenBy { it.index },
        )
    }
    return forced.filter { languageCode(it.language) == null }.singleOrNull()
}

private fun MenuStream.fallbackName(): String =
    title?.takeIf { it.isNotEmpty() } ?: displayTitle?.takeIf { it.isNotEmpty() } ?: "?"

/** An unknown language groups by stream, never with other unknown streams. */
private fun groupKey(
    language: String?,
    index: Int,
): String = language ?: "?$index"

/**
 * "Off" first, then one entry per language in the release's order; a language with both plain and SDH tracks gets
 * a second, `[CC]` entry. [plainOff] makes "Off" play nothing even when the audio has a forced track.
 */
internal fun subtitleEntries(
    streams: List<MenuStream>,
    playingAudio: MenuStream?,
    plainOff: Boolean = false,
): List<TrackEntry> {
    val subtitles = streams.subtitles()
    val forced = if (plainOff) null else forcedFor(subtitles, playingAudio)
    val off =
        TrackEntry(
            index = forced?.index ?: NO_SUBTITLES,
            indexes = listOf(NO_SUBTITLES) + subtitles.filter { it.isForcedTrack() }.map { it.index },
            language = null,
            fallbackName = "",
            off = true,
            forcedLanguage = forced?.let { languageCode(it.language) },
        )

    val groups = linkedMapOf<String, MutableList<MenuStream>>()
    subtitles
        .filterNot { it.isForcedTrack() }
        .forEach { stream ->
            groups.getOrPut(groupKey(languageCode(stream.language), stream.index)) { mutableListOf() } += stream
        }

    val entries =
        groups.values.flatMap { group ->
            val code = languageCode(group.first().language)
            val (sdh, plain) = group.partition { it.isHearingImpairedTrack() }
            val parts = if (plain.isNotEmpty() && sdh.isNotEmpty()) listOf(plain, sdh) else listOf(group)
            parts.mapIndexed { position, part ->
                val best = part.minWith(subtitleOrder)
                TrackEntry(
                    index = best.index,
                    indexes = part.map { it.index },
                    language = code,
                    fallbackName = best.fallbackName(),
                    qualifier = if (position == 0) EntryQualifier.None else EntryQualifier.HearingImpaired,
                )
            }
        }
    return listOf(off) + entries
}

private enum class AudioKind { COMMENTARY, DESCRIPTION }

private fun MenuStream.audioKind(): AudioKind? {
    val name = title.orEmpty()
    return when {
        COMMENTARY.containsMatchIn(name) -> AudioKind.COMMENTARY
        DESCRIPTION.containsMatchIn(name) || DESCRIPTION_SHORT.containsMatchIn(name) -> AudioKind.DESCRIPTION
        else -> null
    }
}

/** The language of an audio track, Québec dubs ("VFQ", "fr-CA") told apart from French ones. */
internal fun audioLanguage(stream: MenuStream?): String? {
    if (stream == null) return null
    val code = languageCode(stream.language)
    return if (code == "fr" && stream.variant() == Variant.QUEBEC) "fr-CA" else code
}

/** One entry per language, and one per commentary or audio description, in the release's order. */
internal fun audioEntries(streams: List<MenuStream>): List<TrackEntry> {
    val groups = linkedMapOf<String, MutableList<MenuStream>>()
    streams
        .filter { it.type == StreamType.AUDIO || it.type == null }
        .forEach { stream ->
            val key =
                when (val kind = stream.audioKind()) {
                    null -> groupKey(audioLanguage(stream), stream.index)
                    else -> "$kind:${stream.index}"
                }
            groups.getOrPut(key) { mutableListOf() } += stream
        }
    return groups.values.map { group ->
        val best = group.minWith(audioOrder)
        val code = audioLanguage(best)
        val title = best.title?.trim().orEmpty()
        TrackEntry(
            index = best.index,
            indexes = group.map { it.index },
            language = code,
            fallbackName = best.fallbackName(),
            qualifier =
                if (best.audioKind() != null && code != null && title.isNotEmpty()) {
                    EntryQualifier.Titled(title)
                } else {
                    EntryQualifier.None
                },
        )
    }
}

/** The entry playing [index]; `null` (or [NO_SUBTITLES]) is no subtitles. */
internal fun List<TrackEntry>.entryFor(index: Int?): TrackEntry? = firstOrNull { (index ?: NO_SUBTITLES) in it.indexes }

/**
 * The subtitle to play once [newAudio] plays: its forced track (or [NO_SUBTITLES]) while subtitles are "Off";
 * `null` — leave it alone — when full subtitles are on or the forced track is already the right one.
 */
internal fun subtitleAfterAudioChange(
    streams: List<MenuStream>,
    subtitleIndex: Int?,
    newAudio: MenuStream?,
): Int? {
    val current = subtitleIndex ?: NO_SUBTITLES
    val off = subtitleEntries(streams, newAudio).first()
    if (current !in off.indexes) return null
    return off.index.takeIf { it != current }
}
