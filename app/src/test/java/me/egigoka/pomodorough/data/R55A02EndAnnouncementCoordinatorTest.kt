package me.egigoka.pomodorough.data

import me.egigoka.pomodorough.timer.shouldStopCompletionAlert
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * R55-A02 Lows L1/L2: the end announced while trusted time is missing shares
 * the completion notification id. Its mark is persisted, so a new process
 * does not chime again for the same end, and it is withdrawn once its timer
 * leaves the projection (sign-out, remote stop, another timer). A completion
 * alert replaces it in place and then owns the notification.
 */
class R55A02EndAnnouncementCoordinatorTest {
    @Test
    fun markIsPersistedOncePerEndAndSurvivesRecreation() {
        val fixture = Fixture()

        assertTrue(fixture.coordinator.markEndAnnouncement("timer-1"))
        assertFalse("one end is announced once", fixture.coordinator.markEndAnnouncement("timer-1"))
        val restarted = Fixture(store = fixture.store)

        assertFalse("a new process keeps the mark", restarted.coordinator.markEndAnnouncement("timer-1"))
        assertTrue("another end is announced", restarted.coordinator.markEndAnnouncement("timer-2"))
        assertEquals("timer-2", fixture.store.timerId)
    }

    @Test
    fun missingOrUnknownStoredKeyNeverBlocksAnotherTimer() {
        val missing = Fixture(store = MemoryStore(initial = null))
        assertTrue(missing.coordinator.markEndAnnouncement("timer-1"))
        assertEquals("timer-1", missing.store.timerId)

        val unknown = Fixture(store = MemoryStore(initial = "unknown-timer"))
        assertTrue(unknown.coordinator.markEndAnnouncement("timer-2"))
        assertEquals("timer-2", unknown.store.timerId)
    }

    @Test
    fun failedMarkIsNotAnnouncedAndIsReported() {
        val fixture = Fixture(store = MemoryStore(commits = false))

        assertFalse(fixture.coordinator.markEndAnnouncement("timer-1"))

        assertEquals(listOf(CompletionAlertPersistenceFailure.Save), fixture.failures)
    }

    @Test
    fun announcementStaysWhileItsTimerRunsOrCompletes() {
        val fixture = Fixture()
        fixture.coordinator.markEndAnnouncement("timer-1")

        fixture.coordinator.reconcileEndAnnouncement(timer("timer-1", TimerStatus.Running))
        fixture.coordinator.reconcileEndAnnouncement(timer("timer-1", TimerStatus.Completed))

        assertEquals(0, fixture.cancels)
        assertEquals("timer-1", fixture.store.timerId)
    }

    @Test
    fun timerLeavingProjectionWithdrawsAnnouncement() {
        val leaving = listOf(
            null,
            timer("timer-2", TimerStatus.Running),
            timer("timer-1", TimerStatus.Paused),
            timer("timer-1", TimerStatus.Cancelled),
            timer("timer-1", TimerStatus.Superseded),
        )
        for (next in leaving) {
            val fixture = Fixture()
            fixture.coordinator.markEndAnnouncement("timer-1")

            fixture.coordinator.reconcileEndAnnouncement(next)
            fixture.coordinator.reconcileEndAnnouncement(next)

            assertEquals("withdrawn once for $next", 1, fixture.cancels)
            assertEquals(null, fixture.store.timerId)
            assertTrue("the next end may be announced", fixture.coordinator.markEndAnnouncement("timer-1"))
        }
    }

    @Test
    fun accountClearWithdrawsAnnouncement() {
        val fixture = Fixture()
        fixture.coordinator.markEndAnnouncement("timer-1")

        fixture.coordinator.cancelForAccountClear()

        assertEquals(1, fixture.cancels)
        assertEquals(null, fixture.store.timerId)
    }

    @Test
    fun completionAlertReplacesAnnouncementWithoutCancellingIt() {
        val fixture = Fixture()
        fixture.coordinator.markEndAnnouncement("timer-1")

        fixture.coordinator.markCompletionAlert("timer-1")
        fixture.coordinator.reconcileEndAnnouncement(null)

        assertEquals("the completion notification now owns the id", 0, fixture.cancels)
        assertEquals(null, fixture.store.timerId)
        assertEquals("timer-1", fixture.coordinator.completionAlertTimerId)
    }

    @Test
    fun failedClearKeepsMarkButStillWithdrawsNotification() {
        val store = MemoryStore()
        val fixture = Fixture(store = store)
        fixture.coordinator.markEndAnnouncement("timer-1")
        store.commits = false

        fixture.coordinator.reconcileEndAnnouncement(null)

        assertEquals(1, fixture.cancels)
        assertEquals(listOf(CompletionAlertPersistenceFailure.Clear), fixture.failures)
        assertFalse("no second chime for this end", fixture.coordinator.markEndAnnouncement("timer-1"))
    }

    @Test
    fun trackedCompletionAlertKeepsSharedNotification() {
        val store = MemoryStore()
        val fixture = Fixture(store = store, completionAlert = MemoryStore(initial = "timer-0"))
        fixture.coordinator.markEndAnnouncement("timer-1")

        fixture.coordinator.reconcileEndAnnouncement(timer("timer-0", TimerStatus.Completed))

        assertEquals(0, fixture.cancels)
        assertEquals(null, store.timerId)
    }

    private class Fixture(
        val store: MemoryStore = MemoryStore(),
        completionAlert: MemoryStore = MemoryStore(),
    ) {
        var cancels = 0
        val failures = mutableListOf<CompletionAlertPersistenceFailure>()
        val coordinator = AlarmCoordinator(
            scheduler = object : AlarmSchedulerPort {
                override fun update(timer: CanonicalTimer?) = Unit
                override fun cancel() = Unit
            },
            alertStore = completionAlert,
            notificationCanceller = CompletionNotificationCanceller { cancels += 1 },
            completionAlertPolicy = CompletionAlertPolicy(::shouldStopCompletionAlert),
            eventSink = AlarmCoordinatorEventSink { event ->
                if (event is AlarmCoordinatorEvent.CompletionAlertPersistenceFailed) failures += event.failure
            },
            endAnnouncementStore = store,
        )
    }

    private class MemoryStore(initial: String? = null, var commits: Boolean = true) : CompletionAlertStore {
        var timerId = initial

        override fun load(): String? = timerId

        override fun save(timerId: String?): Boolean {
            if (!commits) return false
            this.timerId = timerId
            return true
        }
    }

    private fun timer(id: String, status: String) = CanonicalTimer(
        id = id,
        phase = TimerPhase.Focus,
        status = status,
        plannedDurationMs = 1_500_000,
        elapsedAtAnchorMs = 0,
        anchorAt = "2026-01-01T00:00:00Z",
    )
}
