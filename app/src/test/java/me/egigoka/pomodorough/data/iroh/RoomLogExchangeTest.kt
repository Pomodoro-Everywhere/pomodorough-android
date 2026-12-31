package me.egigoka.pomodorough.data.iroh

import computer.iroh.BiStream
import computer.iroh.NoHandle
import computer.iroh.RecvStream
import computer.iroh.SendStream
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import me.egigoka.pomodorough.core.SharedCore
import me.egigoka.pomodorough.data.EventLogSyncEngine
import me.egigoka.pomodorough.data.IrohEventLogDelta
import me.egigoka.pomodorough.data.IrohEventLogHello
import me.egigoka.pomodorough.data.iroh.protocol.IrohPeerInfo
import me.egigoka.pomodorough.data.local.IrohPeerEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

private const val Now = 1_766_728_800_000L
private val RoomKey = ByteArray(32) { 7 }
private val Room = IrohProtocolV1.roomId(RoomKey)

/** One v3 sync between two devices of a room, and what a device refuses from a peer. */
@OptIn(ExperimentalCoroutinesApi::class)
class RoomLogExchangeTest {
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    private val core by lazy {
        val assets = listOf("src/main/assets", "app/src/main/assets").map { File(it, "pomodorough_core.wasm") }
        SharedCore.load(assets.first(File::exists).inputStream())
    }

    @Test
    fun oneExchangeGivesBothDevicesAllEditsAndRoutes() = runTest {
        val phone = Device("device-phone").apply { edit(); edit() }
        val laptop = Device("device-laptop", name = "Laptop").apply { edit() }
        laptop.peers += peer("device-tablet", seenAtMs = Now)
        val (toLaptop, toPhone) = streamPair()

        awaitAll(
            async { phone.exchange("device-laptop").asInitiator(toLaptop) },
            async { laptop.exchange("device-phone").asResponder(toPhone) },
        )

        val clock = mapOf("device-phone" to 2L, "device-laptop" to 1L)
        assertEquals(listOf(clock, clock), listOf(phone, laptop).map { it.engine.vectorClock() })
        assertEquals(listOf(peer("device-laptop", Now, "Laptop"), peer("device-tablet")), phone.peers)
        assertEquals(listOf(peer("device-tablet", Now), peer("device-phone", Now)), laptop.peers)
    }

    @Test
    fun theInitiatorStaysUntilItsEditsAreStored() = runTest {
        val phone = Device("device-phone").apply { edit() }
        val stored = CompletableDeferred<Unit>()
        val laptop = Device("device-laptop").apply { beforeApply = stored::await }
        val (toLaptop, toPhone) = streamPair()

        val initiator = async { phone.exchange("device-laptop").asInitiator(toLaptop) }
        val responder = async { laptop.exchange("device-phone").asResponder(toPhone) }
        runCurrent()
        assertFalse("closing now could lose the delta", initiator.isCompleted)

        stored.complete(Unit)
        awaitAll(initiator, responder)
    }

    @Test
    fun aPeerWithoutARouteStillSyncs() = runTest {
        val laptop = Device("device-laptop").apply { edit() }

        assertNull(laptop.refusalOf(frame(hello()), frame(delta())))

        assertEquals(emptyList<IrohPeerEntity>(), laptop.peers)
        assertEquals(1, laptop.applied)
    }

    @Test
    fun messagesFromOutsideTheRoomAreRefused() = runTest {
        val refused = mapOf(
            "another key" to frame(hello(), key = ByteArray(32) { 8 }),
            "another room" to frame(hello("roomId" to "\"${IrohProtocolV1.roomId(ByteArray(32))}\"")),
            "another type" to frame(delta()),
            "a later key epoch" to frame(hello("keyEpoch" to "2")),
            "a key epoch as text" to frame(hello("keyEpoch" to "\"1\"")),
            "a fractional key epoch" to frame(hello("keyEpoch" to "1.0")),
            "no key epoch" to frame(hello("keyEpoch" to null)),
            "a repeated field" to frame(hello().replaceFirst("{", "{\"keyEpoch\":1,")),
            "a list" to frame("[]"),
        )
        for ((what, bytes) in refused) {
            val laptop = Device("device-laptop").apply { edit() }
            assertTrue(what, laptop.refusalOf(bytes) is Exception)
            assertEquals(what, 0, laptop.answered)
        }
    }

    @Test
    fun aFrameLengthIsCheckedBeforeItsBodyIsRead() = runTest {
        for (length in listOf(0, -1, MAX_V3_FRAME_BYTES + 1)) {
            val header = ByteBuffer.allocate(36).putInt(length).array()
            assertEquals("Invalid v3 frame length", Device("device-laptop").refusalOf(header)?.message)
        }
    }

    @Test
    fun aDeltaOfAnotherRoomIsNotStored() = runTest {
        val laptop = Device("device-laptop")

        val refusal = laptop.refusalOf(frame(hello()), frame(delta("roomId" to "\"elsewhere\"")))

        assertEquals("Wrong room", refusal?.message)
        assertEquals(0, laptop.applied)
    }

    @Test
    fun aRevokedPeerIsRefused() = runTest {
        val laptop = Device("device-laptop", revoked = listOf("device-phone"))

        assertTrue(laptop.refusalOf(frame(hello())) is SecurityException)
        assertEquals(0, laptop.answered)
    }

    @Test
    fun aRouteToAnotherEndpointIsRefused() = runTest {
        val laptop = Device("device-laptop")
        val route = arrayOf("endpointTicket" to "\"ticket-device-tablet\"")

        assertEquals(
            "Peer ticket does not match authenticated endpoint",
            laptop.refusalOf(frame(hello(*route)))?.message,
        )
        assertEquals(emptyList<IrohPeerEntity>(), laptop.peers)
        assertEquals(0, laptop.answered)
    }

    @Test
    fun hearsayNeverReplacesARouteThisDeviceSaw() = runTest {
        val laptop = Device("device-laptop")
        laptop.peers += peer("device-tablet", seenAtMs = 5L)
        laptop.peers += peer("device-watch").copy(endpointTicket = "old-watch")

        laptop.routes().save("device-phone", routes("device-tablet", "device-watch", "device-desk", "device-laptop").let {
            it.copy(peers = it.peers.map { peer -> peer.copy(displayName = "Heard") } +
                peer("device-liar").shared().copy(endpointTicket = "ticket-device-desk"))
        })

        assertEquals(
            setOf(
                peer("device-tablet", seenAtMs = 5L), peer("device-watch", name = "Heard"),
                peer("device-phone", Now), peer("device-desk", name = "Heard"),
            ),
            laptop.peers.toSet(),
        )
    }

    @Test
    fun aFullAddressBookStillUpdatesPeersItKnows() = runTest {
        val laptop = Device("device-laptop")
        val old = (1..IrohProtocolV1.MaxPeers - 2).map { peer("device-$it", seenAtMs = 1L) }
        laptop.peers += old + peer("device-watch").copy(endpointTicket = "old-watch")

        laptop.routes().save("device-phone", routes("device-desk", "device-watch"))

        assertEquals((old + peer("device-watch") + peer("device-phone", Now)).toSet(), laptop.peers.toSet())
    }

    @Test
    fun savedPeersThatWouldSpoilTheHelloAreLeftOut() = runTest {
        val laptop = Device("device-laptop")
        laptop.peers += listOf(peer("device-phone").copy(deviceId = null), peer("device-desk", name = "x".repeat(65)))

        val sent = checkNotNull(parsePeerRoutes(JsonObject(laptop.routes().helloFields() + parse(hello()))))

        assertEquals(listOf(peer("device-desk").shared()), sent.peers)
    }

    @Test
    fun malformedRoutesAreRefused() {
        val good = """"endpointTicket":"ticket-device-a","deviceId":"device-a""""
        val nameless = PeerRoutes("ticket-device-a", "device-a", null, emptyList())
        assertEquals(nameless, parsePeerRoutes(parse("{$good,\"displayName\":\"\"}")))
        val long = "x".repeat(IrohProtocolV1.MaxEndpointTicketBytes + 1)
        val crowd = List(IrohProtocolV1.MaxPeers + 1) { "{\"endpointId\":\"e\",$good}" }
        listOf(
            """{"endpointTicket":"ticket-device-a"}""",
            """{"endpointTicket":7,"deviceId":"device-a"}""",
            """{"endpointTicket":"","deviceId":"device-a"}""",
            """{"endpointTicket":"$long","deviceId":"device-a"}""",
            "{$good,\"peers\":{}}",
            "{$good,\"peers\":[7]}",
            "{$good,\"peers\":[{$good}]}",
            "{$good,\"peers\":[{\"endpointId\":\"${"e".repeat(129)}\",$good}]}",
            "{$good,\"peers\":$crowd}",
        ).forEach { hello ->
            assertThrows(hello.take(80), IllegalArgumentException::class.java) { parsePeerRoutes(parse(hello)) }
        }
    }

    private fun parse(value: String) = json.parseToJsonElement(value).jsonObject

    private fun hello(vararg changes: Pair<String, String?>) = message("event_log_hello", changes)

    private fun delta(vararg changes: Pair<String, String?>) = message("event_log_delta", changes)

    private fun message(type: String, changes: Array<out Pair<String, String?>>): String {
        val fields = mapOf(
            "type" to "\"$type\"", "roomId" to "\"$Room\"", "deviceId" to "\"device-phone\"",
            "vectorClock" to "{}", "compactedClock" to "{}", "keyEpoch" to "1",
        ) + changes
        return fields.filterValues { it != null }.entries.joinToString(",", "{", "}") { "\"${it.key}\":${it.value}" }
    }

    private fun frame(message: String, key: ByteArray = RoomKey) =
        IrohV3Codec.encodeEpochFrame(1L, key, message.encodeToByteArray())

    private fun peer(id: String, seenAtMs: Long? = null, name: String? = null) =
        IrohPeerEntity(Room, id, "ticket-$id", id, name, seenAtMs)

    private fun IrohPeerEntity.shared() =
        IrohPeerInfo(endpointId, endpointTicket, checkNotNull(deviceId))

    private fun routes(vararg heardOf: String) =
        PeerRoutes("ticket-device-phone", "device-phone", null, heardOf.map { peer(it).shared() })

    /** A device whose endpoint id is its device id. */
    private inner class Device(
        private val id: String,
        private val name: String? = null,
        private val revoked: List<String> = emptyList(),
    ) : RoomLogPort {
        val engine = EventLogSyncEngine(id, ::coreCall, json)
        val peers = mutableListOf<IrohPeerEntity>()
        var beforeApply: suspend () -> Unit = {}
        var answered = 0
        var applied = 0

        fun edit() {
            engine.recordLocalAction(buildJsonObject { put("type", "pref.autoStart"); put("enabled", true) }, Now)
        }

        fun routes() = RoomPeerRoutes(
            context = IrohServiceContext(Room, RoomKey, id, name),
            localTicket = "ticket-$id",
            ticketIdentity = { it.removePrefix("ticket-") },
            peers = { peers.toList() },
            upsert = { peer ->
                val saved = peers.indexOfFirst { it.endpointId == peer.endpointId }
                if (saved >= 0) peers[saved] = peer else peers += peer
            },
            nowMs = { Now },
        )

        fun exchange(with: String) = RoomLogExchange(
            membership = IrohRoomMembershipState(Room, revokedPeerIds = revoked),
            roomSecret = RoomKey,
            peerId = with,
            log = this,
            routes = routes(),
            coreCall = ::coreCall,
        )

        /** Serves a phone that sends just these bytes. */
        suspend fun refusalOf(vararg sent: ByteArray): Throwable? {
            val (phone, own) = streamPair()
            sent.forEach { phone.send().writeAll(it) }
            phone.send().finish()
            return runCatching { exchange("device-phone").asResponder(own) }.exceptionOrNull()
        }

        override suspend fun hello(roomId: String, keyEpoch: Long) = engine.buildIrohHello(roomId, keyEpoch)

        override suspend fun delta(remote: IrohEventLogHello, keyEpoch: Long): IrohEventLogDelta {
            answered += 1
            return engine.buildIrohDelta(remote.roomId, remote, keyEpoch)
        }

        override suspend fun apply(delta: IrohEventLogDelta) {
            beforeApply()
            engine.applyIrohDelta(delta, Now)
            applied += 1
        }
    }

    private fun coreCall(operation: String, input: String): String = core.dispatch(operation, input).toString()
}

/** Two ends of one stream. Bytes arrive as soon as they are written. */
private fun streamPair(): Pair<BiStream, BiStream> {
    val there = Channel<ByteArray>(Channel.UNLIMITED)
    val back = Channel<ByteArray>(Channel.UNLIMITED)
    return PipeStream(there, back) to PipeStream(back, there)
}

private class PipeStream(out: Channel<ByteArray>, into: Channel<ByteArray>) : BiStream(NoHandle) {
    private val sending = PipeSend(out)
    private val receiving = PipeRecv(into)
    override fun send(): SendStream = sending
    override fun recv(): RecvStream = receiving
    override fun close() = Unit
}

private class PipeSend(private val out: Channel<ByteArray>) : SendStream(NoHandle) {
    override suspend fun writeAll(buf: ByteArray) = out.send(buf)
    override suspend fun finish() { out.close() }
    override fun close() { out.close() }
}

private class PipeRecv(private val into: Channel<ByteArray>) : RecvStream(NoHandle) {
    private var ready = ByteArray(0)

    override suspend fun readExact(size: UInt): ByteArray {
        while (ready.size < size.toInt()) ready += into.receiveCatching().getOrNull() ?: throw IOException("EOF")
        return take(size.toInt())
    }

    override suspend fun read(sizeLimit: UInt): ByteArray {
        if (ready.isEmpty()) ready = into.receiveCatching().getOrNull() ?: return ByteArray(0)
        return take(minOf(sizeLimit.toInt(), ready.size))
    }

    override fun close() = Unit

    private fun take(count: Int): ByteArray =
        ready.copyOf(count).also { ready = ready.copyOfRange(count, ready.size) }
}
