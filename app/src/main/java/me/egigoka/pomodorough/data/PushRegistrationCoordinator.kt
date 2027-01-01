package me.egigoka.pomodorough.data

import android.content.Context
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import me.egigoka.pomodorough.data.api.PomodoroughService
import me.egigoka.pomodorough.data.api.PushRegistrationRequest

/**
 * Deduplicates and coordinates FCM push token registration and unregistration
 * against `/api/v2/push/register`, and routes silent `sync_v2_head` wakes to
 * [BackgroundSyncScheduler].
 */
class PushRegistrationCoordinator(
    private val service: PomodoroughService,
) {
    private val mutex = Mutex()
    private var currentToken: String? = null
    private var registeredKey: Pair<String, String>? = null

    suspend fun onTokenRefreshed(token: String, accessToken: String?, deviceId: String?): Boolean {
        val trimmed = token.trim()
        if (trimmed.length < 16) return false
        mutex.withLock { currentToken = trimmed }
        if (accessToken.isNullOrBlank() || deviceId.isNullOrBlank()) return false
        return registerIfNeeded(accessToken, deviceId)
    }

    suspend fun registerIfNeeded(accessToken: String, deviceId: String): Boolean = mutex.withLock {
        val token = currentToken ?: return false
        val key = deviceId to token
        if (registeredKey == key) return true
        return try {
            service.registerPushToken(
                accessToken = accessToken,
                request = PushRegistrationRequest(
                    deviceId = deviceId,
                    platform = "fcm",
                    token = token,
                ),
            )
            registeredKey = key
            true
        } catch (error: CancellationException) {
            throw error
            // expected-silent: push wake registration is best-effort and retried on next sync/token refresh.
        } catch (_: Exception) {
            false
        }
    }

    suspend fun unregister(accessToken: String?, deviceId: String?): Boolean = mutex.withLock {
        registeredKey = null
        if (accessToken.isNullOrBlank() || deviceId.isNullOrBlank()) return true
        return try {
            service.unregisterPushToken(accessToken = accessToken, deviceId = deviceId)
            true
        } catch (error: CancellationException) {
            throw error
            // expected-silent: push unregistration is best-effort on sign-out and server cleans dead tokens.
        } catch (_: Exception) {
            false
        }
    }

    fun handleSilentWake(context: Context, payload: Map<String, String>): Boolean =
        BackgroundSyncScheduler.handleSilentPushPayload(context, payload)
}
