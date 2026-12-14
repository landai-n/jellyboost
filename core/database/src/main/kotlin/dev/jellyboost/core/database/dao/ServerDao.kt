package dev.jellyboost.core.database.dao

import androidx.room.Dao
import androidx.room.Query
import androidx.room.Upsert
import dev.jellyboost.core.database.entities.ServerAddressEntity
import dev.jellyboost.core.database.entities.ServerEntity
import kotlinx.coroutines.flow.Flow
import java.util.UUID

/** A constant rather than an inline string so the JVM test runs the very same SQL against a real SQLite. */
internal object ServerSql {
    const val UPDATE_VERSION =
        "UPDATE servers SET version = :version WHERE id = :id AND (version IS NULL OR version != :version)"
}

@Dao
interface ServerDao {
    @Upsert
    suspend fun upsertServer(server: ServerEntity)

    @Query("SELECT * FROM servers WHERE id = :id")
    suspend fun getServer(id: UUID): ServerEntity?

    /** Guarded in SQL rather than read-then-written: `0` rows changed when the stored version is already current. */
    @Query(ServerSql.UPDATE_VERSION)
    suspend fun updateVersion(
        id: UUID,
        version: String,
    ): Int

    @Query("SELECT * FROM servers ORDER BY name COLLATE NOCASE ASC")
    suspend fun getServers(): List<ServerEntity>

    @Query("SELECT * FROM servers ORDER BY name COLLATE NOCASE ASC")
    fun observeServers(): Flow<List<ServerEntity>>

    @Query("SELECT * FROM server_addresses ORDER BY id DESC")
    fun observeAddresses(): Flow<List<ServerAddressEntity>>

    @Upsert
    suspend fun upsertAddresses(addresses: List<ServerAddressEntity>)

    @Query("SELECT * FROM server_addresses WHERE serverId = :serverId")
    suspend fun getAddresses(serverId: UUID): List<ServerAddressEntity>

    /** Its address and user rows go with it, through the `CASCADE` foreign keys. */
    @Query("DELETE FROM servers WHERE id = :id")
    suspend fun deleteServer(id: UUID)
}
