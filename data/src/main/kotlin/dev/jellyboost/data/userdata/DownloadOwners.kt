package dev.jellyboost.data.userdata

import dev.jellyboost.core.database.dao.DownloadDao
import dev.jellyboost.core.database.dao.ItemDao
import dev.jellyboost.core.database.entities.UserDataEntity
import dev.jellyboost.core.network.model.SessionIdentity
import dev.jellyboost.data.cache.ItemEntityMapper
import java.time.Instant
import java.util.UUID
import javax.inject.Inject

/** Who a download on this device belongs to, read from its own row: never from the session. */
internal class DownloadOwners
    @Inject
    constructor(
        private val downloadDao: DownloadDao,
        private val itemDao: ItemDao,
        private val mapper: ItemEntityMapper,
    ) {
        /** The account that downloaded [itemId] from [serverId]; `null` when this device holds no such download. */
        suspend fun ownerOf(
            serverId: UUID,
            itemId: UUID,
        ): SessionIdentity? = downloadDao.get(serverId, itemId)?.let { SessionIdentity(it.serverId, it.userId) }

        /** The watch state [owner]'s server last gave for [itemId], from the cached item; `null` when uncached. */
        suspend fun cachedRow(
            owner: SessionIdentity,
            itemId: UUID,
            at: Instant,
        ): UserDataEntity? =
            itemDao
                .getItem(owner.serverId, itemId)
                ?.let(mapper::toDtoOrNull)
                ?.userData
                ?.toEntity(itemId = itemId, serverId = owner.serverId, userId = owner.userId, adoptedAt = at)
    }
