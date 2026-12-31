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

@Dao
interface IrohRecordsDao {
    @Query(
        "SELECT * FROM iroh_operations WHERE roomId = :roomId " +
            "ORDER BY domain COLLATE BINARY, operationId COLLATE BINARY",
    )
    suspend fun irohOperations(roomId: String): List<IrohOperationEntity>

    @Query(
        "SELECT * FROM iroh_operations WHERE roomId = :roomId " +
            "ORDER BY domain COLLATE BINARY, operationId COLLATE BINARY LIMIT :limit",
    )
    suspend fun irohOperationsCapped(roomId: String, limit: Int): List<IrohOperationEntity>

    @Query("SELECT COUNT(*) FROM iroh_operations WHERE roomId = :roomId")
    suspend fun irohOperationCount(roomId: String): Int

    @Query(
        "SELECT * FROM iroh_operations WHERE roomId = :roomId AND domain = :domain " +
            "AND operationId = :operationId",
    )
    suspend fun irohOperation(
        roomId: String,
        domain: String,
        operationId: String,
    ): IrohOperationEntity?

    @Query(
        "SELECT COUNT(*) FROM iroh_operations " +
            "WHERE roomId = :roomId AND domain = 'genesis' AND operationId = 'genesis'",
    )
    suspend fun hasIrohGenesis(roomId: String): Int

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertIrohOperations(operations: List<IrohOperationEntity>): List<Long>

    @Query("DELETE FROM iroh_operations")
    suspend fun deleteAllIrohOperations()

    @Insert
    suspend fun insertNewIrohOperations(operations: List<IrohOperationEntity>)
}

@Dao
interface IrohTaskPlanRecordsDao {
    @Query(
        "SELECT * FROM iroh_operations WHERE roomId = :roomId AND domain = :domain " +
            "ORDER BY operationId COLLATE BINARY",
    )
    suspend fun irohOperationsByDomain(roomId: String, domain: String): List<IrohOperationEntity>
}

@Dao
interface IrohInventoryDao {
    @Query(
        "SELECT * FROM iroh_operations WHERE roomId = :roomId AND " +
            "(:includeTaskPlans = 1 OR domain != 'taskPlan') AND " +
            "(:afterDomain IS NULL OR domain > :afterDomain COLLATE BINARY OR " +
            "(domain = :afterDomain AND operationId > :afterId COLLATE BINARY)) " +
            "ORDER BY domain COLLATE BINARY, operationId COLLATE BINARY LIMIT :limit",
    )
    suspend fun irohOperationPage(
        roomId: String,
        afterDomain: String?,
        afterId: String?,
        limit: Int,
        includeTaskPlans: Int = 1,
    ): List<IrohOperationEntity>
}

@Dao
interface IrohConflictsDao {
    @Query("SELECT * FROM iroh_conflicts WHERE roomId = :roomId")
    suspend fun irohConflict(roomId: String): IrohConflictEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertIrohConflict(conflict: IrohConflictEntity)

    @Query("DELETE FROM iroh_conflicts WHERE roomId = :roomId")
    suspend fun deleteIrohConflict(roomId: String)

    @Query("DELETE FROM iroh_conflicts")
    suspend fun deleteAllIrohConflicts()
}

data class IrohClockRow(
    val hlcWallMs: Long,
    val hlcCounter: Long,
)

@Dao
interface IrohRoomCheckpointsDao {
    @Query("SELECT * FROM iroh_room_checkpoints WHERE roomId = :roomId")
    suspend fun irohRoomCheckpoint(roomId: String): IrohRoomCheckpointEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertIrohRoomCheckpoint(checkpoint: IrohRoomCheckpointEntity)

    @Query("DELETE FROM iroh_room_checkpoints WHERE roomId = :roomId")
    suspend fun deleteIrohRoomCheckpoint(roomId: String)

    @Query("DELETE FROM iroh_room_checkpoints")
    suspend fun deleteAllIrohRoomCheckpoints()

    @Query(
        "SELECT * FROM iroh_operations WHERE roomId = :roomId AND domain NOT IN ('genesis', 'taskPlan') AND (" +
            ":hasCursor = 0 " +
            "OR hlcWallMs > :afterWallMs " +
            "OR (hlcWallMs = :afterWallMs AND hlcCounter > :afterCounter) " +
            "OR (hlcWallMs = :afterWallMs AND hlcCounter = :afterCounter AND originDeviceId > :afterDeviceId COLLATE BINARY) " +
            "OR (hlcWallMs = :afterWallMs AND hlcCounter = :afterCounter AND originDeviceId = :afterDeviceId COLLATE BINARY " +
            "AND operationId > :afterOperationId COLLATE BINARY) " +
            "OR (hlcWallMs = :afterWallMs AND hlcCounter = :afterCounter AND originDeviceId = :afterDeviceId COLLATE BINARY " +
            "AND operationId = :afterOperationId COLLATE BINARY AND domain > :afterDomain COLLATE BINARY)" +
            ") ORDER BY hlcWallMs, hlcCounter, originDeviceId COLLATE BINARY, " +
            "operationId COLLATE BINARY, domain COLLATE BINARY LIMIT :limit",
    )
    suspend fun irohCanonicalPage(
        roomId: String,
        hasCursor: Int,
        afterWallMs: Long,
        afterCounter: Long,
        afterDeviceId: String,
        afterOperationId: String,
        afterDomain: String,
        limit: Int,
    ): List<IrohOperationEntity>

    @Query(
        "SELECT * FROM iroh_operations WHERE roomId = :roomId AND domain NOT IN ('genesis', 'taskPlan') AND (" +
            "hlcWallMs > :frontierWallMs " +
            "OR (hlcWallMs = :frontierWallMs AND hlcCounter > :frontierCounter) " +
            "OR (hlcWallMs = :frontierWallMs AND hlcCounter = :frontierCounter AND originDeviceId > :frontierDeviceId COLLATE BINARY) " +
            "OR (hlcWallMs = :frontierWallMs AND hlcCounter = :frontierCounter AND originDeviceId = :frontierDeviceId COLLATE BINARY " +
            "AND operationId > :frontierOperationId COLLATE BINARY)" +
            ") ORDER BY hlcWallMs, hlcCounter, originDeviceId COLLATE BINARY, " +
            "operationId COLLATE BINARY, domain COLLATE BINARY LIMIT :limit",
    )
    suspend fun irohCanonicalTailPage(
        roomId: String,
        frontierWallMs: Long,
        frontierCounter: Long,
        frontierDeviceId: String,
        frontierOperationId: String,
        limit: Int,
    ): List<IrohOperationEntity>

    @Query(
        "SELECT COUNT(*) FROM iroh_operations WHERE roomId = :roomId AND domain NOT IN ('genesis', 'taskPlan') AND (" +
            "hlcWallMs > :frontierWallMs " +
            "OR (hlcWallMs = :frontierWallMs AND hlcCounter > :frontierCounter) " +
            "OR (hlcWallMs = :frontierWallMs AND hlcCounter = :frontierCounter AND originDeviceId > :frontierDeviceId COLLATE BINARY) " +
            "OR (hlcWallMs = :frontierWallMs AND hlcCounter = :frontierCounter AND originDeviceId = :frontierDeviceId COLLATE BINARY " +
            "AND operationId > :frontierOperationId COLLATE BINARY)" +
            ")",
    )
    suspend fun irohCanonicalTailCount(
        roomId: String,
        frontierWallMs: Long,
        frontierCounter: Long,
        frontierDeviceId: String,
        frontierOperationId: String,
    ): Int

    @Query(
        "SELECT hlcWallMs, hlcCounter FROM iroh_operations WHERE roomId = :roomId AND domain != 'taskPlan' " +
            "ORDER BY hlcWallMs DESC, hlcCounter DESC LIMIT 1",
    )
    suspend fun irohMaxClock(roomId: String): IrohClockRow?

    @Query(
        "SELECT MAX(deviceSequence) FROM iroh_operations " +
            "WHERE roomId = :roomId AND originDeviceId = :deviceId",
    )
    suspend fun irohMaxDeviceSequence(roomId: String, deviceId: String): Long?

    @Query(
        "SELECT COUNT(*) FROM iroh_operations " +
            "WHERE roomId = :roomId AND originDeviceId = :deviceId AND deviceSequence = :deviceSequence",
    )
    suspend fun hasIrohDeviceSequence(roomId: String, deviceId: String, deviceSequence: Long): Int
}
