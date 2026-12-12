package dev.jellyboost.core.database.dao

import androidx.room.Dao
import androidx.room.Query
import androidx.room.Upsert
import dev.jellyboost.core.database.entities.UserEntity
import kotlinx.coroutines.flow.Flow
import java.time.Instant
import java.util.UUID

/** Never stores access tokens — see [UserEntity]. */
@Dao
interface UserDao {
    @Upsert
    suspend fun upsertUser(user: UserEntity)

    @Query("SELECT * FROM users WHERE id = :id")
    suspend fun getUser(id: UUID): UserEntity?

    @Query("SELECT * FROM users WHERE serverId = :serverId")
    suspend fun getUsersForServer(serverId: UUID): List<UserEntity>

    @Query("DELETE FROM users WHERE id = :id")
    suspend fun deleteUser(id: UUID)

    /** Every account that has signed in on this device, on every server. */
    @Query("SELECT * FROM users ORDER BY lastUsedAt DESC, name COLLATE NOCASE ASC")
    fun observeUsers(): Flow<List<UserEntity>>

    @Query("UPDATE users SET lastUsedAt = :at WHERE id = :id")
    suspend fun markUsed(
        id: UUID,
        at: Instant,
    )

    @Query("DELETE FROM users WHERE serverId = :serverId")
    suspend fun deleteUsersOf(serverId: UUID)
}
