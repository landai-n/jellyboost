package dev.jellyboost.feature.detail.releases

import dev.jellyboost.core.common.releases.ReleasesItem
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import org.junit.jupiter.api.Test

/** Every state of the "Audio and subtitles" section, built from the item's tracks and the server's offer. */
class TracksSectionTest {
    private val englishOnly = Tracks(audio = listOf("en"), subtitles = emptyList())

    private fun walk(
        status: String,
        active: Boolean = true,
        progress: Double? = null,
        startTier: Int? = 4,
        currentTier: Int? = 4,
    ) = ReleasesItem.Walk(
        id = 7,
        status = status,
        active = active,
        startTier = startTier,
        currentTier = currentTier,
        progress = progress,
    )

    private fun movie(
        tier: Int = 4,
        walk: ReleasesItem.Walk? = null,
        canImprove: Boolean = true,
        preparing: ReleasesItem.Preparing? = null,
    ) = ReleasesItem(
        itemId = "i1",
        fileCount = 1,
        source = "live",
        ladder = "standard",
        dubLanguages = listOf("fr"),
        subLanguages = listOf("en", "fr"),
        betterTiers = listOf(1, 2, 3),
        summary =
            ReleasesItem.Summary(
                known = 1,
                worstTier = tier,
                canImprove = canImprove,
                activeWalks = if (walk?.active == true) 1 else 0,
                byTier = mapOf(tier to 1),
            ),
        preparing = preparing,
        files =
            listOf(
                ReleasesItem.File(kind = "movie", tier = tier, effectiveTier = tier, dubStatus = "yes", walk = walk),
            ),
    )

    @Suppress("LongParameterList") // One named argument per input the section reads.
    private fun section(
        releases: ReleasesItem? = movie(),
        solid: Tracks? = englishOnly,
        personal: List<String> = listOf("fr"),
        aggregate: Boolean = false,
        searching: Boolean = false,
        stopping: Boolean = false,
        failed: Boolean = false,
        nothingFound: Boolean = false,
        offered: List<Gain> = emptyList(),
    ) = tracksSection(
        TracksInput(aggregate, solid, releases, personal, searching, stopping, failed, nothingFound, offered),
    )

    @Test
    fun `with no offer the section shows the file's own tracks only - stock server, play build, offline`() {
        val ui = section(releases = null, solid = Tracks(listOf("en", "fr"), listOf("en", "fr")))

        ui.visible shouldBe true
        ui.audio shouldContainExactly listOf(TrackTag("en", TagStyle.HAS), TrackTag("fr", TagStyle.HAS))
        ui.subtitles shouldContainExactly listOf(TrackTag("en", TagStyle.HAS), TrackTag("fr", TagStyle.HAS))
        ui.heading shouldBe TracksHeading.None
        ui.subtitlesNone shouldBe false
    }

    @Test
    fun `no subtitles reads None, and unknown tracks with no offer hide the section`() {
        section(releases = null).subtitlesNone shouldBe true
        section(releases = null, solid = null).visible shouldBe false
    }

    @Test
    fun `the offer adds dashed tags for what the person would gain and a pill in the heading`() {
        val ui = section()

        val offer = ui.heading.shouldBeInstanceOf<TracksHeading.Offer>()
        offer.gains shouldContainExactly listOf(Gain.Audio("fr"), Gain.Subtitles("fr"))
        offer.generic shouldBe false
        ui.audio shouldContainExactly listOf(TrackTag("en", TagStyle.HAS), TrackTag("fr", TagStyle.OFFER))
        ui.subtitles shouldContainExactly listOf(TrackTag("fr", TagStyle.OFFER))
        ui.subtitlesNone shouldBe true
    }

    @Test
    fun `nothing for this person means no offer`() {
        // Reads English only and already has English audio and subtitles: the better version adds French.
        section(personal = listOf("en"), solid = Tracks(listOf("en"), listOf("en"))).heading shouldBe TracksHeading.None
        // The server says it cannot improve.
        section(releases = movie(canImprove = false)).heading shouldBe TracksHeading.None
    }

    @Test
    fun `the person's languages unknown, the offer is the best tier's own languages`() {
        val offer = section(personal = emptyList()).heading.shouldBeInstanceOf<TracksHeading.Offer>()
        offer.gains shouldContainExactly listOf(Gain.Audio("fr"), Gain.Subtitles("en"), Gain.Subtitles("fr"))
    }

    @Test
    fun `when only the original audio is missing the gain is the original`() {
        val full = Tracks(listOf("fr", "en"), listOf("en", "fr"))
        val offer = section(releases = movie(tier = 2), solid = full).heading.shouldBeInstanceOf<TracksHeading.Offer>()
        offer.gains shouldContainExactly listOf(Gain.Original)
    }

    @Test
    fun `languages no search looks for are named under the offer`() {
        section(personal = listOf("fr", "id")).notSearched shouldContainExactly listOf("id")
    }

    @Test
    fun `while a search runs the pill becomes a status and the dashed tags lose their plus`() {
        fun running(walk: ReleasesItem.Walk) = section(releases = movie(walk = walk)).heading as TracksHeading.Running

        running(walk("queued")).status shouldBe RunStatus.SEARCHING
        running(walk("searching")).status shouldBe RunStatus.SEARCHING
        running(walk("downloading", progress = 41.6)).let {
            it.status shouldBe RunStatus.DOWNLOADING
            it.percent shouldBe 42
        }
        running(walk("verifying")).status shouldBe RunStatus.ALMOST
        running(walk("importing")).status shouldBe RunStatus.ALMOST

        val ui = section(releases = movie(walk = walk("queued")))
        ui.audio shouldContainExactly listOf(TrackTag("en", TagStyle.HAS), TrackTag("fr", TagStyle.SEARCHING))
    }

    @Test
    fun `getting ready, the request in flight and a stop in flight all read as running`() {
        val preparing = movie(preparing = ReleasesItem.Preparing("restoring", files = 2, filesReady = 1))
        (section(releases = preparing).heading as TracksHeading.Running).status shouldBe RunStatus.PREPARING
        (section(searching = true).heading as TracksHeading.Running).status shouldBe RunStatus.SEARCHING
        (section(releases = movie(walk = walk("queued")), stopping = true).heading as TracksHeading.Running)
            .stopping shouldBe true
    }

    @Test
    fun `a search that found a better copy says Updated and fills in what it brought`() {
        val done = movie(tier = 2, walk = walk("done", active = false, startTier = 4, currentTier = 2))
        val refreshed = Tracks(listOf("en", "fr"), listOf("fr"))

        val ui = section(releases = done, solid = refreshed, offered = listOf(Gain.Audio("fr"), Gain.Subtitles("fr")))

        ui.heading shouldBe TracksHeading.Updated
        ui.audio shouldContainExactly listOf(TrackTag("en", TagStyle.HAS), TrackTag("fr", TagStyle.GOT))
        ui.subtitles shouldContainExactly listOf(TrackTag("fr", TagStyle.GOT))
    }

    @Test
    fun `a search that found nothing takes the pill away and says the copy is unchanged`() {
        val ui = section(releases = movie(walk = walk("exhausted", active = false)))

        ui.heading shouldBe TracksHeading.None
        ui.nothingFound shouldBe true
        ui.audio shouldContainExactly listOf(TrackTag("en", TagStyle.HAS))
        section(nothingFound = true).nothingFound shouldBe true
    }

    @Test
    fun `a failure keeps the pill and adds the error line`() {
        val ui = section(failed = true)
        ui.heading.shouldBeInstanceOf<TracksHeading.Offer>()
        ui.failed shouldBe true
    }

    @Test
    fun `a season counts the episodes that would gain, and puts the count after the dashed tags`() {
        val episodes =
            List(3) { ReleasesItem.File(kind = "series", tier = 2, effectiveTier = 2, dubStatus = "yes") } +
                List(7) { ReleasesItem.File(kind = "series", tier = 1, effectiveTier = 1, dubStatus = "yes") }
        val season =
            movie().copy(
                fileCount = 10,
                betterTiers = listOf(1),
                summary =
                    ReleasesItem.Summary(
                        known = 10,
                        worstTier = 2,
                        canImprove = true,
                        byTier =
                            mapOf(
                                1 to 7,
                                2 to 3,
                            ),
                    ),
                files = episodes,
            )

        val ui =
            section(
                releases = season,
                solid = Tracks(listOf("en"), listOf("en")),
                aggregate = true,
                personal = listOf("fr", "id"),
            )

        val offer = ui.heading.shouldBeInstanceOf<TracksHeading.Offer>()
        offer.gains shouldContainExactly listOf(Gain.Subtitles("fr"))
        ui.episodes shouldBe 3
        ui.totalEpisodes shouldBe 10
        ui.countOnSubtitles shouldBe true
        ui.subtitles shouldContainExactly listOf(TrackTag("en", TagStyle.HAS), TrackTag("fr", TagStyle.OFFER))
        ui.notSearched shouldContainExactly listOf("id")
    }

    @Test
    fun `nothing known about the copies shows no offer`() {
        section(releases = movie().copy(source = "none", files = emptyList())).heading shouldBe TracksHeading.None
        section(releases = movie().copy(fileCount = 0)).heading shouldBe TracksHeading.None
    }
}
