package me.egigoka.pomodorough.data.iroh

import java.io.IOException
import kotlin.random.Random
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import me.egigoka.pomodorough.data.local.IrohPeerEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class IrohPeerSynchronizationTimeoutTest {
    @Test
    fun peerDeadlineContinuesToHealthyPeerAndPeriodicRetries() = runTest {
        val fixture = PeerFixture { peer -> if (peer.endpointId == "stalled") awaitCancellation() }
        val job = backgroundScope.launch { fixture.sync.periodicSyncLoop(1L) }
        advanceTimeBy(45_000)
        runCurrent()
        assertTrue(job.isActive)
        assertEquals(listOf("stalled", "healthy"), fixture.attempts)
        assertEquals(IrohConnectionStatus.LISTENING, fixture.statuses.last())
        advanceTimeBy(180_000)
        runCurrent()
        assertTrue(job.isActive)
        assertTrue(fixture.attempts.count { it == "healthy" } >= 3)
    }

    @Test
    fun repeatedPeerDeadlinesKeepRetryingWithoutHealthyPeers() = runTest {
        val fixture = PeerFixture(peerIds = listOf("stalled")) { awaitCancellation() }
        val job = backgroundScope.launch { fixture.sync.periodicSyncLoop(1L) }
        advanceTimeBy(240_000)
        runCurrent()
        assertTrue(job.isActive)
        assertTrue(fixture.attempts.size >= 4)
        assertFalse(fixture.statuses.contains(IrohConnectionStatus.LISTENING))
        assertTrue(fixture.statuses.contains(IrohConnectionStatus.WAITING_FOR_PEERS))
    }

    @Test
    fun cancellingPeriodicCallerSkipsHealthyPeerAndFurtherRetries() = runTest {
        val stalledWave = listOf("stalled-1", "stalled-2", "stalled-3", "stalled-4")
        val fixture = PeerFixture(peerIds = stalledWave + "healthy") { awaitCancellation() }
        val job = backgroundScope.launch { fixture.sync.periodicSyncLoop(1L) }
        runCurrent()
        job.cancelAndJoin()
        advanceTimeBy(240_000)
        assertTrue(job.isCancelled)
        assertEquals(stalledWave, fixture.attempts)
        assertTrue(fixture.statuses.isEmpty())
    }

    @Test
    fun outerCallerTimeoutIsNotClassifiedAsPeerFailure() = runTest {
        val stalledWave = listOf("stalled-1", "stalled-2", "stalled-3", "stalled-4")
        val fixture = PeerFixture(peerIds = stalledWave + "healthy") { awaitCancellation() }
        var failure: Throwable? = null
        val job = launch {
            try {
                withTimeout(1_000) { fixture.sync.periodicSyncLoop(1L) }
            } catch (error: CancellationException) {
                failure = error
                throw error
            }
        }
        advanceTimeBy(1_000)
        runCurrent()
        assertTrue(job.isCancelled)
        assertTrue(failure is TimeoutCancellationException)
        assertEquals(stalledWave, fixture.attempts)
    }

    @Test
    fun syncNowDeadlineStillCancelsSecondPeer() = runTest {
        val stalledWave = listOf("stalled-1", "stalled-2", "stalled-3", "stalled-4")
        val fixture = PeerFixture(peerIds = stalledWave + "healthy") { awaitCancellation() }
        val job = launch { fixture.sync.syncNow() }
        advanceTimeBy(60_000)
        runCurrent()
        assertTrue(job.isCancelled)
        assertEquals(stalledWave + "healthy", fixture.attempts)
        assertTrue(fixture.statuses.isEmpty())
    }

    @Test
    fun stalledPeerDoesNotBlockReachablePeerSync() = runTest {
        val completed = mutableListOf<String>()
        val fixture = PeerFixture(peerIds = listOf("stalled-1", "stalled-2", "stalled-3", "healthy")) { peer ->
            if (peer.endpointId.startsWith("stalled")) awaitCancellation()
            completed += peer.endpointId
        }
        val job = launch { fixture.sync.syncNow() }
        advanceTimeBy(100)
        runCurrent()
        assertEquals(listOf("healthy"), completed)
        assertTrue(job.isActive)
        advanceTimeBy(45_000)
        runCurrent()
        job.join()
        assertEquals(IrohConnectionStatus.LISTENING, fixture.statuses.last())
    }

    @Test
    fun nestedPeerRequestTimeoutContinuesToHealthyPeer() = runTest {
        val fixture = PeerFixture { peer ->
            if (peer.endpointId == "stalled") withTimeout(30_000) { awaitCancellation() }
        }
        val job = backgroundScope.launch { fixture.sync.periodicSyncLoop(1L) }
        advanceTimeBy(30_000)
        runCurrent()
        assertTrue(job.isActive)
        assertEquals(listOf("stalled", "healthy"), fixture.attempts)
    }

    @Test
    fun explicitCancellationFromPeerIsRethrownUnchanged() = runTest {
        val cancellation = CancellationException("service stopped")
        val fixture = PeerFixture { throw cancellation }
        val failure = runCatching { fixture.sync.syncNow() }.exceptionOrNull()
        assertCancellationPropagated(cancellation, failure)
        assertEquals(listOf("stalled"), fixture.attempts)
        assertTrue(fixture.statuses.isEmpty())
    }

    @Test
    fun ordinaryPeerFailureStillContinuesToHealthyPeer() = runTest {
        val fixture = PeerFixture { peer ->
            if (peer.endpointId == "stalled") throw IOException("connection failed")
        }
        fixture.sync.syncNow()
        assertEquals(listOf("stalled", "healthy"), fixture.attempts)
        assertEquals(IrohConnectionStatus.LISTENING, fixture.statuses.last())
    }

    @Test
    fun generationChangeDuringTimedOutAttemptSkipsRemainingPeers() = runTest {
        val stalledWave = listOf("stalled-1", "stalled-2", "stalled-3", "stalled-4")
        val fixture = PeerFixture(peerIds = stalledWave + "healthy") { awaitCancellation() }
        val job = backgroundScope.launch { fixture.sync.periodicSyncLoop(1L) }
        runCurrent()
        fixture.owner += 1
        advanceTimeBy(120_000)
        runCurrent()
        assertTrue(job.isCompleted)
        assertEquals(stalledWave, fixture.attempts)
    }

    @Test
    fun peerStorageCancellationPropagatesWithoutUnavailableStatus() = runTest {
        val cancellation = CancellationException("storage cancelled")
        val fixture = PeerFixture {}
        fixture.peersFailure = cancellation
        assertCancellationPropagated(cancellation, runCatching { fixture.sync.syncNow() }.exceptionOrNull())
        assertTrue(fixture.attempts.isEmpty())
        assertTrue(fixture.statuses.isEmpty())
    }

    @Test
    fun peerStorageFailurePublishesTypedUnavailableFailure() = runTest {
        // R54-A13: the status reaches UI state, so it never carries the storage error's text.
        val fixture = PeerFixture {}
        fixture.peersFailure = IOException("peer table at /data/user/0/secret-path is corrupt")
        fixture.sync.syncNow()
        assertEquals(listOf(IrohConnectionStatus.UNAVAILABLE), fixture.statuses)
        assertEquals(listOf(IrohRouteFailure.SAVED_PEERS_READ), fixture.failures)
        assertTrue(fixture.attempts.isEmpty())
    }

    @Test
    fun perPeerTimeoutSwallowIsPinnedWhilePlainCancellationPropagates() = runTest {
        // A49 pinned: TimeoutCancellationException from syncPeer withTimeout(45s)
        // is a per-peer deadline and continues across peers; plain
        // CancellationException must propagate unchanged without status events.
        val timeoutFixture = PeerFixture { peer ->
            if (peer.endpointId == "stalled") withTimeout(30_000) { awaitCancellation() }
        }
        val timeoutJob = launch { timeoutFixture.sync.syncNow() }
        advanceTimeBy(30_000)
        runCurrent()
        timeoutJob.join()
        assertTrue(timeoutJob.isCompleted && !timeoutJob.isCancelled)
        assertEquals(listOf("stalled", "healthy"), timeoutFixture.attempts)
        assertEquals(IrohConnectionStatus.LISTENING, timeoutFixture.statuses.last())

        val cancellation = CancellationException("service stopped")
        val cancelFixture = PeerFixture { throw cancellation }
        val failure = runCatching { cancelFixture.sync.syncNow() }.exceptionOrNull()
        assertCancellationPropagated(cancellation, failure)
        assertEquals(listOf("stalled"), cancelFixture.attempts)
        assertTrue(cancelFixture.statuses.isEmpty())
    }

    @Test
    fun cancellationProvenanceAcceptsOriginalAndRecoveredForms() {
        val cancellation = CancellationException("service stopped").apply {
            initCause(IOException("original cause"))
        }
        val recovered = CancellationException(cancellation.message).apply { initCause(cancellation) }
        assertCancellationPropagated(cancellation, cancellation)
        assertCancellationPropagated(cancellation, recovered)
    }

    @Test
    fun cancellationProvenanceRejectsMissingUnrelatedOrChangedFailures() {
        val cancellation = CancellationException("service stopped")
        val unrelated = CancellationException(cancellation.message)
        val failures = listOf(
            null,
            unrelated,
            IOException(cancellation.message),
            IOException(cancellation.message, cancellation),
            CancellationException("changed reason").apply { initCause(cancellation) },
            CancellationException(cancellation.message).apply { initCause(unrelated) },
            CancellationException(cancellation.message).apply {
                initCause(IOException("unrelated wrapper", cancellation))
            },
        )
        for (failure in failures) {
            assertThrows(AssertionError::class.java) {
                assertCancellationPropagated(cancellation, failure)
            }
        }
    }

    private fun assertCancellationPropagated(expected: CancellationException, actual: Throwable?) {
        assertEquals(expected.javaClass, actual?.javaClass)
        assertEquals(expected.message, actual?.message)
        assertSame(expected, if (actual === expected) actual else actual?.cause)
    }
}

private class PeerFixture(
    private val peerIds: List<String> = listOf("stalled", "healthy"),
    exchange: suspend (IrohPeerEntity) -> Unit,
) : IrohEndpointSessionSource {
    var owner = 1L
    var peersFailure: Throwable? = null
    val attempts = mutableListOf<String>()
    val statuses = mutableListOf<IrohConnectionStatus>()
    val failures = mutableListOf<IrohRouteFailure?>()
    private val endpoint = IrohSyncTestEndpoint()
    private val context = IrohServiceContext("room", ByteArray(32) { 42 }, "device", null)
    val sync = IrohPeerSynchronization(
        this,
        savedPeers = {
            peersFailure?.let { throw it }
            peerIds.map { IrohPeerEntity("room", it, it, null, null, null) }
        },
        onEvent = { event ->
            when (event) {
                is IrohPeerSyncEvent.Status -> {
                    statuses += event.status
                    failures += event.failure
                }
            }
        },
        random = Random(1),
        exchangePeer = { _, _, peer ->
            attempts += peer.endpointId
            exchange(peer)
        },
    )

    override fun session() = IrohEndpointSession(endpoint, context, "local-ticket", owner)

    override fun generation() = owner
}
