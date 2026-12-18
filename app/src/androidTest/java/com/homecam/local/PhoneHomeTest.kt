package com.homecam.local

import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class PhoneHomeTest {
    @Test fun navigationKeepsOnePlayerAndOneSelectedTab() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        instrumentation.runOnMainSync {
            val context = instrumentation.targetContext
            val player = View(context)
            val visits = mutableListOf<String>()
            var observed = false
            val home = PhoneHome(context, player, { observed = true }) { visits.add(it) }
            val header = home.getChildAt(0) as ViewGroup
            val tabs = home.getChildAt(2) as PhoneNavigation
            assertSame(player, home.getChildAt(1))
            assertTrue(tabs.getChildAt(0).isSelected)
            home.cameras(2)
            assertEquals("2 saved cameras", ((header.getChildAt(0) as ViewGroup).getChildAt(1) as TextView).text.toString())
            header.getChildAt(1).performClick()
            assertTrue(observed)
            assertTrue(visits.isEmpty())
            for ((index, target) in listOf("home","timeline","settings").withIndex()) {
                tabs.getChildAt(index).performClick()
                assertEquals(target, visits.last())
                home.display(target)
                assertEquals(listOf(index), (0..2).filter { tabs.getChildAt(it).isSelected })
            }
            home.immersive(true)
            assertEquals(View.GONE, tabs.visibility)
            assertEquals(View.GONE, header.visibility)
            assertEquals(View.VISIBLE, player.visibility)
            home.immersive(false)
            assertSame(player, home.getChildAt(1))
            assertTrue(tabs.getChildAt(2).isSelected)
        }
    }

    @Test fun existingUpdaterAcceptsTheNewVersionLine() {
        val release = org.json.JSONObject()
            .put("schema",1).put("channel","testing").put("package","com.homecam.local")
            .put("versionName","0.3.0-alpha1").put("versionCode",85)
            .put("apk","MiCamGo2RTC-v0.3.0-alpha1.apk")
            .put("signer",UpdatePolicy.SIGNER).put("size",1024)
            .put("sha256","f".repeat(64)).put("notes","Synthetic update")
        val info = UpdatePolicy.parse(release,85,84)
        assertEquals(85,info.code)
        assertTrue(info.url.endsWith("/homecam-build-85/MiCamGo2RTC-v0.3.0-alpha1.apk"))
    }
}
