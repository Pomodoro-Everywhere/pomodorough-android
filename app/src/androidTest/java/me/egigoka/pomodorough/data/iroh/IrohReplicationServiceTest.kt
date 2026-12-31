package me.egigoka.pomodorough.data.iroh

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import computer.iroh.Endpoint
import computer.iroh.EndpointBuilder
import computer.iroh.EndpointTicket
import java.time.Instant
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import me.egigoka.pomodorough.core.SharedCore
import me.egigoka.pomodorough.data.EventLogSyncEngine
import me.egigoka.pomodorough.data.FocusTask
import me.egigoka.pomodorough.data.TaskOperation
import me.egigoka.pomodorough.data.TimerSettings
import me.egigoka.pomodorough.data.local.LocalStateEntity
import me.egigoka.pomodorough.data.local.PendingTaskOperationEntity
import me.egigoka.pomodorough.data.local.PomodoroughDatabase
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith

/** Two devices with their own databases share a room over real endpoints, without relays. */
@RunWith(AndroidJUnit4::class)
class IrohReplicationServiceTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val core = SharedCore.fromAssets(context.assets)
    private val phone = Device("device-phone")
    private val tablet = Device("device-tablet")

    @After
    fun tearDown() = runBlocking {
        phone.close()
        tablet.close()
    }

    @Test
    fun aJoinedRoomSharesTheEditsOfBothDevices() = runBlocking {
        val room = phone.createRoomWith(CallDad)
        val invite = phone.start(room)

        tablet.join(invite)

        assertEquals(listOf(CallDad), tablet.shownTasks())
        tablet.edit(room, Taxes)
        withTimeout(SyncTimeoutMs) { tablet.service.syncNow() }
        assertEquals(setOf(CallDad, Taxes), phone.shownTasks().toSet())
        assertEquals(setOf(CallDad, Taxes), tablet.shownTasks().toSet())
    }

    private fun coreCall(operation: String, input: String): String = core.dispatch(operation, input).toString()

    private inner class Device(private val deviceId: String) {
        private val database = Room.inMemoryDatabaseBuilder(context, PomodoroughDatabase::class.java).build()
        private val store = IrohRoomStore(database.timerDao(), IrohSecretVault(context), core::dispatch)
        val service = IrohReplicationService(
            store = store,
            binding = LocalBinding,
            onProjection = {},
            coreCall = ::coreCall,
        )

        suspend fun createRoomWith(task: FocusTask): String {
            insertState()
            val queued = TaskOperation(
                "77777777-7777-4777-8777-777777777777", task.id, "upsert", task.title,
                Instant.now().toString(), System.currentTimeMillis(), 0,
            )
            database.timerDao().insertTaskOperation(PendingTaskOperationEntity.from(queued))
            val room = store.createRoom(null).first
            store.openRoomLog()
            return room.roomId
        }

        /** Starts this device's endpoint and returns an invite to its room. */
        suspend fun start(roomId: String): IrohRoomInvite {
            val secret = checkNotNull(store.activeRoomSecret())
            val ticket = start(roomId, secret)
            return IrohRoomInvite(roomId, null, ticket, secret)
        }

        suspend fun join(invite: IrohRoomInvite) {
            insertState()
            store.prepareJoinedRoom(invite, service.endpointIdForTicket(invite.endpointTicket))
            start(invite.roomId, invite.roomSecret)
            service.join(invite)
        }

        suspend fun edit(roomId: String, task: FocusTask) {
            val laptop = EventLogSyncEngine("device-laptop", ::coreCall)
            val action = """{"type":"task.upsert","taskId":"${task.id}","title":"${task.title}"}"""
            laptop.recordLocalAction(Json.parseToJsonElement(action).jsonObject, System.currentTimeMillis())
            val delta = laptop.buildIrohDelta(roomId, store.roomLogHello(roomId, 1), 1)
            store.applyRoomLogDelta(roomId, delta) {}
        }

        suspend fun shownTasks(): List<FocusTask> =
            Json.decodeFromString(checkNotNull(database.timerDao().localState()).tasksJson)

        suspend fun close() {
            service.close()
            database.close()
        }

        private suspend fun start(roomId: String, secret: ByteArray): String = service.start(
            IrohServiceContext(roomId, secret.copyOf(), deviceId, null),
            startPeriodicSync = false,
        )

        private suspend fun insertState() = database.timerDao().insertState(
            LocalStateEntity(deviceId = deviceId, settingsJson = IrohJson.strict.encodeToString(TimerSettings())),
        )
    }

    private object LocalBinding : IrohEndpointBinding {
        override suspend fun bind(): Endpoint {
            val builder = EndpointBuilder()
            return try {
                builder.applyMinimal()
                builder.applyN0DisableRelay()
                builder.alpns(listOf(IrohV3Alpn))
                builder.bind()
            } finally {
                builder.close()
            }
        }

        override fun ticket(endpoint: Endpoint): String = endpoint.addr().use { address ->
            EndpointTicket.fromAddr(address).use(Any::toString)
        }
    }

    private companion object {
        const val SyncTimeoutMs = 30_000L
        val Taxes = FocusTask("167a0fe5-9ab6-86f6-9c82-7b695782770d", "Taxes")
        val CallDad = FocusTask("36de63e9-1bc3-8f38-9d4c-db18ca594f7a", "Call dad")
    }
}
