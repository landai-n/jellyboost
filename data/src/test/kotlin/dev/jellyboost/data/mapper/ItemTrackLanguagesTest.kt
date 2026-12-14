package dev.jellyboost.data.mapper

import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.nulls.shouldBeNull
import org.jellyfin.sdk.model.api.BaseItemDto
import org.jellyfin.sdk.model.api.BaseItemKind
import org.jellyfin.sdk.model.api.MediaProtocol
import org.jellyfin.sdk.model.api.MediaSourceInfo
import org.jellyfin.sdk.model.api.MediaSourceType
import org.jellyfin.sdk.model.api.MediaStream
import org.jellyfin.sdk.model.api.MediaStreamProtocol
import org.jellyfin.sdk.model.api.MediaStreamType
import org.junit.jupiter.api.Test
import java.util.UUID

/** The "Audio and subtitles" facts come from the item's own tracks, read as the web fork's `tracksOf` reads them. */
class ItemTrackLanguagesTest {
    private val mapper = ItemMapper(FakeImageUrlFactory())

    @Test
    fun `audio and subtitle languages come from the first media source, once each, forced subtitles left out`() {
        val item =
            mapper.toDomain(
                movie(
                    sources =
                        listOf(
                            source(
                                stream(MediaStreamType.VIDEO, null),
                                stream(MediaStreamType.AUDIO, "eng"),
                                stream(MediaStreamType.AUDIO, "English"),
                                stream(MediaStreamType.AUDIO, "fre"),
                                stream(MediaStreamType.SUBTITLE, "eng", forced = true),
                                stream(MediaStreamType.SUBTITLE, "fre", title = "FR Forced : SRT"),
                                stream(MediaStreamType.SUBTITLE, "spa"),
                                stream(MediaStreamType.SUBTITLE, "ind"),
                                stream(MediaStreamType.SUBTITLE, "in"),
                                stream(MediaStreamType.SUBTITLE, "und"),
                            ),
                            source(stream(MediaStreamType.AUDIO, "ger")),
                        ),
                ),
            )

        item.audioLanguages!! shouldContainExactly listOf("en", "fr")
        item.subtitleLanguages!! shouldContainExactly listOf("es", "id")
    }

    @Test
    fun `a file with no subtitles has an empty list, not an unknown one`() {
        val item = mapper.toDomain(movie(sources = listOf(source(stream(MediaStreamType.AUDIO, "jpn")))))

        item.audioLanguages!! shouldContainExactly listOf("ja")
        item.subtitleLanguages!! shouldContainExactly emptyList()
    }

    @Test
    fun `an episode of a list answer names its tracks at the top level`() {
        val item =
            mapper.toDomain(
                movie(sources = null).copy(
                    type = BaseItemKind.EPISODE,
                    mediaStreams = listOf(stream(MediaStreamType.AUDIO, "eng"), stream(MediaStreamType.SUBTITLE, "fr")),
                ),
            )

        item.audioLanguages!! shouldContainExactly listOf("en")
        item.subtitleLanguages!! shouldContainExactly listOf("fr")
    }

    @Test
    fun `an answer that names no track leaves both unknown`() {
        val lean = mapper.toDomain(movie(sources = null))
        lean.audioLanguages.shouldBeNull()
        lean.subtitleLanguages.shouldBeNull()

        val empty = mapper.toDomain(movie(sources = listOf(source())))
        empty.audioLanguages.shouldBeNull()
    }

    private fun movie(sources: List<MediaSourceInfo>?) =
        BaseItemDto(
            id = UUID.fromString("11111111-1111-1111-1111-111111111111"),
            name = "Paper Harbour",
            type = BaseItemKind.MOVIE,
            mediaSources = sources,
        )

    private fun stream(
        type: MediaStreamType,
        language: String?,
        forced: Boolean = false,
        title: String? = null,
    ) = MediaStream(
        type = type,
        index = 0,
        language = language,
        title = title,
        isInterlaced = false,
        isDefault = false,
        isForced = forced,
        isHearingImpaired = false,
        isOriginal = false,
        isExternal = false,
        isTextSubtitleStream = type == MediaStreamType.SUBTITLE,
        supportsExternalStream = false,
    )

    private fun source(vararg streams: MediaStream) =
        MediaSourceInfo(
            type = MediaSourceType.DEFAULT,
            protocol = MediaProtocol.FILE,
            isRemote = false,
            readAtNativeFramerate = false,
            ignoreDts = false,
            ignoreIndex = false,
            genPtsInput = false,
            supportsTranscoding = true,
            supportsDirectStream = true,
            supportsDirectPlay = true,
            isInfiniteStream = false,
            requiresOpening = false,
            requiresClosing = false,
            requiresLooping = false,
            supportsProbing = true,
            hasSegments = false,
            transcodingSubProtocol = MediaStreamProtocol.HTTP,
            mediaStreams = streams.toList(),
        )
}
