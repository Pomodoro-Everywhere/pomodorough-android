package me.egigoka.pomodorough.data.iroh

import java.io.IOException
import kotlinx.coroutines.test.runTest
import me.egigoka.pomodorough.crash.CrashReporter
import me.egigoka.pomodorough.data.local.IrohRoomEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * R55-AV06: the route card shows a failed action only while it is the latest word on the route.
 * A join that leaves no room is reported by the invite field, and a later successful action
 * replaces the failure with the route's own status.
 */
class R55AV06RouteFailureTest {
    @Test
    fun invalidInviteOnTheOnDeviceRouteLeavesTheCardOnTheRoute() = runTest {
        withHarness(ReplicationMode.OFFLINE) { harness ->
            val before = harness.state.value
            harness.orchestration.joinRoom("pomodorough1:broken")
            assertEquals(before, harness.state.value)
            assertNull("the invite field reports this join", harness.state.value.roomId)
        }
    }

    @Test
    fun invalidInviteOnTheCloudRouteLeavesTheCardOnTheRoute() = runTest {
        withHarness(ReplicationMode.CENTRALIZED) { harness ->
            harness.orchestration.joinRoom("pomodorough1:broken")
            assertEquals(IrohNetworkState(mode = ReplicationMode.CENTRALIZED), harness.state.value)
        }
    }

    @Test
    fun invalidInviteInsideAnOpenRoomNamesTheFailedJoinOnTheCard() = runTest {
        withOpenRoom { harness, roomId ->
            harness.orchestration.joinRoom("pomodorough1:broken")
            assertEquals(roomId, harness.state.value.roomId)
            assertEquals(IrohRouteFailure.ROOM_JOIN, harness.state.value.failure)
        }
    }

    @Test
    fun validInviteWhoseRouteCannotStartAlsoLeavesNoRoom() = runTest {
        // R55-AV28AV29 VL2: a complete invite that fails at bind time reaches the invite field
        // too, so that copy must not blame the invite alone.
        withHarness(ReplicationMode.OFFLINE) { harness ->
            harness.orchestration.initialize()
            harness.enterForeground()
            harness.startFailure = IOException("r55 vl2 bind")
            harness.orchestration.joinRoom(harness.invite())
            assertEquals(1, harness.startCount)
            assertNull("the invite field reports this join", harness.state.value.roomId)
        }
    }

    @Test
    fun successfulRouteChangeEndsAnEarlierFailure() = runTest {
        withHarness(ReplicationMode.CENTRALIZED) { harness ->
            harness.setModeFailure = IOException("r55 av06 route write")
            harness.orchestration.setMode(ReplicationMode.OFFLINE)
            assertEquals(IrohRouteFailure.ROUTE_CHANGE, harness.state.value.failure)
            assertEquals(IrohConnectionStatus.UNAVAILABLE, harness.state.value.status)

            harness.setModeFailure = null
            harness.orchestration.setMode(ReplicationMode.OFFLINE)
            assertEquals(IrohNetworkState(mode = ReplicationMode.OFFLINE), harness.state.value)
        }
    }

    @Test
    fun successfulInviteRefreshEndsAnEarlierRefreshFailure() = runTest {
        withOpenRoom { harness, _ ->
            harness.startFailure = IOException("r55 av06 restart")
            harness.orchestration.refreshInvite()
            assertEquals(IrohRouteFailure.INVITE_REFRESH, harness.state.value.failure)

            harness.startFailure = null
            harness.orchestration.refreshInvite()
            assertNull(harness.state.value.failure)
        }
    }

    private suspend fun withHarness(
        mode: ReplicationMode,
        activeRoomId: String? = null,
        test: suspend (IrohRoomOrchestrationHarness) -> Unit,
    ) {
        val previous = CrashReporter.delegate
        CrashReporter.delegate = {}
        val harness = IrohRoomOrchestrationHarness(initialMode = mode, activeRoomId = activeRoomId)
        try {
            test(harness)
        } finally {
            CrashReporter.delegate = previous
            harness.orchestration.close()
        }
    }

    private suspend fun withOpenRoom(test: suspend (IrohRoomOrchestrationHarness, String) -> Unit) {
        withHarness(ReplicationMode.IROH, activeRoomId = "room-test0001") { harness ->
            val roomId = harness.openValidRoom()
            harness.orchestration.initialize()
            harness.enterForeground()
            harness.await { harness.startCount > 0 }
            harness.orchestration.refreshInvite()
            assertNull(harness.state.value.failure)
            test(harness, roomId)
        }
    }
}

private fun IrohRoomOrchestrationHarness.openValidRoom(): String {
    val roomId = IrohProtocolV1.roomId(checkNotNull(roomSecret))
    room = IrohRoomEntity(
        roomId = roomId,
        roomName = "Test room",
        encryptedRoomSecret = byteArrayOf(1, 2, 3),
        returnStateJson = "return",
        roomStateJson = "room",
        createdAtMs = 1,
        activated = true,
    )
    settings = settings.copy(activeRoomId = roomId)
    snapshot = snapshot.copy(roomId = roomId, roomName = "Test room")
    return roomId
}
