package me.egigoka.pomodorough.data

import java.io.File
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import me.egigoka.pomodorough.core.SharedCore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class EventLogSyncTest {
    @Test
    fun deliveryEvidenceSurvivesMissingAckSequencesAndResetPages() {
        val peer = EventLogSyncEngine("android", ::coreCall, json)
        val action = buildJsonObject { put("type", "pref.autoStart"); put("enabled", true) }
        val event = peer.recordLocalAction(action, 1_766_728_800_000L)
        val page = SyncV2Response(event.atMs, 1, headSeq = 2, hasMore = true)
        peer.applySyncResponse(page.copy(acks = listOf(SyncV2Ack(event.id, "accepted"))))
        assertEquals(listOf(event), peer.buildSyncRequest().push)
        peer.applySyncResponse(page.copy(events = listOf(event.copy(seq = 1))))
        assertEquals(0, peer.pendingEventCount())
        peer.applySyncResponse(page.copy(reset = true))
        val next = peer.recordLocalAction(action, event.atMs + 1)
        assertEquals(2L, next.originSeq)
        peer.applySyncResponse(page.copy(snapshot = buildJsonObject {
            put("vectorClock", buildJsonObject { put("android", 2L) })
        }, baseSeq = 2, hasMore = false))
        assertEquals(0, peer.pendingEventCount())
    }

    @Test
    fun theConfirmedLogFoldsAsFarAsTheServerCompacted() {
        val engine = EventLogSyncEngine("android", ::coreCall, json)
        val events = (1L..3L).map { seq ->
            val action = buildJsonObject { put("type", "pref.autoStart"); put("enabled", seq == 3L) }
            SyncV2Event(seq, "peer-$seq", "peer", seq, 1_766_728_800_000L + seq, action)
        }
        val page = SyncV2Response(1_766_728_801_000L, 1, headSeq = 3)
        engine.applySyncResponse(page.copy(events = events))
        assertEquals(3, engine.syncedEventCount())

        engine.applySyncResponse(page.copy(baseSeq = 3, compactedSeq = 3))

        assertEquals(0, engine.syncedEventCount())
        assertEquals(true, engine.reduce(page.serverTimeMs).getValue("autoStartBreaks").jsonPrimitive.boolean)
    }

    @Test
    fun pushLimitPreservesOverflow() {
        val peer = EventLogSyncEngine("android", ::coreCall, json)
        val action = buildJsonObject {
            put("type", "pref.autoStart")
            put("enabled", true)
        }
        repeat(501) { peer.recordLocalAction(action, 1_766_728_800_000L) }
        val push = peer.buildSyncRequest().push
        assertEquals(500, push.size)
        assertEquals(500L, push.last().originSeq)
        assertEquals(501, peer.pendingEventCount())
        val page = SyncV2Response(1_766_728_801_000L, 2, reset = true, headSeq = 2,
            hasMore = true, acks = push.map { SyncV2Ack(it.id, "rejected") })
        assertEquals(501, peer.applySyncResponse(page).rejected.map { it.id }.distinct().size)
        assertTrue(peer.buildSyncRequest().push.isEmpty())
        peer.applySyncResponse(page.copy(reset = false, hasMore = false, acks = emptyList()))
        assertEquals(1L, peer.recordLocalAction(action, 1_766_728_802_000L).originSeq)
        val restored = page.copy(logEpoch = 1, acks = emptyList(), originHead = 2)
        assertEquals(1, peer.applySyncResponse(restored).displaced.size)
        assertEquals(3L, peer.recordLocalAction(action, 1_766_728_803_000L).originSeq)
    }

    @Test
    fun acknowledgementBeforeDeltaKeepsPendingAction() {
        val peer = EventLogSyncEngine("android", ::coreCall, json)
        val event = peer.recordLocalAction(buildJsonObject {
            put("type", "pref.autoStart"); put("enabled", true)
        }, 1_766_728_800_000L)
        val page = SyncV2Response(
            event.atMs, 1, headSeq = 2, hasMore = true,
            events = listOf(event.copy(id = "remote", deviceId = "other", seq = 1)),
            acks = listOf(SyncV2Ack(event.id, "accepted", 2)),
        )
        peer.applySyncResponse(page)
        assertEquals(listOf(event), peer.buildSyncRequest().push)
        peer.applySyncResponse(page.copy(
            hasMore = false, events = listOf(event.copy(seq = 2)),
            acks = listOf(SyncV2Ack(event.id, "duplicate", 2)),
        ))
        assertEquals(0, peer.pendingEventCount())
    }

    @Test
    fun peerRequestsMissingOriginAfterReceivingNewerEvent() {
        val sender = EventLogSyncEngine("origin", ::coreCall, json)
        val receiver = EventLogSyncEngine("other", ::coreCall, json)
        val now = 1_766_728_800_000L
        val first = sender.recordLocalAction(buildJsonObject { put("type", "pref.autoStart"); put("enabled", true) }, now)
        val second = sender.recordLocalAction(buildJsonObject { put("type", "pref.autoStart"); put("enabled", false) }, now + 1)
        receiver.applyIrohDelta(
            IrohEventLogDelta(roomId = "room", deviceId = "relay", events = listOf(second), vectorClock = emptyMap(), compactedClock = emptyMap()),
            now + 2,
        )
        assertEquals(emptyMap<String, Long>(), receiver.vectorClock())
        val delta = sender.buildIrohDelta("room", receiver.buildIrohHello("room"))
        assertEquals(listOf(first, second), delta.events)
        receiver.applyIrohDelta(delta, now + 3)
        assertEquals(mapOf("origin" to 2L), receiver.vectorClock())
        assertTrue(sender.buildIrohDelta("room", receiver.buildIrohHello("room")).events.isEmpty())
    }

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

    @Test
    fun syncV2AndIrohV3CompactionConvergeAcrossLongOfflinePeer() {
        val baseMs = 1_766_728_800_000L
        val alphaId = json.parseToJsonElement(
            coreCall("task.identity.v1", """{"title":"Alpha"}""")
        ).jsonObject["id"]!!.jsonPrimitive.content
        val betaId = json.parseToJsonElement(
            coreCall("task.identity.v1", """{"title":"Beta"}""")
        ).jsonObject["id"]!!.jsonPrimitive.content

        val peerA = EventLogSyncEngine("android-peer-a", ::coreCall, json)
        val peerB = EventLogSyncEngine("android-peer-b", ::coreCall, json)
        val peerOffline = EventLogSyncEngine("android-peer-off", ::coreCall, json)

        peerA.recordLocalAction(buildJsonObject {
            put("type", "task.upsert"); put("taskId", alphaId); put("title", "Alpha")
        }, baseMs + 1_000L)
        peerA.recordLocalAction(buildJsonObject {
            put("type", "pref.autoStart"); put("enabled", true)
        }, baseMs + 2_000L)

        for (peer in listOf(peerB, peerOffline)) {
            val delta = peerA.buildIrohDelta("room-1", peer.buildIrohHello("room-1"))
            peer.applyIrohDelta(delta, baseMs + 3_000L)
            val back = peer.buildIrohDelta("room-1", peerA.buildIrohHello("room-1"))
            peerA.applyIrohDelta(back, baseMs + 3_000L)
        }

        val laterMs = baseMs + 45L * 24L * 60L * 60L * 1000L
        peerA.recordLocalAction(buildJsonObject { put("type", "task.delete"); put("taskId", alphaId) }, laterMs)
        peerA.recordLocalAction(buildJsonObject { put("type", "task.upsert"); put("taskId", betaId); put("title", "Beta") }, laterMs + 1_000L)
        peerA.recordLocalAction(buildJsonObject {
            put("type", "timer.start"); put("timerId", "tm-a"); put("phase", "focus"); put("plannedDurationMs", 60_000L); put("taskId", betaId)
        }, laterMs + 2_000L)
        peerA.recordLocalAction(buildJsonObject { put("type", "timer.finish"); put("timerId", "tm-a") }, laterMs + 50_000L)

        peerB.applyIrohDelta(peerA.buildIrohDelta("room-1", peerB.buildIrohHello("room-1")), laterMs + 60_000L)
        peerA.applyIrohDelta(peerB.buildIrohDelta("room-1", peerA.buildIrohHello("room-1")), laterMs + 60_000L)

        val compacted = peerB.maybeCompactLocal(
            laterMs + 65_000L,
            EventLogCompactionPolicy(triggerRowCount = 4, minTailEvents = 1, maxUncompactedRows = 100),
        )
        assertTrue(compacted)
        assertEquals(1, peerB.syncedEventCount())

        val day10Ms = baseMs + 10L * 24L * 60L * 60L * 1000L
        peerOffline.recordLocalAction(buildJsonObject { put("type", "task.upsert"); put("taskId", alphaId); put("title", "Alpha") }, day10Ms)
        peerOffline.recordLocalAction(buildJsonObject {
            put("type", "timer.start"); put("timerId", "tm-off"); put("phase", "focus"); put("plannedDurationMs", 60_000L)
        }, day10Ms + 1_000L)
        peerOffline.recordLocalAction(buildJsonObject { put("type", "timer.finish"); put("timerId", "tm-off") }, day10Ms + 40_000L)

        val deltaToOffline = peerB.buildIrohDelta("room-1", peerOffline.buildIrohHello("room-1"))
        assertNotNull(deltaToOffline.snapshot)
        peerOffline.applyIrohDelta(deltaToOffline, laterMs + 70_000L)
        peerB.applyIrohDelta(peerOffline.buildIrohDelta("room-1", peerB.buildIrohHello("room-1")), laterMs + 70_000L)

        val finalNow = laterMs + 80_000L
        val stateB = peerB.reduce(finalNow)
        val stateOff = peerOffline.reduce(finalNow)
        assertEquals(stateB["tasks"], stateOff["tasks"])
        assertEquals(stateB["history"], stateOff["history"])
        assertEquals(1, stateB["tasks"]!!.jsonArray.size)
        assertEquals(betaId, stateB["tasks"]!!.jsonArray[0].jsonObject["id"]!!.jsonPrimitive.content)
        assertEquals(2, stateB["history"]!!.jsonArray.size)
    }

    @Test
    fun peerCheckpointDoesNotConfirmServerUpload() {
        val engine = EventLogSyncEngine("android", ::coreCall)
        engine.recordLocalAction(buildJsonObject { put("type", "pref.autoStart"); put("enabled", true) }, 1000L)
        val clock = mapOf("android" to 1L)
        val snap = buildJsonObject {
            put("version", 1)
            put("compactedAtMs", 1000L)
            put("vectorClock", buildJsonObject { put("android", 1L) })
        }
        engine.applyIrohDelta(IrohEventLogDelta(
            roomId = "r", deviceId = "peer", snapshot = snap, events = emptyList(),
            vectorClock = clock, compactedClock = clock,
        ), 2000L)
        assertEquals(1, engine.pendingEventCount())
    }

    @Test
    fun irohDeltaAndSyncResetKeepOriginSeqAndLogicalClockMonotonic() {
        val baseMs = 1_766_728_800_000L
        val engine = EventLogSyncEngine("and-rehyd", ::coreCall)
        val snap = buildJsonObject {
            put("version", 1)
            put("compactedAtMs", baseMs + 100_000L)
            put("vectorClock", buildJsonObject { put("and-rehyd", 7L) })
        }
        engine.applyIrohDelta(
            IrohEventLogDelta(
                roomId = "r",
                deviceId = "peer-1",
                snapshot = snap,
                events = emptyList(),
                vectorClock = mapOf("and-rehyd" to 7L),
                compactedClock = mapOf("and-rehyd" to 7L),
            ),
            baseMs + 100_000L,
        )
        val ev1 = engine.recordLocalAction(buildJsonObject { put("type", "pref.autoStart"); put("enabled", true) }, baseMs + 50_000L)
        assertEquals(8L, ev1.originSeq)
        assertEquals(baseMs + 100_001L, ev1.atMs)

        engine.applySyncResponse(
            SyncV2Response(
                serverTimeMs = baseMs + 200_000L,
                logEpoch = 2L,
                reset = true,
                headSeq = 0L,
                baseSeq = 0L,
                acks = listOf(SyncV2Ack(id = ev1.id, status = "accepted")),
            ),
        )
        val ev2 = engine.recordLocalAction(buildJsonObject { put("type", "pref.autoStart"); put("enabled", false) }, baseMs + 200_000L)
        assertEquals(1L, ev2.originSeq)
    }
}
