package me.egigoka.pomodorough.data.iroh

import computer.iroh.BiStream
import computer.iroh.Connection
import computer.iroh.EndpointId
import computer.iroh.NoHandle
import computer.iroh.RecvStream
import computer.iroh.SendStream
import java.io.IOException
import java.lang.reflect.Proxy
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.channels.Channel

/** Both ends of one connection between two devices: each end names the other as its peer. */
internal class PeerConnections(private val caller: String, answerer: String, private val callerHangsUp: Boolean = true) {
    private val streams = Channel<BiStream>(Channel.UNLIMITED)
    private val closed = CompletableDeferred<String>()

    /** The devices in the order in which they closed. */
    val closedBy = mutableListOf<String>()
    val calling: Connection = End(caller, answerer)
    val answering: Connection = End(answerer, caller)

    private inner class End(private val own: String, private val peer: String) : Connection(NoHandle) {
        override fun alpn(): ByteArray = IrohV3Alpn.copyOf()

        override fun remoteId(): EndpointId = object : EndpointId(NoHandle) {
            override fun toString() = peer
            override fun close() = Unit
        }

        override suspend fun openBi(): BiStream = streamPair().let { (near, far) -> near.also { streams.send(far) } }

        override suspend fun acceptBi(): BiStream =
            streams.receiveCatching().getOrNull() ?: throw IOException("Connection closed")

        override suspend fun closed(): String = closed.await()

        override fun close(errorCode: Long, reason: ByteArray) {
            if (own == caller && !callerHangsUp) return
            if (own !in closedBy) closedBy += own
            streams.close()
            closed.complete(reason.decodeToString())
        }

        override fun close() = Unit
    }
}

/** A store for tests that override just the calls they expect. */
internal fun unusedStore(): IrohReplicationStore = Proxy.newProxyInstance(
    IrohReplicationStore::class.java.classLoader,
    arrayOf(IrohReplicationStore::class.java),
) { _, method, _ -> error("${method.name} is not expected here") } as IrohReplicationStore

/** Two ends of one stream. Bytes arrive as soon as they are written. */
internal fun streamPair(): Pair<BiStream, BiStream> {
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
