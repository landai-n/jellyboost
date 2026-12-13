package dev.jellyboost.feature.home

import dev.jellyboost.core.common.AppError
import dev.jellyboost.core.common.AppResult
import dev.jellyboost.core.common.model.ItemType
import dev.jellyboost.core.common.model.JellyfinItem
import dev.jellyboost.core.common.prune.KeepForeverState
import dev.jellyboost.core.common.prune.LeavingKind
import dev.jellyboost.core.common.prune.LeavingNotice
import dev.jellyboost.core.common.prune.LeavingState
import dev.jellyboost.core.common.prune.PruneChange
import dev.jellyboost.core.common.prune.PruneRepository
import dev.jellyboost.core.ui.prune.PruneMessage
import dev.jellyboost.data.JellyfinRepository
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Test

@OptIn(ExperimentalCoroutinesApi::class)
class HomeLeavingTest {
    private val leaving = MutableStateFlow<LeavingState>(LeavingState.Unknown)
    private val prune =
        mockk<PruneRepository>(relaxed = true) {
            every { leaving } returns this@HomeLeavingTest.leaving
        }
    private val repository =
        mockk<JellyfinRepository> {
            coEvery { getItem(MOVIE_ID) } returns
                AppResult.Success(
                    JellyfinItem(
                        id = MOVIE_ID,
                        name = "Paper Harbour",
                        type = ItemType.MOVIE,
                        productionYear = 2021,
                        primaryImageUrl = "http://192.168.1.10:8096/Items/$MOVIE_ID/Images/Primary?tag=t1",
                    ),
                )
            coEvery { getItem(SEASON_ID) } returns
                AppResult.Success(
                    JellyfinItem(
                        id = SEASON_ID,
                        name = "Specials",
                        type = ItemType.SEASON,
                        indexNumber = 0,
                        primaryImageUrl = "http://192.168.1.10:8096/Items/$SERIES_ID/Images/Primary?tag=t2",
                    ),
                )
        }

    private val movie =
        LeavingNotice(
            id = "n-movie",
            kind = LeavingKind.MOVIE,
            itemId = MOVIE_ID,
            seriesId = null,
            title = "Paper Harbour",
            seriesName = null,
            seasonNumber = null,
            pruneAtEpochMillis = 2_000L,
            canKeep = true,
            canKeepForever = true,
        )
    private val season =
        movie.copy(
            id = "n-season",
            kind = LeavingKind.SEASON,
            itemId = SEASON_ID,
            seriesId = SERIES_ID,
            title = "Night Shift S00",
            seriesName = "Night Shift",
            seasonNumber = 0,
            pruneAtEpochMillis = 1_000L,
        )

    private fun TestScope.home() = HomeLeaving(prune, repository, backgroundScope).also { it.start() }

    @Test
    fun `cards follow the notices, with the title's year, artwork and season`() =
        runTest {
            val home = home()
            leaving.value = available(season, movie)
            runCurrent()

            val cards = home.row.value.cards
            cards.map { it.noticeId } shouldContainExactly listOf("n-season", "n-movie")
            cards[0].title shouldBe "Night Shift"
            cards[0].isSeason shouldBe true
            cards[0].seasonNumber shouldBe 0
            cards[0].imageUrl shouldBe "http://192.168.1.10:8096/Items/$SERIES_ID/Images/Primary?tag=t2"
            cards[1].year shouldBe 2021
            cards[1].showKeep shouldBe true
            cards[1].showKeepForever shouldBe true
        }

    @Test
    fun `each title is read once, however often the notices change`() =
        runTest {
            home()
            leaving.value = available(movie)
            runCurrent()
            leaving.value = available(movie, season)
            runCurrent()
            leaving.value = available(movie, season).copy(online = false)
            runCurrent()

            coVerify(exactly = 1) { repository.getItem(MOVIE_ID) }
            coVerify(exactly = 1) { repository.getItem(SEASON_ID) }
        }

    @Test
    fun `an account that may not keep sees the cards without buttons`() =
        runTest {
            val home = home()
            leaving.value = available(movie).copy(canKeep = false)
            runCurrent()

            val card =
                home.row.value.cards
                    .single()
            card.showKeep shouldBe false
            card.showKeepForever shouldBe false
        }

    @Test
    fun `nothing leaving, or the gate not known yet, means no row`() =
        runTest {
            val home = home()
            runCurrent()
            home.row.value.cards
                .shouldBeEmpty()

            leaving.value = available()
            runCurrent()
            home.row.value.cards
                .shouldBeEmpty()
        }

    @Test
    fun `offline the countdown stays and a keep only says why nothing happens`() =
        runTest {
            val home = home()
            leaving.value = available(movie).copy(online = false)
            runCurrent()

            val card =
                home.row.value.cards
                    .single()
            card.online shouldBe false
            home.keep(card)
            runCurrent()

            home.actions.message.value shouldBe PruneMessage.OfflineKeep
            coVerify(exactly = 0) { prune.keep(any()) }
        }

    @Test
    fun `a keep marks the card busy until the server answers`() =
        runTest {
            val gate = CompletableDeferred<AppResult<PruneChange<Unit>>>()
            coEvery { prune.keep("n-movie") } coAnswers { gate.await() }
            val home = home()
            leaving.value = available(movie)
            runCurrent()

            home.keep(
                home.row.value.cards
                    .single(),
            )
            runCurrent()
            home.row.value.cards
                .single()
                .keeping shouldBe true
            home.row.value.cards
                .single()
                .busy shouldBe true

            gate.complete(AppResult.Failure(AppError.Server(statusCode = 409)))
            runCurrent()
            home.row.value.cards
                .single()
                .keeping shouldBe false
            home.actions.message.value shouldBe PruneMessage.NoLongerLeaving
        }

    @Test
    fun `keep forever from a card announces with Undo`() =
        runTest {
            coEvery { prune.setKeepForever(MOVIE_ID, true) } returns
                AppResult.Success(PruneChange(KeepForeverState(MOVIE_ID, true, false, true, true), byThisCall = true))
            val home = home()
            leaving.value = available(movie)
            runCurrent()

            home.keepForever(
                home.row.value.cards
                    .single(),
            )
            runCurrent()

            val message =
                home.actions.message.value
                    .shouldBeInstanceOf<PruneMessage.KeptForever>()
            message.itemId shouldBe MOVIE_ID
            message.undoUntilMillis.shouldNotBeNull()
        }

    @Test
    fun `while a card's keep forever is in flight its Keep it waits too`() =
        runTest {
            val gate = CompletableDeferred<AppResult<PruneChange<KeepForeverState>>>()
            coEvery { prune.setKeepForever(MOVIE_ID, true) } coAnswers { gate.await() }
            val home = home()
            leaving.value = available(movie)
            runCurrent()
            val card =
                home.row.value.cards
                    .single()

            home.keepForever(card)
            runCurrent()
            home.row.value.cards
                .single()
                .busy shouldBe true
            home.keep(card)
            runCurrent()

            coVerify(exactly = 0) { prune.keep(any()) }
            gate.complete(AppResult.Failure(AppError.Network()))
            runCurrent()
            home.row.value.cards
                .single()
                .busy shouldBe false
        }

    @Test
    fun `artwork that failed, or came back as the offline placeholder, is read again on refresh`() =
        runTest {
            coEvery { repository.getItem(MOVIE_ID) } returns AppResult.Failure(AppError.Network())
            coEvery { repository.getItem(SEASON_ID) } returns
                AppResult.Success(
                    JellyfinItem(id = SEASON_ID, name = "Specials", type = ItemType.SEASON, available = false),
                )
            val home = home()
            leaving.value = available(movie, season)
            runCurrent()
            home.row.value.cards
                .map { it.imageUrl } shouldBe listOf(null, null)

            coEvery { repository.getItem(MOVIE_ID) } returns
                AppResult.Success(
                    JellyfinItem(id = MOVIE_ID, name = "Paper Harbour", type = ItemType.MOVIE, primaryImageUrl = "art"),
                )
            home.refresh()
            runCurrent()

            home.row.value.cards
                .first { it.itemId == MOVIE_ID }
                .imageUrl shouldBe "art"
            coVerify(exactly = 2) { repository.getItem(SEASON_ID) }
            coVerify { prune.refreshNotices() }
        }

    @Test
    fun `coming back to Home reads the notices again if they are old`() =
        runTest {
            val home = home()

            home.onStart()

            coVerify { prune.refreshNoticesIfStale() }
        }

    @Test
    fun `a card whose title could not be read still opens it`() =
        runTest {
            coEvery { repository.getItem(SEASON_ID) } returns AppResult.Failure(AppError.Network())
            val home = home()
            leaving.value = available(season)
            runCurrent()

            val item =
                home.itemFor(
                    home.row.value.cards
                        .single(),
                )
            item.id shouldBe SEASON_ID
            item.type shouldBe ItemType.SEASON
        }

    private fun available(vararg notices: LeavingNotice) =
        LeavingState.Available(canKeep = true, notices = notices.toList(), online = true, loaded = true)

    private companion object {
        const val MOVIE_ID = "0000000000000000000000000000b001"
        const val SEASON_ID = "0000000000000000000000000000b002"
        const val SERIES_ID = "0000000000000000000000000000b003"
    }
}
