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
                .put("state","verified").put("verification","sha256").put("verified_at",1L).put("chat",-100123L).put("thread",2)
                .put("message",3).put("bot",123456).put("file_id","synthetic")
            assertTrue(capsuleMayPurge(receipt,clip,true))
            assertFalse(capsuleMayPurge(receipt,clip,false))
            receipt.put("verification","metadata");assertTrue(capsuleMayPurge(receipt,clip,true))
            receipt.remove("verification");assertFalse(capsuleMayPurge(receipt,clip,true))
            receipt.put("verification","sha256")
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
    @Test fun samplingIsPerDestinationAndRequiresCompleteMetadata(){
        for(count in 0L..2L)assertTrue(capsuleFullVerificationRequired(count,true,true))
        assertFalse(capsuleFullVerificationRequired(3,true,true))
        assertFalse(capsuleFullVerificationRequired(98,true,true))
        assertTrue(capsuleFullVerificationRequired(99,true,true))
        assertFalse(capsuleFullVerificationRequired(100,true,true))
        assertTrue(capsuleFullVerificationRequired(199,true,true))
        assertTrue(capsuleFullVerificationRequired(10,false,true))
        assertTrue(capsuleFullVerificationRequired(10,true,false))
    }
    @Test fun metadataRejectsContradictionAndMissingSizeNeedsFullHash(){
        val file=JSONObject().put("file_unique_id","same").put("file_size",10L)
        assertTrue(capsuleMetadataMatches(10,"same",10,file))
        assertTrue(capsuleCompleteMetadata(10,10,file))
        assertFalse(capsuleMetadataMatches(10,"different",10,file))
        assertFalse(capsuleMetadataMatches(10,"same",11,file))
        assertFalse(capsuleMetadataMatches(11,"same",11,file))
        file.remove("file_size")
        assertTrue(capsuleMetadataMatches(10,"same",-1,file))
        assertFalse(capsuleCompleteMetadata(10,-1,file))
        file.put("file_size",10)
        assertFalse(capsuleCompleteMetadata(10,-1,file))
        file.remove("file_unique_id")
        assertFalse(capsuleMetadataMatches(10,"same",10,file))
    }
    @Test fun verificationProgressIsDurableAndIdempotent(){
        val context=InstrumentationRegistry.getInstrumentation().targetContext
        val key="synthetic:"+java.util.UUID.randomUUID()
        val value=JSONObject().put("state","verified").put("verification","sha256")
        TimeCapsuleLedger(context).use{
            it.write(key,JSONObject().put("state","remote"))
            assertEquals(0L,it.verificationCount(key))
            it.recordVerification(key,key,value)
            it.recordVerification(key,key,value)
        }
        TimeCapsuleLedger(context).use{
            assertEquals(1L,it.verificationCount(key))
            assertEquals(0L,it.verificationCount(key+":other"))
            assertEquals("sha256",it.read(key)?.optString("verification"))
        }
    }
    @Test fun captionUsesRecordingDayAndSafeRichText(){
        val zone=java.time.ZoneId.of("Asia/Kolkata")
        val start=java.time.LocalDateTime.of(2026,12,13,16,28,7).atZone(zone).toEpochSecond()
        val clip=CapsuleOriginal(File("unused"),"a".repeat(32),start,60,3,"b".repeat(64))
        val caption=capsuleCaption(clip,"Ground & <Floor>",zone)
        assertTrue(caption.html.contains("<b>Ground &amp; &lt;Floor&gt;</b>"))
        assertTrue(caption.html.contains("Sun, 13 Dec 2026"))
        assertTrue(caption.html.contains("04:28:07 PM – 04:29:07 PM"))
        assertTrue(caption.html.contains("(IST)"))
        assertTrue(caption.html.contains("#D20261213 #H16 #D20261213_H16 #D20261213_T1628"))
        assertTrue(caption.html.contains("<tg-spoiler>Source SHA-256: "+clip.hash))
        assertFalse(caption.html.contains(clip.camera))
        assertTrue(caption.filename.matches(Regex("MC_20261213T105807Z_60s_[0-9a-f]{16}\\.mp4")))
        assertEquals(caption.filename,capsuleCaption(clip,"Renamed",java.time.ZoneOffset.UTC).filename)
        assertNotEquals(caption.filename,capsuleCaption(clip.copy(flags=4),"Renamed",zone).filename)
        val midnight=clip.copy(start=java.time.LocalDateTime.of(2026,12,13,23,59,45).atZone(zone).toEpochSecond())
        assertTrue(capsuleCaption(midnight,"Camera",zone).html.contains("11:59:45 PM – 14 Dec 2026, 12:00:45 AM"))
    }
    @Test fun videoPresentationRejectsZeroDurationAndUnexpectedDimensions(){
        assertEquals(60,capsuleVideoDuration(59990)!!)
        assertEquals(61,capsuleVideoDuration(60600)!!)
        assertNull(capsuleVideoDuration(0))
        assertNull(capsuleVideoDuration(-1))
        val remote=JSONObject().put("duration",60).put("width",2304).put("height",1296)
        assertTrue(capsuleVideoPresentationMatches(60,2304,1296,remote))
        remote.put("duration",0)
        assertFalse(capsuleVideoPresentationMatches(60,2304,1296,remote))
        remote.put("duration",62)
        assertTrue(capsuleVideoPresentationMatches(60,2304,1296,remote))
        remote.put("duration",63)
        assertFalse(capsuleVideoPresentationMatches(60,2304,1296,remote))
        remote.put("duration",60).put("width",1280).put("height",720)
        assertFalse(capsuleVideoPresentationMatches(60,2304,1296,remote))
        remote.put("width",1296).put("height",2304)
        assertTrue(capsuleVideoPresentationMatches(60,2304,1296,remote))
        remote.remove("height")
        assertFalse(capsuleVideoPresentationMatches(60,2304,1296,remote))
    }
    @Test fun monitorRatesAndStreamProgressAreMeasured(){
        assertEquals(2000000L,capsuleRate(1000000,500))
        assertNull(capsuleRate(1000000,0))
        assertNull(capsuleRate(-1,10))
        val progress=mutableListOf<Long>()
        val result=capsuleDigest(ByteArrayInputStream(ByteArray(100000)),100000){progress.add(it)}
        assertEquals(100000L,result.first)
        assertEquals(100000L,progress.last())
        assertTrue(progress.zipWithNext().all{it.first<it.second})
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
