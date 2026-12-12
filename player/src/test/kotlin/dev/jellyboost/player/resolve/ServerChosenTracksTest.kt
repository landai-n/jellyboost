package dev.jellyboost.player.resolve

import dev.jellyboost.core.common.AppResult
import dev.jellyboost.core.common.model.DownloadQuality
import dev.jellyboost.data.downloads.offline.DownloadedMediaProvider
import dev.jellyboost.data.downloads.offline.DownloadedSubtitle
import dev.jellyboost.player.PlayerFixtures
import dev.jellyboost.player.api.PlayerApi
import dev.jellyboost.player.bitrate.AutoBitrateDetector
import dev.jellyboost.player.cast.CastStatusHolder
import dev.jellyboost.player.deviceprofile.DeviceCodecs
import dev.jellyboost.player.deviceprofile.DeviceProfileBuilder
import dev.jellyboost.player.deviceprofile.MediaCodecProbe
import dev.jellyboost.player.model.RemotePlaybackMediaSource
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import io.mockk.coEvery
import io.mockk.mockk
import io.mockk.slot
import kotlinx.coroutines.test.runTest
import org.jellyfin.sdk.model.api.PlaybackInfoDto
import org.junit.jupiter.api.Test

/**
 * Both resolvers start on the tracks the server chose for the user — a forced subtitle included — and carry the
 * stream facts the plain-language menus read. Stock-server behaviour: nothing here depends on a fork route.
 */
class ServerChosenTracksTest {
    private val api = mockk<PlayerApi>()
    private val remote =
        PlaybackInfoResolver(
            api,
            DeviceProfileBuilder(
                MediaCodecProbe { DeviceCodecs(videoCodecs = setOf("h264"), audioCodecs = setOf("aac")) },
            ),
            mockk<AutoBitrateDetector>(relaxed = true),
            CastStatusHolder(),
        )
    private val downloads = mockk<DownloadedMediaProvider>()
    private val local = LocalPlaybackResolver(downloads)

    private val streams =
        listOf(
            PlayerFixtures.audioStream(index = 1, language = "fra").copy(isDefault = true, channels = 6),
            PlayerFixtures.subtitleStream(index = 3, language = "fra").copy(isForced = true, title = "Forced"),
            PlayerFixtures.subtitleStream(index = 4, language = "fra").copy(isHearingImpaired = true),
        )

    private val source =
        PlayerFixtures.mediaSourceInfo(
            supportsDirectPlay = true,
            mediaStreams = streams,
            defaultAudioStreamIndex = 1,
            defaultSubtitleStreamIndex = 3,
        )

    @Test
    fun `an open names no track and starts on the server's, a forced subtitle included`() =
        runTest {
            val sent = slot<PlaybackInfoDto>()
            coEvery { api.getPlaybackInfo(any(), capture(sent)) } returns
                PlayerFixtures.playbackInfoResponse(listOf(source))

            val result = remote.resolve(PlaybackResolveRequest(itemId = PlayerFixtures.ITEM_ID))

            result.shouldBeInstanceOf<AppResult.Success<RemotePlaybackMediaSource>>()
            sent.captured.audioStreamIndex.shouldBeNull()
            sent.captured.subtitleStreamIndex.shouldBeNull()
            result.value.selectedAudioIndex shouldBe 1
            result.value.selectedSubtitleIndex shouldBe 3
            val forced = result.value.subtitleTracks.first { it.index == 3 }
            forced.isForced shouldBe true
            forced.title shouldBe "Forced"
            forced.isTextSubtitle shouldBe true
            result.value.subtitleTracks
                .first { it.index == 4 }
                .isHearingImpaired shouldBe true
            val audio = result.value.audioTracks.single()
            audio.isDefaultFlagged shouldBe true
            audio.channels shouldBe 6
        }

    @Test
    fun `a remembered Off from the server opens with subtitles off, not on an index no stream has`() =
        runTest {
            // Stock `RememberSubtitleSelections` serves a user's Off back as DefaultSubtitleStreamIndex = -1.
            coEvery { api.getPlaybackInfo(any(), any()) } returns
                PlayerFixtures.playbackInfoResponse(listOf(source.copy(defaultSubtitleStreamIndex = -1)))

            val result = remote.resolve(PlaybackResolveRequest(itemId = PlayerFixtures.ITEM_ID))

            result.shouldBeInstanceOf<AppResult.Success<RemotePlaybackMediaSource>>()
            // `null` is what the player turns into a disabled text renderer, and what the picker shows as Off.
            result.value.selectedSubtitleIndex.shouldBeNull()
            result.value.subtitleTracks.none { it.isDefault } shouldBe true
        }

    @Test
    fun `a forced sidecar the server chose starts selected offline, and stays forced`() =
        runTest {
            coEvery { downloads.get(PlayerFixtures.ITEM_ID) } returns
                PlayerFixtures.downloadedMedia(
                    mediaSource = source,
                    quality = DownloadQuality.MEDIUM,
                    subtitles =
                        listOf(
                            3,
                            4,
                        ).map { DownloadedSubtitle(streamIndex = it, uri = "file:///downloads/s.$it.srt") },
                )

            val resolved = local.resolve(PlaybackResolveRequest(itemId = PlayerFixtures.ITEM_ID)).shouldNotBeNull()

            resolved.selectedSubtitleIndex shouldBe 3
            resolved.subtitleTracks
                .first { it.index == 3 }
                .isForced shouldBe true
            resolved.allSubtitleTracks
                .first { it.index == 3 }
                .isForced shouldBe true
        }
}
