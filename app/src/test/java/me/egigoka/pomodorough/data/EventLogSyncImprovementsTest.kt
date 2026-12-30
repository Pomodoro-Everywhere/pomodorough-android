package me.egigoka.pomodorough.data

import java.io.File
import java.util.Base64
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import me.egigoka.pomodorough.core.SharedCore
import me.egigoka.pomodorough.data.iroh.IrohInviteV3
import me.egigoka.pomodorough.data.iroh.IrohRoomMembershipState
import me.egigoka.pomodorough.data.iroh.IrohRoomState
import me.egigoka.pomodorough.data.iroh.IrohV3Codec
import me.egigoka.pomodorough.data.iroh.IrohV3RoomSession
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class EventLogSyncImprovementsTest {
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    private val core by lazy {
        val candidates = listOf(
            File("src/main/assets/pomodorough_core.wasm"),
            File("app/src/main/assets/pomodorough_core.wasm"),
        )
        val wasmFile = candidates.firstOrNull { it.exists() }
            ?: error("pomodorough_core.wasm not found in assets")
        SharedCore.load(wasmFile.inputStream())
    }

    private fun coreCall(operation: String, inputJson: String): String =
        core.dispatch(operation, inputJson).toString()

    // Core compares fingerprints only when both come from the same Core version.
    private fun bundledCoreVersion(): String =
        json.parseToJsonElement(coreCall("core.version", "{}"))
            .jsonObject.getValue("coreVersion").jsonPrimitive.content

    @Test
    fun clockSkewRejectionRestampsAndResetsMaxAtMsWithoutDroppingEdit() {
        val engine = EventLogSyncEngine("and-skew", ::coreCall, json)
        val serverNow = 1_766_728_800_000L
        val skewedNow = serverNow + 600_000L
        val ev = engine.recordLocalAction(
            buildJsonObject { put("type", "pref.autoStart"); put("enabled", true) },
            skewedNow,
        )
        assertEquals(skewedNow, ev.atMs)

        val outcome = engine.applySyncResponse(
            SyncV2Response(
                serverTimeMs = serverNow,
                logEpoch = 1L,
                headSeq = 0L,
                baseSeq = 0L,
                acks = listOf(
                    SyncV2Ack(
                        id = ev.id,
                        status = "rejected",
                        reason = "event timestamp outside allowed bounds",
                        code = "clock_skew",
                    ),
                ),
            ),
        )
        assertEquals(1, outcome.restampedCount)
        assertTrue(outcome.retrySuggested)
        assertEquals(1, engine.pendingEventCount())
        assertTrue(engine.rejectedEvents().isEmpty())
        val retried = engine.buildSyncRequest().push.single()
        assertEquals(ev.id, retried.id)
        assertTrue(retried.atMs <= serverNow + 10_000L)
        assertTrue(engine.maxAtMs <= serverNow + 10_000L)
    }

    @Test
    fun unverifiedCompactedArchivesEditAndSupportsRestoreAndDismiss() {
        val engine = EventLogSyncEngine("and-restore", ::coreCall, json)
        val now = 1_766_728_800_000L
        val ev = engine.recordLocalAction(
            buildJsonObject { put("type", "pref.autoStart"); put("enabled", true) },
            now,
        )
        val outcome = engine.applySyncResponse(
            SyncV2Response(
                serverTimeMs = now + 1_000L,
                logEpoch = 1L,
                headSeq = 5L,
                baseSeq = 0L,
                originHead = 5L,
                acks = listOf(
                    SyncV2Ack(
                        id = ev.id,
                        status = "unverified_compacted",
                        reason = "already compacted beyond receipt window",
                        code = "compacted_unverified",
                    ),
                ),
            ),
        )
        assertEquals(1, outcome.rejected.size)
        assertEquals(0, engine.pendingEventCount())
        assertEquals(1, engine.rejectedEvents().size)
        assertEquals("compacted_unverified", engine.rejectedEvents().single().code)

        val restored = engine.restoreRejectedEdit(ev.id, now + 2_000L)
        assertEquals(1, engine.pendingEventCount())
        assertTrue(engine.rejectedEvents().isEmpty())
        assertEquals(6L, restored.originSeq)

        val rotated = engine.rotateDeviceId("and-fresh-install")
        assertEquals(1, rotated)
        assertEquals("and-fresh-install", engine.deviceId)
        assertEquals(1L, engine.buildSyncRequest().push.single().originSeq)
    }

    @Test
    fun divergenceDetectionTriggersOneShotHealAndPreservesLiveBaselineAcrossLocalEdit() {
        val now = 1_766_728_800_000L
        val taskId = core.dispatch("task.identity.v1", """{"title":"Keep Android"}""").toString()
            .let { json.parseToJsonElement(it).let { el -> (el as kotlinx.serialization.json.JsonObject)["id"]!!.toString().trim('"') } }
        val engine = EventLogSyncEngine("and-div", ::coreCall, json)
        engine.applySyncResponse(
            SyncV2Response(
                serverTimeMs = now,
                logEpoch = 1L,
                headSeq = 1L,
                baseSeq = 0L,
                events = listOf(
                    SyncV2Event(
                        seq = 1L,
                        id = "ev-task-keep",
                        deviceId = "peer-1",
                        originSeq = 1L,
                        atMs = now,
                        action = buildJsonObject {
                            put("type", "task.upsert")
                            put("taskId", taskId)
                            put("title", "Keep Android")
                        },
                    ),
                ),
            ),
        )
        val persisted = engine.toPersisted(ownerId = "u1", active = true, cutoverRevision = null)
        val req = EventLogRuntime.buildSyncRequest(persisted, ::coreCall)
        assertTrue(req.includeFingerprint)

        val mismatchResp = SyncV2Response(
            serverTimeMs = now + 1_000L,
            logEpoch = 1L,
            headSeq = 1L,
            baseSeq = 1L,
            fingerprint = "${bundledCoreVersion()}:deadbeef",
        )
        val (healing, outcome) = EventLogRuntime.applySyncResponse(persisted, mismatchResp, req, ::coreCall)
        assertNotNull(outcome.divergence)
        assertTrue(healing.divergenceHealing)
        assertNotNull(healing.healingStaging)
        assertEquals(1L, healing.lastSeq)
        assertEquals(listOf("Keep Android"), outcome.projection.tasks.map { it.title })
        assertTrue(outcome.more)

        // Replacement pull fails, user toggles autoStart: live confirmed task MUST stay intact!
        val (afterEdit, editProj) = EventLogRuntime.recordActions(
            healing,
            listOf(null to buildJsonObject { put("type", "pref.autoStart"); put("enabled", true) }),
            now + 2_000L,
            ::coreCall,
        )
        assertEquals(listOf("Keep Android"), editProj.tasks.map { it.title })
        assertTrue(afterEdit.divergenceHealing)
        assertNotNull(afterEdit.healingStaging)

        // Next sync request fetches from afterSeq = 0 via staging while live tasks remain intact.
        val healReq = EventLogRuntime.buildSyncRequest(afterEdit, ::coreCall)
        assertEquals(0L, healReq.afterSeq)
    }

    @Test
    fun irohV3CodecAndMemberRevocationKeyRotation() {
        val secret1 = ByteArray(32) { (it + 1).toByte() }
        val secret1B64 = IrohV3Codec.encodeSecret(secret1)
        val invite = IrohInviteV3(
            roomId = "room-v3",
            keyEpoch = 1L,
            roomSecret = secret1B64,
            endpointTicket = "endpoint-test",
            roomName = "Focus",
        )
        val encodedInvite = IrohV3Codec.encodeInviteV3(invite)
        assertTrue(encodedInvite.startsWith("pomodorough3."))
        assertEquals(invite, IrohV3Codec.decodeInviteV3(encodedInvite))

        val body = """{"hello":"world"}""".toByteArray(Charsets.UTF_8)
        val frame = IrohV3Codec.encodeEpochFrame(1L, secret1, body)
        assertEquals(36 + body.size, frame.size)
        val decoded = IrohV3Codec.decodeEpochFrame(frame, 1L, secret1)
        assertArrayEquals(body, decoded)

        val room = IrohRoomState(
            membership = IrohRoomMembershipState(
                roomId = "room-v3",
                keyEpoch = 1L,
                activePeerIds = listOf("peer-a", "peer-b", "peer-c"),
            ),
            roomSecret = secret1B64,
        )
        val sessionA = IrohV3RoomSession(room, EventLogSyncEngine("dev-a", ::coreCall, json), ::coreCall)
        val sessionB = IrohV3RoomSession(room, EventLogSyncEngine("dev-b", ::coreCall, json), ::coreCall)
        val sessionC = IrohV3RoomSession(room, EventLogSyncEngine("dev-c", ::coreCall, json), ::coreCall)

        val now = 1_766_728_800_000L
        sessionA.engine.recordLocalAction(
            buildJsonObject { put("type", "pref.autoStart"); put("enabled", true) },
            now,
        )
        val delta1 = sessionA.buildDelta("peer-b", sessionB.buildHello())
        sessionB.applyDelta("peer-a", delta1, now + 100L)
        assertEquals(mapOf("dev-a" to 1L), sessionB.engine.vectorClock())

        val planned = sessionA.planRotation("peer-c", now + 200L)
        val rotation = planned.rotation
        assertEquals(2L, rotation.toKeyEpoch)
        assertEquals(listOf("peer-a", "peer-b"), planned.retainedPeerIds)
        assertTrue(sessionA.applyRotation(rotation, "peer-a"))
        assertTrue(sessionB.applyRotation(rotation, "peer-b"))
        assertFalse(sessionC.applyRotation(rotation, "peer-c"))
        assertEquals(32, sessionA.currentSecret().size)
        assertFalse(sessionA.authorizePeer("peer-c", 2L))
        assertFalse(sessionA.authorizePeer("peer-b", 1L))
        assertTrue(sessionA.authorizePeer("peer-b", 2L))

        val staleDelta = sessionC.engine.buildIrohDelta("room-v3", sessionA.buildHello(), keyEpoch = 1L)
        try {
            sessionA.applyDelta("peer-c", staleDelta, now + 300L)
            fail("Revoked peer delta should have been rejected")
        } catch (_: SecurityException) {
            // Expected
        }
    }
}
