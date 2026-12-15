package dev.jellyboost.feature.discover

import dev.jellyboost.core.common.discover.DiscoverDownload
import dev.jellyboost.core.common.discover.DiscoverDownloadEntry
import dev.jellyboost.core.common.discover.DiscoverItem
import dev.jellyboost.core.common.discover.DiscoverMediaType
import dev.jellyboost.core.common.discover.DiscoverRequest
import dev.jellyboost.core.common.discover.DiscoverRequestState
import dev.jellyboost.core.common.discover.DiscoverRow
import dev.jellyboost.core.common.discover.DiscoverRowKind
import dev.jellyboost.core.common.discover.DiscoverSeason
import dev.jellyboost.core.common.discover.DiscoverStatus
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Nested
import org.junit.jupiter.api.Test
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.util.Locale

/** The web's `units.test.ts`, `status.test.ts` and `format.ts` rules, case for case where the web has one. */
class DiscoverFormatTest {
    private val now = Instant.parse("2026-12-14T13:52:00Z")
    private val format = DiscoverFormat(EnglishStrings, Locale.US, UtcDates) { now }

    /** Intl and the JDK separate the number and the unit with a no-break space in some languages. */
    private fun plain(s: String) = s.replace(' ', ' ').replace(' ', ' ')

    @Suppress("LongParameterList")
    private fun entry(
        status: String = "downloading",
        progress: Float = 0.42f,
        size: Long = 2_800_000_000,
        sizeLeft: Long = 1_600_000_000,
        eta: Instant? = null,
        seasons: List<Int> = emptyList(),
        episodes: Int = 0,
        title: String? = "Quiet Orchard S02",
    ) = DiscoverDownloadEntry(title, status, progress, size, sizeLeft, eta, seasons, episodes)

    @Nested
    inner class Bytes {
        @Test
        fun `uses decimal units in English`() {
            plain(formatBytes(1_800_000_000, Locale.US)) shouldBe "1.8 GB"
            plain(formatBytes(12_345_000_000, Locale.US)) shouldBe "12 GB"
            plain(formatBytes(2_500_000_000_000, Locale.US)) shouldBe "2.5 TB"
            // Intl says "512 byte"; the JDK has no unit names, so bytes take their symbol like the other units.
            plain(formatBytes(512, Locale.US)) shouldBe "512 B"
        }

        @Test
        fun `uses the French units in French`() {
            plain(formatBytes(1_800_000_000, Locale.FRENCH)) shouldBe "1,8 Go"
            plain(formatBytes(4_200_000_000, Locale.FRANCE)) shouldBe "4,2 Go"
            plain(formatBytes(950_000_000, Locale.FRENCH)) shouldBe "950 Mo"
            plain(formatBytes(512, Locale.FRENCH)) shouldBe "512 o"
        }

        @Test
        fun `follows other languages too`() {
            plain(formatBytes(1_800_000_000, Locale.GERMAN)) shouldBe "1,8 GB"
        }

        @Test
        fun `never goes negative`() {
            plain(formatBytes(-5, Locale.US)) shouldBe "0 B"
        }
    }

    @Nested
    inner class Percent {
        @Test
        fun floors() {
            formatPercent(0.999f, Locale.US) shouldBe "99%"
            formatPercent(1f, Locale.US) shouldBe "100%"
            plain(formatPercent(0.425f, Locale.FRENCH)) shouldBe "42 %"
            formatPercent(0.29f, Locale.US) shouldBe "29%"
        }

        @Test
        fun `keeps the progress in 0 to 1`() {
            formatPercent(3f, Locale.US) shouldBe "100%"
            formatPercent(-1f, Locale.US) shouldBe "0%"
            formatPercent(Float.NaN, Locale.US) shouldBe "0%"
        }
    }

    @Nested
    inner class Seasons {
        @Test
        fun `says one or two seasons as they are`() {
            seasonSpan(emptyList()).shouldBeNull()
            seasonSpan(listOf(3)) shouldBe SeasonSpan.One(3)
            seasonSpan(listOf(3, 2)) shouldBe SeasonSpan.Pair(2, 3)
            format.seasons(listOf(3)) shouldBe "Season 3"
            format.seasons(listOf(3, 2)) shouldBe "Season 2 and season 3"
            format.seasons(emptyList()) shouldBe ""
        }

        @Test
        fun `folds a run of seasons into a range`() {
            seasonSpan(listOf(5, 3, 4, 12, 6, 7, 8, 9, 10, 11)) shouldBe SeasonSpan.Range(3, 12)
            format.seasons(listOf(5, 3, 4, 12, 6, 7, 8, 9, 10, 11)) shouldBe "Seasons 3 to 12"
        }

        @Test
        fun `lists seasons with gaps, once each`() {
            seasonSpan(listOf(5, 1, 3, 3)) shouldBe SeasonSpan.List(listOf(1, 3), 5)
            format.seasons(listOf(5, 1, 3, 3)) shouldBe "Seasons 1, 3 and 5"
        }
    }

    @Nested
    inner class Downloads {
        @Test
        fun `estimates minutes, hours and days left, around a time`() {
            format.eta(now + Duration.ofMinutes(12)) shouldBe "12 min left, around 14:04"
            format.eta(now + Duration.ofMinutes(65)) shouldBe "1 h 05 left, around 14:57"
            // Not today: a short weekday comes with the time.
            format.eta(now + Duration.ofHours(50)) shouldBe "2 days left, around Wed 15:52"
            format.eta(now + Duration.ofHours(30)) shouldBe "30 h 00 left, around Tue 19:52"
        }

        @Test
        fun `says almost done once the estimate is past, and nothing without one`() {
            format.eta(now - Duration.ofMinutes(3)) shouldBe "almost done"
            format.eta(null).shouldBeNull()
        }

        @Test
        fun `names every status and shows an unknown one as it comes`() {
            listOf("downloading", "paused", "queued", "delay", "completed", "warning", "failed", "moving")
                .map(format::downloadStatus) shouldBe
                listOf("Downloading", "Paused", "Queued", "Queued", "Importing", "Stalled", "Failed", "moving")
        }

        @Test
        fun `the head floors the percent and the details give sizes and the estimate`() {
            val downloading = entry(progress = 0.429f, eta = now + Duration.ofMinutes(12))
            format.downloadHead(downloading) shouldBe "Downloading · 42%"
            plain(format.downloadDetails(downloading)) shouldBe "1.2 GB of 2.8 GB · 12 min left, around 14:04"
            format.downloadDetails(entry(size = 0, sizeLeft = 0)) shouldBe ""
        }

        @Test
        fun `a waiting download says so alone on a card`() {
            format.downloadLabel(entry(status = "queued")) shouldBe "Queued"
            format.downloadLabel(entry(status = "paused")) shouldBe "Paused"
            format.downloadLabel(entry()) shouldBe "Downloading · 42%"
        }

        @Test
        fun `an entry is named by its seasons and episodes, else its release`() {
            format.downloadEntryName(entry(seasons = listOf(2, 3), episodes = 12)) shouldBe
                "Season 2, Season 3 · 12 episodes"
            format.downloadEntryName(entry(seasons = listOf(4), episodes = 1)) shouldBe "Season 4 · 1 episode"
            format.downloadEntryName(entry(seasons = listOf(4))) shouldBe "Season 4"
            format.downloadEntryName(entry()) shouldBe "Quiet Orchard S02"
        }
    }

    @Nested
    inner class Lines {
        private val item =
            DiscoverItem(tmdbId = 1, mediaType = DiscoverMediaType.MOVIE, title = "Paper Harbour", year = 2024)

        @Test
        fun `a card's subtitle prefers the download, then the request, then the recommendation, else year and type`() {
            val download = DiscoverDownload(entry(), emptyList())
            val request = DiscoverRequest(DiscoverRequestState.NOT_FOUND, null, null, listOf(2, 3))
            format.cardSubtitle(item.copy(download = download, request = request)) shouldBe "Downloading · 42%"
            format.cardSubtitle(item.copy(request = request, because = "Aftersun")) shouldBe
                "Season 2 and season 3 · Not found yet"
            format.cardSubtitle(item.copy(because = "Aftersun")) shouldBe "Like Aftersun"
            format.cardSubtitle(item.copy(because = "Paterson", becauseFavorite = true)) shouldBe "Liked: Paterson"
            format.cardSubtitle(item) shouldBe "2024 · Movie"
            format.cardSubtitle(item.copy(year = null, mediaType = DiscoverMediaType.TV)) shouldBe "Series"
        }

        @Test
        fun `a card is spoken as title, subtitle`() {
            format.cardLabel(item) shouldBe "Paper Harbour, 2024 · Movie"
        }

        @Test
        fun `a card says what its badge and rank show`() {
            format.cardLabel(item.copy(status = DiscoverStatus.AVAILABLE)) shouldBe
                "Paper Harbour, 2024 · Movie, In your library"
            format.cardLabel(item.copy(status = DiscoverStatus.PARTIAL)) shouldBe
                "Paper Harbour, 2024 · Movie, Partly in your library"
            // The 60 s local override: requested, with no request object yet.
            format.cardLabel(item.copy(status = DiscoverStatus.REQUESTED)) shouldBe
                "Paper Harbour, 2024 · Movie, Requested"
            format.cardLabel(item.copy(rank = 3)) shouldBe "Number 3 in the Top 10, Paper Harbour, 2024 · Movie"
            val download = DiscoverDownload(entry(), emptyList())
            format.cardLabel(item.copy(status = DiscoverStatus.REQUESTED, download = download)) shouldBe
                "Paper Harbour, Downloading · 42%"
        }

        @Test
        fun `a request says who asked and when`() {
            val at = Instant.parse("2026-12-02T09:00:00Z")
            format.requestedBy(DiscoverRequest(DiscoverRequestState.SEARCHING, at, "Alex", emptyList())) shouldBe
                "Requested by Alex on December 2"
            format.requestedBy(DiscoverRequest(DiscoverRequestState.SEARCHING, at, null, emptyList())) shouldBe
                "Requested on December 2"
            format
                .requestedBy(
                    DiscoverRequest(DiscoverRequestState.SEARCHING, null, "Alex", emptyList()),
                ).shouldBeNull()
            format.request(DiscoverRequest(DiscoverRequestState.UNRELEASED, null, null, emptyList())) shouldBe
                "Not released yet"
        }

        @Test
        fun `row titles name the service, and a Top 10 its week`() {
            val row = DiscoverRow("top10-8-all", DiscoverRowKind.TOP10, 8, "Streamer One", null)
            format.rowTitle(row) shouldBe "Top 10 on Streamer One"
            format.rowTitle(row.copy(kind = DiscoverRowKind.NEW)) shouldBe "New on Streamer One"
            format.rowTitle(row.copy(kind = DiscoverRowKind.RECENT)) shouldBe "Just added to Streamer One"
            format.rowTitle(row.copy(kind = DiscoverRowKind.POPULAR)) shouldBe "Popular on Streamer One"
            format.weekOf(LocalDate.of(2026, 12, 8)) shouldBe "Week of December 8"
        }

        @Test
        fun `the sheet's facts give seasons for a series and minutes for a movie`() {
            format.facts(
                item.copy(mediaType = DiscoverMediaType.TV, year = 2017),
                seasonCount = 4,
                runtime = null,
            ) shouldBe
                "2017 · Series · 4 seasons"
            format.facts(item.copy(mediaType = DiscoverMediaType.TV), seasonCount = 1, runtime = 50) shouldBe
                "2024 · Series · 1 season"
            format.facts(item.copy(year = 2020), seasonCount = 0, runtime = 112) shouldBe "2020 · Movie · 112 min"
        }

        @Test
        fun `a season's hint gives its episodes and its state, or its download`() {
            val season = DiscoverSeason(3, null, 6, DiscoverStatus.PARTIAL)
            format.seasonHint(season, emptyList()) shouldBe "6 episodes · Partly in your library"
            format.seasonHint(season.copy(status = DiscoverStatus.MISSING), emptyList()) shouldBe "6 episodes"
            format.seasonHint(season, listOf(entry(seasons = listOf(3)))) shouldBe "6 episodes · Downloading 42%"
            format.seasonName(season) shouldBe "Season 3"
            format.seasonName(season.copy(name = "Specials and more")) shouldBe "Specials and more"
        }
    }
}
