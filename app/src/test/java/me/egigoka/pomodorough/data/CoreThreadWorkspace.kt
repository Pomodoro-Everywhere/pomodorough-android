package me.egigoka.pomodorough.data

import android.content.Context
import android.os.Looper
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Runnable
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import me.egigoka.pomodorough.core.SharedCore
import me.egigoka.pomodorough.core.SharedCoreException
import me.egigoka.pomodorough.data.api.PomodoroughService
import me.egigoka.pomodorough.data.local.LocalStateEntity
import me.egigoka.pomodorough.data.iroh.IrohReplicationController
import me.egigoka.pomodorough.data.local.LocalWorkspaceCoordinator
import me.egigoka.pomodorough.data.local.PomodoroughDatabase
import me.egigoka.pomodorough.data.local.TimerDao

/**
 * R55-AV13 harness: real Room and the real Shared Core, offline and signed out. Every Core
 * dispatch records whether it ran on the main looper's thread; [refuseProjections] makes
 * projection dispatches fail as Core does when it rejects an input, [refuseProjectionAfter]
 * refuses one chosen projection, and [blockNext] holds one dispatch inside Core until
 * [releaseBlocked]. [workspaceHandoffs] counts the actions the workspace lock hands to its
 * dispatcher, so a test can tell an action that waits for the lock from one that runs.
 *
 * With an [account] (R55-AV20/AV23) the workspace belongs to that signed-in account; each process
 * then chooses its own server and whether it is online.
 */
internal class CoreThreadWorkspace(private val account: User? = null) {
    val context: Context = ApplicationProvider.getApplicationContext()
    val dispatches = AtomicInteger()
    val refusals = AtomicInteger()
    val mainThreadOperations = CopyOnWriteArrayList<String>()
    val operations = CopyOnWriteArrayList<String>()

    /** The workspace lock's dispatcher, Dispatchers.IO as the application wires it, counted. */
    val workspaceHandoffs = HandoffCountingDispatcher(Dispatchers.IO)

    /** The workspace lock the repository shares with Iroh capture, as the application wires it. */
    val coordinator = LocalWorkspaceCoordinator(workspaceHandoffs)
    @Volatile var refuseProjections = false
    @Volatile private var refusalTrigger: String? = null
    private val projectionsBeforeRefusal = AtomicInteger(-1)
    private val json = Json { ignoreUnknownKeys = true; explicitNulls = false }
    private val database = Room.inMemoryDatabaseBuilder(context, PomodoroughDatabase::class.java)
        .allowMainThreadQueries().build()
    private val core = SharedCore.fromAssets(context.assets)
    private val repositories = mutableListOf<TimerRepository>()
    @Volatile private var blockedOperation: String? = null
    private val entered = CountDownLatch(1)
    private val release = CountDownLatch(1)

    init {
        val state = LocalStateEntity(
            deviceId = "device-1",
            settingsJson = json.encodeToString(TimerSettings()),
            userJson = account?.let { json.encodeToString(it) },
            ownerUserId = account?.id,
        )
        runBlocking { database.timerDao().insertState(state) }
    }

    suspend fun startProcess(vararg taskTitles: String): TimerRepository {
        val repository = newProcess()
        repository.initialize()
        taskTitles.forEach { repository.addTask(it) }
        // The tests record only what the actions after startup dispatch; R55-AV16 tests start
        // the repository with [newProcess] and check startup itself.
        mainThreadOperations.clear()
        operations.clear()
        return repository
    }

    /**
     * A repository over this workspace that has not started yet. By default it is offline and
     * reaches no server; R55-AV20 tests pass a DAO that cancels a commit.
     */
    fun newProcess(
        replication: IrohReplicationController? = null,
        dao: TimerDao = database.timerDao(),
        api: PomodoroughService = PendingDeletionWorkspace.AccountService(),
        online: Boolean = false,
    ): TimerRepository =
        TimerRepository(
            context = context,
            dao = dao,
            api = api,
            auth = PendingDeletionWorkspace.RecordingAuth(signedIn = account != null),
            json = json,
            networkAvailable = { online },
            sharedCoreDispatch = ::dispatch,
            replication = replication,
            workspaceCoordinator = coordinator,
        ).also(repositories::add)

    /** The real DAO of this workspace, wrapped so a test can cancel the tap at its next commit. */
    fun cancellableCommits() = CancellableCommitDao(database.timerDao(), database)

    suspend fun queuedDurations() = database.timerDao().pendingDurationOperations()

    suspend fun queuedDurationMs(phase: String): Long? = queuedDurations().firstOrNull { it.phase == phase }?.durationMs

    suspend fun queuedCommandTypes(): List<String> = database.timerDao().pendingCommands().map { it.type }

    /** Each queued task operation as its type and the title it carries. */
    suspend fun queuedTaskOperations(): List<Pair<String, String?>> =
        database.timerDao().pendingTaskOperations().map { it.type to it.title }

    /**
     * R55-AV21: every queued operation, oldest sync stamp first. Task ids are shown as titles from
     * [titles], so two workspaces with different ids compare equal.
     */
    suspend fun stampOrder(titles: Map<String, String>): List<String> {
        val dao = database.timerDao()
        val stamped = dao.pendingCommands().map { Stamped(it.hlcWallMs, it.hlcCounter, "command:${it.type}") } +
            dao.pendingTaskOperations().map { Stamped(it.hlcWallMs, it.hlcCounter, "task:${it.type}:${it.title ?: titles[it.taskId]}") } +
            dao.pendingDurationOperations().map { Stamped(it.hlcWallMs, it.hlcCounter, "duration:${it.phase}") } +
            dao.pendingAutoStartOperations().map { Stamped(it.hlcWallMs, it.hlcCounter, "autoStart:${it.enabled}") } +
            dao.pendingSelectedTaskOperations().map { Stamped(it.hlcWallMs, it.hlcCounter, "select:${titles[it.taskId]}") }
        return stamped.sortedWith(compareBy(Stamped::wallMs, Stamped::counter)).map(Stamped::label)
    }

    private data class Stamped(val wallMs: Long, val counter: Long, val label: String)

    /** What a user can see and what waits to sync, with task ids replaced by titles. */
    suspend fun outcome(repository: TimerRepository): List<Any?> {
        val dao = database.timerDao()
        val state = repository.state.value
        val titles = state.tasks.associate { it.id to it.title }
        return listOf(
            state.timer?.let { listOf(it.status, it.phase, titles[it.taskId]) },
            titles[state.selectedTaskId],
            state.settings.effectiveDurationsMs(),
            dao.pendingCommands().map { listOf(it.type, it.phase, titles[it.taskId]) },
            dao.pendingDurationOperations().map { it.phase to it.durationMs },
            dao.pendingSelectedTaskOperations().map { titles[it.taskId] },
            queuedTaskOperations(),
        )
    }

    fun blockNext(operation: String) {
        blockedOperation = operation
    }

    /**
     * After the next [trigger] dispatch, lets [passing] projections through and refuses the one
     * after them, once.
     */
    fun refuseProjectionAfter(trigger: String, passing: Int) {
        refusalTrigger = trigger
        projectionsBeforeRefusal.set(passing)
    }

    fun awaitBlocked(): Boolean = entered.await(10, TimeUnit.SECONDS)

    fun releaseBlocked() = release.countDown()

    private fun dispatch(operation: String, input: String): JsonElement {
        dispatches.incrementAndGet()
        operations += operation
        if (Thread.currentThread() === Looper.getMainLooper().thread) mainThreadOperations += operation
        if (operation == refusalTrigger) refusalTrigger = null
        if (CoreProjectionDispatcher.isProjectionOperation(operation) &&
            (refuseProjections || chosenProjectionRefused())
        ) {
            refusals.incrementAndGet()
            throw SharedCoreException.Operation(operation, "test refuses the projection")
        }
        if (operation == blockedOperation ||
            (blockedOperation == CoreProjectionDispatcher.ProjectionOperation &&
                CoreProjectionDispatcher.isProjectionOperation(operation))
        ) {
            blockedOperation = null
            entered.countDown()
            release.await(10, TimeUnit.SECONDS)
        }
        return core.dispatch(operation, input)
    }

    // Counts down only once the trigger has run; the projection that reaches zero is refused.
    private fun chosenProjectionRefused(): Boolean =
        refusalTrigger == null && projectionsBeforeRefusal.get() >= 0 &&
            projectionsBeforeRefusal.getAndDecrement() == 0

    fun close() = runBlocking {
        release.countDown()
        repositories.asReversed().forEach { it.shutdownForTest() }
        database.close()
    }
}

internal fun TimerRepository.taskId(title: String): String = state.value.tasks.first { it.title == title }.id

/** Delegates to [delegate] and counts every action handed to it. */
internal class HandoffCountingDispatcher(private val delegate: CoroutineDispatcher) : CoroutineDispatcher() {
    private val handoffs = AtomicInteger()

    fun count(): Int = handoffs.get()

    override fun isDispatchNeeded(context: CoroutineContext): Boolean = delegate.isDispatchNeeded(context)

    override fun dispatch(context: CoroutineContext, block: Runnable) {
        handoffs.incrementAndGet()
        delegate.dispatch(context, block)
    }
}
