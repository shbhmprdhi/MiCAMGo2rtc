package com.homecam.local

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayInputStream
import java.io.File

@RunWith(AndroidJUnit4::class)
class TimeCapsuleTransferTest {
    @Test fun internetAdmissionSupportsHotspotHostCellularAndRouterWifi(){
        assertTrue(capsuleInternetAllowed(true,true,false,true))
        assertTrue(capsuleInternetAllowed(true,true,true,false))
        assertFalse(capsuleInternetAllowed(true,false,false,true))
        assertFalse(capsuleInternetAllowed(false,true,true,false))
        assertFalse(capsuleInternetAllowed(true,true,false,false))
    }
    @Test fun deletionNeedsVerifiedExactReceiptAndPlaybackApproval(){
        val context=InstrumentationRegistry.getInstrumentation().targetContext
        val file=File.createTempFile("capsule-test-",".mp4",context.cacheDir)
        try{
            file.writeBytes(byteArrayOf(1,2,3))
            val hash=file.inputStream().use{capsuleDigest(it,3).second}
            val clip=CapsuleOriginal(file,"a".repeat(32),1799999000,60,3,hash)
            assertTrue(clip.identity.isNotEmpty())
            val receipt=JSONObject().put("identity",clip.identity).put("sha256",hash).put("bytes",3)
                .put("state","verified").put("verified_at",1L).put("chat",-100123L).put("thread",2)
                .put("message",3).put("bot",123456).put("file_id","synthetic")
            assertTrue(capsuleMayPurge(receipt,clip,true))
            assertFalse(capsuleMayPurge(receipt,clip,false))
            for(state in listOf("uploading","remote","failed","unknown")){
                receipt.put("state",state);assertFalse(capsuleMayPurge(receipt,clip,true))
            }
            receipt.put("state","verified")
            receipt.put("sha256","0".repeat(64));assertFalse(capsuleMayPurge(receipt,clip,true))
            receipt.put("sha256",hash).put("identity","wrong");assertFalse(capsuleMayPurge(receipt,clip,true))
            receipt.put("identity",clip.identity).put("verified_at",0);assertFalse(capsuleMayPurge(receipt,clip,true))
            receipt.put("verified_at",1L).put("message",0);assertFalse(capsuleMayPurge(receipt,clip,true))
            receipt.put("message",3);file.appendBytes(byteArrayOf(4));assertFalse(capsuleMayPurge(receipt,clip,true))
        }finally{file.delete()}
    }
    @Test fun streamingHashIsBounded(){
        val bytes="abc".toByteArray()
        assertEquals(3L to "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad",capsuleDigest(ByteArrayInputStream(bytes),3))
        try{capsuleDigest(ByteArrayInputStream(bytes),2);fail("Expected size rejection")}catch(_:java.io.IOException){}
    }
    @Test fun uncertainReceiptsAndApprovalSurviveReopen(){
        val context=InstrumentationRegistry.getInstrumentation().targetContext
        val key="synthetic:"+java.util.UUID.randomUUID()
        TimeCapsuleLedger(context).use{it.write(key,JSONObject().put("state","uploading"));it.approve(key)}
        TimeCapsuleLedger(context).use{
            assertEquals("uploading",it.read(key)?.optString("state"))
            assertTrue(key in it.identities())
            assertTrue(it.approved(key))
            assertFalse(it.approved(key+":different"))
        }
    }
}
