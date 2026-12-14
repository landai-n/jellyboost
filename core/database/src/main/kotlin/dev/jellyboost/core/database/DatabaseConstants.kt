package dev.jellyboost.core.database

object DatabaseConstants {
    const val DATABASE_NAME = "jellyboost.db"

    const val DATABASE_VERSION = 21

    /**
     * The SQL default of every `serverId` column added in v14, and of `library_views.userId`: a row written
     * before the column existed belongs to nobody yet. `ServerScopeDao.claimLegacyRows` re-homes such rows
     * the first time a session is established; until then they match no real server, so nothing drains,
     * refreshes or fetches them against the wrong one.
     */
    const val LEGACY_OWNER = "00000000-0000-0000-0000-000000000000"
}
