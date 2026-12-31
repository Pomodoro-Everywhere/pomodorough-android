package me.egigoka.pomodorough.data.local

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Update

@Dao
interface ReplicationSettingsDao {
    @Query("SELECT * FROM replication_settings WHERE id = 0")
    suspend fun replicationSettings(): ReplicationSettingsEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertReplicationSettings(settings: ReplicationSettingsEntity)
}

@Dao
interface IrohRoomMetadataDao {
    @Query("SELECT * FROM iroh_rooms ORDER BY roomId")
    suspend fun irohRooms(): List<IrohRoomEntity>

    @Query("SELECT COUNT(*) FROM iroh_rooms")
    suspend fun irohRoomCount(): Int

    @Query("SELECT * FROM iroh_rooms ORDER BY roomId LIMIT :limit")
    suspend fun irohRoomsCapped(limit: Int): List<IrohRoomEntity>

    @Query("SELECT * FROM iroh_rooms WHERE roomId = :roomId")
    suspend fun irohRoom(roomId: String): IrohRoomEntity?

    @Query("SELECT * FROM iroh_rooms WHERE activated = 1 ORDER BY createdAtMs DESC LIMIT 1")
    suspend fun preferredIrohRoom(): IrohRoomEntity?

    @Insert
    suspend fun insertIrohRoom(room: IrohRoomEntity)

    @Update
    suspend fun updateIrohRoom(room: IrohRoomEntity)

    @Query("DELETE FROM iroh_rooms WHERE roomId = :roomId")
    suspend fun deleteIrohRoom(roomId: String)

    @Query("DELETE FROM iroh_rooms")
    suspend fun deleteAllIrohRooms()

    @Query(
        "SELECT * FROM iroh_rooms WHERE NOT EXISTS (" +
            "SELECT 1 FROM iroh_operations WHERE iroh_operations.roomId = iroh_rooms.roomId " +
            "AND domain = 'genesis' AND operationId = 'genesis')",
    )
    suspend fun irohRoomsWithoutGenesis(): List<IrohRoomEntity>
}

@Dao
interface IrohPeersDao {
    @Query("SELECT * FROM iroh_peers WHERE roomId = :roomId ORDER BY endpointId")
    suspend fun irohPeers(roomId: String): List<IrohPeerEntity>

    @Query("SELECT * FROM iroh_peers WHERE roomId = :roomId ORDER BY endpointId LIMIT :limit")
    suspend fun irohPeersCapped(roomId: String, limit: Int): List<IrohPeerEntity>

    @Query("SELECT COUNT(*) FROM iroh_peers WHERE roomId = :roomId")
    suspend fun irohPeerCount(roomId: String): Int

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertIrohPeer(peer: IrohPeerEntity)

    @Query("DELETE FROM iroh_peers")
    suspend fun deleteAllIrohPeers()
}

/**
 * What is left of the records that rooms synced before they had an event log. The records are not
 * read any more: they only tell that this device had the state of the room.
 */
@Dao
interface IrohRecordsDao {
    @Query(
        "SELECT COUNT(*) FROM iroh_operations " +
            "WHERE roomId = :roomId AND domain = 'genesis' AND operationId = 'genesis'",
    )
    suspend fun hasIrohGenesis(roomId: String): Int

    @Query("DELETE FROM iroh_operations")
    suspend fun deleteAllIrohOperations()

    @Query("DELETE FROM iroh_conflicts")
    suspend fun deleteAllIrohConflicts()

    @Query("DELETE FROM iroh_room_checkpoints")
    suspend fun deleteAllIrohRoomCheckpoints()
}
