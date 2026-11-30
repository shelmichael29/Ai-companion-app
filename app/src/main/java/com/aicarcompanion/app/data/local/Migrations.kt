package com.aicarcompanion.app.data.local

import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

/**
 * v1 -> v2: Live Data dashboards. Adds three tables and their indices; no existing data is
 * touched. The SQL is copied from the exported schema (app/schemas/.../2.json).
 */
val MIGRATION_1_2: Migration = object : Migration(1, 2) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL(
            "CREATE TABLE IF NOT EXISTS `dashboard_layouts` (`id` TEXT NOT NULL, `vehicleId` TEXT NOT NULL, `name` TEXT NOT NULL, " +
                "`position` INTEGER NOT NULL, `createdAtMillis` INTEGER NOT NULL, `updatedAtMillis` INTEGER NOT NULL, " +
                "PRIMARY KEY(`id`), FOREIGN KEY(`vehicleId`) REFERENCES `vehicles`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE )",
        )
        db.execSQL("CREATE INDEX IF NOT EXISTS `index_dashboard_layouts_vehicleId` ON `dashboard_layouts` (`vehicleId`)")
        db.execSQL(
            "CREATE TABLE IF NOT EXISTS `dashboard_gauges` (`layoutId` TEXT NOT NULL, `slot` INTEGER NOT NULL, `pid` INTEGER NOT NULL, " +
                "`style` TEXT NOT NULL, `size` TEXT NOT NULL, `unit` TEXT, PRIMARY KEY(`layoutId`, `slot`), " +
                "FOREIGN KEY(`layoutId`) REFERENCES `dashboard_layouts`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE )",
        )
        db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS `index_dashboard_gauges_layoutId_pid` ON `dashboard_gauges` (`layoutId`, `pid`)")
        db.execSQL(
            "CREATE TABLE IF NOT EXISTS `dashboard_prefs` (`vehicleId` TEXT NOT NULL, `activeLayoutId` TEXT, PRIMARY KEY(`vehicleId`), " +
                "FOREIGN KEY(`vehicleId`) REFERENCES `vehicles`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE )",
        )
    }
}

/**
 * v2 -> v3: honest diagnostics. Adds two nullable columns to `dtc_reads` (how the pending and
 * permanent reads ended; old rows stay NULL, meaning unknown) and the `readiness_snapshots` table.
 * Nothing is dropped, rewritten or recreated, so every existing vehicle, code and note survives.
 * The SQL is copied from the exported schema (app/schemas/.../3.json).
 */
val MIGRATION_2_3: Migration = object : Migration(2, 3) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE `dtc_reads` ADD COLUMN `pendingStatus` TEXT")
        db.execSQL("ALTER TABLE `dtc_reads` ADD COLUMN `permanentStatus` TEXT")
        db.execSQL(
            "CREATE TABLE IF NOT EXISTS `readiness_snapshots` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `vehicleId` TEXT NOT NULL, " +
                "`readAtMillis` INTEGER NOT NULL, `milOn` INTEGER NOT NULL, `dtcCount` INTEGER NOT NULL, `ignition` TEXT NOT NULL, " +
                "`monitors` TEXT NOT NULL, `driveCycle` TEXT, " +
                "FOREIGN KEY(`vehicleId`) REFERENCES `vehicles`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE )",
        )
        db.execSQL("CREATE INDEX IF NOT EXISTS `index_readiness_snapshots_vehicleId` ON `readiness_snapshots` (`vehicleId`)")
    }
}

/**
 * v3 -> v4: freeze frames. Adds the `freeze_frames` table (cascades with the code read it belongs to)
 * and its indices. Nothing existing is touched. The SQL is copied from the exported schema (4.json).
 */
val MIGRATION_3_4: Migration = object : Migration(3, 4) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL(
            "CREATE TABLE IF NOT EXISTS `freeze_frames` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `readSessionId` TEXT NOT NULL, " +
                "`vehicleId` TEXT NOT NULL, `dtc` TEXT NOT NULL, `pid` INTEGER NOT NULL, `value` REAL, `unit` TEXT NOT NULL, " +
                "`readAtMillis` INTEGER NOT NULL, `state` TEXT NOT NULL, " +
                "FOREIGN KEY(`readSessionId`) REFERENCES `dtc_reads`(`sessionId`) ON UPDATE NO ACTION ON DELETE CASCADE )",
        )
        db.execSQL("CREATE INDEX IF NOT EXISTS `index_freeze_frames_readSessionId` ON `freeze_frames` (`readSessionId`)")
        db.execSQL("CREATE INDEX IF NOT EXISTS `index_freeze_frames_vehicleId` ON `freeze_frames` (`vehicleId`)")
    }
}
