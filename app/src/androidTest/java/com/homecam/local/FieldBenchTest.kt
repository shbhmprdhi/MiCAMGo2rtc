package com.homecam.local

import androidx.test.ext.junit.runners.AndroidJUnit4
import java.time.ZoneId
import java.util.concurrent.atomic.AtomicBoolean
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.io.IOException
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class FieldBenchTest {
    @Test fun gridLimitsAndTimezones(){
        val zone=ZoneId.of("Asia/Kolkata")
        val day=java.time.LocalDate.of(2026,12,17).atStartOfDay(zone).toEpochSecond()
        val x=(0..1500).map{LabClip(day+60*it,60,0,"key$it")}
        val plan=labPlan(x+x,zone,day+90010)
        assertEquals(24,plan.hours.size)
        assertEquals(60,plan.clips.size)
        assertEquals(83,(plan.hours+plan.clips).distinct().size)
        assertTrue(plan.clips.all{it.start<day+86400})
        assertTrue(labPlan(x,zone,day+120).hours.isEmpty())
        assertEquals(1,labPlan(x,zone,day+3600).hours.size)
        assertEquals("n=4 median 3.5 p95 9 ms",labStats(listOf(9,2,-1,3,4)))
    }
    @Test fun transferLabelsDropPrivateDetails(){
        assertEquals("Upload",LabBook.stage("Telegram upload · Camera private name"))
        assertEquals("Camera read",LabBook.stage("Any private camera and time"))
    }
    @Test fun pairCannotReturnMediaOrPartialSuccess(){
        val ctl=EngineControl("/unused","/unused")
        fun test(count:Int,extra:Int){
            val shape=JSONObject().put("Format","jpeg-observed").put("PrefixZero",true).put("Declared",8).put("Received",12)
            val report=JSONObject().put("Schema",1).put("Operation","thumbnail-pair").put("Outcome","pair-observed")
                .put("Candidate",JSONObject().put("Bytes",0).put("SHA256","")).put("ThumbnailShape",shape)
            if(count==2)report.put("SecondThumbnail",shape)
            val data=JSONObject().put("report",report).toString().toByteArray()
            val b=ByteArrayOutputStream().also{DataOutputStream(it).use{d->d.writeInt(data.size);d.write(data);d.write(ByteArray(extra))}}.toByteArray()
            ctl.decodeArchiveFrame(ByteArrayInputStream(b),b.size,null,AtomicBoolean(false),thumbnailProbe=true,pair=true)
        }
        test(2,0)
        try{test(1,0);fail("missing picture")}catch(_:org.json.JSONException){}
        try{test(2,1);fail("media")}catch(_:IOException){}
    }
}
