package me.egigoka.pomodorough.data.iroh

import computer.iroh.Endpoint
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.test.runTest
import me.egigoka.pomodorough.crash.CrashReporter
import me.egigoka.pomodorough.data.IrohEventLogDelta
import me.egigoka.pomodorough.data.IrohEventLogHello
import me.egigoka.pomodorough.data.local.IrohPeerEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class IrohReplicationServiceTest {
    @Test
    fun retryDelayCapsFinalJitteredValue() {
        assertEquals(15_000L, cappedRetryDelayMs(15_000L, 0L))
        assertEquals(60_000L, cappedRetryDelayMs(60_000L, 12_000L))
        assertEquals(60_000L, cappedRetryDelayMs(55_000L, 11_000L))
        assertThrows(IllegalArgumentException::class.java) {
            cappedRetryDelayMs(1_000L, -1L)
        }
    }

    @Test
    fun transformStateDerivesTheChangeFromTheCurrentState() {
        // R54-A10: the invite collector's change applies to the state current at write time.
        val service = IrohReplicationService(store = FakeStore(), binding = NoopBinding(), onProjection = {})
        val newer = IrohNetworkState(roomId = "room-test0001", failure = IrohRouteFailure.PEER_SYNC)
        service.replaceState(newer)
        service.transformState { current -> current.copy(invite = "invite-1") }
        assertEquals(newer.copy(invite = "invite-1"), service.state.value)
    }

    @Test
    fun transformStateRetriesOnAWriteThatLandsDuringTheTransform() {
        // R54-A10: a write that lands while the change is computed survives, because the change
        // is computed again on the newer state.
        val service = IrohReplicationService(store = FakeStore(), binding = NoopBinding(), onProjection = {})
        service.replaceState(IrohNetworkState(roomId = "room-test0001", failure = IrohRouteFailure.INVITE_REFRESH))
        var calls = 0
        service.transformState { current ->
            calls += 1
            if (calls == 1) service.replaceState(current.copy(failure = IrohRouteFailure.PEER_SYNC))
            current.copy(invite = "invite-1")
        }
        assertEquals(
            IrohNetworkState(roomId = "room-test0001", failure = IrohRouteFailure.PEER_SYNC, invite = "invite-1"),
            service.state.value,
        )
        assertEquals(2, calls)
    }

    @Test
    fun listeningDuringJoinDoesNotFinishTheTransition() = runTest {
        val service = IrohReplicationService(store = FakeStore(), binding = NoopBinding(), onProjection = {})
        service.replaceState(IrohNetworkState(roomId = "room-test0001", transitioning = true))
        service.updateState(IrohConnectionStatus.LISTENING, roomId = "room-test0001")
        assertTrue(service.state.value.transitioning)
    }

    @Test
    fun updateStateOrdinarySnapshotFailureStaysSilentAndPublishesStatus() = runTest {
        val reported = mutableListOf<Throwable>()
        val previous = CrashReporter.delegate
        CrashReporter.delegate = reported::add
        try {
            val service = IrohReplicationService(
                store = FakeStore(snapshotFailure = IOException("storage gone")),
                binding = NoopBinding(),
                onProjection = {},
            )
            service.updateState(
                IrohConnectionStatus.LISTENING,
                roomId = "room-test0001",
                endpointMark = "mark-1",
                failure = IrohRouteFailure.SAVED_PEERS_READ,
            )
            assertTrue(reported.isEmpty())
            assertEquals(IrohConnectionStatus.LISTENING, service.state.value.status)
            assertEquals("room-test0001", service.state.value.roomId)
            assertEquals("mark-1", service.state.value.endpointMark)
            assertEquals(IrohRouteFailure.SAVED_PEERS_READ, service.state.value.failure)
        } finally {
            CrashReporter.delegate = previous
        }
    }

    @Test
    fun nextStatusWithoutAFailureEndsTheEarlierFailure() = runTest {
        // R55-AV06: the route card shows a failure only until the next status event without one.
        val service = IrohReplicationService(store = FakeStore(), binding = NoopBinding(), onProjection = {})
        service.replaceState(
            IrohNetworkState(
                status = IrohConnectionStatus.UNAVAILABLE,
                failure = IrohRouteFailure.PEER_ACCEPT_STOPPED,
            ),
        )
        service.updateState(IrohConnectionStatus.LISTENING, roomId = null)
        assertEquals(IrohConnectionStatus.LISTENING, service.state.value.status)
        assertEquals(null, service.state.value.failure)
    }

    @Test
    fun updateStateCancellationPropagatesWithoutPublishing() = runTest {
        val reported = mutableListOf<Throwable>()
        val previous = CrashReporter.delegate
        CrashReporter.delegate = reported::add
        try {
            val cancellation = CancellationException("gone")
            val service = IrohReplicationService(
                store = FakeStore(snapshotFailure = cancellation),
                binding = NoopBinding(),
                onProjection = {},
            )
            val before = service.state.value
            val failure = runCatching {
                service.updateState(IrohConnectionStatus.LISTENING, roomId = "room-test0001")
            }.exceptionOrNull()
            assertSame(cancellation, failure)
            assertTrue(reported.isEmpty())
            assertEquals(before, service.state.value)
        } finally {
            CrashReporter.delegate = previous
        }
    }

    @Test
    fun updateStateConflictSnapshotForcesConflictStatus() = runTest {
        val service = IrohReplicationService(
            store = FakeStore(
                snapshotState = IrohNetworkState(
                    roomId = "room-test0001",
                    conflict = IrohConflictEvidence(
                        domain = IrohDomain.timer,
                        id = "timer-1",
                        localDigest = "local",
                        receivedDigest = "remote",
                        detectedAtMs = 1,
                    ),
                ),
            ),
            binding = NoopBinding(),
            onProjection = {},
        )
        service.updateState(IrohConnectionStatus.LISTENING, roomId = "room-test0001")
        assertEquals(IrohConnectionStatus.CONFLICT, service.state.value.status)
        assertEquals("room-test0001", service.state.value.roomId)
    }

    @Test
    fun recoveryRequiredReplacesAFailureRecordedWhileTheEndpointBinds() = runTest {
        // R55-AV06, R55-AV28AV29 VL1: the recovery card is the latest word on the route, so a
        // failure written before the vault refused the identity must not stay beside it.
        lateinit var service: IrohReplicationService
        val binding = object : IrohEndpointBinding {
            override suspend fun bind(): Endpoint {
                service.transformState { it.copy(failure = IrohRouteFailure.PEER_SYNC) }
                throw IrohSecretVaultException(IrohIdentityRecoveryKind.KEY_INVALIDATED_OR_MISSING)
            }

            override fun ticket(endpoint: Endpoint): String = error("unreachable")
        }
        service = IrohReplicationService(store = FakeStore(), binding = binding, onProjection = {})
        try {
            val failure = runCatching {
                service.start(IrohServiceContext("room-test0001", ByteArray(32) { 7 }, "device", null))
            }.exceptionOrNull()
            assertTrue(failure is IrohSecretVaultException)
            assertEquals(null, service.state.value.failure)
            assertEquals(IrohIdentityRecoveryKind.KEY_INVALIDATED_OR_MISSING, service.state.value.identityRecovery)
            assertEquals(IrohConnectionStatus.UNAVAILABLE, service.state.value.status)
        } finally {
            service.close()
        }
    }

    private class FakeStore(
        private val snapshotState: IrohNetworkState = IrohNetworkState(),
        private val snapshotFailure: Throwable? = null,
    ) : IrohReplicationStore {
        override suspend fun upsertPeer(peer: IrohPeerEntity) = Unit

        override suspend fun inventory(
            roomId: String,
            after: String?,
            limit: Int,
        ): Pair<List<IrohInventoryEntry>, String?> = emptyList<IrohInventoryEntry>() to null

        override suspend fun operations(
            roomId: String,
            references: List<IrohInventoryReference>,
        ): List<IrohOperationRecord> = emptyList()

        override suspend fun peers(roomId: String): List<IrohPeerEntity> = emptyList()

        override suspend fun snapshot(roomId: String): IrohNetworkState {
            snapshotFailure?.let { throw it }
            return snapshotState
        }

        override suspend fun hasGenesis(roomId: String): Boolean = true

        override suspend fun missingReferences(
            roomId: String,
            remote: List<IrohInventoryEntry>,
        ): List<IrohInventoryReference> = emptyList()

        override suspend fun insertRemoteRecords(roomId: String, records: List<IrohOperationRecord>) = Unit

        override suspend fun refreshProjection(roomId: String): IrohRoomProjection =
            error("unreachable")

        override suspend fun activateJoinedRoom(roomId: String, copy: IrohEventLogDelta): IrohRoomProjection =
            error("unreachable")

        override suspend fun roomLogHello(roomId: String, keyEpoch: Long): IrohEventLogHello =
            error("unreachable")

        override suspend fun roomLogDelta(
            roomId: String,
            remote: IrohEventLogHello,
            keyEpoch: Long,
        ): IrohEventLogDelta = error("unreachable")

        override suspend fun applyRoomLogDelta(
            roomId: String,
            delta: IrohEventLogDelta,
            onStored: suspend () -> Unit,
        ) = error("unreachable")
    }

    private class NoopBinding : IrohEndpointBinding {
        override suspend fun bind(): Endpoint = error("unreachable")

        override fun ticket(endpoint: Endpoint): String = error("unreachable")
    }
}
