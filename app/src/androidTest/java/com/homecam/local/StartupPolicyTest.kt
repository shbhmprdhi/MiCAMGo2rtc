package com.homecam.local

import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class StartupPolicyTest {
    @Test fun pollingIsFastInitiallyAndBounded() {
        assertEquals(20L, StartupPolicy.pauseMs(0, 10_000))
        assertEquals(20L, StartupPolicy.pauseMs(999, 10_000))
        assertEquals(100L, StartupPolicy.pauseMs(1_000, 10_000))
        assertEquals(1L, StartupPolicy.pauseMs(9_999, 10_000))
        assertEquals(0L, StartupPolicy.pauseMs(10_000, 10_000))
        assertEquals(0L, StartupPolicy.pauseMs(15_001, 15_000))
    }

    @Test fun releaseKeepsEveryTcpDenialAndPrivateReadiness() {
        val denied = listOf("api", "api/ws", "api/homecam/prepare", "api/homecam/protocol",
            "api/homecam/native", "api/homecam/benchmark-memory", "api/homecam/session-retry",
            "api/homecam/warm", "api/homecam/motor", "api/homecam/cameras", "api/xiaomi", "api/streams")
        val checked = mutableListOf<String>()
        val control: (String, String) -> Int = { method, path ->
            assertEquals("GET", method)
            assertTrue(path == "api" || path == "api/homecam/cameras")
            200
        }
        assertTrue(StartupPolicy.ready(false, control) { checked.add(it); 404 })
        assertEquals(denied, checked)
        denied.forEach { bad ->
            assertFalse(StartupPolicy.ready(false, control) { if (it == bad) 200 else 404 })
        }
        listOf("api", "api/homecam/cameras").forEach { bad ->
            assertFalse(StartupPolicy.ready(false, { _, path -> if (path == bad) 503 else 200 }) { 404 })
        }
    }

    @Test fun debugRetainsStaticAndRegistrationProbes() {
        val assets = setOf("homecam.html", "homecam.js", "video-rtc.js", "session-policy.js")
        val invalid = setOf("api/homecam/motor", "api/homecam/protocol", "api/homecam/native", "api/homecam/session-retry")
        val checked = mutableSetOf<String>()
        val control: (String, String) -> Int = { method, path ->
            if (path in invalid) {
                assertEquals(if (path == "api/homecam/session-retry") "POST" else "GET", method)
                checked.add(path); 400
            } else 200
        }
        val tcp: (String) -> Int = { if (it in assets) 200 else 404 }
        assertTrue(StartupPolicy.ready(true, control, tcp))
        assertEquals(invalid, checked)
        assets.forEach { bad ->
            assertFalse(StartupPolicy.ready(true, control) { if (it == bad) 503 else tcp(it) })
        }
        invalid.forEach { bad ->
            assertFalse(StartupPolicy.ready(true, { method, path -> if (path == bad) 404 else control(method, path) }, tcp))
        }
    }
}
