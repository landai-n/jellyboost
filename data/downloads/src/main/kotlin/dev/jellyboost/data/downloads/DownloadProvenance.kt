package dev.jellyboost.data.downloads

import dev.jellyboost.core.common.di.IoDispatcher
import dev.jellyboost.core.database.dao.DownloadDao
import dev.jellyboost.core.database.dao.ServerDao
import dev.jellyboost.core.network.SessionRepository
import dev.jellyboost.core.network.model.identity
import dev.jellyboost.data.downloads.model.DownloadItem
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Which server each Downloads-tab row belongs to, as the row needs it: whether it is the signed-in one,
 * and the name to show when it is not.
 *
 * @property activeServerId `null` while signed out — then every row is foreign.
 * @property names every known server's name by id; a server forgotten while its downloads remain keeps
 *   its row for exactly this.
 * @property labelled `true` only when downloads from more than one server exist: a single-server device
 *   never sees a provenance label.
 */
data class DownloadServers(
    val activeServerId: String? = null,
    val names: Map<String, String> = emptyMap(),
    val labelled: Boolean = false,
) {
    fun isForeign(serverId: String): Boolean = serverId != activeServerId

    fun nameOf(serverId: String): String? = names[serverId]

    /** Stamps [DownloadItem.foreign] and, where the tab shows one, [DownloadItem.serverName]. */
    fun annotate(items: List<DownloadItem>): List<DownloadItem> =
        items.map { item ->
            val foreign = isForeign(item.serverId)
            if (!foreign && !labelled) {
                item
            } else {
                item.copy(foreign = foreign, serverName = nameOf(item.serverId))
            }
        }
}

@Singleton
class DownloadProvenanceRepository
    @Inject
    constructor(
        private val downloadDao: DownloadDao,
        private val serverDao: ServerDao,
        private val sessionRepository: SessionRepository,
        @IoDispatcher private val ioDispatcher: CoroutineDispatcher,
    ) {
        fun observe(): Flow<DownloadServers> =
            combine(
                sessionRepository.sessionState.map { it.identity?.serverId?.toString() }.distinctUntilChanged(),
                serverDao.observeServers().map { servers -> servers.associate { it.id.toString() to it.name } },
                downloadDao.observeServerCount(),
            ) { active, names, serverCount ->
                DownloadServers(activeServerId = active, names = names, labelled = serverCount > 1)
            }.distinctUntilChanged()
                .flowOn(ioDispatcher)
    }
