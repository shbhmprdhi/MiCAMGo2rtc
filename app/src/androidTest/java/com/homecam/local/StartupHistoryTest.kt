package com.homecam.local

import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class StartupHistoryTest {
    private fun sample(i: Int, kind: String = "fresh-engine", version: String = "0.2.0-alpha51") =
        StartupHistory.Sample(version, java.time.Instant.ofEpochSecond(1800000000L+i).toString(), kind).apply {
            dashboardMs=100; expected=2; firstMs=200L+i; allMs=300L+i; status="complete"
        }

    @Test fun replacesCheckpointsAndRetainsTenFreshStartsPlusLatestExisting() {
        val history=StartupHistory()
        for(i in 0..11) history.accept(sample(i).encode())
        val latest=sample(11).apply { firstMs=999; allMs=1000 }
        history.accept(latest.encode())
        assertEquals(10,history.snapshot().size)
        history.accept(sample(12,"existing-engine").encode())
        assertEquals(11,history.snapshot().size)
        val report=history.report("0.2.0-alpha51")
        assertTrue(report.contains("existing-engine complete"))
        assertTrue(report.contains("Retained starts: 10"))
        assertTrue(report.contains("First frame: n=10 median 206.5 ms max 999 ms"))
        val reloaded=StartupHistory()
        history.snapshot().forEach(reloaded::accept)
        assertEquals(report,reloaded.report("0.2.0-alpha51"))
        reloaded.clear()
        assertTrue(reloaded.report("0.2.0-alpha51").contains("Not recorded"))
    }

    @Test fun incompleteAndOtherVersionAreNotCountedAsSuccessfulAllFrames() {
        val history=StartupHistory()
        history.accept(sample(0).apply { allMs=-1; status="incomplete" }.encode())
        history.accept(sample(1,version="0.2.0-alpha50").encode())
        history.accept(sample(2,"retry").encode())
        val report=history.report("0.2.0-alpha51")
        assertTrue(report.contains("Retained starts: 1"))
        assertTrue(report.contains("First frame: n=1 median 200.0 ms max 200 ms"))
        assertTrue(report.contains("All frames: n=0"))
    }

    @Test fun rejectsArbitraryOrImpossibleRecords() {
        val history=StartupHistory()
        history.accept("camera secret http://example.invalid")
        history.accept(sample(0).apply { allMs=99 }.encode())
        history.accept(sample(1).apply { expected=17 }.encode())
        history.accept(sample(2).apply { status="pending" }.encode())
        assertTrue(history.snapshot().isEmpty())
    }
}
