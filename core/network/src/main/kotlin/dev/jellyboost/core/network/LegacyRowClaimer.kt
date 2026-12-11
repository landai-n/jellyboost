package dev.jellyboost.core.network

import dev.jellyboost.core.common.AppResult
import dev.jellyboost.core.database.dao.ServerScopeDao
import dev.jellyboost.core.network.model.SessionIdentity
import timber.log.Timber
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Hands the rows written before the schema recorded a server to the identity that is being established —
 * see [ServerScopeDao.claimLegacyRows] for which rows go where.
 *
 * Called by both ways a session comes to exist (a restore, a sign-in) **before** the session is published,
 * so no reader ever scopes a query to an identity whose rows are still unclaimed.
 */
@Singleton
internal class LegacyRowClaimer
    @Inject
    constructor(
        private val serverScopeDao: ServerScopeDao,
    ) {
        /**
         * A storage failure here is transient by nature and costs nothing permanent: unclaimed rows match no
         * server, so they are held — not drained, fetched or deleted — until the next session establishment
         * runs this again. The session itself must still come up.
         */
        suspend fun claimFor(identity: SessionIdentity) {
            val claimed = storageCall { serverScopeDao.claimLegacyRows(identity.serverId, identity.userId) }
            if (claimed is AppResult.Failure) {
                Timber.e(
                    "Could not attribute pre-existing rows to this session; retrying next start: %s",
                    claimed.error,
                )
            }
        }
    }
