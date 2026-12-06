package me.egigoka.pomodorough.data

import android.app.Application
import kotlinx.coroutines.runBlocking
import me.egigoka.pomodorough.data.api.ApiException
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * R55-AV29: an ar-EG system shows the English catalog. A status code the repository puts into
 * its own text must then keep Latin digits, as the rest of the English sentence does.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, qualifiers = "ar-rEG")
class R55AV29RepositoryNoticeDigitsTest {
    private val harness = LegacyQueueHarness()

    @After
    fun closeHarness() {
        harness.close()
    }

    @Test
    fun rejectedHistoryRequestShowsTheStatusInLatinDigits() = runBlocking<Unit> {
        val (repository, _) = harness.signedInArrival()
        harness.server.resolutionFailure = ApiException(422, "unprocessable")

        repository.resolveHistory(BootstrapStrategy.Merge)

        assertEquals(1, harness.events.count("resolveBootstrap"))
        assertEquals(
            "Server permanently rejected the saved history request (422). " +
                "Re-check account history without deleting local queues.",
            repository.state.value.historyResolution?.error,
        )
    }

    @Test
    fun rejectedSyncWithoutAReasonShowsTheStatusInLatinDigits() = runBlocking<Unit> {
        val (repository, _) = harness.signedInArrival(online = true)
        awaitQuiet(harness.events)
        harness.server.nextRowSyncFailure = ReasonlessRejection(422)

        assertTrue(repository.addTask("Modern"))

        assertTrue(awaitCondition { repository.state.value.conflict != null })
        assertEquals("Sync rejected (422)", repository.state.value.conflict)
    }

    // The client always gives ApiException a message; a subclass stands in for a rejection
    // whose message is missing, the only case that shows the status sentence.
    private class ReasonlessRejection(statusCode: Int) : ApiException(statusCode, "") {
        override val message: String? get() = null
    }
}
