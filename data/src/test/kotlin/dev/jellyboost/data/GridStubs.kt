package dev.jellyboost.data

import dev.jellyboost.core.common.model.ItemType
import dev.jellyboost.core.database.dao.ItemDao
import dev.jellyboost.core.database.entities.DownloadedItemKey
import dev.jellyboost.core.database.entities.ItemEntity
import dev.jellyboost.core.database.entities.ItemSource
import dev.jellyboost.data.cache.CacheFixtures
import io.mockk.coEvery
import java.util.UUID

internal class GridStubs(
    val types: MutableList<List<ItemType>> = mutableListOf(),
    val descending: MutableList<Boolean> = mutableListOf(),
)

/**
 * Keys are answered **in the order given**, never re-sorted: ordering is the statement's job, and a
 * fake re-implementing `COLLATE NOCASE` would only pin itself.
 *
 * @param played watched ids; everything else is unwatched, as the query's `LEFT JOIN`/`COALESCE`
 *   produces for an item with no `user_data` row.
 * @param readIds collects the id lists the page read asked for.
 * @param serverId the only server the stubs answer for; a read scoped to another finds nothing stubbed.
 */
@Suppress("LongParameterList") // Every parameter past the first two is a defaulted knob of the stub.
internal fun stubGrid(
    itemDao: ItemDao,
    rows: List<ItemEntity>,
    played: Set<UUID> = emptySet(),
    favorites: Set<UUID> = emptySet(),
    readIds: MutableList<List<UUID>> = mutableListOf(),
    serverId: UUID = CacheFixtures.SERVER_A,
): GridStubs {
    val stubs = GridStubs()
    coEvery {
        itemDao.downloadedListKeys(
            serverId = serverId,
            source = ItemSource.DOWNLOAD,
            types = capture(stubs.types),
            userId = any(),
            descending = capture(stubs.descending),
        )
    } returns
        rows.map { row ->
            DownloadedItemKey(
                id = row.id,
                genres = row.genres,
                productionYear = row.productionYear,
                officialRating = row.officialRating,
                played = row.id in played,
                isFavorite = row.id in favorites,
            )
        }
    coEvery { itemDao.getItems(serverId, any()) } answers {
        val ids = secondArg<List<UUID>>()
        readIds += ids
        rows.filter { it.id in ids.toSet() }
    }
    return stubs
}
