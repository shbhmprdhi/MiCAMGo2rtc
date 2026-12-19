package com.homecam.local

import android.app.AlertDialog
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Typeface
import android.net.LocalSocket
import android.os.*
import android.view.*
import android.widget.*
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.time.Instant
import java.time.ZoneId
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/** Only bounded summaries. Never put a raw engine response, name or file key in a report. */
internal object LabBook {
    private fun store(c:Context)=c.getSharedPreferences("lab-"+BuildConfig.VERSION_CODE,Context.MODE_PRIVATE)
    fun write(c:Context,key:String,value:String) {
        require(key.matches(Regex("(Short|Grid|Cache) C[1-8]|Telegram")))
        store(c).edit().putString(key,value.take(4096)).apply()
    }
    fun summary(c:Context):String {
        val values=store(c).all.toSortedMap()
        return "Lab · latest run per test · -1 unavailable\n"+
            if(values.isEmpty())"No camera or Telegram tests yet." else
                values.entries.joinToString("\n\n"){(key,value)->"$key\n$value"}
    }
    fun clear(c:Context) {
        store(c).edit().clear().apply()
        c.getSharedPreferences("lab-cache",Context.MODE_PRIVATE).edit().clear().apply()
    }
    // Stage labels can contain a camera name or recording timestamp. Only emit categories.
    fun stage(label:String)=when {
        label.startsWith("Telegram upload") -> "Upload"
        label.startsWith("Telegram sample") -> "Verify bytes"
        label.startsWith("Telegram file") -> "Verify metadata"
        label.startsWith("Reading video") -> "Prepare video"
        label.startsWith("Checking approved") -> "Destination"
        label.startsWith("Native playback") -> "Playback approval"
        label.startsWith("Phone cleanup") -> "Local cleanup"
        label.contains("SHA-256") -> "Local checksum"
        label.contains("catalogue",true) -> "Catalogue"
        else -> "Camera read"
    }
}

internal data class LabClip(val start:Long,val duration:Long,val flags:Long,val token:String)
internal data class LabPlan(val hours:List<LabClip>,val clips:List<LabClip>)
internal fun labPlan(entries:List<LabClip>,zone:ZoneId,now:Long):LabPlan {
    // Prefer a past day with the most hours. Exclude the current partial hour.
    val cutoff=Instant.ofEpochSecond(now).atZone(zone).withMinute(0).withSecond(0).withNano(0)
    val groups=entries.filter{it.start+it.duration<=cutoff.toEpochSecond()}
        .distinctBy{it.start}.sortedByDescending{it.start}
        .groupBy{Instant.ofEpochSecond(it.start).atZone(zone).toLocalDate()}
    val days=groups.filterKeys{it<cutoff.toLocalDate()}.ifEmpty{groups}
    val grid=days.values.map{day->day.groupBy{Instant.ofEpochSecond(it.start).atZone(zone).hour}}
        .maxByOrNull{it.size} ?: return LabPlan(emptyList(),emptyList())
    val hour=grid.values.maxByOrNull{it.size}.orEmpty().sortedBy{it.start}.take(60)
    return LabPlan(grid.values.map{it.first()}.take(24),hour)
}

internal fun labStats(values:List<Long>):String {
    val v=values.filter{it>=0}.sorted()
    if(v.isEmpty())return "unavailable"
    return "n=${v.size} median ${(v[(v.size-1)/2]+v[v.size/2])/2.0} p95 ${v[(95*v.size-1)/100]} ms"
}

internal class FieldBench(private val activity:MainActivity,private val control:EngineControl,private val closed:()->Unit) {
    private data class Camera(val id:String,val display:String,val slot:Int)
    private val main=Handler(Looper.getMainLooper())
    private val worker=Executors.newSingleThreadExecutor()
    private val stopped=AtomicBoolean(false)
    @Volatile private var socket:LocalSocket?=null
    private val dir=File(activity.noBackupFilesDir,"archive-previews")
    private val cache=activity.getSharedPreferences("lab-cache",Context.MODE_PRIVATE)
    private val summary=StringBuilder()
    private lateinit var dialog:AlertDialog
    private lateinit var panel:LinearLayout
    private lateinit var label:TextView
    private lateinit var grid:GridLayout
    private lateinit var viewport:ScrollView
    private val thumbnails=linkedMapOf<String,Bitmap>()
    private var cells=listOf<ImageView>()
    private val timeout=Runnable{close()}
    private fun now()=SystemClock.elapsedRealtime()
    private fun dp(n:Int)=(n*activity.resources.displayMetrics.density).toInt()
    private fun line(s:String)=TextView(activity).apply{
        text=s;textSize=15f;setPadding(0,dp(5),0,dp(6));panel.addView(this)
    }
    private fun action(s:String,fn:()->Unit)=Button(activity).apply{
        text=s;isAllCaps=false;setOnClickListener{fn()};panel.addView(this,LinearLayout.LayoutParams(-1,-2))
    }
    fun show(){
        panel=LinearLayout(activity).apply{orientation=LinearLayout.VERTICAL;setPadding(dp(18),dp(8),dp(18),0)}
        label=line("Reading registered cameras…")
        label.setTypeface(Typeface.DEFAULT,Typeface.BOLD)
        val outer=ScrollView(activity).apply{addView(panel)}
        dialog=AlertDialog.Builder(activity).setTitle("Camera tests").setView(outer)
            .setNegativeButton("Close",null).create()
        dialog.setOnDismissListener{close()}
        dialog.setCanceledOnTouchOutside(false)
        dialog.window?.addFlags(WindowManager.LayoutParams.FLAG_SECURE or WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        dialog.show()
        worker.execute{
            runCatching{verifyCache()}
            val list=try{
                val response=control.request("GET","api/homecam/cameras",timeout=2200)
                check(response.status==200)
                val array=JSONArray(response.body)
                (0 until minOf(array.length(),8)).mapNotNull { i->
                    val camera=array.getJSONObject(i)
                    val id=camera.optString("id")
                    if(camera.optString("model")=="chuangmi.camera.029b06"&&id.matches(Regex("[0-9a-f]{32}")))
                        Camera(id,camera.optString("name","Camera").take(64),i+1) else null
                }
            }catch(_:Exception){emptyList()}
            main.post{if(!stopped.get())choose(list)}
        }
    }
    private fun choose(list:List<Camera>){
        if(list.isEmpty()){label.text="No registered 029b06 camera available. Check Home first.";return}
        label.text="Choose one camera"
        val picker=Spinner(activity)
        picker.adapter=ArrayAdapter(activity,android.R.layout.simple_spinner_dropdown_item,list.map{"C${it.slot} · ${it.display}"})
        panel.addView(picker)
        line("Short check · Read the SD index, compare two fresh connections with two pictures on one connection, then check one hour of events.")
        val file=CheckBox(activity).apply{text="Also read one completed video (up to 16 MiB). Discard the test copy."}
        panel.addView(file)
        action("Run short check"){list.getOrNull(picker.selectedItemPosition)?.let{start(it,false,file.isChecked)}}
        line("Grid · Read up to 24 hour covers and 60 clip previews. Test phone drawing, scrolling, memory and disk. Uses the local preview cache.")
        action("Run grid test"){list.getOrNull(picker.selectedItemPosition)?.let{start(it,true,false)}}
        line("Keep this screen open. Stop if you notice heat or recording gaps. No upload, SD changes or automatic retries.")
    }
    private fun start(c:Camera,full:Boolean,file:Boolean){
        if(stopped.get())return
        val key=(if(full)"Grid" else "Short")+" C"+c.slot
        panel.removeAllViews()
        label=line("Reading completed recordings…")
        grid=GridLayout(activity).apply{columnCount=3}
        viewport=ScrollView(activity).apply{addView(grid)}
        panel.addView(viewport,LinearLayout.LayoutParams(-1,dp(272)))
        dialog.getButton(AlertDialog.BUTTON_NEGATIVE).text="Stop"
        LabBook.write(activity,key,"Started · no completed measurements yet")
        main.postDelayed(timeout,180000L)
        worker.execute{
            val started=now()
            var outcome="Complete"
            try {
                val reply=call(c,6)
                val entries=reply.getJSONArray("catalogue")
                val items=(0 until entries.length()).map{i->
                    val e=entries.getJSONObject(i)
                    LabClip(e.getLong("start"),e.getLong("duration"),e.getLong("flags"),e.getString("token"))
                }
                summary.append("Completed entries ${items.size}\n")
                if(full) runGrid(c,items) else quick(c,items,file)
            } catch(_:Exception){
                outcome=if(stopped.get())"Interrupted" else "Stopped · incomplete"
            } finally {
                main.removeCallbacks(timeout)
                val result="$outcome · ${now()-started} ms\n$summary"
                LabBook.write(activity,key,result)
                main.post{
                    if(!stopped.get()){
                        label.text=outcome
                        viewport.visibility=View.GONE
                        line(result).apply{setTextIsSelectable(true)}
                        dialog.getButton(AlertDialog.BUTTON_NEGATIVE).text="Done"
                    }
                }
            }
        }
    }
    private fun guard(){
        if(stopped.get())throw IOException()
        if(Build.VERSION.SDK_INT>=29 && (activity.getSystemService(PowerManager::class.java)?.currentThermalStatus ?: -1)>=PowerManager.THERMAL_STATUS_SEVERE){
            summary.append("Phone thermal stop\n");throw IOException()
        }
    }
    fun close(){
        if(!stopped.compareAndSet(false,true))return
        main.removeCallbacks(timeout)
        runCatching{socket?.close()}
        if(::dialog.isInitialized)dialog.dismiss()
        worker.shutdown()
        closed()
    }
    private fun progress(s:String){main.post{if(!stopped.get())label.text=s}}
    private fun call(c:Camera,cmd:Int,item:LabClip?=null,second:LabClip?=null,part:File?=null,
                     quiet:Boolean=false,receive:((ByteArray)->Unit)?=null):JSONObject {
        guard()
        val started=now()
        val req=UUID.randomUUID().toString().replace("-","")
        val result=try{
            LocalSocket().use{
                socket=it
                guard()
                control.archive(it,c.id,item?.token,part,stopped,req,catalogue=cmd==6,eventProbe=cmd==11,
                    thumbnailProbe=cmd==5,thumbnailPreview=receive,secondPicture=second?.token)
            }
        }catch(e:Exception){
            summary.append("RDT $cmd · interrupted or local read failed\n")
            throw e
        }finally{socket=null}
        val report=result.getJSONObject("report")
        val outcome=report.optString("Outcome")
        val stats=report.optJSONObject("Stats")?.optJSONObject("Timing")
        val expected=when{
            second!=null -> outcome=="pair-observed"
            cmd==5 -> outcome=="jpeg-observed"
            cmd==11 -> outcome in setOf("candidate-layout-observed","disk-shape-observed","empty-envelope")
            else -> outcome=="ok"
        }
        val clean=report.optString("LocalTeardown")=="local-closed"
        if(!quiet || !expected || !clean){
            val code=outcome.takeIf{it.matches(Regex("[a-z0-9-]{1,48}"))} ?: "unknown"
            val stage=report.optString("Stage").takeIf{it.matches(Regex("[a-z-]{1,36}"))} ?: "unknown"
            summary.append("RDT $cmd $code · $stage · local close $clean\n")
            summary.append("App ${now()-started} · engine ${report.optLong("TotalMS",-1)} · handshake ${stats?.optLong("HandshakeMS",-1)?:-1} · auth ${stats?.optLong("AuthMS",-1)?:-1} ms\n")
            for(name in listOf("ThumbnailShape","SecondThumbnail")){
                val shape=report.optJSONObject(name)?:continue
                if(cmd==5 && shape.optString("Format").isNotEmpty())summary.append("Picture · first ${shape.optLong("FirstMS",-1)} · total ${shape.optLong("ElapsedMS",-1)} ms · ${shape.optInt("Declared")} B\n")
            }
            if(cmd==11){
                val shape=report.optJSONObject("EventShape")
                val layouts=shape?.optJSONArray("Layouts")
                summary.append("Events · ${shape?.optInt("Received")?:0} B · ${shape?.optInt("Records")?:0} parsed · ${layouts?.length()?:0} candidate layouts\n")
                if(layouts!=null)for(i in 0 until minOf(3,layouts.length())){
                    val row=layouts.getJSONObject(i)
                    summary.append("Candidate · ${row.optInt("InHour")}/${row.optInt("Records")} in hour · ${row.optInt("RecordBytes")} B/record\n")
                }
            }
        }
        if(!expected||!clean)throw IOException()
        guard()
        return result
    }
    private fun quick(c:Camera,all:List<LabClip>,file:Boolean) {
        val clips=all.distinctBy{it.start}.sortedByDescending{it.start}
        if(clips.isEmpty())throw IOException()
        val fresh=mutableListOf<Long>()
        for(clip in clips.take(2)){
            progress("Timing fresh picture ${fresh.size+1} of 2")
            val report=call(c,5,clip,receive={}).getJSONObject("report")
            fresh.add(report.getLong("TotalMS"))
        }
        if(clips.size>=4){
            progress("Timing two pictures on one connection")
            val report=call(c,5,clips[2],clips[3]).getJSONObject("report")
            summary.append("Engine · fresh ${fresh.sum()} vs shared ${report.getLong("TotalMS")} ms · different clips · identical pair bytes ${report.optBoolean("PairSameJPEG")}\n")
        }else summary.append("Pair unavailable · need four distinct completed clips\n")
        if(file){
            progress("Verifying one temporary recording")
            val temp=File.createTempFile("lab-read-",".part",activity.cacheDir)
            try{
                val report=call(c,1,clips.first(),part=temp).getJSONObject("report")
                check(temp.length()>0 && temp.length()==report.getJSONObject("Candidate").getLong("Bytes"))
                summary.append("Verified ${temp.length()} B · ${report.optLong("BytesPerSecond",-1)} B/s\n")
            }finally{if(temp.exists()&&!temp.delete())summary.append("Temporary file cleanup failed\n")}
        }
        val zone=ZoneId.of("Asia/Kolkata")
        val cutoff=Instant.now().atZone(zone).withMinute(0).withSecond(0).withNano(0).toEpochSecond()
        val hour=clips.firstOrNull{it.start+it.duration<=cutoff}
        if(hour!=null){
            progress("Reading event response for one past hour")
            call(c,11,hour)
        }else summary.append("Events unavailable · no past hour\n")
    }

    // UI callbacks report the first draw with the requested bindings, including
    // offscreen cells. Do not call this an optical display or network timestamp.
    private fun await(latch:CountDownLatch){
        repeat(100){guard();if(latch.await(100,TimeUnit.MILLISECONDS))return}
        summary.append("Phone draw deadline\n");throw IOException()
    }
    private fun post(fn:()->Unit) {main.post{if(!stopped.get())fn()}}
    private fun key(c:Camera,e:LabClip)=archiveThumbnailKey(c.id,e.start,e.duration,e.flags)
    private fun runGrid(c:Camera,items:List<LabClip>){
        val plan=labPlan(items,ZoneId.systemDefault(),System.currentTimeMillis()/1000)
        if(plan.hours.isEmpty()||plan.clips.isEmpty()){
            summary.append("No completed past hour\n");throw IOException()
        }
        val timings=List(6){mutableListOf<Long>()}
        var attempts=0
        try{
            fun phase(name:String,entries:List<LabClip>,mode:Int) {
                guard()
                val start=now()
                val marks=LongArray(3){-1}
                val done=CountDownLatch(1)
                var bound=0
                val before=attempts
                post{
                    viewport.scrollTo(0,0);grid.removeAllViews()
                    cells=entries.map{
                        ImageView(activity).apply{
                            scaleType=ImageView.ScaleType.CENTER_CROP
                            setBackgroundColor(0xffdbe4e7.toInt())
                            val params=GridLayout.LayoutParams().apply{
                                width=0;height=dp(68)
                                columnSpec=GridLayout.spec(GridLayout.UNDEFINED,1f)
                                setMargins(dp(1),dp(1),dp(1),dp(1))
                            }
                            grid.addView(this,params)
                        }
                    }
                    val observer=grid.viewTreeObserver
                    observer.addOnDrawListener(object:ViewTreeObserver.OnDrawListener {
                        override fun onDraw(){
                            if(done.count==0L||stopped.get())return
                            val ms=now()-start
                            if(bound>=1 && marks[0]<0)marks[0]=ms
                            if(bound>=9 && marks[1]<0)marks[1]=ms
                            if(bound==entries.size){
                                marks[2]=ms
                                main.post{if(observer.isAlive)observer.removeOnDrawListener(this)}
                                done.countDown()
                            }
                        }
                    })
                }
                for((index,e) in entries.withIndex()){
                    guard()
                    val k=key(c,e)
                    val bitmap=when(mode){
                        2 -> readArchivePreview(dir,k) ?: run{summary.append("Disk miss · stopped\n");throw IOException()}
                        1 -> checkNotNull(thumbnails[k])
                        else -> thumbnails[k] ?: run{
                            attempts++
                            var image:Bitmap?=null
                            var decode=-1L
                            val began=now()
                            val report=call(c,5,e,quiet=true,receive={data->
                                val t=now()
                                val raw=BitmapFactory.decodeByteArray(data,0,data.size)?:throw IOException()
                                try{
                                    check(raw.width==640&&raw.height==360)
                                    image=Bitmap.createScaledBitmap(raw,320,180,true)
                                }finally{raw.recycle()}
                                decode=now()-t
                            }).getJSONObject("report")
                            val received=now()
                            val b=checkNotNull(image)
                            writeArchivePreview(dir,k,b)
                            val saved=now()
                            val timing=report.getJSONObject("Stats").getJSONObject("Timing")
                            listOf(received-began,timing.getLong("HandshakeMS"),timing.getLong("AuthMS"),
                                report.getJSONObject("ThumbnailShape").getLong("ElapsedMS"),decode,saved-received)
                                .forEachIndexed{i,n->timings[i].add(n)}
                            thumbnails[k]=b
                            b
                        }
                    }
                    post{
                        cells[index].setImageBitmap(bitmap)
                        bound=index+1
                        label.text="$name · $bound / ${entries.size}"
                        grid.invalidate()
                    }
                }
                await(done)
                summary.append("$name · ${entries.size} tiles · ${attempts-before} camera reads · ${marks.joinToString(" / ")} ms\n")
            }
            summary.append("First / ninth / all bound at draw · offscreen included\n")
            phase("Hours",plan.hours,0)
            phase("Clips",plan.clips,0)
            scrollTest()
            phase("Memory",plan.clips,1)
            phase("Disk",plan.clips,2)
            val hashes=plan.clips.map{digest(key(c,it))}.toSet()
            cache.edit().putStringSet("pending",hashes).putInt("slot",c.slot).putString("process",process)
                .putInt("version",BuildConfig.VERSION_CODE).apply()
            LabBook.write(activity,"Cache C${c.slot}","Pending next process · reopen Camera tests")
        }finally{
            summary.append("Camera reads ${timings[0].size}/$attempts completed\n")
            listOf("App response","Handshake","Auth","JPEG response","Decode + scale","Disk write")
                .forEachIndexed{i,title->summary.append("$title · ${labStats(timings[i])}\n")}
        }
    }
    private fun scrollTest(){
        val done=CountDownLatch(1)
        var frames=0;var worst=0L;var slow=0
        post{
            val range=grid.height-viewport.height
            if(range<=0)done.countDown()
            else Choreographer.getInstance().postFrameCallback(object:Choreographer.FrameCallback{
                var base=0L;var last=0L
                override fun doFrame(t:Long){
                    if(stopped.get())return
                    if(base==0L)base=t
                    if(last!=0L){frames++;worst=maxOf(worst,t-last);if(t-last>32000000L)slow++}
                    last=t
                    val f=((t-base)/1600000000.0).coerceIn(0.0,1.0)
                    viewport.scrollTo(0,(range*(1-kotlin.math.abs(2*f-1))).toInt())
                    if(f<1)Choreographer.getInstance().postFrameCallback(this) else done.countDown()
                }
            })
        }
        await(done)
        summary.append(if(frames>0)"Scroll · $slow/$frames callbacks over 32 ms · max ${worst/1000000} ms\n" else "Scroll unavailable\n")
    }
    private fun digest(s:String)=android.util.Base64.encodeToString(java.security.MessageDigest.getInstance("SHA-256").digest(s.toByteArray()),android.util.Base64.NO_WRAP)
    private fun verifyCache(){
        if(cache.getString("process","")==process || cache.getInt("version",-1)!=BuildConfig.VERSION_CODE)return
        val expected=cache.getStringSet("pending",null)?.toSet() ?: return
        val slot=cache.getInt("slot",0)
        if(slot !in 1..8||expected.size !in 1..60)return
        val t=now()
        var hits=0
        for(f in dir.listFiles().orEmpty()){
            if(stopped.get())return
            val k=f.name.removeSuffix(".jpg")
            if(f.name=="$k.jpg" && digest(k) in expected)readArchivePreview(dir,k)?.let{hits++;it.recycle()}
        }
        LabBook.write(activity,"Cache C$slot","New process · $hits/${expected.size} decoded · scan and decode ${now()-t} ms")
        cache.edit().clear().apply()
    }
    companion object{ private val process=UUID.randomUUID().toString() }
}
