package dev.jellyboost.data

import dev.jellyboost.core.common.getOrNull
import dev.jellyboost.core.common.model.DownloadFileType
import dev.jellyboost.core.common.model.DownloadStatus
import dev.jellyboost.core.common.model.ItemQuery
import dev.jellyboost.core.common.model.ItemType
import dev.jellyboost.core.database.dao.ItemDao
import dev.jellyboost.core.database.dao.LibraryViewDao
import dev.jellyboost.core.database.dao.UserDataDao
import dev.jellyboost.core.database.entities.DownloadFileEntity
import dev.jellyboost.core.database.entities.ItemSource
import dev.jellyboost.core.network.SessionRepository
import dev.jellyboost.core.network.model.SessionState
import dev.jellyboost.data.cache.ArtworkOrigin
import dev.jellyboost.data.cache.CacheFixtures
import dev.jellyboost.data.cache.CacheFixtures.IDENTITY_A
import dev.jellyboost.data.cache.CacheFixtures.IDENTITY_B
import dev.jellyboost.data.cache.CacheFixtures.SERVER_A
import dev.jellyboost.data.cache.CacheFixtures.SERVER_B
import dev.jellyboost.data.cache.CacheFixtures.entity
import dev.jellyboost.data.cache.CacheFixtures.episodeDto
import dev.jellyboost.data.cache.CacheFixtures.movieDto
import dev.jellyboost.data.cache.CacheFixtures.uuid
import dev.jellyboost.data.cache.ItemEntityMapper
import dev.jellyboost.data.mapper.FakeImageUrlFactory
import dev.jellyboost.data.mapper.ItemMapper
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldStartWith
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.jellyfin.sdk.model.api.BaseItemDto
import org.jellyfin.sdk.model.api.ImageType
import org.jellyfin.sdk.model.api.UserItemDataDto
import org.junit.jupiter.api.Test
import java.util.UUID

/**
 * Another server's downloads read while [SERVER_A] is signed in: that server's rows only, the user data of the
 * account that downloaded each item over its cached blob, its stored artwork, and nothing that needs an account.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class OfflineOwnedByTest {
    private val itemDao = mockk<ItemDao>()
    private val libraryViewDao = mockk<LibraryViewDao>()
    private val userDataDao = mockk<UserDataDao>()
    private val sessionRepository =
        mockk<SessionRepository> {
            every { sessionState } returns
                MutableStateFlow(
                    SessionState.LoggedIn(
                        serverId = IDENTITY_A.serverId,
                        userId = IDENTITY_A.userId,
                        userName = "casey",
                        serverName = "test-server",
                        serverVersion = "10.11.11",
                    ),
                )
        }

    private val origin =
        object : ArtworkOrigin {
            override fun isSignedIn(serverId: UUID): Boolean = serverId == SERVER_A

            override suspend fun storedFiles(serverId: UUID): List<DownloadFileEntity> =
                if (serverId == SERVER_B) listOf(poster(uuid(1))) else emptyList()
        }

    private val repository =
        OfflineJellyfinRepository(
            itemDao = itemDao,
            libraryViewDao = libraryViewDao,
            userDataDao = userDataDao,
            mapper = ItemEntityMapper(ItemMapper(FakeImageUrlFactory()), FakeImageUrlFactory(), origin = origin),
            sessionRepository = sessionRepository,
            ioDispatcher = UnconfinedTestDispatcher(),
        )

    private val owned = OfflineLocalCopies(repository).of(SERVER_B.toString())

    @Test
    fun `an item is read from the owner's row, with its stored artwork and its cached watch state`() =
        runTest {
            coEvery { itemDao.getItem(SERVER_B, uuid(1)) } returns
                entity(movie(uuid(1), "Arrival (B)", played = true), serverId = SERVER_B)
            coEvery { userDataDao.getDownloadOwnersUserData(SERVER_B, listOf(uuid(1))) } returns emptyList()

            val item = owned.getItem(uuid(1).toString()).getOrNull().shouldNotBeNull()

            item.name shouldBe "Arrival (B)"
            item.userData.played shouldBe true
            item.primaryImageUrl.shouldNotBeNull() shouldStartWith "jellyboost-artwork://$SERVER_B/${uuid(1)}/Primary"
            coVerify(exactly = 0) { itemDao.getItem(SERVER_A, any()) }
            coVerify(exactly = 0) { userDataDao.getUserData(any(), any()) }
        }

    @Test
    fun `the downloader's local user data outranks the cached blob`() =
        runTest {
            coEvery { itemDao.getItem(SERVER_B, uuid(1)) } returns
                entity(movie(uuid(1), "Arrival (B)", played = false), serverId = SERVER_B)
            coEvery { userDataDao.getDownloadOwnersUserData(SERVER_B, listOf(uuid(1))) } returns
                listOf(ownerRow(uuid(1), positionTicks = RESUME_TICKS, isFavorite = true))

            val item = owned.getItem(uuid(1).toString()).getOrNull().shouldNotBeNull()

            item.userData.playbackPositionTicks shouldBe RESUME_TICKS
            item.userData.isFavorite shouldBe true
            coVerify(exactly = 0) { userDataDao.getUserData(any(), IDENTITY_A.userId) }
        }

    @Test
    fun `seasons and episodes are the owner's downloaded rows, with their downloader's user data`() =
        runTest {
            coEvery {
                itemDao.episodesOfSeason(SERVER_B, ItemSource.DOWNLOAD, uuid(3), ItemType.EPISODE)
            } returns
                listOf(
                    entity(episode(uuid(2)), serverId = SERVER_B),
                    entity(episode(uuid(5)), serverId = SERVER_B),
                )
            coEvery { userDataDao.getDownloadOwnersUserData(SERVER_B, listOf(uuid(2), uuid(5))) } returns
                listOf(ownerRow(uuid(2), played = true))

            val episodes =
                owned
                    .getEpisodes(uuid(4).toString(), uuid(3).toString())
                    .getOrNull()
                    .shouldNotBeNull()

            episodes.map { it.name to it.userData.played } shouldBe listOf("E2" to true, "E5" to false)
            coVerify(exactly = 0) { userDataDao.getUserDataFor(any(), any()) }
        }

    @Test
    fun `next up for a series is the first episode its downloader has not watched`() =
        runTest {
            coEvery {
                itemDao.episodesOfSeries(SERVER_B, ItemSource.DOWNLOAD, uuid(4), ItemType.EPISODE)
            } returns
                listOf(
                    entity(episode(uuid(2)), serverId = SERVER_B),
                    entity(episode(uuid(5)), serverId = SERVER_B),
                )
            coEvery { userDataDao.getDownloadOwnersUserData(SERVER_B, any()) } returns
                listOf(ownerRow(uuid(2), played = true))

            owned
                .getNextUpForSeries(uuid(4).toString())
                .getOrNull()
                .shouldNotBeNull()
                .id shouldBe uuid(5).toString()
            coVerify(exactly = 0) { itemDao.unwatchedDownloadedEpisodes(any(), any(), any(), any(), any()) }
        }

    @Test
    fun `next up falls back to the cached blob where the downloader left no row`() =
        runTest {
            coEvery {
                itemDao.episodesOfSeries(SERVER_B, ItemSource.DOWNLOAD, uuid(4), ItemType.EPISODE)
            } returns
                listOf(
                    entity(episode(uuid(2), played = true), serverId = SERVER_B),
                    entity(episode(uuid(5)), serverId = SERVER_B),
                )
            coEvery { userDataDao.getDownloadOwnersUserData(SERVER_B, any()) } returns emptyList()

            owned
                .getNextUpForSeries(uuid(4).toString())
                .getOrNull()
                .shouldNotBeNull()
                .id shouldBe uuid(5).toString()
        }

    @Test
    fun `the lists that need an account answer empty without reading anything`() =
        runTest {
            owned
                .getUserViews()
                .getOrNull()
                .shouldNotBeNull()
                .shouldBeEmpty()
            owned
                .getResumeItems()
                .getOrNull()
                .shouldNotBeNull()
                .shouldBeEmpty()
            owned
                .getNextUp()
                .getOrNull()
                .shouldNotBeNull()
                .shouldBeEmpty()
            owned
                .getItems(ItemQuery(limit = 50))
                .getOrNull()
                .shouldNotBeNull()
                .shouldBeEmpty()
            owned
                .getSimilarItems(uuid(1).toString())
                .getOrNull()
                .shouldNotBeNull()
                .shouldBeEmpty()

            coVerify(exactly = 0) { libraryViewDao.getAll(any(), any()) }
            coVerify(exactly = 0) { itemDao.downloadedListKeys(any(), any(), any(), any(), any()) }
            coVerify(exactly = 0) { itemDao.resumeDownloaded(any(), any(), any(), any(), any()) }
        }

    @Test
    fun `an owner id that names no server reads nobody's rows`() =
        runTest {
            coEvery { itemDao.getItem(any(), any()) } returns null

            OfflineLocalCopies(
                repository,
            ).of("not-a-server").getItem(uuid(1).toString()).getOrNull()!!.available shouldBe
                false
            coVerify { itemDao.getItem(UUID(0L, 0L), uuid(1)) }
            coVerify(exactly = 0) { itemDao.getItem(SERVER_A, any()) }
        }

    private fun ownerRow(
        itemId: UUID,
        played: Boolean = false,
        positionTicks: Long = 0L,
        isFavorite: Boolean = false,
    ) = CacheFixtures.userData(
        itemId = itemId,
        played = played,
        positionTicks = positionTicks,
        isFavorite = isFavorite,
        owner = IDENTITY_B,
    )

    private fun movie(
        id: UUID,
        name: String,
        played: Boolean,
    ): BaseItemDto =
        movieDto(id, name).copy(
            imageTags = mapOf(ImageType.PRIMARY to "p"),
            userData = blobUserData(id, played),
        )

    private fun episode(
        id: UUID,
        played: Boolean = false,
    ): BaseItemDto =
        episodeDto(
            id = id,
            name = if (id == uuid(2)) "E2" else "E5",
            seriesId = uuid(4),
            seriesName = "Westworld",
            seasonId = uuid(3),
            seasonNumber = 1,
            episodeNumber = if (id == uuid(2)) 2 else 5,
        ).copy(userData = blobUserData(id, played))

    private fun blobUserData(
        id: UUID,
        played: Boolean,
    ) = UserItemDataDto(
        rating = null,
        playedPercentage = null,
        unplayedItemCount = null,
        playbackPositionTicks = 0L,
        playCount = 0,
        isFavorite = false,
        likes = null,
        lastPlayedDate = null,
        played = played,
        key = id.toString(),
        itemId = id,
    )

    private fun poster(itemId: UUID) =
        DownloadFileEntity(
            itemId = itemId,
            serverId = SERVER_B,
            type = DownloadFileType.IMAGE_PRIMARY,
            fileName = "primary.webp",
            path = "/downloads/primary.webp",
            url = "https://test-server/Items/$itemId/Images/Primary?tag=p",
            status = DownloadStatus.DOWNLOADED,
        )

    private companion object {
        const val RESUME_TICKS = 12_000_000_000L
    }
}
