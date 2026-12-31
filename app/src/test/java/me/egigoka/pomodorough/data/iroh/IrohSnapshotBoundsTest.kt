package me.egigoka.pomodorough.data.iroh

import java.lang.reflect.Proxy
import java.security.SecureRandom
import kotlinx.coroutines.test.runTest
import me.egigoka.pomodorough.data.local.IrohPersistenceDao
import me.egigoka.pomodorough.data.local.IrohRoomEntity
import me.egigoka.pomodorough.data.local.LocalWorkspaceCoordinator
import org.junit.Assert.assertEquals
import org.junit.Test

class IrohSnapshotBoundsTest {
    @Test
    fun snapshotCountsPeersWithoutLoadingThem() = runTest {
        val room = IrohRoomEntity("room", "Room", ByteArray(32), "{}", "{}", 1L, activated = true)
        val metadata = IrohRoomMetadataPersistence(
            dao = answering(mapOf("irohRoom" to room, "irohPeerCount" to 7, "replicationSettings" to null)),
            roomLog = blankInstance(),
            vault = blankInstance(),
            peerRegistry = blankInstance(),
            projection = blankInstance(),
            workspaceCoordinator = LocalWorkspaceCoordinator(),
            random = SecureRandom(),
            currentTimeMillis = { 1L },
        )

        assertEquals(7, metadata.snapshot("room").peerCount)
    }

    private fun answering(values: Map<String, Any?>) = Proxy.newProxyInstance(
        javaClass.classLoader,
        arrayOf(IrohPersistenceDao::class.java),
    ) { _, method, _ ->
        if (method.name !in values && method.name.startsWith("iroh")) throw AssertionError("${method.name} loads rows")
        values[method.name]
    } as IrohPersistenceDao
}

private inline fun <reified T> blankInstance(): T {
    val unsafeClass = Class.forName("sun.misc.Unsafe")
    val field = unsafeClass.getDeclaredField("theUnsafe").apply { isAccessible = true }
    return unsafeClass.getMethod("allocateInstance", Class::class.java)
        .invoke(field.get(null), T::class.java) as T
}
