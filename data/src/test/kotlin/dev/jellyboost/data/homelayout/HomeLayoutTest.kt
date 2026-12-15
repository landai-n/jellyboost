package dev.jellyboost.data.homelayout

import dev.jellyboost.core.common.model.HomeSectionType
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test

/** The cases of jellyfin-web's (Jellyboost fork) `homeSections.test.ts`, over the same slots. */
class HomeLayoutTest {
    private val layout =
        resolveHomeLayout(
            mapOf(
                "homesection0" to "smalllibrarytiles",
                "homesection1" to "resume",
                "homesection2" to "nextup",
                "homesection3" to "latestmedia",
                "homesection4" to "none",
                "homesection5" to "none",
                "homesection6" to "none",
                "homesection7" to "none",
                "homesection8" to "none",
                "homesection9" to "none",
            ),
        )

    @Test
    fun `the slots keep the empty ones, the sections do not`() {
        layout.slots.size shouldBe 10
        layout.sections shouldContainExactly
            listOf(
                HomeSectionType.SMALL_LIBRARY_TILES,
                HomeSectionType.RESUME,
                HomeSectionType.NEXT_UP,
                HomeSectionType.LATEST_MEDIA,
            )
    }

    @Test
    fun `-1 puts the rows after every section`() {
        layout.insertionIndex(-1) shouldBe 4
    }

    @Test
    fun `N puts the rows after slot N, and past the last slot at the end`() {
        layout.insertionIndex(0) shouldBe 1
        layout.insertionIndex(2) shouldBe 3
        layout.insertionIndex(99) shouldBe 4
    }

    @Test
    fun `an empty slot counts as a slot`() {
        val gapped =
            resolveHomeLayout(mapOf("homesection0" to "resume", "homesection1" to "none", "homesection2" to "nextup"))
        gapped.insertionIndex(1) shouldBe 1
        gapped.insertionIndex(2) shouldBe 2
    }

    @Test
    fun `a section repeated in a later slot is placed by its first slot`() {
        val repeated =
            resolveHomeLayout(
                mapOf(
                    "homesection0" to "resume",
                    "homesection1" to "resume",
                    "homesection2" to "nextup",
                ),
            )
        repeated.sections.take(2) shouldContainExactly listOf(HomeSectionType.RESUME, HomeSectionType.NEXT_UP)
        repeated.insertionIndex(1) shouldBe 1
    }

    @Test
    fun `without the server's slots the sections stand for them`() {
        val offline = HomeLayout(listOf(HomeSectionType.RESUME, HomeSectionType.NEXT_UP))
        offline.insertionIndex(0) shouldBe 1
        offline.insertionIndex(-1) shouldBe 2
    }
}
