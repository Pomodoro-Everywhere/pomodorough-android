package me.egigoka.pomodorough.data

import android.app.Application
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** DESIGN §4: "changes waiting more than a day" reads the wall time of the oldest queued row. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class OldestPendingChangeTest {
    private val harness = StartupWithoutWorkspaceHarness()

    @Before
    fun setUp() = harness.open()

    @After
    fun tearDown() = harness.close()

    @Test
    fun oldestPendingFollowsTheQueue() = runBlocking {
        val before = System.currentTimeMillis()
        val repo = harness.startHealthy()
        assertNull(repo.state.value.oldestPendingAtMs)

        assertTrue(repo.addTask("first"))
        repo.toggleTimer()
        val queued = harness.queuedWallTimes()

        assertTrue("both changes stay queued offline", queued.size >= 2)
        assertEquals(queued.min(), repo.state.value.oldestPendingAtMs)
        val oldest = requireNotNull(repo.state.value.oldestPendingAtMs)
        assertTrue("HLC wall time is epoch milliseconds", oldest in before..System.currentTimeMillis())
    }
}
