package me.egigoka.pomodorough.data.iroh

import me.egigoka.pomodorough.core.SharedCore
import me.egigoka.pomodorough.data.DurationsMs
import me.egigoka.pomodorough.data.TimerPhase
import me.egigoka.pomodorough.data.TimerSettings
import me.egigoka.pomodorough.data.local.LocalStateEntity
import me.egigoka.pomodorough.data.local.LocalWorkspaceSnapshot
import me.egigoka.pomodorough.data.local.PendingCommandEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * R52-A02: room creation retained the centralized safe-base durations.
 * The room projects 35 minutes, but the copied row keeps the centralized
 * 25-minute safe base, so the repository displays and starts 25 minutes.
 * Room construction and projection updates must clear centralized
 * safe-base metadata; the room owns its canonical settings instead.
 */
class R52A02RoomSafeBaseOwnershipTest {
    private val core by lazy {
        SharedCore.load(
            requireNotNull(javaClass.classLoader?.getResourceAsStream("pomodorough_core.wasm")),
        )
    }
    private val persistence by lazy {
        IrohRoomProjectionPersistence(
            sharedCoreDispatch = { operation, input -> core.dispatch(operation, input) },
            currentTimeMillis = { HeadWallMs },
        )
    }

    @Test
    fun roomDeviceStateClearsCentralizedSafeBaseKeepsRoomDurations() {
        val source = sourceWithCentralizedBase(TimerSettings(focusMinutes = 35))
        val result = persistence.makeRoomDeviceState(source)

        assertRoomDurations(result.local.settingsJson)
        assertSafeBaseCleared(result.local)
        assertEquals(source.local.deviceSequence, result.local.deviceSequence)
    }

    private fun sourceWithCentralizedBase(settings: TimerSettings): LocalWorkspaceSnapshot {
        val local = LocalStateEntity(
            deviceId = "device-1",
            deviceSequence = 7,
            settingsJson = IrohJson.strict.encodeToString(TimerSettings.serializer(), settings),
            safeBaseDurationsJson = IrohJson.strict.encodeToString(DurationsMs.serializer(), DurationsMs()),
            safeCanonicalHeadWallMs = HeadWallMs,
            safeCanonicalHeadCounter = 0,
        )
        return LocalWorkspaceSnapshot(local = local, commands = listOf(centralizedCommand()))
    }

    private fun centralizedCommand() = PendingCommandEntity(
        id = "command-central-1",
        deviceSequence = 7,
        timerId = "timer-central-1",
        type = "start",
        phase = TimerPhase.Focus,
        plannedDurationMs = 1_500_000,
        occurredAt = "2026-01-01T00:00:00Z",
        hlcWallMs = HeadWallMs,
        hlcCounter = 0,
        observedElapsedMs = 0,
    )

    private fun assertRoomDurations(settingsJson: String) {
        val settings = IrohJson.strict.decodeFromString(TimerSettings.serializer(), settingsJson)
        assertEquals(35, settings.focusMinutes)
        assertEquals(2_100_000L, settings.durationMsFor(TimerPhase.Focus))
    }

    private fun assertSafeBaseCleared(local: LocalStateEntity) {
        assertNull(local.safeBaseDurationsJson)
        assertNull(local.safeBaseSelectedTaskId)
        assertNull(local.safeCanonicalHeadWallMs)
        assertNull(local.safeCanonicalHeadCounter)
    }

    private companion object {
        const val HeadWallMs = 1_767_225_600_000L
    }
}
