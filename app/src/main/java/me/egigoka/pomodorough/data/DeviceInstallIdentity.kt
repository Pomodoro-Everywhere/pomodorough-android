package me.egigoka.pomodorough.data

import android.content.Context
import java.util.UUID

/**
 * Non-backed-up installation identity. Stored in dedicated SharedPreferences excluded
 * by `backup_rules.xml` and `data_extraction_rules.xml`.
 *
 * On first run after an upgrade (`recordedDevice == null`), seeds the existing `persisted.deviceId`
 * so existing signed-in devices keep their token-bound device identity. When a foreign or restored
 * state arrives with a `deviceId` differing from the recorded device for this install, rotates
 * `deviceId` via Core so compacted `originSeq` slots cannot silently collide.
 */
object DeviceInstallIdentity {
    private const val PREFS_NAME = "pomodorough_install_identity"
    private const val KEY_INSTALL_ID = "install_id"
    private const val KEY_RECORDED_DEVICE_ID = "recorded_device_id"

    fun currentInstallId(context: Context): String {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val existing = prefs.getString(KEY_INSTALL_ID, null)?.trim().orEmpty()
        if (existing.isNotEmpty()) return existing
        val fresh = "and-${UUID.randomUUID().toString().lowercase()}"
        prefs.edit().putString(KEY_INSTALL_ID, fresh).apply()
        return fresh
    }

    fun reconcileBackupRestore(
        context: Context,
        persisted: PersistedEventLogState,
        coreCall: CoreJsonCaller,
    ): Pair<PersistedEventLogState, Boolean> {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val installId = currentInstallId(context)
        val recordedDevice = prefs.getString(KEY_RECORDED_DEVICE_ID, null)
        if (recordedDevice == null || recordedDevice == persisted.deviceId) {
            if (recordedDevice == null) {
                prefs.edit().putString(KEY_RECORDED_DEVICE_ID, persisted.deviceId).apply()
            }
            return persisted to false
        }
        val (rotated, _) = EventLogRuntime.rotateDeviceId(persisted, installId, coreCall)
        prefs.edit().putString(KEY_RECORDED_DEVICE_ID, rotated.deviceId).apply()
        return rotated to true
    }
}
