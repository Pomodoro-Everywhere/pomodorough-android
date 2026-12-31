package me.egigoka.pomodorough.data.iroh

import android.app.Application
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
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import me.egigoka.pomodorough.R
import me.egigoka.pomodorough.core.SharedCore
import me.egigoka.pomodorough.core.SharedCoreException
import me.egigoka.pomodorough.data.BootstrapResolutionRequest
import me.egigoka.pomodorough.data.CanonicalTimer
import me.egigoka.pomodorough.data.CommandType
import me.egigoka.pomodorough.data.DurationsMs
import me.egigoka.pomodorough.data.MeResponse
import me.egigoka.pomodorough.data.NativeChallenge
import me.egigoka.pomodorough.data.NativeExchangeRequest
import me.egigoka.pomodorough.data.SyncRequest
import me.egigoka.pomodorough.data.SyncResponse
import me.egigoka.pomodorough.data.TimerCommand
import me.egigoka.pomodorough.data.TimerPhase
import me.egigoka.pomodorough.data.TimerRepository
import me.egigoka.pomodorough.data.TimerSettings
import me.egigoka.pomodorough.data.TimerStatus
import me.egigoka.pomodorough.data.TokenPair
import me.egigoka.pomodorough.data.api.PomodoroughService
import me.egigoka.pomodorough.data.auth.AuthCredentialState
import me.egigoka.pomodorough.data.auth.AuthSession
import me.egigoka.pomodorough.data.auth.GoogleCredentialProvider
import me.egigoka.pomodorough.data.iroh.protocol.IrohOperationRecord
import me.egigoka.pomodorough.data.local.IrohRoomEntity
import me.egigoka.pomodorough.data.local.LocalStateEntity
import me.egigoka.pomodorough.data.local.LocalWorkspaceSnapshot
import me.egigoka.pomodorough.data.local.PomodoroughDatabase
import me.egigoka.pomodorough.data.local.ReplicationSettingsEntity
import me.egigoka.pomodorough.data.local.TimerDao
import me.egigoka.pomodorough.timer.CompletionNotificationAction
import me.egigoka.pomodorough.timer.CompletionNotificationActionHandler
import okhttp3.sse.EventSource
import okhttp3.sse.EventSourceListener
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class SkipReachesRoomTest {
    private lateinit var context: Context
    private lateinit var db: PomodoroughDatabase
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    private val core by lazy {
        SharedCore.load(requireNotNull(javaClass.classLoader?.getResourceAsStream("pomodorough_core.wasm")))
    }
    private var nowMs = Instant.parse("2026-12-30T10:00:00Z").toEpochMilli()
    @Volatile private var skipDecisionFails = false
    @Volatile private var skipDecisionStopsCore = false
    @Volatile private var coreStopped = false
    private val roomId = IrohProtocolV1.roomId(ByteArray(32) { 11 })
    private val repositories = mutableListOf<TimerRepository>()

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        db = Room.inMemoryDatabaseBuilder(context, PomodoroughDatabase::class.java)
            .allowMainThreadQueries()
            .build()
    }

    @After
    fun tearDown() = runBlocking {
        repositories.forEach { it.shutdownForTest() }
        db.close()
    }

    @Test
    fun skipAfterFocusSendsAClearToTheRoom() = runBlocking {
        val (_, _, repo) = createActiveIrohRepository()
        val focusId = finishFocus(repo)

        repo.skipShown(TimerPhase.Focus)

        assertEquals(TimerPhase.Focus, repo.state.value.settings.selectedPhase)
        assertEquals(listOf(focusId), clearedTimers())
        assertNull(requireNotNull(db.timerDao().localState()).canonicalTimerJson)
        assertTrue(repo.state.value.history.any { it.timerId == focusId && it.status == TimerStatus.Completed })
    }

    @Test
    fun skipIntoTheBreakKeepsTheFinishedFocusForTheRoom() = runBlocking {
        val (_, _, repo) = createActiveIrohRepository()
        val focusId = finishFocus(repo)
        repo.selectPhase(TimerPhase.Focus)

        repo.skipShown(TimerPhase.ShortBreak)

        assertEquals(TimerPhase.ShortBreak, repo.state.value.settings.selectedPhase)
        assertEquals(emptyList<String>(), clearedTimers())
        val stored = requireNotNull(db.timerDao().localState()).canonicalTimerJson
        assertEquals(focusId, json.decodeFromString<CanonicalTimer>(requireNotNull(stored)).id)
    }

    @Test
    fun skipReceivedFromThePeerReturnsToFocus() = runBlocking {
        val (store, _, repo) = createActiveIrohRepository()
        val focusId = finishFocus(repo)

        insertRemoteClear(store, focusId)
        repo.reloadWorkspace(ReplicationMode.IROH)

        assertEquals(TimerPhase.Focus, repo.state.value.settings.selectedPhase)
        assertEquals(TimerPhase.Focus, storedSettings().selectedPhase)
    }

    @Test
    fun skipReceivedFromThePeerKeepsAPhaseThePersonChose() = runBlocking {
        val (store, _, repo) = createActiveIrohRepository()
        val focusId = finishFocus(repo)
        repo.selectPhase(TimerPhase.LongBreak)

        insertRemoteClear(store, focusId)
        repo.reloadWorkspace(ReplicationMode.IROH)

        assertEquals(TimerPhase.LongBreak, repo.state.value.settings.selectedPhase)
    }

    @Test
    fun skipReceivedFromThePeerKeepsTheBreakThePersonTappedAgain() = runBlocking {
        val (store, _, repo) = createActiveIrohRepository()
        val focusId = finishFocus(repo)
        repo.selectPhase(TimerPhase.ShortBreak)

        insertRemoteClear(store, focusId)
        repo.reloadWorkspace(ReplicationMode.IROH)

        assertEquals(TimerPhase.ShortBreak, repo.state.value.settings.selectedPhase)
    }

    @Test
    fun aSkipUndoesTheAdvanceAPeerFinishMade() = runBlocking {
        val (store, _, repo) = createActiveIrohRepository()
        repo.reloadWorkspace(ReplicationMode.IROH)
        repo.selectPhase(TimerPhase.Focus)
        insertRemoteFinishedFocus(store)
        repo.reloadWorkspace(ReplicationMode.IROH)
        assertEquals(TimerPhase.ShortBreak, repo.state.value.settings.selectedPhase)

        insertRemoteClear(store, PEER_FOCUS)
        repo.reloadWorkspace(ReplicationMode.IROH)

        assertEquals(TimerPhase.Focus, repo.state.value.settings.selectedPhase)
        assertNull(repo.state.value.timer)
    }

    @Test
    fun aBreakChosenBeforeThePeerFinishedStaysAfterThePeerSkipsIt() = runBlocking {
        val (store, _, repo) = createActiveIrohRepository()
        repo.reloadWorkspace(ReplicationMode.IROH)
        repo.selectPhase(TimerPhase.ShortBreak)
        insertRemoteFinishedFocus(store)
        repo.reloadWorkspace(ReplicationMode.IROH)
        assertEquals(TimerPhase.ShortBreak, repo.state.value.settings.selectedPhase)

        insertRemoteClear(store, PEER_FOCUS)
        repo.reloadWorkspace(ReplicationMode.IROH)

        assertEquals(TimerPhase.ShortBreak, repo.state.value.settings.selectedPhase)
    }

    @Test
    fun aBreakChosenBeforeThePeerFinishedStays() = runBlocking {
        val (store, _, repo) = createActiveIrohRepository()
        repo.reloadWorkspace(ReplicationMode.IROH)
        repo.selectPhase(TimerPhase.LongBreak)

        insertRemoteFinishedFocus(store)
        repo.reloadWorkspace(ReplicationMode.IROH)

        assertEquals(TimerPhase.LongBreak, repo.state.value.settings.selectedPhase)
        assertEquals(TimerPhase.LongBreak, storedSettings().selectedPhase)
    }

    @Test
    fun aFinishAndItsSkipBeforeOneReloadLeaveFocusSelected() = runBlocking {
        val (store, _, repo) = createActiveIrohRepository()
        repo.reloadWorkspace(ReplicationMode.IROH)

        insertRemoteFinishedFocus(store)
        insertRemoteClear(store, PEER_FOCUS)
        repo.reloadWorkspace(ReplicationMode.IROH)

        assertEquals(TimerPhase.Focus, repo.state.value.settings.selectedPhase)
        assertEquals(TimerPhase.Focus, storedSettings().selectedPhase)
        assertEquals(1, repo.state.value.history.size)
    }

    @Test
    fun aFinishAndItsSkipBeforeOneReloadKeepTheEarlierChoice() = runBlocking {
        val (store, _, repo) = createActiveIrohRepository()
        repo.reloadWorkspace(ReplicationMode.IROH)
        repo.selectPhase(TimerPhase.ShortBreak)

        insertRemoteFinishedFocus(store)
        insertRemoteClear(store, PEER_FOCUS)
        repo.reloadWorkspace(ReplicationMode.IROH)

        assertEquals(TimerPhase.ShortBreak, repo.state.value.settings.selectedPhase)
        assertTrue(storedSettings().phaseChosenByUser)
    }

    @Test
    fun aSkipKeepsThePhaseChosenAfterANaturalExpiry() = runBlocking {
        val (store, _, repo) = createActiveIrohRepository()
        repo.submitStartText("1 Skip", openEndedDefault = false)
        val focusId = requireNotNull(repo.state.value.timer?.id)
        nowMs += 60_500L
        assertTrue(repo.finishExpiredTimer())
        repo.selectPhase(TimerPhase.LongBreak)

        insertRemoteClear(store, focusId)
        repo.reloadWorkspace(ReplicationMode.IROH)

        assertEquals(TimerPhase.LongBreak, repo.state.value.settings.selectedPhase)
    }

    @Test
    fun aSkipUndoesTheAdvanceANaturalExpiryMade() = runBlocking {
        val (store, _, repo) = createActiveIrohRepository()
        repo.submitStartText("1 Skip", openEndedDefault = false)
        val focusId = requireNotNull(repo.state.value.timer?.id)
        repo.selectPhase(TimerPhase.Focus)
        nowMs += 60_500L
        assertTrue(repo.finishExpiredTimer())
        assertEquals(TimerPhase.ShortBreak, repo.state.value.settings.selectedPhase)

        insertRemoteClear(store, focusId)
        repo.reloadWorkspace(ReplicationMode.IROH)

        assertEquals(TimerPhase.Focus, repo.state.value.settings.selectedPhase)
    }

    @Test
    fun aReloadAfterALocalSkipKeepsFocus() = runBlocking {
        val (_, _, repo) = createActiveIrohRepository()
        finishFocus(repo)
        repo.skipShown(TimerPhase.Focus)

        repo.reloadWorkspace(ReplicationMode.IROH)

        assertEquals(TimerPhase.Focus, repo.state.value.settings.selectedPhase)
    }

    @Test
    fun theClearAndThePhaseAreSavedTogether() = runBlocking {
        val (store, _, repo) = createActiveIrohRepository()
        val focusId = finishFocus(repo)
        val database = db.openHelper.writableDatabase
        database.execSQL(
            "CREATE TRIGGER reject_state BEFORE INSERT ON local_state WHEN NEW.canonicalTimerJson IS NULL " +
                "BEGIN SELECT RAISE(ABORT, 'disk full'); END",
        )

        val failure = runCatching { insertRemoteClear(store, focusId) }

        database.execSQL("DROP TRIGGER reject_state")
        assertTrue(failure.isFailure)
        assertEquals(emptyList<String>(), clearedTimers())
        repo.reloadWorkspace(ReplicationMode.IROH)
        assertEquals(TimerPhase.ShortBreak, repo.state.value.settings.selectedPhase)

        insertRemoteClear(store, focusId)

        assertEquals(TimerPhase.Focus, storedSettings().selectedPhase)
        assertNull(requireNotNull(db.timerDao().localState()).canonicalTimerJson)
    }

    @Test
    fun aChangeMadeBeforeTheReloadStillFollowsThePeer() = runBlocking {
        val (store, _, repo) = createActiveIrohRepository()
        val focusId = finishFocus(repo)
        insertRemoteClear(store, focusId)

        repo.changeDuration(TimerPhase.Focus, 1)

        assertEquals(TimerPhase.Focus, repo.state.value.settings.selectedPhase)
        assertEquals(26, repo.state.value.settings.minutesFor(TimerPhase.Focus))
    }

    @Test
    fun aNewSessionEndsTheEarlierChoice() = runBlocking {
        val (store, _, repo) = createActiveIrohRepository()
        repo.selectPhase(TimerPhase.LongBreak)
        repo.selectPhase(TimerPhase.Focus)
        val focusId = finishFocus(repo)
        assertFalse(storedSettings().phaseChosenByUser)

        insertRemoteClear(store, focusId)
        repo.reloadWorkspace(ReplicationMode.IROH)

        assertEquals(TimerPhase.Focus, repo.state.value.settings.selectedPhase)
    }

    @Test
    fun anUnrelatedReloadKeepsTheBreak() = runBlocking {
        val (store, _, repo) = createActiveIrohRepository()
        finishFocus(repo)

        store.refreshProjection(roomId)
        repo.reloadWorkspace(ReplicationMode.IROH)

        assertEquals(TimerPhase.ShortBreak, repo.state.value.settings.selectedPhase)
    }

    @Test
    fun dismissOnThisDeviceKeepsTheBreak() = runBlocking {
        val (_, _, repo) = createActiveIrohRepository()
        finishFocus(repo)

        repo.clearTimer()

        assertEquals(TimerPhase.ShortBreak, repo.state.value.settings.selectedPhase)
    }

    @Test
    fun skipWithoutAnEndedSessionStaysOnThisDevice() = runBlocking {
        val (_, _, repo) = createActiveIrohRepository()
        repo.selectPhase(TimerPhase.ShortBreak)

        repo.skipShown(TimerPhase.Focus)

        assertEquals(TimerPhase.Focus, repo.state.value.settings.selectedPhase)
        assertEquals(emptyList<String>(), clearedTimers())
    }

    @Test
    fun aSecondSkipSendsNothingMore() = runBlocking {
        val (_, _, repo) = createActiveIrohRepository()
        val focusId = finishFocus(repo)

        repo.skipShown(TimerPhase.Focus)
        repo.selectPhase(TimerPhase.ShortBreak)
        repo.skipShown(TimerPhase.Focus)

        assertEquals(listOf(focusId), clearedTimers())
    }

    @Test
    fun aFailedSaveKeepsTheBreakAndSendsNothing() = runBlocking {
        val (_, _, repo) = createActiveIrohRepository()
        finishFocus(repo)
        val database = db.openHelper.writableDatabase
        database.execSQL(
            "CREATE TRIGGER reject_commands BEFORE INSERT ON pending_commands " +
                "BEGIN SELECT RAISE(ABORT, 'disk full'); END",
        )

        repo.skipShown(TimerPhase.Focus)

        database.execSQL("DROP TRIGGER reject_commands")
        assertEquals(TimerPhase.ShortBreak, repo.state.value.settings.selectedPhase)
        assertEquals(TimerPhase.ShortBreak, storedSettings().selectedPhase)
        assertEquals(emptyList<String>(), clearedTimers())
    }

    @Test
    fun aSkipThatCannotBeQueuedChangesNothing() = runBlocking {
        val (_, _, repo) = createActiveIrohRepository()
        finishFocus(repo)
        nowMs -= 60L * 60_000L

        repo.skipShown(TimerPhase.Focus)

        assertEquals(TimerPhase.ShortBreak, repo.state.value.settings.selectedPhase)
        assertEquals(TimerPhase.ShortBreak, storedSettings().selectedPhase)
        assertEquals(emptyList<String>(), clearedTimers())
        assertEquals(context.getString(R.string.local_clock_out_of_range), repo.state.value.notice)
    }

    @Test
    fun aSkipThatCoreCannotDecideChangesNothing() = runBlocking {
        val (_, _, repo) = createActiveIrohRepository()
        finishFocus(repo)
        skipDecisionFails = true

        repo.skipShown(TimerPhase.Focus)

        assertEquals(TimerPhase.ShortBreak, repo.state.value.settings.selectedPhase)
        assertEquals(TimerPhase.ShortBreak, storedSettings().selectedPhase)
        assertEquals(emptyList<String>(), clearedTimers())
        assertEquals(context.getString(R.string.shared_core_invalid_output), repo.state.value.notice)
    }

    @Test
    fun aSkipThatCannotBeQueuedStillLetsPeerUpdatesIn() = runBlocking {
        val (store, _, repo) = createActiveIrohRepository()
        val focusId = finishFocus(repo)
        nowMs -= 60L * 60_000L
        repo.skipShown(TimerPhase.Focus)
        assertEquals(context.getString(R.string.local_clock_out_of_range), repo.state.value.notice)
        nowMs += 60L * 60_000L

        insertRemoteClear(store, focusId)
        repo.reloadWorkspace(ReplicationMode.IROH)

        assertEquals(TimerPhase.Focus, repo.state.value.settings.selectedPhase)
        assertNull(repo.state.value.timer)
    }

    @Test
    fun aSkipThatCoreCannotDecideStillLetsPeerUpdatesIn() = runBlocking {
        val (store, _, repo) = createActiveIrohRepository()
        val focusId = finishFocus(repo)
        skipDecisionFails = true
        repo.skipShown(TimerPhase.Focus)
        assertEquals(context.getString(R.string.shared_core_invalid_output), repo.state.value.notice)
        skipDecisionFails = false

        insertRemoteClear(store, focusId)
        repo.reloadWorkspace(ReplicationMode.IROH)

        assertEquals(TimerPhase.Focus, repo.state.value.settings.selectedPhase)
        assertNull(repo.state.value.timer)
    }

    @Test
    fun aSkipThatStopsCoreKeepsTheLoadedWorkspaceWhenThePeerUpdates() = runBlocking {
        val (store, _, repo) = createActiveIrohRepository()
        val focusId = finishFocus(repo)
        skipDecisionStopsCore = true
        repo.skipShown(TimerPhase.Focus)
        val shown = repo.state.value
        assertEquals(context.getString(R.string.shared_core_invalid_output), shown.notice)

        insertRemoteClear(store, focusId)
        repo.reloadWorkspace(ReplicationMode.IROH)

        assertEquals(shown, repo.state.value)
    }

    @Test
    fun aSkipOfferedForAnEarlierSessionKeepsThePeersNewerOne() = runBlocking {
        val (store, _, repo) = createActiveIrohRepository()
        finishFocus(repo)
        insertRemoteFinishedFocus(store)

        repo.skipShown(TimerPhase.Focus)

        assertPeerFocusKept(repo)
    }

    @Test
    fun aNotificationSkipForAnEarlierSessionKeepsThePeersNewerOne() = runBlocking {
        val (store, _, repo) = createActiveIrohRepository()
        val focusId = finishFocus(repo)
        insertRemoteFinishedFocus(store)
        repo.reloadWorkspace(ReplicationMode.IROH)

        CompletionNotificationActionHandler(repo, {}, {})
            .handle(CompletionNotificationAction.SkipNext, focusId, TimerPhase.Focus)

        assertPeerFocusKept(repo)
    }

    @Test
    fun aSkipShownWithoutASessionKeepsAPeerSessionThatLoadedSince() = runBlocking {
        val (store, _, repo) = createActiveIrohRepository()
        repo.reloadWorkspace(ReplicationMode.IROH)
        repo.selectPhase(TimerPhase.ShortBreak)
        assertEquals(TimerPhase.Focus, repo.state.value.skipDestinationPhase)
        insertRemoteFinishedFocus(store)
        repo.reloadWorkspace(ReplicationMode.IROH)

        repo.skipPhase(TimerPhase.Focus, null)

        assertPeerFocusKept(repo)
    }

    @Test
    fun aFailedRoomFinishWaitsForTheNextUpdate() = runBlocking {
        val (_, controller, repo) = createActiveIrohRepository()
        repo.submitStartText("1 Skip", openEndedDefault = false)
        nowMs += 60_500L
        controller.refreshFails = true
        val before = controller.refreshes

        repeat(3) { assertFalse(repo.finishExpiredTimer()) }

        assertEquals("the tick must not repeat a failed finish", 1, controller.refreshes - before)
        controller.refreshFails = false
        repo.reloadWorkspace(ReplicationMode.IROH)
        assertTrue(repo.finishExpiredTimer())
        assertEquals(TimerPhase.ShortBreak, repo.state.value.settings.selectedPhase)
    }

    @Test
    fun aFailedRoomFinishIsTriedAgainWhenTheAppReturns() = runBlocking {
        val (_, controller, repo) = createActiveIrohRepository()
        repo.submitStartText("1 Skip", openEndedDefault = false)
        nowMs += 60_500L
        controller.refreshFails = true
        assertFalse(repo.finishExpiredTimer())
        controller.refreshFails = false

        repo.onForeground()

        assertTrue(repo.finishExpiredTimer())
    }

    @Test
    fun anEarlierFailureDoesNotKeepARoomFinishFromTheReturnOfTheApp() = runBlocking {
        val repo = createRepositoryWithTwoFailures()

        repo.onForeground()

        assertTrue(repo.finishExpiredTimer())
    }

    @Test
    fun anEarlierFailureDoesNotKeepARoomFinishFromTheNextUpdate() = runBlocking {
        val repo = createRepositoryWithTwoFailures()

        repo.reloadWorkspace(ReplicationMode.IROH)

        assertTrue(repo.finishExpiredTimer())
    }

    // A pause fails on the clock, then the finish of the same session fails on the room.
    private suspend fun createRepositoryWithTwoFailures(): TimerRepository {
        val (_, controller, repo) = createActiveIrohRepository()
        repo.submitStartText("1 Skip", openEndedDefault = false)
        nowMs -= 60L * 60_000L
        repo.toggleTimer()
        assertEquals(context.getString(R.string.local_clock_out_of_range), repo.state.value.notice)
        nowMs += 60L * 60_000L + 60_500L
        controller.refreshFails = true
        assertFalse(repo.finishExpiredTimer())
        assertFalse(repo.finishExpiredTimer())
        controller.refreshFails = false
        return repo
    }

    @Test
    fun aSkipShownForAnEarlierSessionKeepsAPeerSessionThatLoadedSince() = runBlocking {
        val (store, _, repo) = createActiveIrohRepository()
        val focusId = finishFocus(repo)
        assertEquals(focusId, repo.state.value.skipTimerId)
        insertRemoteFinishedFocus(store)
        repo.reloadWorkspace(ReplicationMode.IROH)
        assertEquals(PEER_FOCUS, repo.state.value.skipTimerId)

        repo.skipPhase(TimerPhase.Focus, focusId)

        assertPeerFocusKept(repo)
    }

    /** Taps Skip on the state that is shown now. */
    private suspend fun TimerRepository.skipShown(destination: String) =
        skipPhase(destination, state.value.skipTimerId)

    private suspend fun assertPeerFocusKept(repo: TimerRepository) {
        assertEquals(emptyList<String>(), clearedTimers())
        assertEquals(TimerPhase.ShortBreak, repo.state.value.settings.selectedPhase)
        val stored = requireNotNull(db.timerDao().localState()).canonicalTimerJson
        assertEquals(PEER_FOCUS, json.decodeFromString<CanonicalTimer>(requireNotNull(stored)).id)
    }

    @Test
    fun aSkipOfferedBeforeThePeerFinishedChangesNothing() = runBlocking {
        val (store, _, repo) = createActiveIrohRepository()
        repo.reloadWorkspace(ReplicationMode.IROH)
        val offered = requireNotNull(repo.state.value.skipDestinationPhase)
        assertEquals(TimerPhase.ShortBreak, offered)
        insertRemoteFinishedFocus(store)

        repo.skipPhase(offered, repo.state.value.skipTimerId)

        assertEquals(emptyList<String>(), clearedTimers())
        assertEquals(TimerPhase.ShortBreak, repo.state.value.settings.selectedPhase)
        val stored = requireNotNull(db.timerDao().localState()).canonicalTimerJson
        assertEquals(PEER_FOCUS, json.decodeFromString<CanonicalTimer>(requireNotNull(stored)).id)
        assertEquals(TimerPhase.Focus, repo.state.value.skipDestinationPhase)
    }

    @Test
    fun aSkippedBreakStartsTheNextFocus() = runBlocking {
        val (_, _, repo) = createActiveIrohRepository()
        finishFocus(repo)
        repo.skipShown(TimerPhase.Focus)

        repo.toggleTimer()

        assertEquals(TimerPhase.Focus, repo.state.value.timer?.phase)
        assertEquals(TimerStatus.Running, repo.state.value.timer?.status)
    }

    @Test
    fun settingsSavedBeforeThisVersionStillLoad() {
        val saved = """{"selectedPhase":"short_break","focusMinutes":25}"""

        assertFalse(json.decodeFromString<TimerSettings>(saved).phaseChosenByUser)
        assertFalse(IrohJson.strict.decodeFromString<TimerSettings>(saved).phaseChosenByUser)
    }

    private suspend fun finishFocus(repo: TimerRepository): String {
        repo.submitStartText("1 Skip", openEndedDefault = false)
        val focusId = requireNotNull(repo.state.value.timer?.id)
        nowMs += 30_000L
        repo.finishTimer()
        assertEquals(TimerPhase.ShortBreak, repo.state.value.settings.selectedPhase)
        nowMs += 1_000L
        return focusId
    }

    private suspend fun storedSettings(): TimerSettings =
        json.decodeFromString(requireNotNull(db.timerDao().localState()).settingsJson)

    private suspend fun clearedTimers(): List<String> = db.timerDao().irohOperations(roomId)
        .filter { it.domain == IrohDomain.timer.name }
        .map { json.parseToJsonElement(it.operationJson).jsonObject }
        .filter { it["type"]?.jsonPrimitive?.content == CommandType.Clear }
        .map { requireNotNull(it["timerId"]).jsonPrimitive.content }

    private suspend fun insertRemoteFinishedFocus(store: IrohRoomStore) {
        val start = peerCommand(CommandType.Start, PEER_FOCUS, sequence = 1L, elapsedMs = 0L)
        nowMs += 60_000L
        val finish = peerCommand(CommandType.Finish, PEER_FOCUS, sequence = 2L, elapsedMs = 60_000L)
        nowMs += 1_000L
        store.insertRemoteRecords(roomId, listOf(start, finish).map { IrohOperationRecord.timer("device-linux", it) })
    }

    private suspend fun insertRemoteClear(store: IrohRoomStore, timerId: String) {
        val clear = peerCommand(CommandType.Clear, timerId, sequence = 3L, elapsedMs = 60_000L)
        store.insertRemoteRecords(roomId, listOf(IrohOperationRecord.timer("device-linux", clear)))
    }

    private fun peerCommand(type: String, timerId: String, sequence: Long, elapsedMs: Long) = TimerCommand(
        id = "cmd-$type-$timerId",
        deviceSequence = sequence,
        timerId = timerId,
        type = type,
        phase = TimerPhase.Focus,
        plannedDurationMs = 60_000L,
        occurredAt = Instant.ofEpochMilli(nowMs).toString(),
        hlcWallMs = nowMs,
        hlcCounter = 0L,
        observedElapsedMs = elapsedMs,
    )

    private suspend fun createActiveRoom(dao: TimerDao) {
        val initialLocal = LocalStateEntity(
            deviceId = "device-android",
            settingsJson = IrohJson.strict.encodeToString(TimerSettings()),
            tasksJson = "[]",
            knownTasksJson = "[]",
            hlcWallMs = nowMs,
            hlcCounter = 0L,
        )
        val snapshot = LocalWorkspaceSnapshot(initialLocal)
        val genesis = IrohGenesis(
            canonicalTimer = null,
            history = emptyList(),
            tasks = emptyList(),
            durationsMs = DurationsMs(),
            autoStartBreaks = false,
            selectedTaskId = null,
            hlcWallMs = nowMs,
            hlcCounter = 0L,
        )
        val room = IrohRoomEntity(
            roomId = roomId,
            roomName = "QA Room",
            encryptedRoomSecret = ByteArray(32) { 11 },
            returnStateJson = WorkspaceCodec.encodeReturnState(snapshot),
            roomStateJson = WorkspaceCodec.encodeRoomState(snapshot),
            createdAtMs = nowMs,
            activated = true,
        )
        dao.createIrohRoom(
            room = room,
            genesis = IrohOperationRecord.genesis("device-android", genesis).toIrohEntity(roomId),
            settings = ReplicationSettingsEntity(mode = ReplicationMode.IROH.name, activeRoomId = roomId),
            snapshot = snapshot,
        )
    }

    private fun dispatch(operation: String, input: String): JsonElement {
        if (skipDecisionFails && operation == "timer.completionState.v1") {
            throw SharedCoreException.Operation(operation, "test refuses the skip decision")
        }
        // A stopped Core refuses every later call, as SharedCore does after a trap.
        if (skipDecisionStopsCore && operation == "timer.completionState.v1") coreStopped = true
        if (coreStopped) throw SharedCoreException.Abi("test stopped the shared core during $operation")
        return core.dispatch(operation, input)
    }

    private suspend fun createActiveIrohRepository(): Triple<IrohRoomStore, LocalIrohTestController, TimerRepository> {
        val dao = db.timerDao()
        createActiveRoom(dao)
        val store = IrohRoomStore(
            dao = dao,
            vault = IrohSecretVault(context, "qa065-test-${System.nanoTime()}"),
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

    private companion object {
        const val PEER_FOCUS = "peer-focus"
    }

    private class LocalIrohTestController(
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
            check(!refreshFails) { "Immutable Iroh operation conflict" }
            val projected = store.captureLocalOperations()
            _state.value = _state.value.copy(operationCount = projected.operationCount)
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
}
