package me.egigoka.pomodorough.data

import android.content.Context
import java.util.UUID

/**
 * Non-backed-up installation identity. Stored in dedicated SharedPreferences excluded
 * by `backup_rules.xml` and `data_extraction_rules.xml` so restoring a database backup
 * onto a new or wiped install detects the mismatch and rotates `deviceId` before syncing.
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
        if (recordedDevice == persisted.deviceId) {
            return persisted to false
        }
        val restoredFromBackup = recordedDevice == null &&
            (persisted.lastSeq > 0L || persisted.nextOriginSeq > 1L || persisted.snapshot != null)
        if (!restoredFromBackup) {
            prefs.edit().putString(KEY_RECORDED_DEVICE_ID, persisted.deviceId).apply()
            return persisted to false
        }
        val (rotated, _) = EventLogRuntime.rotateDeviceId(persisted, installId, coreCall)
        prefs.edit().putString(KEY_RECORDED_DEVICE_ID, rotated.deviceId).apply()
        return rotated to true
    }
}
