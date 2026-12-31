package me.egigoka.pomodorough.data.iroh

import android.app.Application
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import java.io.File
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import me.egigoka.pomodorough.data.local.IrohOperationEntity
import me.egigoka.pomodorough.data.local.LocalWorkspaceSnapshot
import me.egigoka.pomodorough.data.local.PomodoroughDatabase
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Version 18 databases get the room checkpoint table, and a deleted room takes its rows along. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class R55AV26RoomCheckpointTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val databases = mutableListOf<PomodoroughDatabase>()

    @After
    fun tearDown() {
        databases.forEach { runCatching { it.close() } }
        databases.clear()
    }

    @Test
    fun version18DatabaseMigratesTo19WithRoomCheckpointTableAndCascadeDelete() = runBlocking<Unit> {
        val dbName = "pomodorough.db"
        createVersion18Database(dbName)
        val database = PomodoroughDatabase.create(context).also(databases::add)
        val dao = database.timerDao()

        assertEquals(1, dao.irohRoomCount())
        assertEquals(1, database.rowCount("iroh_operations"))
        assertEquals(0, database.rowCount("iroh_room_checkpoints"))

        database.openHelper.writableDatabase.execSQL(
            "INSERT INTO iroh_room_checkpoints VALUES " +
                "('room-v18', '{}', 1000, 0, 'dev-1', 'op-1', NULL, '[]', '[]', '[]', 1, 'digest', NULL, 0)",
        )
        assertEquals(1, database.rowCount("iroh_room_checkpoints"))

        dao.deleteIrohRoom("room-v18")
        assertEquals("FK cascade must remove room checkpoint", 0, database.rowCount("iroh_room_checkpoints"))
    }

    private fun createVersion18Database(name: String) {
        val path = context.getDatabasePath(name).apply { parentFile?.mkdirs(); delete() }
        val schema = Json.parseToJsonElement(File(SCHEMA_18_PATH).readText()).jsonObject.getValue("database").jsonObject
        SQLiteDatabase.openOrCreateDatabase(path, null).use { db ->
            for (entity in schema.getValue("entities").jsonArray.map { it.jsonObject }) {
                val table = entity.getValue("tableName").jsonPrimitive.content
                db.execSQL(entity.getValue("createSql").jsonPrimitive.content.replace("\${TABLE_NAME}", table))
                entity["indices"]?.jsonArray?.forEach {
                    db.execSQL(it.jsonObject.getValue("createSql").jsonPrimitive.content.replace("\${TABLE_NAME}", table))
                }
            }
            schema.getValue("setupQueries").jsonArray.forEach { db.execSQL(it.jsonPrimitive.content) }
            db.execSQL(
                "INSERT INTO iroh_rooms (roomId, roomName, encryptedRoomSecret, returnStateJson, roomStateJson, createdAtMs, activated) " +
                    "VALUES ('room-v18', 'V18 Room', X'00', '{}', '{}', 1000, 1)",
            )
            db.execSQL(
                "INSERT INTO iroh_operations (roomId, domain, operationId, originDeviceId, operationJson, digest, " +
                    "hlcWallMs, hlcCounter, deviceSequence) " +
                    "VALUES ('room-v18', 'genesis', 'op-1', 'dev-1', '{}', 'digest', 1000, 0, NULL)",
            )
            db.version = 18
        }
    }

    private companion object {
        const val SCHEMA_18_PATH = "schemas/me.egigoka.pomodorough.data.local.PomodoroughDatabase/18.json"
    }
}
