package dev.jellyboost.player.tracks

import dev.jellyboost.player.model.PlaybackTrack

internal fun PlaybackTrack.toMenuStream(type: StreamType): MenuStream =
    MenuStream(
        index = index,
        type = type,
        language = language,
        title = title,
        displayTitle = label,
        codec = codec,
        isDefault = isDefaultFlagged,
        isExternal = isExternalFile,
        isForced = isForced,
        isHearingImpaired = isHearingImpaired,
        isTextSubtitleStream = isTextSubtitle,
        channels = channels,
    )

internal fun List<PlaybackTrack>.audioMenu(): List<TrackEntry> = audioEntries(map { it.toMenuStream(StreamType.AUDIO) })

/** [audioIndex] is the audio playing: its language decides which forced track "Off" plays. */
internal fun List<PlaybackTrack>.subtitleMenu(
    audioTracks: List<PlaybackTrack>,
    audioIndex: Int?,
): List<TrackEntry> =
    subtitleEntries(
        map { it.toMenuStream(StreamType.SUBTITLE) },
        audioTracks.firstOrNull { it.index == audioIndex }?.toMenuStream(StreamType.AUDIO),
    )

/**
 * The subtitle to switch to once [newAudioIndex] plays, as [subtitleAfterAudioChange] decides it; `null` leaves
 * the subtitles alone.
 */
internal fun List<PlaybackTrack>.subtitleAfterAudioSwitch(
    audioTracks: List<PlaybackTrack>,
    subtitleIndex: Int?,
    newAudioIndex: Int,
): Int? =
    subtitleAfterAudioChange(
        map { it.toMenuStream(StreamType.SUBTITLE) },
        subtitleIndex,
        audioTracks.firstOrNull { it.index == newAudioIndex }?.toMenuStream(StreamType.AUDIO),
    )
