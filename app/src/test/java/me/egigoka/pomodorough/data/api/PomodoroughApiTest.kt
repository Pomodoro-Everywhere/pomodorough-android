package me.egigoka.pomodorough.data.api

import kotlinx.coroutines.test.runTest
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import me.egigoka.pomodorough.data.AutoStartOperation
import me.egigoka.pomodorough.data.DurationOperation
import me.egigoka.pomodorough.data.BootstrapResolutionRequest
import me.egigoka.pomodorough.data.BootstrapStrategy
import me.egigoka.pomodorough.data.SyncRequest
import me.egigoka.pomodorough.data.SyncResponse
import me.egigoka.pomodorough.data.TaskCompletionRequest
import me.egigoka.pomodorough.data.SelectedTaskOperation
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class PomodoroughApiTest {
    private lateinit var server: MockWebServer
    private lateinit var api: PomodoroughApi

    @Before
    fun setUp() {
        server = MockWebServer().apply { start() }
        api = PomodoroughApi(
            baseUrl = server.url("/api/v1/").toString(),
            client = OkHttpClient(),
            json = Json {
                ignoreUnknownKeys = true
                explicitNulls = false
            },
        )
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    @Test
    fun completionsRequireBothAnAdvertisedFeatureAndAnIncarnation() = runTest {
        val fixture = checkNotNull(javaClass.classLoader?.getResourceAsStream("protocol-fixtures-v1.json"))
            .bufferedReader().use { Json.parseToJsonElement(it.readText()).jsonObject }
        val incarnation = "f".repeat(64)
        val body = fixture.getValue("syncResponse").toString().dropLast(1) +
            ""","accountIncarnation":"$incarnation"}"""
        val request = SyncRequest("fixture-decoder", 0, emptyList(), emptyList())
        server.enqueue(jsonResponse(body))
        assertEquals(null, api.sync("token", request).taskCompletionIncarnation)
        server.enqueue(jsonResponse(body).addHeader("X-Pomodorough-Task-Completions", "1"))
        assertEquals(incarnation, api.sync("token", request).taskCompletionIncarnation)
        server.takeRequest()
        server.takeRequest()
        server.enqueue(jsonResponse("""{"completions":[]}"""))
        assertTrue(api.taskCompletions("token", incarnation, TaskCompletionRequest(emptyList())).completions.isEmpty())
        val sent = server.takeRequest()
        assertEquals("POST", sent.method)
        assertEquals("/api/v1/task-completions", sent.path)
        assertEquals("Bearer token", sent.getHeader("Authorization"))
        assertEquals(incarnation, sent.getHeader("X-Pomodorough-Account-Incarnation"))
        assertEquals("""{"changes":[]}""", sent.body.readUtf8())
    }

    @Test
    fun canonicalShippingFixtureUsesProductionSyncDecoder() = runTest {
        val fixture = checkNotNull(javaClass.classLoader?.getResourceAsStream("protocol-fixtures-v1.json"))
            .bufferedReader()
            .use { Json.parseToJsonElement(it.readText()).jsonObject }
        server.enqueue(jsonResponse(fixture.getValue("syncResponse").toString()))

        val response: SyncResponse = api.sync(
            "access-token",
            SyncRequest("fixture-decoder", 0, emptyList(), emptyList()),
        )

        assertEquals(5, response.revision)
        assertEquals("01a0219e-0800-7002-8000-000000000002", response.canonicalTimer?.id)
        assertEquals("Ship release", response.tasks.single().title)
        assertEquals(1, response.acknowledgements.size)
        assertEquals(1, response.taskAcknowledgements.size)
        assertEquals(1, response.durationAcknowledgements.size)
        assertEquals(1, response.autoStartAcknowledgements.size)
        assertEquals(1, response.selectedTaskAcknowledgements.size)
        assertEquals(null, response.selectedTaskId)
    }

    @Test
    fun challengeUsesExpectedEndpointAndBody() = runTest {
        server.enqueue(jsonResponse("""{
            "challenge":"sealed",
            "nonce":"nonce",
            "expiresAt":"2026-01-01T00:05:00Z"
        }"""))

        val challenge = api.createChallenge()
        val request = server.takeRequest()

        assertEquals("sealed", challenge.challenge)
        assertEquals("POST", request.method)
        assertEquals("/api/v1/auth/google/challenge", request.path)
        assertEquals("{}", request.body.readUtf8())
        assertEquals("no-store", request.getHeader("Cache-Control"))
    }

    @Test
    fun deleteAccountUsesAuthenticatedDeleteAndExactCaseConfirmation() = runTest {
        server.enqueue(MockResponse().setResponseCode(204))

        api.deleteAccount("access-token", "DELETE")
        val request = server.takeRequest()

        assertEquals("DELETE", request.method)
        assertEquals("/api/v1/account", request.path)
        assertEquals("Bearer access-token", request.getHeader("Authorization"))
        assertEquals("application/json; charset=utf-8", request.getHeader("Content-Type"))
        assertEquals("{\"confirmation\":\"DELETE\"}", request.body.readUtf8())
    }

    @Test
    fun syncSendsBearerTokenAndRequestPayload() = runTest {
        server.enqueue(jsonResponse("""{
            "acknowledgements":[],
            "revision":8,
            "canonicalTimer":null,
            "history":[],
            "durationAcknowledgements":[],
            "durationsMs":{"focus":1500000,"short_break":300000,"long_break":900000},
            "taskAcknowledgements":[],
            "tasks":[],
            "autoStartAcknowledgements":[],
            "autoStartBreaks":false,
            "selectedTaskAcknowledgements":[],
            "selectedTaskId":null,
            "serverTime":"2026-01-01T00:00:00Z",
            "serverHlcWallMs":1767225600000,
            "serverHlcCounter":7
        }"""))

        val response = api.sync("access-token", SyncRequest("device-1", 7, emptyList(), emptyList()))
        val request = server.takeRequest()
        val body = request.body.readUtf8()

        assertEquals(8, response.revision)
        assertEquals(7, response.serverHlcCounter)
        assertEquals("Bearer access-token", request.getHeader("Authorization"))
        assertEquals("/api/v1/sync", request.path)
        assertTrue(body.contains("\"deviceId\":\"device-1\""))
        assertTrue(body.contains("\"lastRevision\":7"))
        assertTrue(body.contains("\"commands\":[]"))
        assertTrue(body.contains("\"durationOperations\":[]"))
    }

    @Test
    fun bootstrapIsReadOnlyAuthorizedGet() = runTest {
        server.enqueue(jsonResponse(canonicalResponse(revision = 12)))

        val response = api.bootstrap("access-token")
        val request = server.takeRequest()

        assertEquals(12L, response.revision)
        assertTrue(response.acknowledgements.isEmpty())
        assertEquals("GET", request.method)
        assertEquals("/api/v1/bootstrap", request.path)
        assertEquals("Bearer access-token", request.getHeader("Authorization"))
        assertEquals(0L, request.bodySize)
    }

    @Test
    fun bootstrapResolutionSendsExactRequiredEnvelope() = runTest {
        server.enqueue(jsonResponse(canonicalResponse(revision = 13)))
        val requestModel = BootstrapResolutionRequest(
            requestId = "bootstrap-request-1",
            deviceId = "device-1",
            expectedRevision = 12,
            strategy = BootstrapStrategy.Merge,
            commands = emptyList(),
            taskOperations = emptyList(),
            durationOperations = emptyList(),
            autoStartOperations = emptyList(),
            selectedTaskOperations = emptyList(),
        )

        api.resolveBootstrap("access-token", requestModel)
        val request = server.takeRequest()
        val body = Json.parseToJsonElement(request.body.readUtf8()).jsonObject

        assertEquals("POST", request.method)
        assertEquals("/api/v1/bootstrap/resolve", request.path)
        assertEquals(
            setOf(
                "requestId",
                "deviceId",
                "expectedRevision",
                "strategy",
                "commands",
                "taskOperations",
                "durationOperations",
                "autoStartOperations",
                "selectedTaskOperations",
            ),
            body.keys,
        )
        assertEquals("merge", body.getValue("strategy").jsonPrimitive.content)
        assertTrue(body.getValue("commands").jsonArray.isEmpty())
        assertTrue(body.getValue("taskOperations").jsonArray.isEmpty())
        assertTrue(body.getValue("durationOperations").jsonArray.isEmpty())
        assertTrue(body.getValue("autoStartOperations").jsonArray.isEmpty())
        assertTrue(body.getValue("selectedTaskOperations").jsonArray.isEmpty())
    }

    @Test
    fun selectedTaskSyncUsesNullableCanonicalWireAndExactAcknowledgements() = runTest {
        server.enqueue(jsonResponse(canonicalResponse(
            revision = 8,
            selectedTaskId = "aaf83054-24b2-8c0e-901f-a974147bfe82",
            selectedTaskAcknowledgements = """[{"operationId":"selected-task-op-1","outcome":"applied","reason":""}]""",
        )))
        val operation = SelectedTaskOperation(
            id = "selected-task-op-1",
            taskId = null,
            occurredAt = "2026-01-01T00:00:00Z",
            hlcWallMs = 1_767_225_600_000,
            hlcCounter = 2,
        )

        val response = api.sync(
            "access-token",
            SyncRequest(
                "device-1",
                7,
                emptyList(),
                emptyList(),
                selectedTaskOperations = listOf(operation),
            ),
        )
        val body = Json.parseToJsonElement(server.takeRequest().body.readUtf8()).jsonObject
        val encoded = body.getValue("selectedTaskOperations").jsonArray.single().jsonObject

        assertEquals(
            setOf("id", "taskId", "occurredAt", "hlcWallMs", "hlcCounter"),
            encoded.keys,
        )
        assertTrue(encoded.getValue("taskId").toString() == "null")
        assertEquals(operation.id, response.selectedTaskAcknowledgements.single().operationId)
        assertEquals("aaf83054-24b2-8c0e-901f-a974147bfe82", response.selectedTaskId)
    }

    @Test
    fun bootstrapSelectedTaskOperationsPreserveOmissionVersusPresentEmpty() = runTest {
        server.enqueue(jsonResponse(canonicalResponse(revision = 13)))
        api.resolveBootstrap(
            "access-token",
            BootstrapResolutionRequest(
                requestId = "bootstrap-request-omitted",
                deviceId = "device-1",
                expectedRevision = 12,
                strategy = BootstrapStrategy.ReplaceRemote,
                commands = emptyList(),
                taskOperations = emptyList(),
                durationOperations = emptyList(),
                selectedTaskOperations = null,
            ),
        )
        val omitted = Json.parseToJsonElement(server.takeRequest().body.readUtf8()).jsonObject
        assertTrue("selectedTaskOperations" !in omitted)

        server.enqueue(jsonResponse(canonicalResponse(revision = 14)))
        api.resolveBootstrap(
            "access-token",
            BootstrapResolutionRequest(
                requestId = "bootstrap-request-empty",
                deviceId = "device-1",
                expectedRevision = 13,
                strategy = BootstrapStrategy.ReplaceRemote,
                commands = emptyList(),
                taskOperations = emptyList(),
                durationOperations = emptyList(),
                selectedTaskOperations = emptyList(),
            ),
        )
        val present = Json.parseToJsonElement(server.takeRequest().body.readUtf8()).jsonObject
        assertTrue(present.getValue("selectedTaskOperations").jsonArray.isEmpty())
    }

    @Test
    fun bootstrapRevisionConflictHasStructuredType() = runTest {
        server.enqueue(
            MockResponse()
                .setResponseCode(409)
                .setHeader("Content-Type", "application/json")
                .setBody("""{"error":"revision_conflict"}"""),
        )
        val request = BootstrapResolutionRequest(
            requestId = "bootstrap-request-1",
            deviceId = "device-1",
            expectedRevision = 12,
            strategy = BootstrapStrategy.KeepRemote,
            commands = emptyList(),
            taskOperations = emptyList(),
            durationOperations = emptyList(),
        )

        val error = capture<BootstrapConflictException> {
            api.resolveBootstrap("access-token", request)
        }

        assertEquals(BootstrapConflictKind.Revision, error.kind)
        assertEquals(409, error.statusCode)
        assertEquals("revision_conflict", error.message)
    }

    @Test
    fun durationSyncUsesExactWireKeysAndDecodesCanonicalDurations() = runTest {
        server.enqueue(jsonResponse("""{
            "acknowledgements":[],
            "durationAcknowledgements":[{"operationId":"duration-1","outcome":"applied","reason":""}],
            "revision":8,
            "canonicalTimer":null,
            "history":[],
            "durationsMs":{"focus":1800000,"short_break":360000,"long_break":1200000},
            "taskAcknowledgements":[],
            "tasks":[],
            "autoStartAcknowledgements":[],
            "autoStartBreaks":false,
            "selectedTaskAcknowledgements":[],
            "selectedTaskId":null,
            "serverTime":"2026-01-01T00:00:00Z",
            "serverHlcWallMs":1767225600000,
            "serverHlcCounter":0
        }"""))
        val operation = DurationOperation(
            id = "duration-1",
            phase = "short_break",
            durationMs = 360_000,
            occurredAt = "2026-01-01T00:00:00Z",
            hlcWallMs = 1_767_225_600_000,
            hlcCounter = 2,
        )

        val response = api.sync(
            "access-token",
            SyncRequest("device-1", 7, emptyList(), listOf(operation)),
        )
        val body = Json.parseToJsonElement(server.takeRequest().body.readUtf8()).jsonObject
        val encoded = body.getValue("durationOperations").jsonArray.single().jsonObject

        assertEquals(
            setOf("id", "phase", "durationMs", "occurredAt", "hlcWallMs", "hlcCounter"),
            encoded.keys,
        )
        assertEquals(360_000, encoded.getValue("durationMs").jsonPrimitive.long)
        assertEquals("duration-1", response.durationAcknowledgements.single().operationId)
        assertEquals(1_800_000L, response.durationsMs.focus)
        assertEquals(360_000L, response.durationsMs.shortBreak)
        assertEquals(1_200_000L, response.durationsMs.longBreak)
    }

    @Test
    fun autoStartSyncUsesExactWireKeysForTrueAndFalseAndDecodesAcknowledgements() = runTest {
        server.enqueue(jsonResponse("""{
            "acknowledgements":[],
            "durationAcknowledgements":[],
            "taskAcknowledgements":[],
            "autoStartAcknowledgements":[
                {"operationId":"00000000-0000-4000-8000-000000000001","outcome":"applied","reason":""},
                {"operationId":"00000000-0000-4000-8000-000000000002","outcome":"applied","reason":""}
            ],
            "autoStartBreaks":false,
            "selectedTaskAcknowledgements":[],
            "selectedTaskId":null,
            "revision":8,
            "canonicalTimer":null,
            "history":[],
            "durationsMs":{"focus":1500000,"short_break":300000,"long_break":900000},
            "tasks":[],
            "serverTime":"2026-01-01T00:00:00Z",
            "serverHlcWallMs":1767225600000,
            "serverHlcCounter":0
        }"""))
        val operations = listOf(true, false).mapIndexed { index, enabled ->
            AutoStartOperation(
                id = "00000000-0000-4000-8000-00000000000${index + 1}",
                deviceId = "device-1",
                enabled = enabled,
                occurredAt = "2026-01-01T00:00:0${index}Z",
                hlcWallMs = 1_767_225_600_000 + index,
                hlcCounter = 0,
            )
        }

        val response = api.sync(
            "access-token",
            SyncRequest("device-1", 7, emptyList(), emptyList(), autoStartOperations = operations),
        )
        val encoded = Json.parseToJsonElement(server.takeRequest().body.readUtf8())
            .jsonObject.getValue("autoStartOperations").jsonArray

        assertEquals(
            listOf("true", "false"),
            encoded.map { it.jsonObject.getValue("enabled").jsonPrimitive.content },
        )
        assertEquals(
            setOf("id", "deviceId", "enabled", "occurredAt", "hlcWallMs", "hlcCounter"),
            encoded.first().jsonObject.keys,
        )
        assertEquals(operations.map { it.id }, response.autoStartAcknowledgements.map { it.operationId })
        assertTrue(!response.autoStartBreaks)
    }

    @Test
    fun syncRejectsResponseWithoutCanonicalDurations() = runTest {
        server.enqueue(jsonResponse("""{
            "acknowledgements":[],
            "durationAcknowledgements":[],
            "revision":8,
            "canonicalTimer":null,
            "history":[],
            "taskAcknowledgements":[],
            "tasks":[],
            "autoStartAcknowledgements":[],
            "autoStartBreaks":false,
            "selectedTaskAcknowledgements":[],
            "selectedTaskId":null,
            "serverTime":"2026-01-01T00:00:00Z",
            "serverHlcWallMs":1767225600000,
            "serverHlcCounter":0
        }"""))

        capture<SerializationException> {
            api.sync("access-token", SyncRequest("device-1", 7, emptyList(), emptyList()))
        }
    }

    @Test
    fun syncRejectsResponseWithoutDurationAcknowledgements() = runTest {
        server.enqueue(jsonResponse("""{
            "acknowledgements":[],
            "revision":8,
            "canonicalTimer":null,
            "history":[],
            "durationsMs":{"focus":1500000,"short_break":300000,"long_break":900000},
            "taskAcknowledgements":[],
            "tasks":[],
            "autoStartAcknowledgements":[],
            "autoStartBreaks":false,
            "selectedTaskAcknowledgements":[],
            "selectedTaskId":null,
            "serverTime":"2026-01-01T00:00:00Z",
            "serverHlcWallMs":1767225600000,
            "serverHlcCounter":0
        }"""))

        capture<SerializationException> {
            api.sync("access-token", SyncRequest("device-1", 7, emptyList(), emptyList()))
        }
    }

    @Test
    fun syncRejectsResponseWithoutTaskAcknowledgements() = runTest {
        server.enqueue(jsonResponse("""{
            "acknowledgements":[],
            "durationAcknowledgements":[],
            "revision":8,
            "canonicalTimer":null,
            "history":[],
            "durationsMs":{"focus":1500000,"short_break":300000,"long_break":900000},
            "tasks":[],
            "autoStartAcknowledgements":[],
            "autoStartBreaks":false,
            "selectedTaskAcknowledgements":[],
            "selectedTaskId":null,
            "serverTime":"2026-01-01T00:00:00Z",
            "serverHlcWallMs":1767225600000,
            "serverHlcCounter":0
        }"""))

        capture<SerializationException> {
            api.sync("access-token", SyncRequest("device-1", 7, emptyList(), emptyList()))
        }
    }

    @Test
    fun syncRejectsResponseWithoutCanonicalTasks() = runTest {
        server.enqueue(jsonResponse("""{
            "acknowledgements":[],
            "durationAcknowledgements":[],
            "taskAcknowledgements":[],
            "revision":8,
            "canonicalTimer":null,
            "history":[],
            "durationsMs":{"focus":1500000,"short_break":300000,"long_break":900000},
            "autoStartAcknowledgements":[],
            "autoStartBreaks":false,
            "selectedTaskAcknowledgements":[],
            "selectedTaskId":null,
            "serverTime":"2026-01-01T00:00:00Z",
            "serverHlcWallMs":1767225600000,
            "serverHlcCounter":0
        }"""))

        capture<SerializationException> {
            api.sync("access-token", SyncRequest("device-1", 7, emptyList(), emptyList()))
        }
    }

    @Test
    fun syncRejectsResponseWithoutRequiredAutoStartFields() = runTest {
        server.enqueue(jsonResponse("""{
            "acknowledgements":[],
            "durationAcknowledgements":[],
            "taskAcknowledgements":[],
            "revision":8,
            "canonicalTimer":null,
            "history":[],
            "durationsMs":{"focus":1500000,"short_break":300000,"long_break":900000},
            "tasks":[],
            "serverTime":"2026-01-01T00:00:00Z",
            "serverHlcWallMs":1767225600000,
            "serverHlcCounter":0
        }"""))

        capture<SerializationException> {
            api.sync("access-token", SyncRequest("device-1", 7, emptyList(), emptyList()))
        }
    }

    @Test
    fun structuredErrorBecomesApiException() = runTest {
        server.enqueue(
            MockResponse()
                .setResponseCode(403)
                .setHeader("Content-Type", "application/json")
                .setBody("""{"error":"device mismatch"}"""),
        )

        val error = capture<ApiException> { api.me("token") }

        assertEquals(403, error.statusCode)
        assertEquals("device mismatch", error.message)
    }

    @Test
    fun malformedErrorUsesStatusFallback() = runTest {
        server.enqueue(MockResponse().setResponseCode(502).setBody("not-json"))

        val error = capture<ApiException> { api.me("token") }

        assertEquals(502, error.statusCode)
        assertEquals("Request failed (502)", error.message)
    }

    @Test
    fun emptySuccessfulJsonResponseIsRejected() = runTest {
        server.enqueue(MockResponse().setResponseCode(200))

        val error = capture<java.io.IOException> { api.me("token") }

        assertEquals("Server returned an empty response", error.message)
    }

    @Test
    fun logoutPostsEmptyAuthorizedRequest() = runTest {
        server.enqueue(MockResponse().setResponseCode(204))

        api.logout("logout-token")
        val request = server.takeRequest()

        assertEquals("POST", request.method)
        assertEquals("/api/v1/auth/logout", request.path)
        assertEquals(0, request.bodySize)
        assertEquals("Bearer logout-token", request.getHeader("Authorization"))
    }

    private fun jsonResponse(body: String) = MockResponse()
        .setResponseCode(200)
        .setHeader("Content-Type", "application/json")
        .setBody(body)

    private fun canonicalResponse(
        revision: Long,
        selectedTaskId: String? = null,
        selectedTaskAcknowledgements: String = "[]",
    ) = """{
        "acknowledgements":[],
        "revision":$revision,
        "canonicalTimer":null,
        "history":[],
        "durationAcknowledgements":[],
        "durationsMs":{"focus":1500000,"short_break":300000,"long_break":900000},
        "taskAcknowledgements":[],
        "tasks":[],
        "autoStartAcknowledgements":[],
        "autoStartBreaks":false,
        "selectedTaskAcknowledgements":$selectedTaskAcknowledgements,
        "selectedTaskId":${selectedTaskId?.let { "\"$it\"" } ?: "null"},
        "serverTime":"2026-01-01T00:00:00Z",
        "serverHlcWallMs":1767225600000,
        "serverHlcCounter":0
    }"""

    private suspend inline fun <reified T : Throwable> capture(crossinline block: suspend () -> Unit): T {
        return try {
            block()
            throw AssertionError("Expected ${T::class.java.simpleName}")
        } catch (error: Throwable) {
            assertTrue("Expected ${T::class.java.name}, got ${error::class.java.name}", error is T)
            error as T
        }
    }
}
