package com.aicarcompanion.app.diagnostics.obd

import com.aicarcompanion.app.domain.livedata.LivePollSnapshot
import com.aicarcompanion.app.domain.livedata.LiveSensorCatalog
import com.aicarcompanion.app.domain.livedata.O2Layout
import com.aicarcompanion.app.domain.livedata.O2SensorLocations
import com.aicarcompanion.app.domain.livedata.PidSample
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.Instant

/** The outcome of asking the vehicle for one sensor once. */
sealed interface PollRead {
    data class Value(val value: Double) : PollRead
    data object NoAnswer : PollRead
    /** The vehicle does not report this sensor. No command was sent. */
    data object Unsupported : PollRead
    /** Held off on purpose (clearing codes). No command was sent. */
    data object Skipped : PollRead
}

/**
 * The single, demand-driven live-data poller. Screens ask for the sensors they show with
 * [request]; the union of everything requested is read, nothing else. With no collector, with the
 * adapter not connected, with the link unhealthy, or while [paused] is true (clearing codes), it
 * sends nothing, and with no collector at all it is not even running. Reads go through [read],
 * which uses the read-only command policy.
 */
class LivePidPoller(
    private val scope: CoroutineScope,
    private val connection: StateFlow<ObdConnectionState>,
    private val paused: StateFlow<Boolean>,
    private val intervalMillis: () -> Long,
    private val now: () -> Instant,
    private val read: suspend (ObdPid) -> PollRead,
    /** True only when the selected vehicle is known to run on gasoline (needed for calculated air-fuel ratio). */
    private val isGasoline: () -> Boolean = { false },
) {
    private val lock = Any()
    private var nextLease = 0L
    private val leases = HashMap<Long, Set<Int>>()
    private val everyRoundLeases = HashMap<Long, Set<Int>>()

    /** Rounds run since polling started; slow sensors (see [LiveSensor.pollEvery]) are read on every n-th one. */
    private var roundNumber = 0L
    private var o2LayoutResolved = false
    private var job: Job? = null
    private val snapshot = MutableStateFlow(LivePollSnapshot())

    /**
     * Cold: polling for [pids] lasts exactly as long as the returned flow is collected. Slow sensors
     * are read every n-th round, except those in [everyRound] (the Home heartbeat), read every round.
     */
    fun request(pids: Set<Int>, everyRound: Set<Int> = emptySet()): Flow<LivePollSnapshot> = channelFlow {
        val id = acquire(pids, everyRound)
        try {
            snapshot.map { s -> s.copy(perPid = s.perPid.filterKeys { it in pids }) }.collect { send(it) }
        } finally {
            release(id)
        }
    }

    private fun acquire(pids: Set<Int>, everyRound: Set<Int>): Long = synchronized(lock) {
        val id = ++nextLease
        leases[id] = pids
        everyRoundLeases[id] = everyRound
        if (job == null) job = scope.launch { run() }
        id
    }

    private fun release(id: Long) = synchronized(lock) {
        leases.remove(id)
        everyRoundLeases.remove(id)
        if (leases.isEmpty()) {
            job?.cancel()
            job = null
            roundNumber = 0
            o2LayoutResolved = false
            snapshot.value = LivePollSnapshot() // nothing from an old session is replayed as current
        }
    }

    private fun wanted(): Set<Int> = synchronized(lock) { leases.values.flatten().toSet() }
    private fun everyRound(): Set<Int> = synchronized(lock) { everyRoundLeases.values.flatten().toSet() }

    private fun ready(s: ObdConnectionState) = s is ObdConnectionState.Connected && s.vehicleProtocol != null && s.health == LinkHealth.OK

    private suspend fun run() {
        connection.collectLatest { state ->
            if (!ready(state)) {
                snapshot.update { it.copy(paused = false) }
                return@collectLatest // no traffic until the link is healthy again
            }
            o2LayoutResolved = false // a new link may be a different car or ECU
            snapshot.update { it.copy(o2Layout = null) }
            paused.collectLatest { isPaused ->
                snapshot.update { it.copy(paused = isPaused) }
                if (isPaused) return@collectLatest
                while (true) {
                    round()
                    delay(intervalMillis())
                }
            }
        }
    }

    private suspend fun round() {
        val wanted = wanted()
        val everyRound = everyRound()
        val round = roundNumber++
        // A calculated sensor needs its inputs read even when no screen shows them.
        val polled = wanted + wanted.flatMap { CalculatedSensors.inputsOf(it) }
        if (polled.any { O2SensorLocations.positionOf(it) != null }) resolveO2Layout()
        for (sensor in LiveSensorCatalog.all) {
            if (sensor.calculated || sensor.pid !in polled) continue // calculated sensors never get a command
            if (round % effectiveEvery(sensor.pollEvery) != 0L && sensor.pid !in everyRound) continue
            if (paused.value || !ready(connection.value)) return
            val pid = ObdPid.fromPid(sensor.pid)
            val result = if (pid == null) PollRead.Unsupported else withContext(NonCancellable) { read(pid) }
            record(sensor.pid, result)
        }
        val samples = snapshot.value.perPid
        for (sensor in LiveSensorCatalog.all) {
            if (sensor.calculated && sensor.pid in wanted) record(sensor.pid, CalculatedSensors.compute(sensor.pid, samples, isGasoline()))
        }
        // Requested ids the catalog does not know can never be answered.
        for (unknown in wanted.filter { LiveSensorCatalog.find(it) == null }) record(unknown, PollRead.Unsupported)
    }

    /**
     * [pollEvery] scaled down so a slow sensor's gap between reads stays within [MAX_READ_GAP_MILLIS]
     * (well under the 10 s stale limit): a long user poll interval never makes a slow sensor look Stale.
     */
    private fun effectiveEvery(pollEvery: Int): Long =
        minOf(pollEvery.toLong(), maxOf(1L, MAX_READ_GAP_MILLIS / maxOf(1L, intervalMillis())))

    /** Reads which O2 sensors are fitted (0x1D if supported, else 0x13) once per link; never sends for an unsupported one. */
    private suspend fun resolveO2Layout() {
        if (o2LayoutResolved) return
        for (source in listOf(O2SensorLocations.LAYOUT_FOUR_BANKS, O2SensorLocations.LAYOUT_TWO_BANKS)) {
            if (paused.value || !ready(connection.value)) return
            val pid = ObdPid.fromPid(source) ?: continue
            when (val r = withContext(NonCancellable) { read(pid) }) {
                is PollRead.Value -> {
                    snapshot.update { it.copy(o2Layout = O2Layout(source, r.value.toInt())) }
                    o2LayoutResolved = true
                    return
                }
                PollRead.Unsupported -> Unit // try the other one
                PollRead.NoAnswer, PollRead.Skipped -> return // ask again next round
            }
        }
        o2LayoutResolved = true // neither is supported: locations stay generic
    }

    private fun record(pid: Int, result: PollRead) {
        val at = now()
        snapshot.update { s ->
            val previous = s.perPid[pid]
            val lastGood = when (previous) {
                is PidSample.Ok -> previous
                is PidSample.NoAnswer -> previous.lastGood
                else -> null
            }
            val sample = when (result) {
                is PollRead.Value -> PidSample.Ok(result.value, at)
                PollRead.NoAnswer -> PidSample.NoAnswer(at, lastGood)
                PollRead.Unsupported -> PidSample.Unsupported
                PollRead.Skipped -> return@update s
            }
            s.copy(perPid = s.perPid + (pid to sample))
        }
    }

    companion object {
        /** Longest planned gap between two reads of any sensor; the stale limit is 10 s. */
        const val MAX_READ_GAP_MILLIS = 6_000L
    }
}
