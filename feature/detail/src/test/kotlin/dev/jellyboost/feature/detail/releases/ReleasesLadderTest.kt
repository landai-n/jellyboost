package dev.jellyboost.feature.detail.releases

import dev.jellyboost.core.common.releases.ReleasesItem
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Nested
import org.junit.jupiter.api.Test

/** The web fork's `ladder.test.ts`, `forYou.test.ts` and `format.test.ts`, case for case. */
class ReleasesLadderTest {
    private fun file(
        tier: Int? = 2,
        dubStatus: String? = "yes",
        walk: ReleasesItem.Walk? = null,
    ) = ReleasesItem.File(kind = "movie", tier = tier, effectiveTier = tier, dubStatus = dubStatus, walk = walk)

    @Suppress("LongParameterList")
    private fun item(
        ladder: String = "standard",
        ladderLanguage: String? = null,
        dubLanguages: List<String>? = null,
        subLanguages: List<String>? = null,
        files: List<ReleasesItem.File> = listOf(file()),
        fileCount: Int = 1,
        source: String = "live",
        preparing: ReleasesItem.Preparing? = null,
        activeWalks: Int = 0,
    ) = ReleasesItem(
        itemId = "i1",
        fileCount = fileCount,
        source = source,
        ladder = ladder,
        ladderLanguage = ladderLanguage,
        dubLanguages = dubLanguages,
        subLanguages = subLanguages,
        betterTiers = listOf(1),
        summary = ReleasesItem.Summary(known = 1, worstTier = 2, canImprove = true, activeWalks = activeWalks),
        preparing = preparing,
        files = files,
    )

    private fun ladder(
        dubs: List<String> = listOf("fr"),
        subs: List<String> = listOf("en", "fr"),
        original: String? = null,
        dubNone: Boolean = false,
    ) = Ladder(dubs, subs, original, dubNone)

    private fun audio(language: String) = Gain.Audio(language)

    private fun subs(language: String) = Gain.Subtitles(language)

    @Nested
    inner class LadderCases {
        @Test
        fun `reads the lists the server sends, and grab's defaults when it sends none`() {
            ladderOf(item(dubLanguages = listOf("fr"), subLanguages = listOf("en", "fr", "id"))) shouldBe
                ladder(subs = listOf("en", "fr", "id"))
            ladderOf(item()) shouldBe ladder()
            ladderOf(item(ladder = "french")).original shouldBe "fr"
            ladderOf(
                item(
                    ladder = "es",
                    ladderLanguage = "es",
                    dubLanguages = listOf("fr", "es"),
                    subLanguages = listOf("en"),
                ),
            ).original shouldBe "es"
            ladderOf(item(files = listOf(file(dubStatus = "none")))).dubNone shouldBe true
            ladderOf(item(files = listOf(file(dubStatus = "none"), file()))).dubNone shouldBe false
            ladderOf(item(ladder = "french", files = listOf(file(dubStatus = "none")))).dubNone shouldBe false
        }

        @Test
        fun `wants dub audio first, then the other subtitles`() {
            wantsOf(ladder(subs = listOf("en", "fr", "id"))) shouldContainExactly
                listOf(audio("fr"), subs("fr"), subs("id"))
            wantsOf(ladder(original = "fr")) shouldContainExactly listOf(subs("en"), subs("fr"))
            lastTier(ladder()) shouldBe 5
            lastTier(ladder(subs = listOf("en", "fr", "id"))) shouldBe 9
        }

        @Test
        fun `describes the default tiers as before`() {
            val standard = ladder()
            tierContents(standard, 1) shouldBe TierContents(true, listOf("fr"), listOf("en", "fr"))
            tierContents(standard, 2) shouldBe TierContents(true, listOf("fr"), listOf("en"))
            tierContents(standard, 3) shouldBe TierContents(true, emptyList(), listOf("en", "fr"))
            tierContents(standard, 4) shouldBe TierContents(true, emptyList(), listOf("en"))
            tierContents(standard, 5) shouldBe TierContents(false, listOf("en"), emptyList(), without = "en")
            tierContents(standard, 6) shouldBe null

            val french = ladder(original = "fr")
            tierContents(french, 1) shouldBe TierContents(true, listOf("fr"), listOf("en", "fr"))
            tierContents(french, 3) shouldBe TierContents(true, listOf("fr"), listOf("fr"))
            tierContents(french, 4) shouldBe TierContents(true, listOf("fr"), emptyList())
            tierContents(french, 5) shouldBe null
        }

        @Test
        fun `describes the tiers of the dashboard's lists, Indonesian subtitles too`() {
            val withId = ladder(subs = listOf("en", "fr", "id"))
            tierContents(withId, 1) shouldBe TierContents(true, listOf("fr"), listOf("en", "fr", "id"))
            tierContents(withId, 2) shouldBe TierContents(true, listOf("fr"), listOf("en", "fr"))
            tierContents(withId, 8) shouldBe TierContents(true, emptyList(), listOf("en"))
            tierContents(withId, 9) shouldBe TierContents(false, listOf("en"), emptyList(), without = "en")
            tierContents(withId, 10) shouldBe null
        }

        @Test
        fun `without a dub, leaves the dub audio out and reads a renumbered last tier`() {
            val noDub = ladder(dubNone = true)
            tierContents(noDub, 1) shouldBe TierContents(true, emptyList(), listOf("en", "fr"))
            tierContents(noDub, 2) shouldBe TierContents(true, emptyList(), listOf("en"))
            tierContents(noDub, 3)?.without shouldBe "en"
            tierContents(noDub, 5)?.without shouldBe "en"
        }

        @Test
        fun `says what a copy lacks for a tier, from its real tracks`() {
            val frEn = Tracks(listOf("fr", "en"), listOf("fr", "en"))
            missingFor(ladder(subs = listOf("en", "fr", "id")), 1, frEn) shouldBe listOf(subs("id"))
            missingFor(ladder(), 1, frEn) shouldBe emptyList()

            val tomAndJerry = Tracks(listOf("en"), listOf("fr"))
            missingFor(ladder(), 1, tomAndJerry) shouldBe listOf(audio("fr"), subs("en"))
            missingFor(ladder(), 3, tomAndJerry) shouldBe listOf(subs("en"))
            missingFor(ladder(original = "fr"), 1, Tracks(listOf("fr"), emptyList())) shouldBe
                listOf(subs("en"), subs("fr"))
            missingFor(ladder(), 5, tomAndJerry) shouldBe null
            missingFor(ladder(), 6, tomAndJerry) shouldBe null
        }
    }

    @Nested
    inner class ForYouCases {
        private fun household(
            subs: List<String>,
            original: String? = null,
        ) = Ladder(listOf("fr"), subs, original, dubNone = false)

        private val frEn = Tracks(listOf("fr", "en"), listOf("fr", "en"))

        @Test
        fun `names what the better version adds in the person's languages`() {
            val withId = household(listOf("en", "fr", "id"))
            betterFor(withId, 1, frEn, listOf("fr", "en", "id")) shouldBe
                BetterForPerson(listOf(subs("id")), emptyList())
            betterFor(withId, 1, frEn, listOf("fr")) shouldBe BetterForPerson(emptyList(), emptyList())
        }

        @Test
        fun `names the languages the person reads that the ladder does not look for`() {
            betterFor(household(listOf("en", "fr")), 1, frEn, listOf("fr", "en", "id")) shouldBe
                BetterForPerson(listOf(Gain.Original), listOf("id"))
            val withId = Tracks(listOf("fr", "en"), listOf("fr", "en", "id"))
            betterFor(household(listOf("en", "fr")), 1, withId, listOf("fr", "en", "id")) shouldBe
                BetterForPerson(listOf(Gain.Original), emptyList())
        }

        @Test
        fun `keeps only what the person can use`() {
            val tomAndJerry = Tracks(listOf("en"), listOf("fr"))
            val ladder = household(listOf("en", "fr"))
            betterFor(ladder, 1, tomAndJerry, listOf("fr")) shouldBe BetterForPerson(listOf(audio("fr")), emptyList())
            betterFor(ladder, 1, tomAndJerry, listOf("en", "id")) shouldBe
                BetterForPerson(listOf(subs("en")), listOf("id"))
            betterFor(ladder, 1, tomAndJerry, listOf("id")) shouldBe BetterForPerson(emptyList(), listOf("id"))
        }

        @Test
        fun `says nothing for itself when the person or the tier is unknown`() {
            betterFor(household(listOf("en", "fr")), 1, frEn, emptyList()) shouldBe null
            betterFor(household(listOf("en", "fr")), 6, frEn, listOf("fr")) shouldBe null
            betterFor(household(listOf("en", "fr"), "fr"), 1, frEn, listOf("fr")) shouldBe
                BetterForPerson(emptyList(), emptyList())
        }

        private val withIdLadder = Ladder(listOf("fr"), listOf("en", "fr", "id"), null, dubNone = false)

        @Test
        fun `offers nothing to someone who reads English and French when only Indonesian subtitles are missing`() {
            tierGainsFor(withIdLadder, 2, 1, listOf("fr", "en")) shouldBe emptyList()
            tierGainsFor(withIdLadder, 2, 1, listOf("fr", "en", "id")) shouldBe listOf(subs("id"))
        }

        @Test
        fun `keeps what the person reads, and the original audio`() {
            tierGainsFor(withIdLadder, 4, 1, listOf("fr")) shouldBe listOf(subs("fr"))
            tierGainsFor(withIdLadder, 9, 1, listOf("de")) shouldBe listOf(Gain.Original)
            tierGainsFor(withIdLadder, 10, 2, listOf("fr")) shouldBe listOf(Gain.Original, audio("fr"), subs("fr"))
        }

        @Test
        fun `tier gains say nothing for themselves when the person or a tier is unknown`() {
            tierGainsFor(withIdLadder, 2, 1, emptyList()) shouldBe null
            tierGainsFor(withIdLadder, 2, 42, listOf("fr")) shouldBe null
        }

        @Test
        fun `merges the gains of several files once each`() {
            mergeGains(listOf(listOf(audio("fr")), emptyList(), listOf(audio("fr"), Gain.Original))) shouldBe
                listOf(audio("fr"), Gain.Original)
        }
    }

    @Nested
    inner class FormatCases {
        @Suppress("LongParameterList")
        private fun walk(
            status: String = "queued",
            active: Boolean = true,
            progress: Double? = null,
            startTier: Int? = null,
            currentTier: Int? = null,
            id: Long = 1,
        ) = ReleasesItem.Walk(id, status, active, startTier, currentTier, progress)

        @Test
        fun `shows nothing when nothing is known`() {
            hasTiers(null) shouldBe false
            hasTiers(item(source = "none", files = emptyList())) shouldBe false
            hasTiers(item(fileCount = 0)) shouldBe false
            hasTiers(item()) shouldBe true
            hasTiers(item(source = "snapshot")) shouldBe true
            hasTiers(item(source = "measured")) shouldBe true
        }

        @Test
        fun `keeps showing a search that is getting its files ready, whatever else is known`() {
            val preparing = ReleasesItem.Preparing("restoring", 3, 1)
            hasTiers(item(preparing = preparing, source = "none", files = emptyList())) shouldBe true
            hasTiers(item(preparing = preparing, fileCount = 0)) shouldBe false
            item(preparing = preparing).isPreparing shouldBe true
            item().isPreparing shouldBe false
        }

        @Test
        fun `runs, so polls, only while a search runs or gets ready`() {
            item().isRunning shouldBe false
            item(activeWalks = 2).isRunning shouldBe true
            item(preparing = ReleasesItem.Preparing("waiting-for-grab", 1, 1)).isRunning shouldBe true
        }

        @Test
        fun `shows a single title's tier, not a folder's`() {
            singleTier(item())?.effectiveTier shouldBe 2
            singleTier(item(files = listOf(file(), file()))) shouldBe null
            singleTier(item(files = listOf(file(tier = null)))) shouldBe null
        }

        @Test
        fun `describes each status`() {
            walkOutcome(walk(status = "downloading", progress = 41.6)) shouldBe WalkOutcome.DOWNLOADING
            walkOutcome(walk(status = "searching")) shouldBe WalkOutcome.SEARCHING
            walkOutcome(walk(status = "done", active = false, startTier = 4, currentTier = 2)) shouldBe
                WalkOutcome.UPGRADED
            walkOutcome(walk(status = "exhausted", active = false, startTier = 4, currentTier = 4)) shouldBe
                WalkOutcome.NOTHING
            walkOutcome(walk(status = "cancelled", active = false)) shouldBe WalkOutcome.CANCELLED
            walkOutcome(walk(status = "failed", active = false)) shouldBe WalkOutcome.FAILED
            walkOutcome(walk(status = "verifying")) shouldBe WalkOutcome.ALMOST
        }

        @Test
        fun `shows the active walk that has made the least progress`() {
            val a = walk(id = 1, status = "downloading", progress = 80.0)
            val b = walk(id = 2, status = "downloading", progress = 10.0)
            val c = walk(id = 3, status = "done", active = false)
            shownWalk(item(files = listOf(file(walk = a), file(walk = b), file(walk = c))))?.id shouldBe 2
            shownWalk(item(files = listOf(file(walk = c))))?.id shouldBe 3
            shownWalk(item()) shouldBe null
        }

        @Test
        fun `averages the progress of downloading walks`() {
            fun down(p: Double) = file(walk = walk(status = "downloading", progress = p))
            downloadProgress(item(files = listOf(down(20.0), down(60.0)))) shouldBe 40
            downloadProgress(item(files = listOf(file(walk = walk(status = "searching"))))) shouldBe null
        }
    }
}
