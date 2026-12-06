package io.github.ekansh116.uec.diagnostics

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class EventLogRepositoryTest {

    @Test
    fun `records events newest-first and computes monotonic deltas`() {
        var wall = 1_000_000L
        var mono = 5_000L
        val repo = EventLogRepository(
            maxEntries = 10,
            wallClock = { wall },
            monotonicClock = { mono },
        )

        val first = repo.record(EventSource.MEDIA_SESSION_BUTTON, "PLAY_PAUSE [DOWN]")
        wall += 250L
        mono += 250L
        val second = repo.record(EventSource.MEDIA_SESSION_BUTTON, "PLAY_PAUSE [UP]")

        assertNull(first.deltaFromPreviousMs)
        assertEquals(250L, second.deltaFromPreviousMs)
        assertEquals(listOf(second, first), repo.events.value)
        assertEquals(2L, repo.captureStats.value.eventsReceivedCount)
        assertEquals("PLAY_PAUSE [UP]", repo.captureStats.value.lastReceivedEventSummary)
    }

    @Test
    fun `synthetic and system events do not increment hardware capture count`() {
        val repo = EventLogRepository(
            maxEntries = 10,
            wallClock = { 10_000L },
            monotonicClock = { 1_000L },
        )

        val sys = repo.record(EventSource.SYSTEM_INFO, "MediaSession created")
        val syn = repo.record(EventSource.SYNTHETIC_TEST, "[SYNTHETIC] TEST")

        assertFalse(sys.isSynthetic)
        assertTrue(syn.isSynthetic)
        assertEquals(0L, repo.captureStats.value.eventsReceivedCount)
        assertNull(repo.captureStats.value.lastReceivedEventSummary)

        repo.record(EventSource.ACTIVITY_KEY_EVENT, "KEYCODE_VOLUME_UP [DOWN]")
        assertEquals(1L, repo.captureStats.value.eventsReceivedCount)
        assertEquals("KEYCODE_VOLUME_UP [DOWN]", repo.captureStats.value.lastReceivedEventSummary)
    }

    @Test
    fun `respects ring buffer capacity and resets stats on clear`() {
        var mono = 100L
        val repo = EventLogRepository(
            maxEntries = 2,
            wallClock = { 1_000L },
            monotonicClock = { mono },
        )

        repo.record(EventSource.MEDIA_SESSION_BUTTON, "one")
        mono += 10L
        val two = repo.record(EventSource.MEDIA_SESSION_BUTTON, "two")
        mono += 20L
        val three = repo.record(EventSource.MEDIA_SESSION_BUTTON, "three")

        assertEquals(listOf(three, two), repo.events.value)
        assertEquals(3L, repo.captureStats.value.eventsReceivedCount)

        repo.clear()
        assertTrue(repo.events.value.isEmpty())
        assertEquals(0L, repo.captureStats.value.eventsReceivedCount)
        assertNull(repo.captureStats.value.lastReceivedEventSummary)

        mono += 500L
        val afterClear = repo.record(EventSource.SYSTEM_INFO, "fresh")
        assertNull(afterClear.deltaFromPreviousMs)
    }

    @Test
    fun `buildDiagnosticReport labels synthetic events and prints chronological entries`() {
        var wall = 1_700_000_000_000L
        var mono = 100L
        val repo = EventLogRepository(
            maxEntries = 10,
            wallClock = { wall },
            monotonicClock = { mono },
        )
        repo.record(EventSource.MEDIA_SESSION_BUTTON, "First event", "details-1")
        wall += 100L
        mono += 100L
        repo.record(EventSource.SYNTHETIC_TEST, "[SYNTHETIC] Fake tap")

        val report = repo.buildDiagnosticReport(
            env = DeviceEnvironmentInfo("Google", "Pixel 8", "15", 35, "0.1.0-poc (1)"),
            connectedAudioSummary = "TestBuds (A2DP)",
            sessionStatusSummary = "captureRunning=true",
            foregroundCaptureSummary = "Enabled",
            latencySummaryText = "=== End-to-End Latency Telemetry ===\n  Event-to-Dispatch: avg=0.50 ms",
        )

        assertTrue(report.contains("Device: Google Pixel 8"))
        assertTrue(report.contains("Android: 15 (API 35)"))
        assertTrue(report.contains("Bluetooth Audio: TestBuds (A2DP)"))
        assertTrue(report.contains("Hardware/Input Events Received: 1"))
        assertTrue(report.contains("=== End-to-End Latency Telemetry ==="))
        assertTrue(report.contains("[SYNTHETIC - NOT HARDWARE]"))
        val idxFirst = report.indexOf("First event")
        val idxSecond = report.indexOf("[SYNTHETIC] Fake tap")
        assertTrue(idxFirst in 0 until idxSecond)
        assertTrue(report.contains("+100ms"))
    }
}
