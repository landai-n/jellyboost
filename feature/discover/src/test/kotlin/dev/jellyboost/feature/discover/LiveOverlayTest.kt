package dev.jellyboost.feature.discover

import dev.jellyboost.core.common.discover.DiscoverDownload
import dev.jellyboost.core.common.discover.DiscoverDownloadEntry
import dev.jellyboost.core.common.discover.DiscoverGenre
import dev.jellyboost.core.common.discover.DiscoverItem
import dev.jellyboost.core.common.discover.DiscoverLive
import dev.jellyboost.core.common.discover.DiscoverMediaType
import dev.jellyboost.core.common.discover.DiscoverRequest
import dev.jellyboost.core.common.discover.DiscoverRequestState
import dev.jellyboost.core.common.discover.DiscoverRow
import dev.jellyboost.core.common.discover.DiscoverRowKind
import dev.jellyboost.core.common.discover.DiscoverSort
import dev.jellyboost.core.common.discover.DiscoverStatus
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Nested
import org.junit.jupiter.api.Test

/** The web's `status.test.ts` (badges, live snapshot) and `catalogState.test.ts` (view rules), case for case. */
class LiveOverlayTest {
    private fun download(
        status: String = "downloading",
        progress: Float = 0.42f,
    ) = DiscoverDownload(DiscoverDownloadEntry("x", status, progress, 100, 58, null, emptyList(), 0), emptyList())

    private fun item(
        tmdbId: Int = 1,
        mediaType: DiscoverMediaType = DiscoverMediaType.MOVIE,
        status: DiscoverStatus = DiscoverStatus.MISSING,
        download: DiscoverDownload? = null,
        request: DiscoverRequest? = null,
    ) = DiscoverItem(
        tmdbId = tmdbId,
        mediaType = mediaType,
        title = "T",
        year = 2024,
        status = status,
        download = download,
        request = request,
    )

    @Nested
    inner class Badges {
        @Test
        fun `has no badge for missing titles`() {
            resolveBadge(item()).shouldBeNull()
        }

        @Test
        fun `maps available, partial and requested to their own badge`() {
            resolveBadge(item(status = DiscoverStatus.AVAILABLE)) shouldBe Badge(BadgeKind.AVAILABLE)
            resolveBadge(item(status = DiscoverStatus.PARTIAL)) shouldBe Badge(BadgeKind.PARTIAL)
            resolveBadge(item(status = DiscoverStatus.REQUESTED)) shouldBe Badge(BadgeKind.REQUESTED)
        }

        @Test
        fun `hides available when asked (library recommendations, other seasons)`() {
            resolveBadge(item(status = DiscoverStatus.AVAILABLE), hideAvailable = true).shouldBeNull()
            resolveBadge(item(status = DiscoverStatus.REQUESTED), hideAvailable = true) shouldBe
                Badge(BadgeKind.REQUESTED)
            val recommended = item(status = DiscoverStatus.AVAILABLE).copy(because = "Aftersun", jellyfinId = "id")
            resolveBadge(recommended).shouldBeNull()
        }

        @Test
        fun `lets a download win over the status, with its progress`() {
            resolveBadge(item(status = DiscoverStatus.REQUESTED, download = download())) shouldBe
                Badge(BadgeKind.DOWNLOADING, 0.42f)
            resolveBadge(item(status = DiscoverStatus.PARTIAL, download = download(progress = 0.9f))) shouldBe
                Badge(BadgeKind.DOWNLOADING, 0.9f)
            resolveBadge(item(download = download(status = "queued")))?.waiting shouldBe true
        }

        @Test
        fun `flags a warning or failed download as stalled`() {
            for (status in listOf("warning", "failed")) {
                resolveBadge(item(status = DiscoverStatus.REQUESTED, download = download(status = status))) shouldBe
                    Badge(BadgeKind.STALLED, 0.42f)
            }
        }

        @Test
        fun `keeps the progress in 0 to 1`() {
            resolveBadge(item(download = download(progress = 3f)))?.progress shouldBe 1f
            resolveBadge(item(download = download(progress = -1f)))?.progress shouldBe 0f
            resolveBadge(item(download = download(progress = Float.NaN)))?.progress shouldBe 0f
        }
    }

    @Nested
    inner class Snapshot {
        private val live =
            DiscoverLive(
                downloads = listOf(item(tmdbId = 7, status = DiscoverStatus.REQUESTED, download = download())),
                requests =
                    listOf(
                        item(
                            tmdbId = 8,
                            status = DiscoverStatus.REQUESTED,
                            request = DiscoverRequest(DiscoverRequestState.NOT_FOUND, null, null, listOf(2)),
                        ),
                    ),
                statuses =
                    mapOf(
                        "movie:1" to DiscoverStatus.AVAILABLE,
                        "tv:2" to DiscoverStatus.PARTIAL,
                        "movie:7" to DiscoverStatus.REQUESTED,
                        "movie:8" to DiscoverStatus.REQUESTED,
                    ),
            )

        @Test
        fun `indexes statuses, downloads and requests by type and id`() {
            val s = LiveSnapshot.of(live)
            s.statuses["movie:1"] shouldBe DiscoverStatus.AVAILABLE
            s.statuses["tv:2"] shouldBe DiscoverStatus.PARTIAL
            s.downloads["movie:7"]?.summary?.progress shouldBe 0.42f
            s.requests["movie:8"]?.state shouldBe DiscoverRequestState.NOT_FOUND
            item(tmdbId = 2, mediaType = DiscoverMediaType.TV).key shouldBe "tv:2"
        }

        @Test
        fun `lays the live state over a cached item`() {
            val s = LiveSnapshot.of(live)
            item(tmdbId = 1).withLive(s).status shouldBe DiscoverStatus.AVAILABLE
            item(tmdbId = 7)
                .withLive(s)
                .download
                ?.summary
                ?.status shouldBe "downloading"
            // Titles absent from the snapshot are missing, whatever the cached page said.
            item(tmdbId = 99, status = DiscoverStatus.AVAILABLE).withLive(s).status shouldBe DiscoverStatus.MISSING
        }

        @Test
        fun `keeps the cached status before the first snapshot`() {
            item(status = DiscoverStatus.PARTIAL).withLive(null).status shouldBe DiscoverStatus.PARTIAL
            statusOf("movie:1", null, emptyMap(), DiscoverStatus.PARTIAL) shouldBe DiscoverStatus.PARTIAL
            statusOf("movie:1", LiveSnapshot.Empty, emptyMap(), DiscoverStatus.PARTIAL) shouldBe DiscoverStatus.MISSING
        }

        @Test
        fun `prefers a status the user just caused, until the server reports the title`() {
            var local = mapOf("movie:5" to LocalStatus(DiscoverStatus.REQUESTED, atMillis = 1_000))
            val empty = LiveSnapshot.of(DiscoverLive(emptyList(), emptyList(), emptyMap()))
            statusOf("movie:5", empty, local) shouldBe DiscoverStatus.REQUESTED

            local = local.pruned(empty, nowMillis = 2_000)
            local.containsKey("movie:5") shouldBe true

            local =
                local.pruned(
                    LiveSnapshot.of(
                        DiscoverLive(
                            emptyList(),
                            emptyList(),
                            mapOf(
                                "movie:5" to DiscoverStatus.REQUESTED,
                            ),
                        ),
                    ),
                    2_000,
                )
            local.containsKey("movie:5") shouldBe false
        }

        @Test
        fun `drops local statuses after a minute`() {
            val local = mapOf("movie:5" to LocalStatus(DiscoverStatus.REQUESTED, atMillis = 0))
            local.pruned(LiveSnapshot.Empty, nowMillis = 61_000).size shouldBe 0
        }
    }

    @Nested
    inner class ViewRules {
        private fun row(
            id: String,
            kind: DiscoverRowKind = DiscoverRowKind.NEW,
            providerId: Int = 8,
            mediaType: DiscoverMediaType? = null,
        ) = DiscoverRow(id, kind, providerId, "Streamer One", mediaType)

        @Test
        fun `starts on Featured, popular, all genres`() {
            DiscoverView(type = DiscoverMediaType.TV) shouldBe
                DiscoverView(
                    DiscoverMediaType.TV,
                    service = null,
                    seeAll = null,
                    sort = DiscoverSort.POPULAR,
                    genre = null,
                )
        }

        @Test
        fun `resets the genre when the media type changes (genre ids differ)`() {
            val s = DiscoverView(DiscoverMediaType.MOVIE, service = 8, genre = 28, sort = DiscoverSort.RATED)
            s.withType(DiscoverMediaType.TV) shouldBe
                DiscoverView(DiscoverMediaType.TV, service = 8, sort = DiscoverSort.RATED)
            s.withType(DiscoverMediaType.MOVIE) shouldBe s
        }

        @Test
        fun `starts a service from its defaults and leaves See all`() {
            val s = DiscoverView(DiscoverMediaType.TV, service = 8, genre = 28, sort = DiscoverSort.RATED, seeAll = "x")
            s.withService(119) shouldBe DiscoverView(DiscoverMediaType.TV, service = 119)
        }

        @Test
        fun `changes sort and genre independently`() {
            val s = DiscoverView(service = 8)
            s.withSort(DiscoverSort.RECENT).sort shouldBe DiscoverSort.RECENT
            s.withGenre(35).genre shouldBe 35
            s.withSeeAll("top10-8-all").seeAll shouldBe "top10-8-all"
        }

        @Test
        fun `drops a genre the media type does not have`() {
            val genres = listOf(DiscoverGenre(28, "Action"))
            validGenre(28, genres) shouldBe 28
            validGenre(99, genres).shouldBeNull()
            validGenre(null, genres).shouldBeNull()
            validGenre(28, null).shouldBeNull()
        }

        @Test
        fun `keeps Top 10 and new releases on Featured, for the media type`() {
            val rows =
                listOf(
                    row("a", DiscoverRowKind.TOP10),
                    row("b", mediaType = DiscoverMediaType.TV),
                    row("c", DiscoverRowKind.RECENT),
                    row("d", providerId = 119, mediaType = DiscoverMediaType.MOVIE),
                )
            featuredRows(rows, DiscoverMediaType.MOVIE).map { it.id } shouldBe listOf("a", "d")
            featuredRows(rows, DiscoverMediaType.TV).map { it.id } shouldBe listOf("a", "b")
            serviceRows(rows, DiscoverMediaType.MOVIE, 8).map { it.id } shouldBe listOf("a", "c")
            serviceRows(rows, DiscoverMediaType.MOVIE, 119).map { it.id } shouldBe listOf("d")
        }

        @Test
        fun `skips titles already shown, keeping the first occurrence`() {
            val seen = mutableSetOf<String>()
            val first = listOf(item(1), item(2)).distinctTitles(seen)
            val second = listOf(item(2), item(3), item(1, DiscoverMediaType.TV)).distinctTitles(seen)
            (first + second).map { it.key } shouldBe listOf("movie:1", "movie:2", "movie:3", "tv:1")
        }
    }
}
