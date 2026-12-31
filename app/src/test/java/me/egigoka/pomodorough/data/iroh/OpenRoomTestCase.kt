package me.egigoka.pomodorough.data.iroh

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import java.time.Instant
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import me.egigoka.pomodorough.core.SharedCore
import me.egigoka.pomodorough.data.BootstrapResolutionRequest
import me.egigoka.pomodorough.data.EventLogRuntime
import me.egigoka.pomodorough.data.EventLogSyncEngine
import me.egigoka.pomodorough.data.MeResponse
import me.egigoka.pomodorough.data.NativeChallenge
import me.egigoka.pomodorough.data.NativeExchangeRequest
import me.egigoka.pomodorough.data.PersistedEventLogState
import me.egigoka.pomodorough.data.SyncRequest
import me.egigoka.pomodorough.data.SyncResponse
import me.egigoka.pomodorough.data.TimerPhase
import me.egigoka.pomodorough.data.TimerRepository
import me.egigoka.pomodorough.data.TimerSettings
import me.egigoka.pomodorough.data.TokenPair
import me.egigoka.pomodorough.data.api.PomodoroughService
import me.egigoka.pomodorough.data.auth.AuthCredentialState
import me.egigoka.pomodorough.data.auth.AuthSession
import me.egigoka.pomodorough.data.auth.GoogleCredentialProvider
import me.egigoka.pomodorough.data.local.IrohRoomEntity
import me.egigoka.pomodorough.data.local.LocalStateEntity
import me.egigoka.pomodorough.data.local.LocalWorkspaceSnapshot
import me.egigoka.pomodorough.data.local.PomodoroughDatabase
import me.egigoka.pomodorough.data.local.ReplicationSettingsEntity
import okhttp3.sse.EventSource
import okhttp3.sse.EventSourceListener
import org.junit.After
import org.junit.Before

/** A repository with an open event log room, and peers that write to the same room. */
abstract class OpenRoomTestCase {
    internal lateinit var context: Context
    internal lateinit var db: PomodoroughDatabase
    internal val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    internal val core by lazy {
        SharedCore.load(requireNotNull(javaClass.classLoader?.getResourceAsStream("pomodorough_core.wasm")))
    }
    internal var nowMs = Instant.parse("2026-12-30T10:00:00Z").toEpochMilli()
    private val roomId = IrohProtocolV1.roomId(ByteArray(32) { 11 })
    private val repositories = mutableListOf<TimerRepository>()
    private val peers = mutableMapOf<String, EventLogSyncEngine>()

    @Before
    fun openDatabase() {
        context = ApplicationProvider.getApplicationContext()
        db = Room.inMemoryDatabaseBuilder(context, PomodoroughDatabase::class.java)
            .allowMainThreadQueries()
            .build()
    }

    @After
    fun closeDatabase() = runBlocking {
        repositories.forEach { it.shutdownForTest() }
        db.close()
    }

    /** What the repository gets from Core. Tests replace it to make Core refuse. */
    internal open fun dispatch(operation: String, input: String): JsonElement = core.dispatch(operation, input)

    internal suspend fun createActiveIrohRepository(): Triple<IrohRoomStore, LocalIrohTestController, TimerRepository> {
        val dao = db.timerDao()
        saveOpenRoom()
        val store = IrohRoomStore(
            dao = dao,
            vault = IrohSecretVault(context, "open-room-${System.nanoTime()}"),
            sharedCoreDispatch = core::dispatch,
            currentTimeMillis = { nowMs },
        )
        val controller = LocalIrohTestController(store, roomId)
        val repo = TimerRepository(
            context = context,
            dao = dao,
            api = UnusedService(),
            auth = SignedOutAuth(),
            json = json,
            networkAvailable = { false },
            currentTimeMillis = { nowMs },
            elapsedRealtimeMillis = { nowMs },
            bootId = { "boot-qa" },
            sharedCoreDispatch = ::dispatch,
            replication = controller,
            workspaceCoordinator = store.coordinator,
        ).also(repositories::add)
        repo.initialize()
        return Triple(store, controller, repo)
    }

    /**
     * A peer edits the room, after it read the log of this device unless it was offline. The
     * repository has not reloaded yet.
     */
    internal suspend fun peerEdits(
        store: IrohRoomStore,
        vararg actions: Pair<Long, String>,
        peerId: String = "device-linux",
        sawTheRoom: Boolean = true,
    ) {
        val peer = peers.getOrPut(peerId) { EventLogSyncEngine.fromPersisted(emptyLog(peerId), ::coreCall) }
        if (sawTheRoom) peer.applyIrohDelta(store.roomLog.delta(roomId, peer.buildIrohHello(roomId, 1), 1), nowMs)
        actions.forEach { (atMs, action) -> peer.recordLocalAction(json.parseToJsonElement(action).jsonObject, atMs) }
        store.roomLog.apply(roomId, peer.buildIrohDelta(roomId, store.roomLog.hello(roomId, 1), 1)) {}
    }

    /** A peer runs a session of one minute and finishes it. */
    internal suspend fun peerFinishesSession(
        store: IrohRoomStore,
        timerId: String,
        phase: String = TimerPhase.Focus,
        startMs: Long = nowMs,
        peerId: String = "device-linux",
        sawTheRoom: Boolean = true,
    ) {
        val start = """{"type":"timer.start","timerId":"$timerId","phase":"$phase","plannedDurationMs":60000}"""
        val finish = """{"type":"timer.finish","timerId":"$timerId"}"""
        nowMs = maxOf(nowMs, startMs + 61_000L)
        peerEdits(store, startMs to start, startMs + 60_000L to finish, peerId = peerId, sawTheRoom = sawTheRoom)
    }

    internal suspend fun peerClears(store: IrohRoomStore, timerId: String) =
        peerEdits(store, nowMs to """{"type":"timer.clear","timerId":"$timerId"}""")

    /** Saving the workspace fails while [block] runs, for the rows that match [condition]. */
    internal suspend fun <T> whileSavesFail(condition: String = "1", block: suspend () -> T): T {
        val database = db.openHelper.writableDatabase
        listOf("INSERT", "UPDATE").forEach { change ->
            database.execSQL(
                "CREATE TRIGGER reject_$change BEFORE $change ON local_state WHEN $condition " +
                    "BEGIN SELECT RAISE(ABORT, 'disk full'); END",
            )
        }
        try {
            return block()
        } finally {
            listOf("INSERT", "UPDATE").forEach { database.execSQL("DROP TRIGGER reject_$it") }
        }
    }

    /** The actions of one type that this device wrote to the log of the room. */
    internal suspend fun recordedActions(type: String): List<JsonObject> {
        val log = requireNotNull(EventLogRuntime.parseState(requireNotNull(db.timerDao().localState())))
        return log.pendingEvents.values.sortedBy { it.originSeq }.map { it.action }
            .filter { it.getValue("type").jsonPrimitive.content == type }
    }

    private suspend fun saveOpenRoom() {
        val local = LocalStateEntity(
            deviceId = "device-android",
            settingsJson = json.encodeToString(TimerSettings()),
            tasksJson = "[]",
            knownTasksJson = "[]",
            hlcWallMs = nowMs,
            hlcCounter = 0L,
        )
        val opened = LocalWorkspaceSnapshot(
            local.copy(eventLogStateJson = EventLogRuntime.encodeState(emptyLog(local.deviceId))),
        )
        val room = IrohRoomEntity(
            roomId = roomId,
            roomName = "QA Room",
            encryptedRoomSecret = ByteArray(32) { 11 },
            returnStateJson = WorkspaceCodec.encodeReturnState(LocalWorkspaceSnapshot(local)),
            roomStateJson = WorkspaceCodec.encodeRoomState(opened),
            createdAtMs = nowMs,
            activated = true,
        )
        val settings = ReplicationSettingsEntity(mode = ReplicationMode.IROH.name, activeRoomId = roomId)
        db.timerDao().createIrohRoom(room, settings, opened)
    }

    private fun emptyLog(deviceId: String) =
        PersistedEventLogState(ownerId = RoomEventLog.ownerId(roomId), active = true, deviceId = deviceId)

    private fun coreCall(operation: String, input: String): String = core.dispatch(operation, input).toString()
}

internal class LocalIrohTestController(
    private val store: IrohRoomStore,
    roomId: String,
) : IrohReplicationController {
    @Volatile var syncFails = false
    @Volatile var refreshFails = false
    @Volatile var refreshes = 0
    private val _state = MutableStateFlow(
        IrohNetworkState(
            mode = ReplicationMode.IROH,
            status = IrohConnectionStatus.LISTENING,
            roomId = roomId,
        ),
    )
    override val state: StateFlow<IrohNetworkState> = _state

    override suspend fun initialize() = Unit
    override suspend fun setMode(mode: ReplicationMode) = Unit
    override suspend fun createRoom(name: String) = Unit
    override suspend fun joinRoom(invite: String) = Unit
    override suspend fun leaveRoom() = Unit
    override suspend fun refreshInvite() = Unit
    override suspend fun syncNow() {
        if (syncFails) throw IllegalStateException("peer sync stalled")
    }

    override suspend fun refreshLocalProjection() {
        refreshes += 1
        check(!refreshFails) { "The room log cannot be opened" }
        store.openRoomLog {}
    }

    override suspend fun afterLocalMutation() {
        refreshLocalProjection()
        // Matches IrohRoomOrchestration.syncAfterCapture: sync failures never abort local capture.
        runCatching { syncNow() }.onFailure {
            _state.value = _state.value.copy(
                status = IrohConnectionStatus.UNAVAILABLE,
                failure = IrohRouteFailure.PEER_SYNC,
            )
        }
    }

    override suspend fun clearAccountData() = Unit
    override fun onForeground() = Unit
}

private class SignedOutAuth : AuthSession {
    override suspend fun signIn(credentialProvider: GoogleCredentialProvider, deviceId: String): TokenPair =
        error("unused")
    override fun hasTokens() = false
    override fun credentialState() = AuthCredentialState.Empty
    override suspend fun <T> authorized(block: suspend (String) -> T): T = error("unused")
    override suspend fun logout() = Unit
    override suspend fun deleteAccount(confirmation: String) = Unit
    override fun clear() = Unit
}

private class UnusedService : PomodoroughService {
    override suspend fun createChallenge(): NativeChallenge = error("unused")
    override suspend fun exchange(request: NativeExchangeRequest): TokenPair = error("unused")
    override suspend fun refresh(refreshToken: String): TokenPair = error("unused")
    override suspend fun me(accessToken: String): MeResponse = error("unused")
    override suspend fun bootstrap(accessToken: String): SyncResponse = error("unused")
    override suspend fun sync(accessToken: String, request: SyncRequest): SyncResponse = error("unused")
    override suspend fun resolveBootstrap(accessToken: String, request: BootstrapResolutionRequest): SyncResponse = error("unused")
    override suspend fun logout(accessToken: String) = Unit
    override fun revisionStream(accessToken: String, listener: EventSourceListener): EventSource = error("unused")
}
