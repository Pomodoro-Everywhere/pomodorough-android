package me.egigoka.pomodorough.data

import android.app.Application
import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import me.egigoka.pomodorough.core.SharedCore
import me.egigoka.pomodorough.data.api.PomodoroughApi
import me.egigoka.pomodorough.data.api.PomodoroughService
import me.egigoka.pomodorough.data.auth.AuthCredentialState
import me.egigoka.pomodorough.data.auth.AuthSession
import me.egigoka.pomodorough.data.auth.GoogleCredentialProvider
import me.egigoka.pomodorough.data.local.LocalStateEntity
import me.egigoka.pomodorough.data.local.PomodoroughDatabase
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class OpenEndedSyncCapabilityTest {
    private lateinit var server: MockWebServer
    private lateinit var api: PomodoroughApi
    private lateinit var db: PomodoroughDatabase
    private val json = Json { ignoreUnknownKeys = true; explicitNulls = false }
    private val core by lazy {
        SharedCore.load(requireNotNull(javaClass.classLoader?.getResourceAsStream("pomodorough_core.wasm")))
    }

    @Before
    fun setUp() {
        server = MockWebServer().apply { start() }
        api = PomodoroughApi(server.url("/api/v1/").toString(), OkHttpClient(), json)
        val context = ApplicationProvider.getApplicationContext<Context>()
        db = Room.inMemoryDatabaseBuilder(context, PomodoroughDatabase::class.java)
            .allowMainThreadQueries()
            .build()
    }

    @After
    fun tearDown() {
        db.close()
        server.shutdown()
    }

    @Test
    fun apiDetectsOpenEndedCapabilityFromEitherHeaderAndDefaultsFalseWhenAbsent() = runTest {
        server.enqueue(syncMockResponse().addHeader("X-Pomodorough-Open-Ended", "1"))
        assertEquals(true, api.sync("tok", emptySyncRequest()).serverSupportsOpenEnded)

        server.enqueue(syncMockResponse().addHeader("X-Pomodorough-Task-Plans", "1"))
        assertEquals(true, api.sync("tok", emptySyncRequest()).serverSupportsOpenEnded)

        server.enqueue(syncMockResponse())
        assertEquals(false, api.sync("tok", emptySyncRequest()).serverSupportsOpenEnded)

        server.enqueue(syncMockResponse())
        assertEquals(false, api.bootstrap("tok").serverSupportsOpenEnded)
    }

    @Test
    fun repositoryOmitsOpenEndedOnWireAgainstLegacyServerWithoutBrickingOutbox() = runBlocking {
        seedSignedInLocalState()
        val syncBodies = CopyOnWriteArrayList<String>()
        val commandSyncLatch = CountDownLatch(1)
        server.dispatcher = routeDispatcher(
            headers = emptyMap(),
            onSync = { body ->
                if (hasCommands(body)) {
                    syncBodies += body
                    commandSyncLatch.countDown()
                    legacyAckSyncResponse(body, revision = 2)
                } else {
                    syncMockResponse(revision = 2)
                }
            },
        )
        val repo = newRepository(api)
        try {
            repo.initialize()
            assertEquals(AuthStatus.SignedIn, repo.state.value.authStatus)

            repo.submitStartText("flow")
            assertEquals(true, repo.state.value.timer?.openEnded)
            assertTrue("Timed out waiting for sync with Flow command", commandSyncLatch.await(5, TimeUnit.SECONDS))
            awaitSyncedOutboxDrained(repo)

            val commands = json.parseToJsonElement(syncBodies.first()).jsonObject["commands"]!!.jsonArray
            assertEquals(1, commands.size)
            assertFalse(
                "Legacy server without capability headers must not receive openEnded on wire: $commands",
                "openEnded" in commands[0].jsonObject,
            )
            assertTrue("Outbox must drain after legacy ack", db.timerDao().pendingCommandCount() == 0)
            assertEquals(SyncStatus.Synced, repo.state.value.syncStatus)
            assertEquals(
                "Local Flow timer must remain open-ended after syncing with legacy server",
                true,
                repo.state.value.timer?.openEnded,
            )
        } finally {
            repo.shutdownForTest()
        }
    }

    @Test
    fun repositorySendsOpenEndedWhenServerAdvertisesCapabilityHeader() = runBlocking {
        seedSignedInLocalState()
        val syncBodies = CopyOnWriteArrayList<String>()
        val commandSyncLatch = CountDownLatch(1)
        server.dispatcher = routeDispatcher(
            headers = mapOf("X-Pomodorough-Open-Ended" to "1"),
            onSync = { body ->
                if (hasCommands(body)) {
                    syncBodies += body
                    commandSyncLatch.countDown()
                }
                syncMockResponse(revision = 2).addHeader("X-Pomodorough-Open-Ended", "1")
            },
        )
        val repo = newRepository(api)
        try {
            repo.initialize()
            assertEquals(AuthStatus.SignedIn, repo.state.value.authStatus)

            repo.submitStartText("flow")
            assertTrue("Timed out waiting for sync with Flow command", commandSyncLatch.await(5, TimeUnit.SECONDS))

            val commands = json.parseToJsonElement(syncBodies.first()).jsonObject["commands"]!!.jsonArray
            assertEquals(1, commands.size)
            assertTrue("Capable server must receive openEnded:true", "openEnded" in commands[0].jsonObject)
        } finally {
            repo.shutdownForTest()
        }
    }

    @Test
    fun repositoryRecoversFromColdStartHttp400WhenLegacyServerRejectsOpenEnded() = runBlocking {
        seedSignedInLocalState()
        val syncBodies = CopyOnWriteArrayList<String>()
        val recoveredLatch = CountDownLatch(1)
        server.dispatcher = routeDispatcher(
            headers = emptyMap(),
            onSync = { body ->
                if (!hasCommands(body)) {
                    syncMockResponse(revision = 1)
                } else {
                    syncBodies += body
                    val commands = json.parseToJsonElement(body).jsonObject["commands"]!!.jsonArray
                    if ("openEnded" in commands[0].jsonObject) {
                        MockResponse().setResponseCode(400).setBody("""{"error":"unknown field openEnded"}""")
                    } else {
                        recoveredLatch.countDown()
                        legacyAckSyncResponse(body, revision = 2)
                    }
                }
            },
        )
        // Mask capability headers on bootstrap & empty sync to simulate an already-signed-in upgrade cold start.
        val coldStartService = object : PomodoroughService by api {
            override suspend fun bootstrap(accessToken: String): SyncResponse =
                api.bootstrap(accessToken).copy(serverSupportsOpenEnded = null)

            override suspend fun sync(accessToken: String, request: SyncRequest): SyncResponse {
                val response = api.sync(accessToken, request)
                return if (request.commands.isEmpty()) response.copy(serverSupportsOpenEnded = null) else response
            }
        }
        val repo = newRepository(coldStartService)
        try {
            repo.initialize()
            assertEquals(AuthStatus.SignedIn, repo.state.value.authStatus)

            repo.submitStartText("flow")
            assertEquals(true, repo.state.value.timer?.openEnded)
            assertTrue("Timed out waiting for stripped retry after 400", recoveredLatch.await(5, TimeUnit.SECONDS))
            awaitSyncedOutboxDrained(repo)
            assertEquals(2, syncBodies.size)
            val firstCmd = json.parseToJsonElement(syncBodies[0]).jsonObject["commands"]!!.jsonArray[0].jsonObject
            val retryCmd = json.parseToJsonElement(syncBodies[1]).jsonObject["commands"]!!.jsonArray[0].jsonObject
            assertTrue("First unknown-capability attempt includes openEnded", "openEnded" in firstCmd)
            assertFalse("Retried sync after 400 must omit openEnded", "openEnded" in retryCmd)
            assertTrue("Outbox must drain after cold-start 400 recovery", db.timerDao().pendingCommandCount() == 0)
            assertEquals(SyncStatus.Synced, repo.state.value.syncStatus)
            assertEquals(true, repo.state.value.timer?.openEnded)
        } finally {
            repo.shutdownForTest()
        }
    }

    private suspend fun seedSignedInLocalState() {
        val user = User("user-1", "u@example.com", "User", "")
        db.timerDao().insertState(
            LocalStateEntity(
                deviceId = "device-test0001",
                revision = 1,
                settingsJson = json.encodeToString(TimerSettings()),
                userJson = json.encodeToString(user),
                ownerUserId = user.id,
            ),
        )
    }

    private fun newRepository(service: PomodoroughService) = TimerRepository(
        context = ApplicationProvider.getApplicationContext(),
        dao = db.timerDao(),
        api = service,
        auth = StaticAuthSession,
        json = json,
        networkAvailable = { true },
        currentTimeMillis = { 1_800_000_000_000L },
        sharedCoreDispatch = core::dispatch,
    )

    private fun hasCommands(body: String): Boolean =
        json.parseToJsonElement(body).jsonObject["commands"]?.jsonArray?.isNotEmpty() == true

    private fun routeDispatcher(
        headers: Map<String, String>,
        onSync: (String) -> MockResponse,
    ) = object : Dispatcher() {
        override fun dispatch(request: RecordedRequest): MockResponse = when (request.path) {
            "/api/v1/me" -> MockResponse().setResponseCode(200)
                .setBody("""{"user":{"id":"user-1","email":"u@example.com","name":"User","avatarUrl":""},"csrfToken":"c"}""")
            "/api/v1/bootstrap" -> syncMockResponse(revision = 1).apply {
                headers.forEach { (k, v) -> addHeader(k, v) }
            }
            "/api/v1/sync" -> onSync(request.body.readUtf8())
            else -> MockResponse().setResponseCode(404)
        }
    }

    private suspend fun awaitSyncedOutboxDrained(repo: TimerRepository) {
        withTimeout(5_000L) {
            while (repo.state.value.syncStatus != SyncStatus.Synced || db.timerDao().pendingCommandCount() > 0) {
                delay(15)
            }
        }
    }

    private fun legacyAckSyncResponse(requestBody: String, revision: Long): MockResponse {
        val commands = json.parseToJsonElement(requestBody).jsonObject["commands"]!!.jsonArray
        val acks = commands.joinToString(",") { entry ->
            val id = entry.jsonObject["id"]!!.jsonPrimitive.content
            """{"commandId":"$id","outcome":"applied"}"""
        }
        val start = commands.first().jsonObject
        val timerId = start["timerId"]!!.jsonPrimitive.content
        val cmdId = start["id"]!!.jsonPrimitive.content
        val phase = start["phase"]!!.jsonPrimitive.content
        val plannedMs = start["plannedDurationMs"]!!.jsonPrimitive.content
        val occurredAt = start["occurredAt"]!!.jsonPrimitive.content
        val serverHlcWall = start["hlcWallMs"]!!.jsonPrimitive.content
        val serverHlcCounter = start["hlcCounter"]!!.jsonPrimitive.content
        // Legacy pre-0.64.0 server returns bounded canonicalTimer without openEnded field.
        val canonicalTimerJson = """
            {
              "id": "$timerId",
              "phase": "$phase",
              "status": "running",
              "plannedDurationMs": $plannedMs,
              "elapsedAtAnchorMs": 0,
              "anchorAt": "$occurredAt",
              "startedByDeviceId": "device-test0001",
              "lastIntent": {"type": "start", "commandId": "$cmdId", "occurredAt": "$occurredAt", "deviceId": "device-test0001"}
            }
        """.trimIndent()
        return MockResponse()
            .setResponseCode(200)
            .addHeader("Content-Type", "application/json")
            .setBody(
                """
                {
                  "acknowledgements": [$acks],
                  "revision": $revision,
                  "canonicalTimer": $canonicalTimerJson,
                  "history": [],
                  "serverTime": "2027-01-15T08:00:00Z",
                  "serverHlcWallMs": $serverHlcWall,
                  "serverHlcCounter": $serverHlcCounter,
                  "durationAcknowledgements": [],
                  "durationsMs": {"focus": 1500000, "short_break": 300000, "long_break": 900000},
                  "taskAcknowledgements": [],
                  "tasks": [],
                  "autoStartAcknowledgements": [],
                  "autoStartBreaks": false,
                  "selectedTaskAcknowledgements": [],
                  "selectedTaskId": null
                }
                """.trimIndent(),
            )
    }

    private fun emptySyncRequest() = SyncRequest(
        deviceId = "device-test0001",
        lastRevision = 0,
        commands = emptyList(),
        durationOperations = emptyList(),
    )

    private fun syncMockResponse(revision: Long = 0) = MockResponse()
        .setResponseCode(200)
        .addHeader("Content-Type", "application/json")
        .setBody(
            """
            {
              "acknowledgements": [],
              "revision": $revision,
              "canonicalTimer": null,
              "history": [],
              "serverTime": "2027-01-15T08:00:00Z",
              "serverHlcWallMs": 1800000000000,
              "serverHlcCounter": 0,
              "durationAcknowledgements": [],
              "durationsMs": {"focus": 1500000, "short_break": 300000, "long_break": 900000},
              "taskAcknowledgements": [],
              "tasks": [],
              "autoStartAcknowledgements": [],
              "autoStartBreaks": false,
              "selectedTaskAcknowledgements": [],
              "selectedTaskId": null
            }
            """.trimIndent(),
        )

    private object StaticAuthSession : AuthSession {
        override fun hasTokens(): Boolean = true
        override fun credentialState(): AuthCredentialState = AuthCredentialState.Active
        override suspend fun signIn(credentialProvider: GoogleCredentialProvider, deviceId: String): TokenPair =
            error("unused")
        override suspend fun <T> authorized(block: suspend (String) -> T): T = block("access-token")
        override suspend fun logout() = Unit
        override fun clear() = Unit
    }
}
