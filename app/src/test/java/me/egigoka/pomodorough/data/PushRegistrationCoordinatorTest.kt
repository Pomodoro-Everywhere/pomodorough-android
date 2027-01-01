package me.egigoka.pomodorough.data

import kotlinx.coroutines.test.runTest
import me.egigoka.pomodorough.data.api.PomodoroughService
import me.egigoka.pomodorough.data.api.PushRegistrationRequest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

private class FakePushService : PomodoroughService {
    val registered = mutableListOf<Pair<String, PushRegistrationRequest>>()
    val unregistered = mutableListOf<Pair<String, String>>()
    var failNextRegister = false

    override suspend fun registerPushToken(accessToken: String, request: PushRegistrationRequest) {
        if (failNextRegister) {
            failNextRegister = false
            throw RuntimeException("transient failure")
        }
        registered += accessToken to request
    }

    override suspend fun unregisterPushToken(accessToken: String, deviceId: String) {
        unregistered += accessToken to deviceId
    }

    override suspend fun createChallenge(): NativeChallenge = error("unused")
    override suspend fun exchange(request: NativeExchangeRequest): TokenPair = error("unused")
    override suspend fun refresh(refreshToken: String): TokenPair = error("unused")
    override suspend fun me(accessToken: String): MeResponse = error("unused")
    override suspend fun bootstrap(accessToken: String): SyncResponse = error("unused")
    override suspend fun resolveBootstrap(accessToken: String, request: BootstrapResolutionRequest): SyncResponse = error("unused")
    override suspend fun sync(accessToken: String, request: SyncRequest): SyncResponse = error("unused")
    override suspend fun logout(accessToken: String) = Unit
}

class PushRegistrationCoordinatorTest {
    @Test
    fun deduplicatesRetriesOnFailureRotatesAndUnregisters() = runTest {
        val service = FakePushService()
        val coordinator = PushRegistrationCoordinator(service)

        // Short token rejected.
        assertFalse(coordinator.onTokenRefreshed("short", "tok-1", "dev-1"))
        assertTrue(service.registered.isEmpty())

        // Failed registration is not cached and retries cleanly.
        service.failNextRegister = true
        assertFalse(coordinator.onTokenRefreshed("fcm-token-1111111111111111", "tok-1", "dev-1"))
        assertTrue(coordinator.registerIfNeeded("tok-1", "dev-1"))
        assertEquals(1, service.registered.size)

        // Duplicate call for same (deviceId, token) is a no-op.
        assertTrue(coordinator.registerIfNeeded("tok-1", "dev-1"))
        assertEquals(1, service.registered.size)

        // Token rotation triggers a fresh registration.
        assertTrue(coordinator.onTokenRefreshed("fcm-token-2222222222222222", "tok-1", "dev-1"))
        assertEquals(2, service.registered.size)
        assertEquals("fcm-token-2222222222222222", service.registered.last().second.token)

        // Unregister clears cache so a subsequent sign-in re-registers.
        assertTrue(coordinator.unregister("tok-1", "dev-1"))
        assertEquals(listOf("tok-1" to "dev-1"), service.unregistered)
        assertTrue(coordinator.registerIfNeeded("tok-2", "dev-1"))
        assertEquals(3, service.registered.size)
    }
}
