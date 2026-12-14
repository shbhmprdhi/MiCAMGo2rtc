package com.homecam.local

import androidx.test.ext.junit.runners.AndroidJUnit4
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.net.URL

@RunWith(AndroidJUnit4::class)
class UpdatePolicyTest {
    @Test fun selectsOnlyNewerPublishedTestingBuilds() {
        val releases = JSONArray("""[
          {"tag_name":"homecam-build-16","draft":false,"prerelease":true},
          {"tag_name":"homecam-build-99","draft":true,"prerelease":true},
          {"tag_name":"homecam-build-98","draft":false,"prerelease":false},
          {"tag_name":"homecam-build-17","draft":false,"prerelease":true}
        ]""")
        assertEquals(17, UpdatePolicy.newest(releases,15)?.code)
        assertNull(UpdatePolicy.newest(releases,17))
        assertTrue(UpdatePolicy.allowed(URL("https://github.com/example")))
        assertFalse(UpdatePolicy.allowed(URL("http://github.com/example")))
        assertFalse(UpdatePolicy.allowed(URL("https://github.com.evil.example/")))
    }
    @Test fun foregroundUpdateCadence(){
        val t=1_000_000L
        assertTrue(UpdatePolicy.due(t,0,0))
        assertFalse(UpdatePolicy.due(t+299999,t,t))
        assertTrue(UpdatePolicy.due(t+300000,t,t))
        assertFalse(UpdatePolicy.due(t+119999,t,t-1))
        assertTrue(UpdatePolicy.due(t+120000,t,t-1))
        assertTrue(UpdatePolicy.due(t-1,t,t))
        assertEquals(0L to 86400000L,archiveCoverageWindow(0L,86400000L,3600000L,24))
        assertEquals(0L to 3600000L,archiveCoverageWindow(0L,86400000L,1000L,1))
        assertEquals(82800000L to 86400000L,archiveCoverageWindow(0L,86400000L,86399999L,1))
    }
    @Test fun blockedUpdateOfferIsRetainedUntilPresented() {
        val state = UpdateOfferState()
        val old = UpdatePolicy.Info(67, "0.2.0-alpha57", "unused.apk", 1000, "a".repeat(64), "")
        val newer = old.copy(code = 68)
        state.discovered(old)
        assertEquals(old, state.candidate(manual = false, blocked = false))
        state.presented(old)
        state.discovered(newer)
        assertNull(state.candidate(manual = false, blocked = true))
        assertNull(state.candidate(manual = true, blocked = true))
        assertEquals(newer, state.candidate(manual = false, blocked = false))
        // Merely obtaining a candidate must not consume it.
        assertEquals(newer, state.candidate(manual = false, blocked = false))
        state.presented(newer)
        assertNull(state.candidate(manual = false, blocked = false))
    }

    @Test fun automaticOffersDeduplicateButManualDiscoveryCanReoffer() {
        val state = UpdateOfferState()
        val info = UpdatePolicy.Info(67, "0.2.0-alpha57", "unused.apk", 1000, "a".repeat(64), "")
        state.discovered(info)
        state.presented(info)
        state.discovered(info)
        assertNull(state.candidate(manual = false, blocked = false))
        assertEquals(info, state.candidate(manual = true, blocked = false))
        state.discovered(info.copy(code = 66))
        assertNull(state.candidate(manual = false, blocked = false))
        state.discovered(info.copy(code = 68))
        assertEquals(68, state.candidate(manual = false, blocked = false)?.code)
        state.discovered(null)
        assertNull(state.candidate(manual = true, blocked = false))
    }

    @Test fun metadataRejectsWrongPackageSignerAndVersion() {
        val raw = JSONObject().put("schema",1).put("channel","testing")
            .put("package","com.homecam.local").put("signer",UpdatePolicy.SIGNER)
            .put("versionCode",17).put("versionName","0.2.0-alpha07")
            .put("apk","HomeCam-v0.2.0-alpha07.apk").put("size",1000)
            .put("sha256","a".repeat(64)).put("notes","Test notes")
        assertEquals(17,UpdatePolicy.parse(raw,17,16).code)
        assertEquals(17,UpdatePolicy.parse(JSONObject(raw.toString()).put("apk","MiCamGo2RTC-v0.2.0-alpha07.apk"),17,16).code)
        for (bad in listOf("package" to "wrong", "signer" to "bad", "apk" to "../bad.apk")) {
            try { UpdatePolicy.parse(JSONObject(raw.toString()).put(bad.first,bad.second),17,16); fail("Accepted bad metadata") }
            catch (_: IllegalArgumentException) {}
        }
        try { UpdatePolicy.parse(raw,17,17); fail("Accepted downgrade") } catch (_: IllegalArgumentException) {}
    }
}
