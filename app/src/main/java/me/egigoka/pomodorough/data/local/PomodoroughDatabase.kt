package me.egigoka.pomodorough.data.local

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase

@Database(
    entities = [
        LocalStateEntity::class,
        PendingCommandEntity::class,
        PendingTaskOperationEntity::class,
        PendingDurationOperationEntity::class,
        PendingBootstrapResolutionEntity::class,
        PendingAutoStartOperationEntity::class,
        PendingSelectedTaskOperationEntity::class,
        ReplicationSettingsEntity::class,
        IrohRoomEntity::class,
        IrohPeerEntity::class,
        IrohOperationEntity::class,
        IrohConflictEntity::class,
        ProjectionCheckpointEntity::class,
        IrohRoomCheckpointEntity::class,
        TaskPlanEntity::class,
        PendingTaskPlanEntity::class,
        TaskPlanMetaEntity::class,
        HistorySegmentEntity::class,
    ],
    version = 23,
    exportSchema = true,
)
abstract class PomodoroughDatabase : RoomDatabase() {
    // Room generates one implementation; callers consume its focused interface views.
    abstract fun timerDao(): TimerDao

    companion object {
        fun create(context: Context): PomodoroughDatabase =
            Room.databaseBuilder(
                context.applicationContext,
                PomodoroughDatabase::class.java,
                "pomodorough.db",
            ).addMigrations(*AllMigrations).build()

        val Migration1To2 = TimerMigrations.Migration1To2
        val Migration2To3 = TimerMigrations.Migration2To3
        val Migration3To4 = TimerMigrations.Migration3To4
        val Migration4To5 = TimerMigrations.Migration4To5
        val Migration5To6 = TimerMigrations.Migration5To6
        val Migration6To7 = TimerMigrations.Migration6To7
        val Migration7To8 = TimerMigrations.Migration7To8
        val Migration8To9 = TimerMigrations.Migration8To9
        val Migration9To10 = TimerMigrations.Migration9To10
        val Migration10To11 = IrohMigration.Migration10To11
        val Migration11To12 = TimerMigrations.Migration11To12
        val Migration12To13 = TimerMigrations.Migration12To13
        val Migration13To14 = TimerMigrations.Migration13To14
        val Migration14To15 = TimerMigrations.Migration14To15
        val Migration15To16 = TimerMigrations.Migration15To16
        val Migration16To17 = TimerMigrations.Migration16To17
        val Migration17To18 = TimerMigrations.Migration17To18
        val Migration18To19 = TimerMigrations.Migration18To19
        val Migration19To20 = TimerMigrations.Migration19To20
        val Migration20To21 = TimerMigrations.Migration20To21
        val Migration21To22 = TimerMigrations.Migration21To22
        val Migration22To23 = TimerMigrations.Migration22To23

        val AllMigrations = arrayOf(
            Migration1To2,
            Migration2To3,
            Migration3To4,
            Migration4To5,
            Migration5To6,
            Migration6To7,
            Migration7To8,
            Migration8To9,
            Migration9To10,
            Migration10To11,
            Migration11To12,
            Migration12To13,
            Migration13To14,
            Migration14To15,
            Migration15To16,
            Migration16To17,
            Migration17To18,
            Migration18To19,
            Migration19To20,
            Migration20To21,
            Migration21To22,
            Migration22To23,
        )
    }
}
