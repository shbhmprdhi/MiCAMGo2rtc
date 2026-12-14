package com.homecam.local

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import android.content.pm.PackageManager
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class HardeningPolicyTest {
    @Test fun nasPreflightOnlyReportsFixedLocalPortsAndCategories(){
        val calls=mutableListOf<Pair<String,Int>>()
        val report=NasPortPreflight.report(36,"test"){kind,port->calls.add(kind to port);"permission-denied"}
        assertEquals(listOf("tcp" to 139,"tcp" to 445,"tcp" to 4450,"udp" to 137,"udp" to 138),calls)
        val rows=report.getJSONArray("ports")
        assertEquals(5,rows.length())
        for(i in 0 until rows.length())assertEquals("permission-denied",rows.getJSONObject(i).getString("outcome"))
        assertFalse(report.getBoolean("lanListener"))
        assertFalse(report.getBoolean("cameraTraffic"))
        assertEquals("available",NasPortPreflight.bind("tcp",0))
        assertEquals("available",NasPortPreflight.bind("udp",0))
    }

    @Test fun notificationPermissionDeclared() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        @Suppress("DEPRECATION")
        val permissions = context.packageManager.getPackageInfo(context.packageName, PackageManager.GET_PERMISSIONS).requestedPermissions
        assertTrue(permissions?.contains(android.Manifest.permission.POST_NOTIFICATIONS) == true)
    }

    @Test fun telemetryDoesNotCaptureOperationalOrCloudRequests() {
        val source = "hc_" + "a".repeat(32) + "_q3"
        assertTrue(OptionalTelemetry.matches("GET", "api/homecam/protocol?src=$source"))
        assertTrue(OptionalTelemetry.matches("GET", "api/homecam/protocol?src=homecam_hd"))
        assertTrue(OptionalTelemetry.matches("GET", "api/homecam/benchmark-memory"))
        for (target in listOf("api/homecam/protocol?src=$source&view=state",
            "api/homecam/protocol?view=state&src=$source", "api/homecam/protocol?src=other",
            "api/homecam/cameras", "api/homecam/motor?src=$source", "api/xiaomi",
            "api/homecam/prepare", "api/streams")) {
            assertFalse(target, OptionalTelemetry.matches("GET", target))
        }
        assertFalse(OptionalTelemetry.matches("POST", "api/homecam/protocol?src=$source"))
    }

    @Test fun hintsEvictLeastRecentlySavedAndKeepLegacyRecordsUntilCapacity() {
        val full = (0 until 16).associate { "key" + it.toString().padStart(2, '0') to (100L-it) }
        assertEquals(emptyList<String>(), HintRecency.victims(full, "key00"))
        assertEquals(listOf("key15"), HintRecency.victims(full, "new"))
        assertEquals(101L, HintRecency.next(full))
        val legacy = full + ("legacy" to 0L)
        assertEquals(listOf("legacy", "key15"), HintRecency.victims(legacy, "new"))
        assertEquals(emptyList<String>(), HintRecency.victims(mapOf("old" to 0L), "new"))
        assertEquals(1L, HintRecency.next(mapOf("legacy" to -1L)))
        assertEquals(Long.MAX_VALUE-1, HintRecency.next(mapOf("bad" to Long.MAX_VALUE)))
    }
}
