package me.egigoka.pomodorough.data.iroh

import computer.iroh.Endpoint
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import me.egigoka.pomodorough.data.local.IrohRoomEntity
import me.egigoka.pomodorough.data.local.ReplicationSettingsEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class IrohInviteRelayRefreshTest {
    @Test
    fun startAwaitsOnlineBeforeMintingInitialTicketWhenRelayIsNotReady() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        var relayReady = false
        var awaitCalls = 0
        val binding = object : IrohEndpointBinding {
            override suspend fun bind(): Endpoint = IrohSyncTestEndpoint()
            override fun hasRelayUrl(endpoint: Endpoint): Boolean = relayReady
            override suspend fun awaitOnline(endpoint: Endpoint, timeoutMs: Long) {
                awaitCalls += 1
                relayReady = true
            }
            override fun ticket(endpoint: Endpoint): String =
                if (relayReady) "ticket-with-relay" else "ticket-no-relay"
        }
        val lifecycle = IrohEndpointLifecycle(
            binding = binding,
            onEvent = {},
            dispatcher = dispatcher,
            initialOnlineTimeoutMs = 5_000L,
            lateRelayTimeoutMs = 10_000L,
        )
        try {
            val ticket = lifecycle.start(
                nextContext = IrohServiceContext("room-1", ByteArray(32) { 1 }, "device-1", null),
                startPeriodicSync = false,
                acceptLoop = { _, _ -> awaitCancellation() },
                periodicSync = { _ -> awaitCancellation() },
            )
            assertEquals(1, awaitCalls)
            assertEquals("ticket-with-relay", ticket)
        } finally {
            lifecycle.close()
        }
    }

    @Test
    fun lateRelayDiscoveryRefreshesTicketAndEmitsTicketRefreshedEvent() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        var relayReady = false
        var awaitCalls = 0
        val lateRelayGate = CompletableDeferred<Unit>()
        val events = mutableListOf<IrohEndpointEvent>()
        val binding = object : IrohEndpointBinding {
            override suspend fun bind(): Endpoint = IrohSyncTestEndpoint()
            override fun hasRelayUrl(endpoint: Endpoint): Boolean = relayReady
            override suspend fun awaitOnline(endpoint: Endpoint, timeoutMs: Long) {
                awaitCalls += 1
                if (awaitCalls >= 2) {
                    lateRelayGate.await()
                    relayReady = true
                }
            }
            override fun ticket(endpoint: Endpoint): String =
                if (relayReady) "ticket-with-late-relay" else "ticket-no-relay"
        }
        val lifecycle = IrohEndpointLifecycle(
            binding = binding,
            onEvent = { events += it },
            dispatcher = dispatcher,
            initialOnlineTimeoutMs = 1_000L,
            lateRelayTimeoutMs = 10_000L,
        )
        try {
            val initialTicket = lifecycle.start(
                nextContext = IrohServiceContext("room-1", ByteArray(32) { 1 }, "device-1", null),
                startPeriodicSync = false,
                acceptLoop = { _, _ -> awaitCancellation() },
                periodicSync = { _ -> awaitCancellation() },
            )
            assertEquals("ticket-no-relay", initialTicket)
            runCurrent()
            lateRelayGate.complete(Unit)
            runCurrent()
            val refreshed = events.filterIsInstance<IrohEndpointEvent.TicketRefreshed>().single()
            assertEquals("room-1", refreshed.roomId)
            assertEquals("ticket-with-late-relay", refreshed.endpointTicket)
            assertEquals("ticket-with-late-relay", lifecycle.session()?.endpointTicket)
        } finally {
            lifecycle.close()
        }
    }

    @Test
    fun orchestrationRefreshesPublishedInviteWhenEndpointDiscoversRelayTicket() = runTest {
        val ticketUpdates = MutableStateFlow<Pair<String, String>?>(null)
        val secret = ByteArray(32) { (it + 7).toByte() }
        val roomId = IrohProtocolV1.roomId(secret)
        val harness = IrohRoomOrchestrationHarness(
            initialMode = ReplicationMode.OFFLINE,
            activeRoomId = null,
        )
        val state = harness.state
        val orchestration = IrohRoomOrchestration(
            service = IrohRoomServicePort(
                state = state,
                publishState = { state.value = it },
                transformState = { transform -> state.value = transform(state.value) },
                start = { _, _ -> "ticket-initial-no-relay" },
                stop = {},
                close = {},
                stopIf = {},
                join = { harness.capturedProjection },
                endpointIdForTicket = { "endpoint-1" },
                syncNow = {},
                endpointTicket = ticketUpdates,
            ),
            persistence = IrohRoomPersistencePort(
                localState = { harness.local },
                room = { harness.room?.takeIf { r -> r.roomId == it } },
                replicationSettings = { harness.settings },
                discardIncompleteRooms = {},
                setMode = {},
                snapshot = { harness.snapshot.copy(roomId = it) },
                captureLocalOperations = { harness.capturedProjection },
                createRoom = { name ->
                    val created = IrohRoomEntity(
                        roomId = roomId,
                        roomName = name,
                        encryptedRoomSecret = byteArrayOf(1, 2, 3),
                        returnStateJson = "return",
                        roomStateJson = "room",
                        createdAtMs = 1,
                        activated = true,
                    )
                    harness.room = created
                    harness.settings = ReplicationSettingsEntity(mode = ReplicationMode.IROH.name, activeRoomId = roomId)
                    created to harness.capturedProjection
                },
                activeRoom = { harness.room },
                activeRoomSecret = { secret.copyOf() },
                prepareJoinedRoom = { _, _ -> error("unused") },
                discardIncompleteInactiveRoom = {},
                leaveActiveRoom = {},
                clearAccountData = {},
            ),
        )
        try {
            orchestration.onForeground()
            orchestration.createRoom("Alpine Room")
            val initialInvite = state.value.invite
            assertNotNull(initialInvite)
            assertEquals("ticket-initial-no-relay", IrohRoomInvite.decode(initialInvite!!).endpointTicket)

            ticketUpdates.value = roomId to "ticket-discovered-relay"
            withTimeout(5_000L) {
                while (state.value.invite == initialInvite) {
                    kotlinx.coroutines.delay(10)
                }
            }
            val updatedInvite = state.value.invite
            assertNotNull(updatedInvite)
            assertTrue(updatedInvite != initialInvite)
            assertEquals("ticket-discovered-relay", IrohRoomInvite.decode(updatedInvite!!).endpointTicket)
        } finally {
            orchestration.close()
        }
    }

    @Test
    fun orchestrationRoutesVaultExceptionDuringAutomaticInviteRefreshToRecovery() = runTest {
        val ticketUpdates = MutableStateFlow<Pair<String, String>?>(null)
        val secret = ByteArray(32) { (it + 3).toByte() }
        val roomId = IrohProtocolV1.roomId(secret)
        var failVault = false
        val harness = IrohRoomOrchestrationHarness(
            initialMode = ReplicationMode.OFFLINE,
            activeRoomId = null,
        )
        val state = harness.state
        val orchestration = IrohRoomOrchestration(
            service = IrohRoomServicePort(
                state = state,
                publishState = { state.value = it },
                transformState = { transform -> state.value = transform(state.value) },
                start = { _, _ -> "ticket-initial" },
                stop = {},
                close = {},
                stopIf = {},
                join = { harness.capturedProjection },
                endpointIdForTicket = { "endpoint-1" },
                syncNow = {},
                endpointTicket = ticketUpdates,
            ),
            persistence = IrohRoomPersistencePort(
                localState = { harness.local },
                room = { harness.room?.takeIf { r -> r.roomId == it } },
                replicationSettings = { harness.settings },
                discardIncompleteRooms = {},
                setMode = {},
                snapshot = { harness.snapshot.copy(roomId = it) },
                captureLocalOperations = { harness.capturedProjection },
                createRoom = { name ->
                    val created = IrohRoomEntity(
                        roomId = roomId,
                        roomName = name,
                        encryptedRoomSecret = byteArrayOf(1, 2, 3),
                        returnStateJson = "return",
                        roomStateJson = "room",
                        createdAtMs = 1,
                        activated = true,
                    )
                    harness.room = created
                    harness.settings = ReplicationSettingsEntity(mode = ReplicationMode.IROH.name, activeRoomId = roomId)
                    created to harness.capturedProjection
                },
                activeRoom = { harness.room },
                activeRoomSecret = {
                    if (failVault) {
                        throw IrohSecretVaultException(
                            IrohIdentityRecoveryKind.KEY_INVALIDATED_OR_MISSING,
                            IllegalStateException("vault unreadable"),
                        )
                    }
                    secret.copyOf()
                },
                prepareJoinedRoom = { _, _ -> error("unused") },
                discardIncompleteInactiveRoom = {},
                leaveActiveRoom = {},
                clearAccountData = {},
            ),
        )
        try {
            orchestration.onForeground()
            orchestration.createRoom("Vault Test Room")
            failVault = true
            ticketUpdates.value = roomId to "ticket-with-relay"
            withTimeout(5_000L) {
                while (state.value.identityRecovery == null) {
                    kotlinx.coroutines.delay(10)
                }
            }
            assertEquals(IrohIdentityRecoveryKind.KEY_INVALIDATED_OR_MISSING, state.value.identityRecovery)
        } finally {
            orchestration.close()
        }
    }
}
