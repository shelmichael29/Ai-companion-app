package com.aicarcompanion.app.domain.model

import java.time.Instant

/** A trouble code as it was read (or entered) at a specific time, kept per vehicle. */
data class RecordedTroubleCode(
    val id: Long = 0,
    val vehicleId: String,
    val code: String,
    val status: DtcStatus,
    val readAt: Instant,
    /** Codes read together share a session id, so "latest read" is well defined. */
    val readSessionId: String,
    val origin: DataOrigin,
)

/** A timestamped sensor value stored in history. */
data class RecordedSensorReading(
    val id: Long = 0,
    val vehicleId: String,
    val pid: String?,
    val name: String,
    val value: Double,
    val unit: String,
    val recordedAt: Instant,
    val origin: DataOrigin,
)

/**
 * Something noted about a vehicle. [kind] keeps verified facts apart from symptoms and
 * hypotheses so a future AI mechanic never presents a suspicion as a confirmed diagnosis.
 */
data class DiagnosticObservation(
    val id: String,
    val vehicleId: String,
    val createdAt: Instant,
    val kind: ObservationKind,
    val text: String,
    val relatedCode: String? = null,
    val origin: DataOrigin,
)

enum class ObservationKind(val label: String, val isVerified: Boolean) {
    /** Something the owner noticed, e.g. "rough idle when cold". */
    SYMPTOM("Symptom reported", isVerified = false),
    /** A free-form note from the owner. */
    NOTE("Note", isVerified = false),
    /** Confirmed by a measurement, inspection or repair (e.g. "coolant leak at water pump confirmed"). */
    VERIFIED_FINDING("Verified finding", isVerified = true),
    /** A possible cause that has not been confirmed. */
    HYPOTHESIS("Possible cause (unconfirmed)", isVerified = false),
}

data class MileageEntry(
    val id: Long = 0,
    val vehicleId: String,
    val odometerMiles: Int,
    val recordedAt: Instant,
    val origin: DataOrigin,
)

/** How reading one set of codes (pending via Mode 07, permanent via Mode 0A) ended. */
enum class CodeSetStatus {
    /** The car answered; an empty list for this set really means "none". */
    READ,
    /** The car or adapter doesn't offer this set. Never shown as zero. */
    UNSUPPORTED,
    /** No usable answer (timeout, bus error). Never shown as zero. */
    FAILED,
}

/**
 * One trouble-code read. [codes] may be empty, which means "no stored codes found at [readAt]".
 * [pendingStatus] and [permanentStatus] say whether those two sets were actually read; null means
 * unknown (a read saved before the app recorded this, or entered by hand), which is also never zero.
 */
data class TroubleCodeRead(
    val sessionId: String,
    val vehicleId: String,
    val readAt: Instant,
    val origin: DataOrigin,
    val codes: List<RecordedTroubleCode>,
    val pendingStatus: CodeSetStatus? = null,
    val permanentStatus: CodeSetStatus? = null,
)

/** Check-engine light, code count and emissions monitors as the car reported them (Mode 01 PID 01). */
data class ReadinessSnapshot(
    val vehicleId: String,
    val readAt: Instant,
    val milOn: Boolean,
    val dtcCount: Int,
    val ignition: com.aicarcompanion.app.diagnostics.obd.IgnitionType,
    val monitors: Map<com.aicarcompanion.app.diagnostics.obd.Monitor, com.aicarcompanion.app.diagnostics.obd.MonitorState>,
    /** Mode 01 PID 41, only when the car lists it as supported; null otherwise. */
    val driveCycle: Map<com.aicarcompanion.app.diagnostics.obd.Monitor, com.aicarcompanion.app.diagnostics.obd.MonitorState>? = null,
)

/**
 * The freeze frame the car stored for [dtc] (SAE J1979 Mode 02, frame 0), saved with the code read
 * [sessionId]. A null [FreezeFrameReading.value] means the car didn't report it: never zero.
 */
data class FreezeFrame(
    val sessionId: String,
    val vehicleId: String,
    val dtc: String,
    val readAt: Instant,
    val readings: List<FreezeFrameReading>,
    /** True when several ECUs answered: no value could be matched to the ECU that stored [dtc], so [readings] is empty. */
    val valuesWithheld: Boolean = false,
)

/** Why a freeze-frame reading has (or has no) value. Never shown as zero when there is no value. */
enum class FreezeFrameReadState {
    REPORTED,
    /** Asked for, and the car didn't report it. */
    NOT_REPORTED,
    /** Never asked for, because an earlier answer was missing. */
    NOT_READ,
}

data class FreezeFrameReading(
    val pid: Int,
    val value: Double?,
    val unit: String,
    val state: FreezeFrameReadState = if (value != null) FreezeFrameReadState.REPORTED else FreezeFrameReadState.NOT_REPORTED,
)
