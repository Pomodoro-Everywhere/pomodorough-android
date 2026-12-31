package me.egigoka.pomodorough.data.iroh

import computer.iroh.Connection
import computer.iroh.Endpoint
import computer.iroh.Incoming
import computer.iroh.IrohException
import computer.iroh.NoHandle
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runTest
import me.egigoka.pomodorough.crash.CrashReporter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class IrohIncomingRpcHandlerCrashReportingTest {
    @Test
    fun acceptFailurePublishesBoundedUnavailableText() = runTest {
        // R54-A13: the Unavailable event reaches UI state, so it never carries the socket error's text.
        val events = mutableListOf<IrohIncomingRpcEvent>()
        val handler = handler { events += it }
        val endpoint = AcceptFailingEndpoint(IOException("accept failed at /data/user/0/secret-path"))
        handler.acceptLoop(endpoint, 1L)
        testScheduler.advanceUntilIdle()
        assertEquals(
            listOf(IrohIncomingRpcEvent.Unavailable(IrohRouteFailure.PEER_ACCEPT_STOPPED)),
            events,
        )
    }

    @Test
    fun handshakeIOExceptionStaysSilent() = runTest {
        val reported = mutableListOf<Throwable>()
        val previous = CrashReporter.delegate
        CrashReporter.delegate = reported::add
        try {
            val handler = handler()
            val endpoint = FakeEndpoint(FakeIncoming(IOException("peer reset")))
            handler.acceptLoop(endpoint, 1L)
            testScheduler.advanceUntilIdle()
            assertTrue(reported.isEmpty())
        } finally {
            CrashReporter.delegate = previous
        }
    }

    @Test
    fun handshakeIllegalArgumentStaysSilent() = runTest {
        val reported = mutableListOf<Throwable>()
        val previous = CrashReporter.delegate
        CrashReporter.delegate = reported::add
        try {
            val handler = handler()
            val endpoint = FakeEndpoint(FakeIncoming(IllegalArgumentException("Wrong ALPN")))
            handler.acceptLoop(endpoint, 1L)
            testScheduler.advanceUntilIdle()
            assertTrue(reported.isEmpty())
        } finally {
            CrashReporter.delegate = previous
        }
    }

    @Test
    fun handshakeUnexpectedFailureIsReported() = runTest {
        val reported = mutableListOf<Throwable>()
        val previous = CrashReporter.delegate
        CrashReporter.delegate = reported::add
        try {
            val handler = handler()
            val endpoint = FakeEndpoint(FakeIncoming(IllegalStateException("invariant broken")))
            handler.acceptLoop(endpoint, 1L)
            testScheduler.advanceUntilIdle()
            assertTrue(reported.size == 1)
            assertTrue(reported.single() is IllegalStateException)
        } finally {
            CrashReporter.delegate = previous
        }
    }

    @Test
    fun answeringAPeerThatIsRefusedOrGoneStaysSilent() = runTest {
        for (expected in listOf(
            IOException("peer gone"),
            IllegalArgumentException("Wrong room"),
            SecurityException("not a member"),
            RoomLogUnavailableException("Iroh room is not open"),
            IrohException(NoHandle),
        )) {
            assertTrue(expected.javaClass.name, reportedWhileAnswering(expected).isEmpty())
        }
    }

    @Test
    fun answeringUnexpectedFailureIsReported() = runTest {
        val broken = IllegalStateException("invariant broken")
        assertEquals(listOf<Throwable>(broken), reportedWhileAnswering(broken))
    }

    @Test
    fun answeringCancellationPropagatesWithoutAReport() = runTest {
        val cancellation = CancellationException("gone")
        val reported = mutableListOf<Throwable>()
        val previous = CrashReporter.delegate
        CrashReporter.delegate = reported::add
        try {
            val connection = RoomLogConnection()
            val handler = handlerWithSession { _, _ -> throw cancellation }
            val failure = runCatching { handler.handleIncoming(connection, 1L) }.exceptionOrNull()
            assertSame(cancellation, failure)
            assertNull(connection.closedWith)
            assertTrue(reported.isEmpty())
        } finally {
            CrashReporter.delegate = previous
        }
    }

    @Test
    fun aConnectionOfAnotherProtocolIsClosedUnanswered() = runTest {
        val connection = RoomLogConnection("me.egigoka.pomodorough/sync/2".encodeToByteArray())
        var answered = false
        handlerWithSession { _, _ -> answered = true }.handleIncoming(connection, 1L)
        assertEquals("wrong protocol", connection.closedWith)
        assertFalse(answered)
    }

    /** What is reported when answering a room log exchange fails; the peer's connection always closes. */
    private suspend fun reportedWhileAnswering(failure: Exception): List<Throwable> {
        val reported = mutableListOf<Throwable>()
        val previous = CrashReporter.delegate
        CrashReporter.delegate = reported::add
        try {
            val connection = RoomLogConnection()
            handlerWithSession { _, _ -> throw failure }.handleIncoming(connection, 1L)
            assertEquals("connection ended", connection.closedWith)
        } finally {
            CrashReporter.delegate = previous
        }
        return reported
    }

    private fun handler(onEvent: suspend (IrohIncomingRpcEvent) -> Unit = {}) =
        IrohIncomingRpcHandler(FakeSessions(), IrohEndpointTransport(), onEvent) { _, _ -> }

    private fun handlerWithSession(answerPeer: suspend (Connection, IrohServiceContext) -> Unit) =
        IrohIncomingRpcHandler(
            SessionFixture(IrohServiceContext("room", ByteArray(32) { 1 }, "device", null)),
            IrohEndpointTransport(),
            {},
            answerPeer,
        )

    private class FakeSessions : IrohEndpointSessionSource {
        override fun session() = null
        override fun generation() = 1L
    }

    private class SessionFixture(private val context: IrohServiceContext) : IrohEndpointSessionSource {
        private val endpoint = IrohSyncTestEndpoint()
        override fun session() = IrohEndpointSession(endpoint, context, "local-ticket", 1L)
        override fun generation() = 1L
    }

    private class FakeEndpoint(private val first: Incoming) : Endpoint(NoHandle) {
        private var calls = 0
        override suspend fun acceptNext(): Incoming? {
            calls += 1
            return if (calls == 1) first else null
        }
        override fun isClosed() = false
    }

    private class AcceptFailingEndpoint(private val failure: Exception) : Endpoint(NoHandle) {
        override suspend fun acceptNext(): Incoming? = throw failure
        override fun isClosed() = false
    }

    private class FakeIncoming(private val failure: Exception) : Incoming(NoHandle) {
        override suspend fun accept() = throw failure
        override suspend fun ignore() = Unit
    }

    private class RoomLogConnection(private val protocol: ByteArray = IrohV3Alpn) : Connection(NoHandle) {
        var closedWith: String? = null
            private set

        override fun alpn(): ByteArray = protocol.copyOf()
        override fun close(errorCode: Long, reason: ByteArray) {
            closedWith = reason.decodeToString()
        }
    }
}
