package com.aicarcompanion.app.data.local

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase

@Database(
    entities = [
        VehicleEntity::class,
        ServiceRecordEntity::class,
        TroubleCodeReadEntity::class,
        TroubleCodeEntity::class,
        ReadinessSnapshotEntity::class,
        FreezeFrameEntity::class,
        SensorReadingEntity::class,
        ObservationEntity::class,
        MileageEntity::class,
        CachedResponseEntity::class,
        DashboardLayoutEntity::class,
        DashboardGaugeEntity::class,
        DashboardPrefsEntity::class,
    ],
    version = 4,
    exportSchema = true,
)
abstract class AppDatabase : RoomDatabase() {
    abstract fun vehicleDao(): VehicleDao
    abstract fun serviceRecordDao(): ServiceRecordDao
    abstract fun diagnosticHistoryDao(): DiagnosticHistoryDao
    abstract fun responseCacheDao(): ResponseCacheDao
    abstract fun dashboardDao(): DashboardDao

    companion object {
        fun create(context: Context): AppDatabase =
            Room.databaseBuilder(context, AppDatabase::class.java, "car_companion.db")
                .addMigrations(MIGRATION_1_2, MIGRATION_2_3, MIGRATION_3_4)
                .build()
    }
}
