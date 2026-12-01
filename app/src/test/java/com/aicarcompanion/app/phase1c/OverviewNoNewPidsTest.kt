@file:OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)

package com.aicarcompanion.app.phase1c

import com.aicarcompanion.app.data.local.ExplanationLevel
import com.aicarcompanion.app.diagnostics.obd.LivePidPoller
import com.aicarcompanion.app.diagnostics.obd.ObdConnectionState
import com.aicarcompanion.app.diagnostics.obd.ObdManager
import com.aicarcompanion.app.diagnostics.obd.ObdPid
import com.aicarcompanion.app.diagnostics.obd.ObdTransport
import com.aicarcompanion.app.diagnostics.obd.PollRead
import com.aicarcompanion.app.domain.livedata.LiveSensorCatalog
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant

/**
 * The DIY Overview's live strip reads the Live Data layout the app already requests. It must never
 * make the vehicle answer a sensor the DIY home was not already asking for (no new OBD traffic).
 */
class OverviewNoNewPidsTest {
    private val diyHomePids: Set<Int> = ObdManager.LIVE_PIDS.filter { it.visibleAt(ExplanationLevel.DIY) }.map { it.pid }.toSet()

    @Test fun `every original Live Data sensor and every default gauge is already polled by the DIY home`() {
        // 0.16.0 added live-only sensors (oil, fuel pressure, O2, ...). They are asked for only by the
        // Live Data workspace when chosen; the home list and the default gauges must not include them.
        val original = ObdPid.freezeFrameCatalog.map { it.pid }.toSet()
        val catalogOriginal = LiveSensorCatalog.all.map { it.pid }.filter { it in original }.toSet()
        assertEquals(original, catalogOriginal)
        assertTrue("original sensors not polled by DIY home: ${catalogOriginal - diyHomePids}", diyHomePids.containsAll(catalogOriginal))
        assertTrue("default gauges not polled by DIY home", diyHomePids.containsAll(LiveSensorCatalog.defaultPids))
        val added = ObdPid.entries.filter { it.liveOnly }.map { it.pid }.toSet()
        assertTrue(added.isNotEmpty())
        assertTrue("new sensors must not be in the home list", diyHomePids.none { it in added })
        assertTrue("new sensors must not be default gauges", LiveSensorCatalog.defaultPids.none { it in added })
    }

    @Test fun `two screens asking at once read only sensors the DIY home asks for`() = runTest {
        val connected = MutableStateFlow<ObdConnectionState>(
            ObdConnectionState.Connected(ObdTransport.BLUETOOTH_CLASSIC, "OBDII", vehicleProtocol = "ISO 15765-4 CAN"),
        )
        val read = mutableSetOf<Int>()
        val poller = LivePidPoller(
            scope = backgroundScope, connection = connected, paused = MutableStateFlow(false),
            intervalMillis = { 1_000 }, now = { Instant.parse("2026-11-26T12:00:00Z") },
            read = { pid: ObdPid -> read += pid.pid; PollRead.Value(1.0) },
        )
        // The DIY home's own request, and the Overview strip / Live Data tab asking for the default gauges.
        val home = backgroundScope.launch { poller.request(diyHomePids).collect { } }
        val strip = backgroundScope.launch { poller.request(LiveSensorCatalog.defaultPids.toSet()).collect { } }
        runCurrent(); advanceTimeBy(4_500)
        assertTrue(read.isNotEmpty())
        assertTrue("read $read but the home asks for $diyHomePids", diyHomePids.containsAll(read))
        home.cancel(); strip.cancel()
    }
}
