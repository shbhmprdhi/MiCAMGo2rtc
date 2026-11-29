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
