package com.aicarcompanion.app.data

import android.app.Application
import android.database.sqlite.SQLiteDatabase
import androidx.room.Room
import com.aicarcompanion.app.data.local.AppDatabase
import com.aicarcompanion.app.data.local.DashboardDao
import com.aicarcompanion.app.data.local.DashboardGaugeEntity
import com.aicarcompanion.app.data.local.DashboardLayoutEntity
import com.aicarcompanion.app.data.local.MIGRATION_1_2
import com.aicarcompanion.app.data.local.MIGRATION_2_3
import com.aicarcompanion.app.data.local.MIGRATION_3_4
import com.aicarcompanion.app.domain.model.FreezeFrame
import com.aicarcompanion.app.domain.model.FreezeFrameReadState
import com.aicarcompanion.app.domain.model.FreezeFrameReading
import com.aicarcompanion.app.data.local.RoomHistoryRepository
import com.aicarcompanion.app.diagnostics.obd.Monitor
import com.aicarcompanion.app.diagnostics.obd.MonitorState
import com.aicarcompanion.app.diagnostics.obd.IgnitionType
import com.aicarcompanion.app.domain.model.CodeSetStatus
import com.aicarcompanion.app.domain.model.DataOrigin
import com.aicarcompanion.app.domain.model.DtcStatus
import com.aicarcompanion.app.domain.model.ReadinessSnapshot
import java.time.Instant
import com.aicarcompanion.app.data.local.RoomDashboardRepository
import com.aicarcompanion.app.domain.livedata.DashboardLayout
import com.aicarcompanion.app.domain.livedata.GaugeSize
import com.aicarcompanion.app.domain.livedata.GaugeSpec
import com.aicarcompanion.app.domain.livedata.GaugeStyle
import com.aicarcompanion.app.domain.livedata.UnitChoice
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File

/**
 * Builds a real version-1 (or version-2) database from the committed schema (app/schemas/.../N.json),
 * opens it with Room at the current version through [MIGRATION_1_2] and [MIGRATION_2_3], and checks
 * Room's own schema validation passes and old data survives. No destructive fallback exists, so a
 * wrong migration fails here.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
class AppDatabaseMigrationTest {
    private val context get() = RuntimeEnvironment.getApplication()
    private val name = "migration-test.db"
    private var db: AppDatabase? = null

    @Before fun clean() { context.deleteDatabase(name) }
    @After fun close() { db?.close(); context.deleteDatabase(name) }

    private fun schemaFile(version: Int): File {
        val dir = File("schemas/com.aicarcompanion.app.data.local.AppDatabase")
        return File(dir, "$version.json").also { assertTrue("missing ${it.path}", it.exists()) }
    }

    private fun createV1() = createFromSchema(1)

    private fun createFromSchema(version: Int) {
        val json = JSONObject(schemaFile(version).readText()).getJSONObject("database")
        val raw = SQLiteDatabase.openOrCreateDatabase(context.getDatabasePath(name), null)
        raw.execSQL("PRAGMA foreign_keys=OFF")
        val entities = json.getJSONArray("entities")
        for (i in 0 until entities.length()) {
            val e = entities.getJSONObject(i)
            val table = e.getString("tableName")
            raw.execSQL(e.getString("createSql").replace("\${TABLE_NAME}", table))
            val indices = e.optJSONArray("indices")
            for (j in 0 until (indices?.length() ?: 0)) raw.execSQL(indices!!.getJSONObject(j).getString("createSql").replace("\${TABLE_NAME}", table))
        }
        val setup = json.getJSONArray("setupQueries")
        for (i in 0 until setup.length()) raw.execSQL(setup.getString(i))
        raw.execSQL(
            "INSERT INTO vehicles (id, year, make, model, trim, displacementLiters, cylinders, engineLayout, fuelType, aspiration, " +
                "engineCode, fuelGrade, transmission, drivetrain, vin, odometerMiles, nickname, identificationSource, catalogId, " +
                "userConfirmed, updatedAtMillis) VALUES ('bmw', 2011, 'BMW', '528i', NULL, 3.0, 6, 'INLINE', 'GASOLINE', 'NATURAL', " +
                "'N52B30', NULL, NULL, NULL, NULL, 98000, NULL, 'USER', NULL, 1, 1)",
        )
        raw.version = version
        raw.close()
    }

    /** A real v2 database as an installed v0.13.0 would hold it: a vehicle plus one saved code read. */
    private fun createV2WithCodeRead() {
        createFromSchema(2)
        val raw = SQLiteDatabase.openDatabase(context.getDatabasePath(name).path, null, SQLiteDatabase.OPEN_READWRITE)
        raw.execSQL("INSERT INTO dtc_reads (sessionId, vehicleId, readAtMillis, origin) VALUES ('s1', 'bmw', 1000, 'OBD_BLUETOOTH')")
        raw.execSQL(
            "INSERT INTO dtc_records (vehicleId, readSessionId, code, status, readAtMillis, origin) " +
                "VALUES ('bmw', 's1', 'P0171', 'STORED', 1000, 'OBD_BLUETOOTH')",
        )
        raw.close()
    }

    private fun openV2(): AppDatabase = Room.databaseBuilder(context, AppDatabase::class.java, name)
        .addMigrations(MIGRATION_1_2, MIGRATION_2_3, MIGRATION_3_4).allowMainThreadQueries().build().also { db = it }

    @Test fun `v2 schema file is committed and has the dashboard tables`() {
        val tables = JSONObject(schemaFile(2).readText()).getJSONObject("database").getJSONArray("entities")
            .let { a -> (0 until a.length()).map { a.getJSONObject(it).getString("tableName") } }
        assertTrue(tables.containsAll(listOf("dashboard_layouts", "dashboard_gauges", "dashboard_prefs", "vehicles")))
    }

    @Test fun `a v1 database migrates to v2, keeps its vehicle and accepts layouts`() = runBlocking {
        createV1()
        val database = openV2()
        val vehicles = database.vehicleDao().observeAll().first()
        assertEquals(listOf("bmw"), vehicles.map { it.id })

        val dao = database.dashboardDao()
        dao.saveLayout(
            DashboardLayoutEntity("l1", "bmw", "Track", 0, 1, 1),
            listOf(DashboardGaugeEntity("l1", 0, 0x0C, "ANALOG", "LARGE", null)),
        )
        assertEquals(listOf("Track"), dao.observeLayouts("bmw").first().map { it.name })
        assertEquals(1, dao.observeGauges("bmw").first().size)
    }

    @Test fun `deleting the vehicle removes its layouts and gauges`() = runBlocking {
        createV1()
        val database = openV2()
        val dao = database.dashboardDao()
        dao.saveLayout(DashboardLayoutEntity("l1", "bmw", "A", 0, 1, 1), listOf(DashboardGaugeEntity("l1", 0, 0x0C, "DIGITAL", "SMALL", null)))
        database.vehicleDao().delete("bmw")
        assertTrue(dao.observeLayouts("bmw").first().isEmpty())
        assertTrue(dao.observeGauges("bmw").first().isEmpty())
    }

    @Test fun `the database itself refuses a ninth gauge and a repeated sensor`() = runBlocking {
        createV1()
        val dao: DashboardDao = openV2().dashboardDao()
        val layout = DashboardLayoutEntity("l1", "bmw", "Full", 0, 1, 1)
        val nine = (0 until 9).map { DashboardGaugeEntity("l1", it, it + 1, "DIGITAL", "SMALL", null) }
        try {
            dao.saveLayout(layout, nine)
            fail("nine gauges must be refused")
        } catch (expected: IllegalArgumentException) {
            // refused in the DAO transaction
        }
        assertTrue(dao.observeLayouts("bmw").first().isEmpty()) // nothing half-saved
        try {
            dao.saveLayout(layout, listOf(DashboardGaugeEntity("l1", 0, 5, "DIGITAL", "SMALL", null), DashboardGaugeEntity("l1", 1, 5, "DIGITAL", "SMALL", null)))
            fail("a repeated sensor must be refused")
        } catch (expected: android.database.sqlite.SQLiteConstraintException) {
            // unique (layoutId, pid)
        }
    }

    @Test fun `repository round trip keeps order, style, size, unit and active layout`() = runBlocking {
        createV1()
        val repo = RoomDashboardRepository(openV2().dashboardDao())
        val layout = DashboardLayout(
            "l1", "bmw", "Economy",
            listOf(GaugeSpec(0x05, GaugeStyle.ANALOG, GaugeSize.LARGE, UnitChoice.FAHRENHEIT), GaugeSpec(0x0D, GaugeStyle.LINE_GRAPH, GaugeSize.MEDIUM, UnitChoice.MPH)),
        )
        repo.save(layout)
        repo.setActive("bmw", "l1")
        assertEquals(layout, repo.layouts("bmw").first().single())
        assertEquals("l1", repo.activeLayoutId("bmw").first())
        repo.save(layout.copy(gauges = layout.gauges.reversed()))
        assertEquals(listOf(0x0D, 0x05), repo.layouts("bmw").first().single().gauges.map { it.pid })
        repo.delete("l1")
        assertTrue(repo.layouts("bmw").first().isEmpty())
        assertNull(repo.activeLayoutId("bmw").first())
        assertFalse(repo.layouts("other").first().any())
    }

    @Test fun `v3 schema file is committed with the new columns and table`() {
        val entities = JSONObject(schemaFile(3).readText()).getJSONObject("database").getJSONArray("entities")
        val byName = (0 until entities.length()).associate { entities.getJSONObject(it).getString("tableName") to entities.getJSONObject(it) }
        assertTrue("readiness_snapshots" in byName)
        val columns = byName.getValue("dtc_reads").getJSONArray("fields").let { f -> (0 until f.length()).map { f.getJSONObject(it) } }
        listOf("pendingStatus", "permanentStatus").forEach { c ->
            assertFalse("$c must be nullable so old rows mean unknown", columns.single { it.getString("columnName") == c }.optBoolean("notNull", false))
        }
    }

    @Test fun `a v2 database migrates to v3 keeping every old row and leaving the new statuses unknown`() = runBlocking {
        createV2WithCodeRead()
        val database = openV2()
        assertEquals(listOf("bmw"), database.vehicleDao().observeAll().first().map { it.id })
        val repo = RoomHistoryRepository(database.serviceRecordDao(), database.diagnosticHistoryDao())
        val read = repo.latestTroubleCodeRead("bmw").first()!!
        assertEquals("s1", read.sessionId)
        assertEquals(listOf("P0171" to DtcStatus.STORED), read.codes.map { it.code to it.status })
        assertNull("an old read has no pending outcome: unknown, not zero", read.pendingStatus)
        assertNull("an old read has no permanent outcome: unknown, not zero", read.permanentStatus)
        assertNull(repo.latestReadiness("bmw").first())
    }

    @Test fun `after migrating, statuses and readiness snapshots round trip and cascade with the vehicle`() = runBlocking {
        createV2WithCodeRead()
        val database = openV2()
        val repo = RoomHistoryRepository(database.serviceRecordDao(), database.diagnosticHistoryDao())
        repo.recordTroubleCodes(
            "bmw", listOf("P0420" to DtcStatus.STORED), DataOrigin.OBD_BLUETOOTH, Instant.ofEpochMilli(2000),
            pendingStatus = CodeSetStatus.FAILED, permanentStatus = CodeSetStatus.UNSUPPORTED,
        )
        val read = repo.latestTroubleCodeRead("bmw").first()!!
        assertEquals(CodeSetStatus.FAILED, read.pendingStatus)
        assertEquals(CodeSetStatus.UNSUPPORTED, read.permanentStatus)

        val snapshot = ReadinessSnapshot(
            "bmw", Instant.ofEpochMilli(2000), milOn = true, dtcCount = 2, ignition = IgnitionType.SPARK,
            monitors = mapOf(Monitor.CATALYST to MonitorState.COMPLETE, Monitor.EVAP to MonitorState.INCOMPLETE, Monitor.EGR_VVT to MonitorState.NOT_SUPPORTED),
            driveCycle = mapOf(Monitor.CATALYST to MonitorState.INCOMPLETE),
        )
        repo.recordReadiness(snapshot)
        assertEquals(snapshot, repo.latestReadiness("bmw").first())
        database.vehicleDao().delete("bmw")
        assertNull(repo.latestReadiness("bmw").first())
    }

    /** A real v3 database as an installed v0.14.0 holds it: a vehicle, a code read with statuses, a code and a readiness snapshot. */
    private fun createV3WithData() {
        createFromSchema(3)
        val raw = SQLiteDatabase.openDatabase(context.getDatabasePath(name).path, null, SQLiteDatabase.OPEN_READWRITE)
        raw.execSQL("INSERT INTO dtc_reads (sessionId, vehicleId, readAtMillis, origin, pendingStatus, permanentStatus) VALUES ('s1', 'bmw', 1000, 'OBD_BLUETOOTH', 'READ', 'UNSUPPORTED')")
        raw.execSQL(
            "INSERT INTO dtc_records (vehicleId, readSessionId, code, status, readAtMillis, origin) VALUES ('bmw', 's1', 'P0171', 'STORED', 1000, 'OBD_BLUETOOTH')",
        )
        raw.execSQL("INSERT INTO readiness_snapshots (vehicleId, readAtMillis, milOn, dtcCount, ignition, monitors) VALUES ('bmw', 1000, 1, 1, 'SPARK', 'MISFIRE:C')")
        raw.close()
    }

    @Test fun `v4 schema file is committed with the freeze_frames table and a cascading read key`() {
        val entities = JSONObject(schemaFile(4).readText()).getJSONObject("database").getJSONArray("entities")
        val table = (0 until entities.length()).map { entities.getJSONObject(it) }.single { it.getString("tableName") == "freeze_frames" }
        val fields = table.getJSONArray("fields").let { f -> (0 until f.length()).map { f.getJSONObject(it).getString("columnName") } }
        assertEquals(listOf("id", "readSessionId", "vehicleId", "dtc", "pid", "value", "unit", "readAtMillis", "state"), fields)
        val fk = table.getJSONArray("foreignKeys").getJSONObject(0)
        assertEquals("dtc_reads", fk.getString("table"))
        assertEquals("CASCADE", fk.getString("onDelete"))
    }

    @Test fun `a v3 database migrates to v4 keeping every old row`() = runBlocking {
        createV3WithData()
        val database = openV2()
        assertEquals(listOf("bmw"), database.vehicleDao().observeAll().first().map { it.id })
        val repo = RoomHistoryRepository(database.serviceRecordDao(), database.diagnosticHistoryDao())
        val read = repo.latestTroubleCodeRead("bmw").first()!!
        assertEquals("s1", read.sessionId)
        assertEquals(listOf("P0171" to DtcStatus.STORED), read.codes.map { it.code to it.status })
        assertEquals(CodeSetStatus.READ, read.pendingStatus)
        assertEquals(CodeSetStatus.UNSUPPORTED, read.permanentStatus)
        assertEquals(true, repo.latestReadiness("bmw").first()!!.milOn)
        assertNull("old reads have no freeze frame", repo.latestFreezeFrame("bmw").first())
    }

    @Test fun `freeze frames round trip keep not reported as null and cascade with the code read`() = runBlocking {
        createV3WithData()
        val database = openV2()
        val repo = RoomHistoryRepository(database.serviceRecordDao(), database.diagnosticHistoryDao())
        val frame = FreezeFrame(
            "s1", "bmw", "P0171", Instant.ofEpochMilli(1000),
            listOf(FreezeFrameReading(0x05, null, "°C"), FreezeFrameReading(0x0C, 800.0, "rpm"), FreezeFrameReading(0x0D, null, "km/h", FreezeFrameReadState.NOT_READ)),
        )
        repo.recordFreezeFrame(frame)
        assertEquals(frame, repo.latestFreezeFrame("bmw").first())
        database.openHelper.writableDatabase.execSQL("PRAGMA foreign_keys=ON")
        database.openHelper.writableDatabase.execSQL("DELETE FROM dtc_reads WHERE sessionId = 's1'")
        assertNull(repo.latestFreezeFrame("bmw").first())
    }

    @Test fun `a frame whose values were withheld round trips as withheld`() = runBlocking {
        createV3WithData()
        val repo = RoomHistoryRepository(openV2().serviceRecordDao(), openV2().diagnosticHistoryDao())
        val frame = FreezeFrame("s1", "bmw", "P0171", Instant.ofEpochMilli(1000), emptyList(), valuesWithheld = true)
        repo.recordFreezeFrame(frame)
        assertEquals(frame, repo.latestFreezeFrame("bmw").first())
    }
}
