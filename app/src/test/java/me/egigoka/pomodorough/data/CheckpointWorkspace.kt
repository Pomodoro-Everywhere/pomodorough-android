package me.egigoka.pomodorough.data

import android.content.Context
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.test.core.app.ApplicationProvider
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import me.egigoka.pomodorough.core.SharedCore
import me.egigoka.pomodorough.data.iroh.IrohReplicationController
import me.egigoka.pomodorough.data.iroh.IrohReplicationRepository
import me.egigoka.pomodorough.data.local.LocalStateEntity
import me.egigoka.pomodorough.data.local.LocalWorkspaceCoordinator
import me.egigoka.pomodorough.data.local.PomodoroughDatabase

/**
 * R55-AV18 test workspace: a file-backed Room database, the real Shared Core and a scripted
 * server that stays offline unless [service] holds an account. A copy of the database file
 * without the checkpoint row replays the full queue, which is the reference for every
 * equivalence check.
 */
internal class CheckpointWorkspace(
    val name: String,
    account: User? = null,
    seedState: Boolean = true,
) {
    val context: Context = ApplicationProvider.getApplicationContext()
    val service = PendingDeletionWorkspace.AccountService()
    val auth = PendingDeletionWorkspace.RecordingAuth(signedIn = account != null)
    private val json = Json { ignoreUnknownKeys = true; explicitNulls = false }
    val database: PomodoroughDatabase = open(context, name)
    val dao get() = database.timerDao()
    private val core = SharedCore.fromAssets(context.assets)
    private val coordinator = LocalWorkspaceCoordinator()
    @Volatile private var activeCoordinator = coordinator
    private val repositories = mutableListOf<TimerRepository>()

    /** Timer commands in each `projection.apply.v2` request, in order. */
    val projectedCommandCounts = CopyOnWriteArrayList<Int>()

    /** Every `projection.checkpoint.v1` call fails while this is set. */
    @Volatile var checkpointFailure: Exception? = null

    /** Retained rows (every queue but durations) in each `projection.apply.v2` request, in order. */
    val projectedItemCounts = CopyOnWriteArrayList<Int>()

    /** Rows passed to each `projection.checkpoint.v1` call, in order. */
    val foldCallSizes = CopyOnWriteArrayList<Int>()

    /**
     * Replaces Shared Core's checkpoint answer: it gets the call's input and Core's answer
     * and returns what the folder sees. Null passes Core's answer through.
     */
    @Volatile var checkpointAnswer: ((JsonObject, JsonElement) -> JsonElement)? = null

    /** Runs with the checkpoint answer the folder will see, before the folder sees it. */
    @Volatile var afterCheckpoint: ((JsonElement) -> Unit)? = null

    init {
        if (seedState) {
            val state = LocalStateEntity(
                deviceId = "device-1",
                settingsJson = json.encodeToString(TimerSettings()),
                userJson = account?.let { json.encodeToString(it) },
                ownerUserId = account?.id,
            )
            runBlocking { dao.insertState(state) }
        }
    }

    suspend fun startProcess(replication: IrohReplicationController? = null): TimerRepository {
        val workspaceCoordinator = (replication as? IrohReplicationRepository)?.workspaceCoordinator ?: coordinator
        activeCoordinator = workspaceCoordinator
        val repository = TimerRepository(
            context = context,
            dao = dao,
            api = service,
            auth = auth,
            json = json,
            networkAvailable = { false },
            sharedCoreDispatch = ::dispatch,
            replication = replication,
            workspaceCoordinator = workspaceCoordinator,
        ).also(repositories::add)
        repository.initialize()
        return repository
    }

    private fun dispatch(operation: String, input: String): JsonElement {
        val request = json.parseToJsonElement(input) as? JsonObject
        val pending = request?.get("pending") as? JsonObject
        if (CoreProjectionDispatcher.isProjectionOperation(operation) && pending != null) {
            projectedCommandCounts += pending["commands"]?.jsonArray?.size ?: 0
            projectedItemCounts += retainedRows(pending)
        }
        if (!CoreProjectionDispatcher.isCheckpointOperation(operation) || pending == null) {
            return core.dispatch(operation, input)
        }
        foldCallSizes += retainedRows(pending)
        checkpointFailure?.let { throw it }
        val answer = core.dispatch(operation, input)
        val seen = checkpointAnswer?.invoke(checkNotNull(request), answer) ?: answer
        return seen.also { afterCheckpoint?.invoke(it) }
    }

    private fun retainedRows(pending: JsonObject): Int =
        RetainedQueues.sumOf { pending[it]?.jsonArray?.size ?: 0 }

    /**
     * Copies the database file and its rollback journal to [target] while this workspace
     * runs, which is what a process killed at this moment leaves on disk. Acquiring the
     * workspace lock avoids copying a torn OS file pair mid-transaction while still running
     * before a pending checkpoint fold commits.
     */
    fun copyFilesAsCrashed(target: String) = runBlocking {
        activeCoordinator.withLock {
            val source = context.getDatabasePath(name)
            source.copyTo(context.getDatabasePath(target), overwrite = true)
            val journal = java.io.File(source.path + "-journal")
            val targetJournal = java.io.File(context.getDatabasePath(target).path + "-journal")
            if (journal.exists()) journal.copyTo(targetJournal, overwrite = true) else targetJournal.delete()
        }
    }

    /** Shuts every process down and closes the database, so its file can be copied. */
    fun close() = runBlocking {
        repositories.asReversed().forEach { it.shutdownForTest() }
        repositories.clear()
        database.close()
    }

    /**
     * Closes this workspace and copies its database file to [target]. With [dropCheckpoint]
     * the copy loses the checkpoint row, so a process on it replays every pending row.
     */
    fun closeAndCopy(target: String, dropCheckpoint: Boolean): CheckpointWorkspace {
        close()
        context.getDatabasePath(name).copyTo(context.getDatabasePath(target), overwrite = true)
        return CheckpointWorkspace(target, seedState = false).also { copy ->
            if (dropCheckpoint) runBlocking { copy.dao.deleteProjectionCheckpoint() }
        }
    }

    companion object {
        const val ProjectionOperation = "projection.apply.v2"
        const val CheckpointOperation = "projection.checkpoint.v1"
        val RetainedQueues = listOf("commands", "taskOperations", "autoStartOperations", "selectedTaskOperations")

        fun open(context: Context, name: String): PomodoroughDatabase =
            Room.databaseBuilder(context, PomodoroughDatabase::class.java, name)
                .setJournalMode(RoomDatabase.JournalMode.TRUNCATE)
                .addCallback(
                    object : RoomDatabase.Callback() {
                        override fun onOpen(db: SupportSQLiteDatabase) {
                            db.execSQL("PRAGMA synchronous = OFF")
                        }
                    },
                )
                .allowMainThreadQueries()
                .build()
    }
}

/** The projected part of [AppState] that a checkpoint must leave unchanged. */
internal data class ProjectedView(
    val timer: CanonicalTimer?,
    val history: List<HistoryItem>,
    val tasks: List<FocusTask>,
    val knownTasks: List<FocusTask>,
    val selectedTaskId: String?,
    val settings: TimerSettings,
    val pendingCount: Int,
)

internal fun AppState.projectedView() =
    ProjectedView(timer, history, tasks, knownTasks, selectedTaskId, settings, pendingCount)

/** Runs [count] signed-out timer cycles: start, finish, clear. */
internal suspend fun TimerRepository.runCycles(count: Int) = repeat(count) {
    toggleTimer()
    finishTimer()
    clearTimer()
}
