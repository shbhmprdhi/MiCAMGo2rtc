package com.homecam.local

import androidx.test.ext.junit.runners.AndroidJUnit4
import org.json.JSONObject
import org.json.JSONArray
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class TelegramCloudLabTest {
    @Test fun tokenCannotInjectUrlPathOrQuery(){
        val fake="123456:"+("x".repeat(32))
        assertTrue(telegramTokenValid(fake))
        for(s in listOf("",fake+"/getMe",fake+"?x=y",fake+"\n",fake+"@evil.example","https://api.telegram.org/"+fake))assertFalse(telegramTokenValid(s))
    }
    @Test fun acceptsOnlyPrivateForum(){
        val chat=JSONObject().put("id",-100123L).put("type","supergroup").put("is_forum",true)
        assertTrue(telegramPrivateForum(chat,-100123L))
        assertFalse(telegramPrivateForum(chat,-100124L))
        chat.put("username","public_test");assertFalse(telegramPrivateForum(chat,-100123L))
        chat.remove("username");chat.put("active_usernames",JSONArray().put("public_test"));assertFalse(telegramPrivateForum(chat,-100123L))
        chat.remove("active_usernames");chat.put("is_forum",false);assertFalse(telegramPrivateForum(chat,-100123L))
    }
    @Test fun requiresMediaPostingPermission(){
        val chat=JSONObject().put("permissions",JSONObject().put("can_send_videos",true).put("can_send_documents",true))
        val member=JSONObject().put("status","member")
        assertTrue(telegramCanPost(member,chat))
        chat.getJSONObject("permissions").put("can_send_documents",false)
        assertFalse(telegramCanPost(member,chat))
        member.put("status","left");assertFalse(telegramCanPost(member,chat))
        member.put("status","administrator");assertTrue(telegramCanPost(member,chat))
    }
    @Test fun storageAdmissionUsesActualFreeSpaceNotAggregateQuota(){
        assertFalse(archiveHasDownloadSpace(80L*1024*1024-1))
        assertTrue(archiveHasDownloadSpace(80L*1024*1024))
        assertTrue(archiveHasDownloadSpace(30L*1024*1024*1024))
    }
}
