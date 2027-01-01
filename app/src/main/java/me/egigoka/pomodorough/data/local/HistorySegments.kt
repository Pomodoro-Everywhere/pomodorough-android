package me.egigoka.pomodorough.data.local

import androidx.room.Entity
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import java.io.ByteArrayOutputStream
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream

/**
 * One month of focus history that the server sealed outside the event log snapshot. The body is
 * compressed because Android cannot read a database row larger than 2 MiB.
 */
@Entity(tableName = "event_log_segments")
class HistorySegmentEntity(
    @PrimaryKey val segmentId: String,
    val body: ByteArray,
) {
    fun bodyJson(): String = GZIPInputStream(body.inputStream()).use { it.readBytes() }.decodeToString()

    companion object {
        fun of(segmentId: String, bodyJson: String): HistorySegmentEntity {
            val compressed = ByteArrayOutputStream()
            GZIPOutputStream(compressed).use { it.write(bodyJson.encodeToByteArray()) }
            return HistorySegmentEntity(segmentId, compressed.toByteArray())
        }
    }
}

interface HistorySegmentDao {
    // The reads block because Core calls do. Both run on the workspace dispatcher.
    @Query("SELECT segmentId FROM event_log_segments")
    fun historySegmentIds(): List<String>

    @Query("SELECT * FROM event_log_segments")
    fun historySegments(): List<HistorySegmentEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertHistorySegment(segment: HistorySegmentEntity)

    @Query("DELETE FROM event_log_segments WHERE segmentId IN (:segmentIds)")
    suspend fun deleteHistorySegments(segmentIds: List<String>)

    @Query("DELETE FROM event_log_segments")
    suspend fun deleteAllHistorySegments()
}
