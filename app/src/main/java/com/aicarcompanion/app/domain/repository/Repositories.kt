package com.aicarcompanion.app.domain.repository

import com.aicarcompanion.app.domain.model.DataOrigin
import com.aicarcompanion.app.domain.model.DiagnosticObservation
import com.aicarcompanion.app.domain.model.DiagnosticTroubleCode
import com.aicarcompanion.app.domain.model.DtcStatus
import com.aicarcompanion.app.domain.model.MaintenanceRecord
import com.aicarcompanion.app.domain.model.MileageEntry
import com.aicarcompanion.app.domain.model.RecordedSensorReading
import com.aicarcompanion.app.domain.model.CodeSetStatus
import com.aicarcompanion.app.domain.model.FreezeFrame
import com.aicarcompanion.app.domain.model.ReadinessSnapshot
import com.aicarcompanion.app.domain.model.RecordedTroubleCode
import com.aicarcompanion.app.domain.model.SensorReading
import com.aicarcompanion.app.domain.model.TroubleCodeRead
import com.aicarcompanion.app.domain.model.Vehicle
import kotlinx.coroutines.flow.Flow
import java.time.Instant

/**
 * Repository interfaces are the seam between UI and data. Implementations are chosen in
 * [com.aicarcompanion.app.AppContainer] (Room on-device, in-memory for tests).
 */
interface VehicleRepository {
    val vehicles: Flow<List<Vehicle>>
    val activeVehicleId: Flow<String?>

    fun observeVehicle(id: String): Flow<Vehicle?>
    suspend fun upsert(vehicle: Vehicle)
    suspend fun delete(id: String)
    suspend fun setActive(id: String)
}

/** What the dashboard and Penelope show right now: latest codes and current sensor values. */
interface DiagnosticsRepository {
    fun troubleCodes(vehicleId: String): Flow<List<DiagnosticTroubleCode>>
    fun sensorReadings(vehicleId: String): Flow<List<SensorReading>>

    /**
     * Home's connection heartbeat: one sensor instead of the full list (see
     * [com.aicarcompanion.app.diagnostics.obd.ObdConnection.connectionHeartbeat]). Demonstration mode
     * yields sample readings and never touches the adapter.
     */
    fun connectionHeartbeat(vehicleId: String): Flow<List<SensorReading>> = sensorReadings(vehicleId)

    /**
     * Per-sensor state for exactly [pids]. Only these sensors are requested from the vehicle, and
     * only while the flow is collected. Demonstration mode yields labelled sample states only.
     */
    fun liveSensors(pids: Set<Int>): Flow<Map<Int, com.aicarcompanion.app.domain.livedata.SensorValueState>>
}

interface MaintenanceRepository {
    fun history(vehicleId: String): Flow<List<MaintenanceRecord>>
    suspend fun save(record: MaintenanceRecord) {}
    suspend fun delete(id: String) {}
}

/** Long-term, per-vehicle diagnostic memory. */
interface VehicleHistoryRepository {
    /** The most recent trouble-code read for the vehicle, or null if codes were never read. */
    fun latestTroubleCodeRead(vehicleId: String): Flow<TroubleCodeRead?>
    fun troubleCodeHistory(vehicleId: String): Flow<List<RecordedTroubleCode>>
    suspend fun recordTroubleCodes(
        vehicleId: String,
        codes: List<Pair<String, DtcStatus>>,
        origin: DataOrigin,
        readAt: Instant,
        /** Outcome of the Mode 07 / Mode 0A reads; null when not attempted (e.g. entered by hand). */
        pendingStatus: CodeSetStatus? = null,
        permanentStatus: CodeSetStatus? = null,
    )

    /** The most recent check-engine / readiness read, or null if it was never read. */
    fun latestReadiness(vehicleId: String): Flow<ReadinessSnapshot?>
    suspend fun recordReadiness(snapshot: ReadinessSnapshot)

    /** The most recent freeze frame, or null. Callers must compare its [FreezeFrame.sessionId] with the read on screen. */
    fun latestFreezeFrame(vehicleId: String): Flow<FreezeFrame?>
    suspend fun recordFreezeFrame(frame: FreezeFrame)

    fun sensorHistory(vehicleId: String, limit: Int = 200): Flow<List<RecordedSensorReading>>
    suspend fun recordSensorReadings(readings: List<RecordedSensorReading>)

    fun observations(vehicleId: String): Flow<List<DiagnosticObservation>>
    suspend fun saveObservation(observation: DiagnosticObservation)
    suspend fun deleteObservation(id: String)

    fun mileage(vehicleId: String): Flow<List<MileageEntry>>
    suspend fun recordMileage(entry: MileageEntry)
}
