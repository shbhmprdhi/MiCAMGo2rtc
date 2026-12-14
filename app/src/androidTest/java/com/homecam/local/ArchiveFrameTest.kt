package com.homecam.local

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicBoolean

@RunWith(AndroidJUnit4::class)
class ArchiveFrameTest {
    private val control=EngineControl("/nonexistent","/private")
    private fun frame(body:ByteArray=byteArrayOf(),hash:String="",selection:String="",schema:Int=1,outcome:String="ok",declared:Int=body.size):ByteArray {
        val report=JSONObject().put("Schema",schema).put("Outcome",outcome).put("Candidate",JSONObject().put("Bytes",declared).put("SHA256",hash))
        val meta=JSONObject().put("report",report).put("selection",selection).toString().toByteArray()
        return ByteArrayOutputStream().also { stream -> DataOutputStream(stream).use { it.writeInt(meta.size);it.write(meta);it.write(body) } }.toByteArray()
    }
    private fun decode(frame:ByteArray,part:File?=null,length:Int=frame.size,cancel:Boolean=false)=control.decodeArchiveFrame(ByteArrayInputStream(frame),length,part,AtomicBoolean(cancel))
    private fun rejected(action:()->Unit){try{action();fail("Malformed archive response accepted")}catch(_:java.io.IOException){}}
    @Test fun indexAndFailureNeverWriteMedia(){
        val token="a".repeat(32)
        assertEquals(token,decode(frame(selection=token)).getString("selection"))
        assertEquals("cancelled",decode(frame(outcome="cancelled")).getJSONObject("report").getString("Outcome"))
        rejected{decode(frame(selection="bad"))}
        rejected{decode(frame())}
        rejected{decode(frame(selection=token,schema=2))}
        rejected{decode(frame(selection=token,declared=1))}
        rejected{decode(byteArrayOf(0,0,0,0,0))}
    }
    @Test fun catalogueIsPrivateAndBounded(){
        val token="a".repeat(32)
        val entry=JSONObject().put("start",1799999000L).put("duration",60).put("flags",3).put("token",token)
        fun cat(entries:org.json.JSONArray):ByteArray{
            val report=JSONObject().put("Schema",1).put("Outcome","ok").put("Candidate",JSONObject().put("Bytes",0).put("SHA256",""))
            val data=JSONObject().put("report",report).put("catalogue",entries).toString().toByteArray()
            return ByteArrayOutputStream().also{stream->DataOutputStream(stream).use{it.writeInt(data.size);it.write(data)}}.toByteArray()
        }
        val valid=cat(org.json.JSONArray().put(entry))
        assertEquals(1,control.decodeArchiveFrame(ByteArrayInputStream(valid),valid.size,null,AtomicBoolean(false),true).getJSONArray("catalogue").length())
        rejected{decode(valid)}
        val duplicate=cat(org.json.JSONArray().put(entry).put(entry))
        rejected{control.decodeArchiveFrame(ByteArrayInputStream(duplicate),duplicate.size,null,AtomicBoolean(false),true)}
        assertEquals(2000L to 6000L,archiveOverlap(1000,5000,2000,5000))
        assertNull(archiveOverlap(1000,1000,2000,1000))
        assertNull(archiveOverlap(Long.MAX_VALUE-10,20,0,2000))
    }
    @Test fun continuationNeverRefreshesExhaustedOrExpiredSnapshot(){
        assertTrue(archiveCanContinueSD(false,true,1,100,99))
        assertFalse(archiveCanContinueSD(false,true,0,100,99))
        assertFalse(archiveCanContinueSD(false,true,1,100,100))
        assertFalse(archiveCanContinueSD(false,false,1,100,99))
        assertFalse(archiveCanContinueSD(true,true,1,100,99))
    }
    @Test fun chronologicalContinuationStopsAtGapsAndOverflow(){
        assertTrue(archiveClipsTouch(100,60,160))
        assertTrue(archiveClipsTouch(100,60,159))
        assertFalse(archiveClipsTouch(100,60,161))
        assertFalse(archiveClipsTouch(100,60,100))
        assertFalse(archiveClipsTouch(100,0,101))
        assertFalse(archiveClipsTouch(Long.MAX_VALUE-1,2,Long.MAX_VALUE))
    }
    @Test fun privatePreviewRoundTripAndExactIdentity(){
        val context=InstrumentationRegistry.getInstrumentation().targetContext
        val dir=File(context.cacheDir,"preview-test-"+java.util.UUID.randomUUID())
        val key=archiveThumbnailKey("a".repeat(32),1799999000L,60L,3L)
        val bitmap=android.graphics.Bitmap.createBitmap(640,360,android.graphics.Bitmap.Config.ARGB_8888)
        try{
            bitmap.eraseColor(android.graphics.Color.BLUE)
            writeArchivePreview(dir,key,bitmap)
            val restored=readArchivePreview(dir,key)
            assertNotNull(restored)
            assertEquals(320,restored!!.width)
            assertEquals(180,restored.height)
            restored.recycle()
            assertNull(readArchivePreview(dir,archiveThumbnailKey("b".repeat(32),1799999000L,60L,3L)))
            assertNull(readArchivePreview(dir,archiveThumbnailKey("a".repeat(32),1799999001L,60L,3L)))
            assertNull(archivePreviewFile(dir,"../invalid"))
            archivePreviewFile(dir,key)!!.writeText("not a JPEG")
            assertNull(readArchivePreview(dir,key))
        }finally{bitmap.recycle();dir.deleteRecursively()}
    }
    @Test fun selectedRecordingTimeIsHalfOpenAndOverflowSafe(){
        assertEquals(0L,archivePlaybackOffsetMs(100,60,100000))
        assertEquals(23500L,archivePlaybackOffsetMs(100,60,123500))
        assertEquals(59999L,archivePlaybackOffsetMs(100,60,159999))
        assertNull(archivePlaybackOffsetMs(100,60,99999))
        assertNull(archivePlaybackOffsetMs(100,60,160000))
        assertNull(archivePlaybackOffsetMs(100,0,100000))
        assertNull(archivePlaybackOffsetMs(-1,60,0))
        assertNull(archivePlaybackOffsetMs(Long.MAX_VALUE,60,Long.MAX_VALUE))
        assertNull(archivePlaybackOffsetMs(Long.MAX_VALUE/1000,1,Long.MAX_VALUE))
    }
    @Test fun catalogueCacheContainsMetadataOnly(){
        val cache=archiveCatalogueCache(listOf(Triple(1799999000L,60L,3L)),123456L)
        assertEquals(1,cache.getInt("schema"))
        assertEquals(123456L,cache.getLong("capturedAt"))
        val entry=cache.getJSONArray("entries").getJSONObject(0)
        assertEquals(1799999000L,entry.getLong("start"))
        assertEquals(60L,entry.getLong("duration"))
        assertEquals(3L,entry.getLong("flags"))
        assertEquals(setOf("start","duration","flags"),entry.keys().asSequence().toSet())
        assertFalse(cache.toString().contains("token"))
        assertFalse(cache.toString().contains("selection"))
    }
    @Test fun eventProbeIsReportOnly(){
        fun eventFrame(operation:String="event-probe",selection:String="",body:ByteArray=byteArrayOf()):ByteArray {
            val report=JSONObject().put("Schema",1).put("Operation",operation).put("Outcome","disk-shape-observed")
                .put("Candidate",JSONObject().put("Bytes",body.size).put("SHA256",""))
            val meta=JSONObject().put("report",report).put("selection",selection).toString().toByteArray()
            return ByteArrayOutputStream().also{stream->DataOutputStream(stream).use{it.writeInt(meta.size);it.write(meta);it.write(body)}}.toByteArray()
        }
        fun read(b:ByteArray)=control.decodeArchiveFrame(ByteArrayInputStream(b),b.size,null,AtomicBoolean(false),eventProbe=true)
        assertEquals("disk-shape-observed",read(eventFrame()).getJSONObject("report").getString("Outcome"))
        rejected{read(eventFrame(operation="index"))}
        rejected{read(eventFrame(selection="a".repeat(32)))}
        rejected{read(eventFrame(body=byteArrayOf(1)))}
    }
    @Test fun galleryGroupsByLocalHourNotUtc(){
        val zone=java.time.ZoneId.of("Asia/Kolkata")
        val a=java.time.Instant.parse("2026-01-01T04:29:00Z").epochSecond
        val b=a+60
        val c=b+60
        val hours=archiveHourGroups(listOf(a,b,c),zone)
        assertEquals(listOf(10,9),hours.keys.toList())
        assertEquals(listOf(b,c),hours[10])
        assertEquals(listOf(a),hours[9])
        assertTrue(archiveHourGroups(emptyList(),zone).isEmpty())
    }
    @Test fun thumbnailProbeReportOnly(){
        fun frame(op:String):ByteArray {
            val report=JSONObject().put("Schema",1).put("Operation",op).put("Outcome","empty-or-error-response")
                .put("Candidate",JSONObject().put("Bytes",0).put("SHA256",""))
            val meta=JSONObject().put("report",report).put("selection","").toString().toByteArray()
            return ByteArrayOutputStream().also{stream->DataOutputStream(stream).use{it.writeInt(meta.size);it.write(meta)}}.toByteArray()
        }
        val good=frame("thumbnail-probe")
        assertEquals("empty-or-error-response",control.decodeArchiveFrame(ByteArrayInputStream(good),good.size,null,AtomicBoolean(false),thumbnailProbe=true).getJSONObject("report").getString("Outcome"))
        val wrong=frame("event-probe")
        rejected{control.decodeArchiveFrame(ByteArrayInputStream(wrong),wrong.size,null,AtomicBoolean(false),thumbnailProbe=true)}
    }
    @Test fun thumbnailBodyHashAndBounds(){
        val body=byteArrayOf(1,2,3,4)
        val hash=MessageDigest.getInstance("SHA-256").digest(body).joinToString(""){"%02x".format(it.toInt() and 255)}
        fun thumbFrame(digest:String):ByteArray {
            val shape=JSONObject().put("JPEG",JSONObject().put("Bytes",body.size).put("Width",640).put("Height",360)).put("PrefixZero",true).put("Declared",body.size).put("Received",body.size+4).put("SHA256",digest)
            val report=JSONObject().put("Schema",1).put("Operation","thumbnail-probe").put("Outcome","jpeg-observed").put("Candidate",JSONObject().put("Bytes",0).put("SHA256","")).put("ThumbnailShape",shape)
            val meta=JSONObject().put("report",report).put("selection","").toString().toByteArray()
            return ByteArrayOutputStream().also{stream->DataOutputStream(stream).use{it.writeInt(meta.size);it.write(meta);it.write(body)}}.toByteArray()
        }
        var got:ByteArray?=null
        val good=thumbFrame(hash)
        control.decodeArchiveFrame(ByteArrayInputStream(good),good.size,null,AtomicBoolean(false),thumbnailProbe=true,thumbnailPreview={got=it})
        assertArrayEquals(body,got)
        val bad=thumbFrame("0".repeat(64))
        rejected{control.decodeArchiveFrame(ByteArrayInputStream(bad),bad.size,null,AtomicBoolean(false),thumbnailProbe=true,thumbnailPreview={throw AssertionError("bad checksum delivered")})}
        rejected{control.decodeArchiveFrame(ByteArrayInputStream(good),good.size,null,AtomicBoolean(true),thumbnailProbe=true,thumbnailPreview={throw AssertionError("cancelled delivered")})}
    }
    @Test fun thumbnailIdentityAndLocalFallbackRejectsUnverified(){
        val id="a".repeat(32)
        val key=archiveThumbnailKey(id,1700000000L,60L,256L)
        assertTrue(key.isNotEmpty())
        assertNotEquals(key,archiveThumbnailKey("b".repeat(32),1700000000L,60L,256L))
        assertNotEquals(key,archiveThumbnailKey(id,1700000060L,60L,256L))
        assertNotEquals(key,archiveThumbnailKey(id,1700000000L,61L,256L))
        assertNotEquals(key,archiveThumbnailKey(id,1700000000L,60L,0L))
        assertEquals("",archiveThumbnailKey("bad",1700000000L,60L,256L))
        val context=InstrumentationRegistry.getInstrumentation().targetContext
        val f=File.createTempFile("thumb-test",".mp4",context.cacheDir)
        try{f.writeBytes(byteArrayOf(1,2,3,4));assertNull(archiveOpeningFrame(f,"0".repeat(64)));assertNull(archiveOpeningFrame(f,""))}finally{f.delete()}
    }
    @Test fun boundedOriginalBytesAndHash(){
        val context=InstrumentationRegistry.getInstrumentation().targetContext
        val file=File.createTempFile("archive-test",".part",context.cacheDir)
        try {
            val body=byteArrayOf(0,1,2,3,4,5)
            val hash=MessageDigest.getInstance("SHA-256").digest(body).joinToString(""){"%02x".format(it.toInt() and 255)}
            val good=frame(body,hash)
            decode(good,file)
            assertArrayEquals(body,file.readBytes())
            rejected{decode(frame(body,"0".repeat(64)),file)}
            rejected{decode(good.copyOf(good.size-1),file,length=good.size)}
            rejected{decode(good,file,cancel=true)}
            rejected{decode(good)}
            rejected{decode(frame(body,hash,selection="b".repeat(32)),file)}
        }finally{file.delete()}
    }
}
