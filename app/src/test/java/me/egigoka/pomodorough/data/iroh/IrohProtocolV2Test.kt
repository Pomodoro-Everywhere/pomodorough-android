package me.egigoka.pomodorough.data.iroh

import java.time.Instant
import me.egigoka.pomodorough.data.CanonicalTimer
import me.egigoka.pomodorough.data.CommandType
import me.egigoka.pomodorough.data.DurationsMs
import me.egigoka.pomodorough.data.HistoryItem
import me.egigoka.pomodorough.data.TimerCommand
import me.egigoka.pomodorough.data.TimerPhase
import me.egigoka.pomodorough.data.TimerStatus
import me.egigoka.pomodorough.data.iroh.protocol.IrohProtocolV2
import me.egigoka.pomodorough.data.iroh.protocol.OutdatedIrohInviteException
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class IrohProtocolV2Test {
    @Test
    fun versionTwoConstantsAndUnchangedDigestVectorsMatchSpec() {
        assertEquals(2, IrohProtocolV2.Version)
        assertArrayEquals("me.egigoka.pomodorough/sync/2".encodeToByteArray(), IrohProtocolV2.Alpn)
        assertEquals("pomodorough3.", IrohProtocolV2.InvitePrefix)
        val secret = ByteArray(32) { it.toByte() }
        assertEquals("Z_qLtnvZQsi-d2Giw1lvj7yy1x20hyE4jUgODkFsQBs", IrohProtocolV2.roomId(secret))
    }

    @Test
    fun invitesOfOlderAppsThrowOutdatedException() {
        val secret = ByteArray(32) { it.toByte() }
        val roomId = IrohProtocolV2.roomId(secret)
        listOf(1, 2).forEach { version ->
            val payload =
                """{"v":$version,"roomId":"$roomId","endpointTicket":"endpoint-ticket","roomSecret":"${Base64Url.encode(secret)}"}"""
            assertThrows(OutdatedIrohInviteException::class.java) {
                IrohRoomInvite.decode("pomodorough1." + Base64Url.encode(payload.encodeToByteArray()))
            }
        }
    }

    @Test
    fun openEndedFocusStartChangesDigestAndRejectsBreaks() {
        val occurredAt = "2026-12-23T09:00:00Z"
        val normal = IrohOperationRecord.timer(
            "device-test0001",
            TimerCommand(
                id = "command-test0001",
                deviceSequence = 1,
                timerId = "timer-test0001",
                type = CommandType.Start,
                phase = TimerPhase.Focus,
                plannedDurationMs = 1_500_000L,
                occurredAt = occurredAt,
                hlcWallMs = Instant.parse(occurredAt).toEpochMilli(),
                hlcCounter = 0,
                observedElapsedMs = 0,
            ),
        )
        val open = IrohOperationRecord.timer(
            "device-test0001",
            normal.decodeOperation<TimerCommand>().copy(openEnded = true),
        )
        open.validate()
        assertEquals(open, IrohOperationRecord.fromJson(open.toJson()))
        assertNotEquals(normal.digest(), open.digest())

        val invalidBreak = IrohOperationRecord.timer(
            "device-test0001",
            normal.decodeOperation<TimerCommand>().copy(phase = TimerPhase.ShortBreak, openEnded = true),
        )
        assertThrows(IllegalArgumentException::class.java) {
            IrohOperationRecord.fromJson(invalidBreak.toJson())
        }
    }

    @Test
    fun genesisAcceptsStartedAtAndOpenEndedOnTimerAndHistory() {
        val record = IrohOperationRecord.genesis(
            "device-test0001",
            IrohGenesis(
                canonicalTimer = CanonicalTimer(
                    id = "timer-test0001",
                    phase = TimerPhase.Focus,
                    status = TimerStatus.Running,
                    plannedDurationMs = 1_500_000L,
                    elapsedAtAnchorMs = 2_000_000L,
                    anchorAt = "2026-12-23T09:33:20Z",
                    startedAt = "2026-12-23T09:00:00Z",
                    openEnded = true,
                ),
                history = listOf(
                    HistoryItem(
                        id = "history-test0001",
                        timerId = "timer-prev0001",
                        commandId = "command-prev0001",
                        phase = TimerPhase.Focus,
                        status = TimerStatus.Completed,
                        plannedDurationMs = 1_500_000L,
                        completedAt = "2026-12-23T08:50:00Z",
                        endedAt = "2026-12-23T08:50:00Z",
                        elapsedMs = 3_000_000L,
                        startedAt = "2026-12-23T08:00:00Z",
                        openEnded = true,
                    ),
                ),
                tasks = emptyList(),
                durationsMs = DurationsMs(),
                autoStartBreaks = false,
                hlcWallMs = 1_766_482_400_000L,
                hlcCounter = 0,
            ),
        )
        assertEquals(record, IrohOperationRecord.fromJson(record.toJson()))
    }
}
