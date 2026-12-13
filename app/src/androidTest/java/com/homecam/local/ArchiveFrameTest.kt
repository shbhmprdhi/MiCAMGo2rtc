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
