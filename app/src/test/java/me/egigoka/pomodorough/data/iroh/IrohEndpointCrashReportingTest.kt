package me.egigoka.pomodorough.data.iroh

import computer.iroh.Endpoint
import computer.iroh.NoHandle
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import me.egigoka.pomodorough.crash.CrashReporter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class IrohEndpointCrashReportingTest {
    @Test
    fun unexpectedBindFailureIsReported() = runTest {
        val reported = mutableListOf<Throwable>()
        val previous = CrashReporter.delegate
        CrashReporter.delegate = reported::add
        val events = mutableListOf<IrohEndpointEvent>()
        val lifecycle = IrohEndpointLifecycle(
            FailingBinding(RuntimeException("native bind failed")),
            { events += it },
            StandardTestDispatcher(testScheduler),
        )
        try {
            val failure = runCatching {
                lifecycle.start(
                    IrohServiceContext("room", ByteArray(32) { 7 }, "device", null),
                    true,
                    { _, _ -> awaitCancellation() },
                    { awaitCancellation() },
                )
            }.exceptionOrNull()
            runCurrent()
            assertTrue(failure is RuntimeException)
            assertEquals(1, reported.size)
            assertTrue(events.any {
                it is IrohEndpointEvent.Status && it.status == IrohConnectionStatus.UNAVAILABLE
            })
        } finally {
            CrashReporter.delegate = previous
            lifecycle.close()
        }
    }

    @Test
    fun vaultBindFailureStaysSilentAndRequestsRecovery() = runTest {
        val reported = mutableListOf<Throwable>()
        val previous = CrashReporter.delegate
        CrashReporter.delegate = reported::add
        val events = mutableListOf<IrohEndpointEvent>()
        val lifecycle = IrohEndpointLifecycle(
            FailingBinding(IrohSecretVaultException(IrohIdentityRecoveryKind.ENDPOINT_CORRUPTED)),
            { events += it },
            StandardTestDispatcher(testScheduler),
        )
        try {
            val failure = runCatching {
                lifecycle.start(
                    IrohServiceContext("room", ByteArray(32) { 7 }, "device", null),
                    true,
                    { _, _ -> awaitCancellation() },
                    { awaitCancellation() },
                )
            }.exceptionOrNull()
            runCurrent()
            assertTrue(failure is IrohSecretVaultException)
            assertTrue(reported.isEmpty())
            assertTrue(events.any {
                it is IrohEndpointEvent.RecoveryRequired &&
                    it.kind == IrohIdentityRecoveryKind.ENDPOINT_CORRUPTED
            })
        } finally {
            CrashReporter.delegate = previous
            lifecycle.close()
        }
    }

    @Test
    fun bindAndTicketFailureStatusesCarryTypedFailures() = runTest {
        // R54-A13, R55-AV06: these Status events reach UI state, so they carry a typed reason, never text.
        val bind = unavailableFailures(FailingBinding(RuntimeException(NativeErrorText)), true)
        val ticket = unavailableFailures(
            TicketFailingBinding(IrohShutdownFailingEndpoint(), RuntimeException(NativeErrorText)),
            false,
        )
        assertEquals(listOf(IrohRouteFailure.ENDPOINT_START), bind.distinct())
        assertEquals(listOf(IrohRouteFailure.ENDPOINT_TICKET), ticket.distinct())
    }

    private suspend fun TestScope.unavailableFailures(
        binding: IrohEndpointBinding,
        startPeriodicSync: Boolean,
    ): List<IrohRouteFailure?> {
        val previous = CrashReporter.delegate
        CrashReporter.delegate = {}
        val events = mutableListOf<IrohEndpointEvent>()
        val lifecycle = IrohEndpointLifecycle(binding, { events += it }, StandardTestDispatcher(testScheduler))
        try {
            runCatching {
                lifecycle.start(
                    IrohServiceContext("room", ByteArray(32) { 7 }, "device", null),
                    startPeriodicSync,
                    { _, _ -> awaitCancellation() },
                    { awaitCancellation() },
                )
            }
            runCurrent()
        } finally {
            CrashReporter.delegate = previous
            lifecycle.close()
        }
        return events.filterIsInstance<IrohEndpointEvent.Status>()
            .filter { it.status == IrohConnectionStatus.UNAVAILABLE }
            .map { it.failure }
    }

    private class FailingBinding(private val failure: Exception) : IrohEndpointBinding {
        override suspend fun bind(): Endpoint = throw failure
        override fun ticket(endpoint: Endpoint): String = error("unreachable")
    }

    @Test
    fun ticketFailureReportsOnceWhenShutdownAlsoFails() = runTest {
        val reported = mutableListOf<Throwable>()
        val previous = CrashReporter.delegate
        CrashReporter.delegate = reported::add
        val events = mutableListOf<IrohEndpointEvent>()
        val ticketFailure = RuntimeException("ticket failed")
        val lifecycle = IrohEndpointLifecycle(
            TicketFailingBinding(IrohShutdownFailingEndpoint(), ticketFailure),
            { events += it },
            StandardTestDispatcher(testScheduler),
        )
        try {
            val failure = runCatching {
                lifecycle.start(
                    IrohServiceContext("room", ByteArray(32) { 7 }, "device", null),
                    false,
                    { _, _ -> awaitCancellation() },
                    { awaitCancellation() },
                )
            }.exceptionOrNull()
            runCurrent()
            assertSame(ticketFailure, failure)
            assertEquals(listOf(ticketFailure), reported)
            assertTrue(events.any {
                it is IrohEndpointEvent.Status && it.status == IrohConnectionStatus.UNAVAILABLE
            })
        } finally {
            CrashReporter.delegate = previous
            lifecycle.close()
        }
    }

    private class TicketFailingBinding(
        private val endpoint: Endpoint,
        private val failure: Exception,
    ) : IrohEndpointBinding {
        override suspend fun bind(): Endpoint = endpoint
        override fun ticket(endpoint: Endpoint): String = throw failure
    }

    private class IrohShutdownFailingEndpoint : Endpoint(NoHandle) {
        override suspend fun shutdown(): Unit = throw RuntimeException("shutdown failed")
        override fun isClosed() = false
    }

    @Test
    fun bindCancellationPropagatesWithoutReport() = runTest {
        val reported = mutableListOf<Throwable>()
        val previous = CrashReporter.delegate
        CrashReporter.delegate = reported::add
        val events = mutableListOf<IrohEndpointEvent>()
        val cancellation = CancellationException("gone")
        val lifecycle = IrohEndpointLifecycle(
            FailingBinding(cancellation),
            { events += it },
            StandardTestDispatcher(testScheduler),
        )
        try {
            val failure = runCatching {
                lifecycle.start(
                    IrohServiceContext("room", ByteArray(32) { 7 }, "device", null),
                    true,
                    { _, _ -> awaitCancellation() },
                    { awaitCancellation() },
                )
            }.exceptionOrNull()
            runCurrent()
            assertSame(cancellation, failure)
            assertTrue(reported.isEmpty())
            assertTrue(events.none {
                it is IrohEndpointEvent.Status && it.status == IrohConnectionStatus.UNAVAILABLE
            })
        } finally {
            CrashReporter.delegate = previous
            lifecycle.close()
        }
    }

    @Test
    fun ticketCancellationPropagatesWithoutReport() = runTest {
        val reported = mutableListOf<Throwable>()
        val previous = CrashReporter.delegate
        CrashReporter.delegate = reported::add
        val events = mutableListOf<IrohEndpointEvent>()
        val cancellation = CancellationException("gone")
        val lifecycle = IrohEndpointLifecycle(
            TicketFailingBinding(FakeEndpoint(), cancellation),
            { events += it },
            StandardTestDispatcher(testScheduler),
        )
        try {
            val failure = runCatching {
                lifecycle.start(
                    IrohServiceContext("room", ByteArray(32) { 7 }, "device", null),
                    false,
                    { _, _ -> awaitCancellation() },
                    { awaitCancellation() },
                )
            }.exceptionOrNull()
            runCurrent()
            assertSame(cancellation, failure)
            assertTrue(reported.isEmpty())
            assertTrue(events.none {
                it is IrohEndpointEvent.Status && it.status == IrohConnectionStatus.UNAVAILABLE
            })
        } finally {
            CrashReporter.delegate = previous
            lifecycle.close()
        }
    }

    private class FakeEndpoint : Endpoint(NoHandle) {
        override fun isClosed() = false
    }

    private companion object {
        const val NativeErrorText = "native bind failed at /data/user/0/secret-path"
    }
}
