package me.egigoka.pomodorough.data.iroh

import me.egigoka.pomodorough.data.local.PomodoroughDatabase

/** The tables of rooms that older versions kept as records. The app only asks whether a room had records. */
internal fun PomodoroughDatabase.insertRoomRecord(roomId: String) = openHelper.writableDatabase.execSQL(
    "INSERT INTO iroh_operations (roomId, domain, operationId, originDeviceId, operationJson, digest, " +
        "hlcWallMs, hlcCounter, deviceSequence) VALUES (?, 'genesis', 'genesis', 'device-own', '{}', 'digest', 1, 0, NULL)",
    arrayOf(roomId),
)

internal fun PomodoroughDatabase.insertRoomConflict(roomId: String) = openHelper.writableDatabase.execSQL(
    "INSERT INTO iroh_conflicts (roomId, domain, operationId, localDigest, receivedDigest, detectedAtMs) " +
        "VALUES (?, 'task', 'operation', 'a', 'b', 1)",
    arrayOf(roomId),
)

internal fun PomodoroughDatabase.rowCount(table: String): Int =
    openHelper.readableDatabase.query("SELECT COUNT(*) FROM $table").use { it.moveToFirst(); it.getInt(0) }
