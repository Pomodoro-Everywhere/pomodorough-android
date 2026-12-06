package me.egigoka.pomodorough.timer

import java.io.IOException
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.test.runTest
import me.egigoka.pomodorough.crash.CrashReporter
import me.egigoka.pomodorough.crash.CrashReportingRuntime
import me.egigoka.pomodorough.data.CanonicalTimer
import me.egigoka.pomodorough.data.TimerStatus
import me.egigoka.pomodorough.ui.CompletionAlertFailure
import me.egigoka.pomodorough.ui.CompletionAlertReporter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class TimerAlarmDeliveryPolicyTest {
    @Test
    fun successfulCompletionShowsExactlyOneNotification() = runTest {
        var completionCalls = 0
        var notificationCalls = 0
        val policy = TimerAlarmDeliveryPolicy(
            completion = ExpiredTimerCompleting {
                completionCalls += 1
                true
            },
            notification = TimerCompletionNotifying {
                notificationCalls += 1
                true
            },
        )

        val result = policy.deliver()

        assertEquals(TimerAlarmDeliveryResult.CompletedAndNotified, result)
        assertEquals(1, completionCalls)
        assertEquals(1, notificationCalls)
    }

    @Test
    fun duplicateOrEarlyDeliveryDoesNotNotify() = runTest {
        val completionResults = ArrayDeque(listOf(true, false))
        var notificationCalls = 0
        val policy = TimerAlarmDeliveryPolicy(
            completion = ExpiredTimerCompleting { completionResults.removeFirst() },
            notification = TimerCompletionNotifying {
                notificationCalls += 1
                true
            },
        )

        assertEquals(TimerAlarmDeliveryResult.CompletedAndNotified, policy.deliver())
        assertEquals(TimerAlarmDeliveryResult.NotExpired, policy.deliver())
        assertEquals(1, notificationCalls)
    }

    // R55-A02: a refused finish may still announce the end; the completion
    // notifier is never used for it.
    @Test
    fun refusedFinishAnnouncesEndAwaitingTrustedTime() = runTest {
        var completionNotifications = 0
        val announced = ArrayDeque(listOf(true, false))
        val policy = TimerAlarmDeliveryPolicy(
            completion = ExpiredTimerCompleting { false },
            notification = TimerCompletionNotifying { completionNotifications += 1; true },
            endAwaitingTrustedTime = TimerCompletionNotifying { announced.removeFirst() },
        )

        assertEquals(TimerAlarmDeliveryResult.EndedAwaitingTrustedTime, policy.deliver())
        assertEquals(TimerAlarmDeliveryResult.NotExpired, policy.deliver())
        assertEquals(0, completionNotifications)
    }

    // R55-L02A02 L3: a failed background announcement is classified like the
    // foreground completion alert. A refused post stays unreported; any other
    // failure sends one fixed-message report per process, with no cause and
    // no exception text. Cancellation propagates.
    @Test
    fun endAnnouncementFailureIsReportedClassifiedAndCancellationPropagates() = runTest {
        val reports = mutableListOf<Throwable>()
        val previous = CrashReporter.delegate
        val previousEnabled = CrashReportingRuntime.reportingEnabled
        CompletionAlertReporter.resetForTest()
        CrashReporter.delegate = { reports += it }
        CrashReportingRuntime.reportingEnabled = true
        try {
            val refused = failingAnnouncement(SecurityException("uid 10123 denied"))
            assertEquals(TimerAlarmDeliveryResult.NotExpired, refused.deliver())
            assertTrue("a refused post is expected and stays unreported", reports.isEmpty())

            repeat(2) {
                assertEquals(
                    TimerAlarmDeliveryResult.NotExpired,
                    failingAnnouncement(IOException("notification service gone for timer-1")).deliver(),
                )
            }
            val report = reports.single()
            assertEquals(CompletionAlertFailure.EndAnnouncementUnexpected.reportMessage, report.message)
            assertNull("the original failure never leaves the device", report.cause)

            val cancellation = CancellationException("alarm cancelled")
            assertSame(cancellation, runCatching { failingAnnouncement(cancellation).deliver() }.exceptionOrNull())
            assertEquals(1, reports.size)
        } finally {
            CrashReporter.delegate = previous
            CrashReportingRuntime.reportingEnabled = previousEnabled
            CompletionAlertReporter.resetForTest()
        }
    }

    private fun failingAnnouncement(failure: Exception) = TimerAlarmDeliveryPolicy(
        completion = ExpiredTimerCompleting { false },
        notification = TimerCompletionNotifying { true },
        endAwaitingTrustedTime = TimerCompletionNotifying { throw failure },
    )

    @Test
    fun completionFailurePropagatesWithoutNotification() = runTest {
        val failure = IOException("database unavailable")
        var notified = false
        val policy = TimerAlarmDeliveryPolicy(
            completion = ExpiredTimerCompleting { throw failure },
            notification = TimerCompletionNotifying {
                notified = true
                true
            },
        )

        val thrown = runCatching { policy.deliver() }.exceptionOrNull()

        assertSame(failure, thrown)
        assertFalse(notified)
    }

    @Test
    fun notificationFailureDoesNotUndoCompletedTimer() = runTest {
        val policy = TimerAlarmDeliveryPolicy(
            completion = ExpiredTimerCompleting { true },
            notification = TimerCompletionNotifying { throw IOException("notifications unavailable") },
        )

        assertEquals(TimerAlarmDeliveryResult.CompletedWithoutNotification, policy.deliver())
    }

    @Test
    fun deniedNotificationReportsCompletedWithoutNotification() = runTest {
        val policy = TimerAlarmDeliveryPolicy(
            completion = ExpiredTimerCompleting { true },
            notification = TimerCompletionNotifying { false },
        )

        assertEquals(TimerAlarmDeliveryResult.CompletedWithoutNotification, policy.deliver())
    }

    @Test
    fun autoStartedTimerSuppressesCompletionNotification() = runTest {
        var notificationCalls = 0
        val policy = TimerAlarmDeliveryPolicy(
            completion = ExpiredTimerCompleting { true },
            notification = TimerCompletionNotifying {
                notificationCalls += 1
                true
            },
            shouldNotify = { shouldPostCompletionAlert(timer(TimerStatus.Running, "next-break")) },
        )

        assertEquals(TimerAlarmDeliveryResult.CompletedWithActiveReplacement, policy.deliver())
        assertEquals(0, notificationCalls)
    }

    @Test
    fun differentActiveTimerStopsExistingCompletionAlert() {
        assertTrue(shouldStopCompletionAlert("completed-focus", timer(TimerStatus.Running, "next-break")))
        assertTrue(shouldStopCompletionAlert("completed-focus", timer(TimerStatus.Paused, "next-break")))
        assertTrue(shouldStopCompletionAlert("same-timer", timer(TimerStatus.Running, "same-timer")))
        assertTrue(shouldStopCompletionAlert("completed-focus", timer(TimerStatus.Completed, "next-break")))
        assertTrue(shouldStopCompletionAlert("completed-focus", null))
        assertFalse(shouldStopCompletionAlert("same-timer", timer(TimerStatus.Completed, "same-timer")))
        assertFalse(shouldStopCompletionAlert(null, timer(TimerStatus.Completed, "same-timer")))
    }

    @Test
    fun concurrentDuplicateDeliveriesCompleteAndNotifyOnce() = runTest {
        val completionMutex = Mutex()
        val completed = AtomicBoolean(false)
        val notificationCalls = AtomicInteger(0)
        val ready = AtomicInteger(0)
        val start = CompletableDeferred<Unit>()
        val policy = TimerAlarmDeliveryPolicy(
            completion = ExpiredTimerCompleting {
                ready.incrementAndGet()
                start.await()
                completionMutex.withLock {
                    if (completed.get()) false else {
                        completed.set(true)
                        true
                    }
                }
            },
            notification = TimerCompletionNotifying {
                notificationCalls.incrementAndGet()
                true
            },
        )

        val attempts = List(8) { async(Dispatchers.Default) { policy.deliver() } }
        while (ready.get() < attempts.size) Thread.yield()
        start.complete(Unit)
        val results = attempts.awaitAll()

        assertEquals(1, results.count { it == TimerAlarmDeliveryResult.CompletedAndNotified })
        assertEquals(7, results.count { it == TimerAlarmDeliveryResult.NotExpired })
        assertEquals(1, notificationCalls.get())
    }

    @Test
    fun notificationPermissionPolicyMatchesPlatformRequirement() {
        assertTrue(SystemTimerCompletionNotifier.canPostNotification(32, permissionGranted = false))
        assertFalse(SystemTimerCompletionNotifier.canPostNotification(33, permissionGranted = false))
        assertTrue(SystemTimerCompletionNotifier.canPostNotification(33, permissionGranted = true))
    }

    @Test
    fun coldProcessAlarmInitializesBeforeMatchingDurableTimer() = runTest {
        var currentTimerId: String? = null
        var finishCalls = 0

        val completed = completeMatchingExpiredTimer(
            expectedTimerId = "timer-1",
            initialize = { currentTimerId = "timer-1" },
            currentTimerId = { currentTimerId },
            finish = {
                finishCalls += 1
                true
            },
        )

        assertTrue(completed)
        assertEquals(1, finishCalls)
    }

    @Test
    fun coldProcessAlarmRejectsDifferentTimerAfterInitialization() = runTest {
        var currentTimerId: String? = null
        var finishCalls = 0

        val completed = completeMatchingExpiredTimer(
            expectedTimerId = "stale-timer",
            initialize = { currentTimerId = "current-timer" },
            currentTimerId = { currentTimerId },
            finish = {
                finishCalls += 1
                true
            },
        )

        assertFalse(completed)
        assertEquals(0, finishCalls)
    }

    @Test
    fun notificationFailureIsReportedToCrashReporter() = runTest {
        val reported = mutableListOf<Throwable>()
        val previous = CrashReporter.delegate
        CrashReporter.delegate = reported::add
        try {
            val policy = TimerAlarmDeliveryPolicy(
                completion = ExpiredTimerCompleting { true },
                notification = TimerCompletionNotifying { throw IOException("sound failed") },
            )
            assertEquals(TimerAlarmDeliveryResult.CompletedWithoutNotification, policy.deliver())
            assertEquals(1, reported.size)
        } finally {
            CrashReporter.delegate = previous
        }
    }

    @Test
    fun cancellationPropagatesWithoutReport() = runTest {
        val reported = mutableListOf<Throwable>()
        val previous = CrashReporter.delegate
        CrashReporter.delegate = reported::add
        try {
            val cancellation = CancellationException("gone")
            val policy = TimerAlarmDeliveryPolicy(
                completion = ExpiredTimerCompleting { true },
                notification = TimerCompletionNotifying { throw cancellation },
            )
            val failure = runCatching { policy.deliver() }.exceptionOrNull()
            assertSame(cancellation, failure)
            assertTrue(reported.isEmpty())
        } finally {
            CrashReporter.delegate = previous
        }
    }

    @Test
    fun onReceiveLaunchRethrowsCancellationBeforeGenericCatch() {
        // Structural pin: onReceive runs on a BroadcastReceiver (no JVM
        // harness here); a dropped guard must still fail fast.
        // Accepted risk: behavioral onReceive launch lives in androidTest;
        // this JVM pin only guards catch ordering.
        val root = sequenceOf(java.io.File("src/main/java"), java.io.File("app/src/main/java"))
            .firstOrNull(java.io.File::isDirectory)
        val source = java.io.File(
            checkNotNull(root) { "production source root" },
            "me/egigoka/pomodorough/timer/TimerAlarmReceiver.kt",
        ).readText()
        val start = source.indexOf("fun onReceive(")
        assertTrue(start >= 0)
        val window = source.drop(start).take(1_600)
        val cancel = window.indexOf("catch (error: CancellationException)")
        val generic = window.indexOf("catch (error: Exception)")
        assertTrue(cancel >= 0 && generic >= 0 && cancel < generic)
    }

    @Test
    fun stopSoundBroadcastIsRecognizedExactly() {
        assertTrue(TimerAlarmReceiver.isStopSoundAction(TimerAlarmReceiver.StopSoundAction))
        assertFalse(TimerAlarmReceiver.isStopSoundAction(null))
        assertFalse(TimerAlarmReceiver.isStopSoundAction("me.egigoka.pomodorough.TIMER_ALARM"))
    }

    private fun timer(status: String, id: String) = CanonicalTimer(
        id = id,
        phase = "focus",
        status = status,
        plannedDurationMs = 60_000,
        elapsedAtAnchorMs = 0,
        anchorAt = "2026-01-01T00:00:00Z",
    )
}
