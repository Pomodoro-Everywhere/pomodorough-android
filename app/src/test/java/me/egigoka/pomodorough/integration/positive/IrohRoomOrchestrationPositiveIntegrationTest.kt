package me.egigoka.pomodorough.integration.positive

import kotlinx.coroutines.test.runTest
import me.egigoka.pomodorough.data.iroh.IrohConnectionStatus
import me.egigoka.pomodorough.data.iroh.IrohRoomOrchestrationHarness
import me.egigoka.pomodorough.data.iroh.ReplicationMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class IrohRoomOrchestrationPositiveIntegrationTest {
    @Test
    fun roomCreationMutationSyncAndLeaveFollowOneForegroundLifecycle() = runTest {
        val harness = IrohRoomOrchestrationHarness()
        harness.enterForeground()

        harness.orchestration.createRoom("  Team room  ")
        val invite = harness.state.value.invite

        assertEquals(listOf("Team room"), harness.createdNames)
        assertNotNull(invite)
        assertTrue(invite!!.startsWith("pomodorough3."))
        assertEquals(ReplicationMode.IROH, harness.state.value.mode)
        assertEquals(1, harness.startCount)

        harness.orchestration.afterLocalMutation()
        harness.orchestration.syncNow()

        assertEquals(1, harness.roomLogOpenCount)
        assertEquals(2, harness.syncCount)
        val createdRoomId = requireNotNull(harness.room).roomId
        assertTrue(harness.startedContexts.all { it.roomId == createdRoomId })

        harness.orchestration.leaveRoom()

        assertEquals(ReplicationMode.OFFLINE, harness.state.value.mode)
        assertEquals(IrohConnectionStatus.STOPPED, harness.state.value.status)
        assertEquals(2, harness.roomLogOpenCount)
        assertEquals(1, harness.stopCount)
    }
}
