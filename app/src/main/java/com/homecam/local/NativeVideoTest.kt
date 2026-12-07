package com.homecam.local

import android.net.LocalSocket
import android.net.LocalSocketAddress
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.media.MediaCodecList
import android.view.SurfaceView
import android.view.ViewGroup
import android.widget.Button
import android.widget.FrameLayout
import android.widget.TextView
import android.graphics.Color
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.VideoSize
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.BaseDataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.analytics.AnalyticsListener
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import java.io.BufferedInputStream
import java.io.IOException

/** One private media open per explicitly requested native test, shared by all
 * Media3 DataSource instances. Cancellation closes the socket without waiting
 * for the loader or holding a lock during network I/O. */
internal class NativeSocketLease {
    private var used=false
    private var cancelled=false
    private var active:LocalSocket?=null
    @Synchronized fun acquire():LocalSocket {
        if(used||cancelled)throw IOException("Native test open already consumed")
        used=true
        return LocalSocket().also{active=it}
    }
    @Synchronized fun current(socket:LocalSocket)=!cancelled&&active===socket
    fun release(socket:LocalSocket){
        synchronized(this){if(active===socket)active=null}
        try{socket.close()}catch(_:Exception){}
    }
    fun cancel(){
        val socket=synchronized(this){cancelled=true;active.also{active=null}}
        if(socket!=null)try{socket.close()}catch(_:Exception){}
    }
}

/** Monotonic native startup milestones; one loader writes, UI reads. */
internal class NativeStartup {
    @Volatile var headerAt=0L
    @Volatile var firstReadAt=0L
    var decoderAt=0L
    fun offset(at:Long,started:Long,elapsed:Long):Long =
        if(at>=started&&started>0L&&at-started<=elapsed)at-started else -1L
}

/** Non-seekable fragmented MP4 over app-private Unix IPC; no TCP listener. */
@UnstableApi
internal class UnixVideoSource(private val path:String,private val base:String,private val source:String,private val lease:NativeSocketLease,private val startup:NativeStartup,private val audio:Boolean):BaseDataSource(false) {
    private var socket: LocalSocket?=null
    private var input: BufferedInputStream?=null
    private var opened=false
    override fun open(spec:DataSpec):Long {
        if(spec.position!=0L || !NativeVideoTest.validSource(source))throw IOException("Invalid native source")
        transferInitializing(spec)
        try {
            val s=lease.acquire();socket=s
            s.connect(LocalSocketAddress(path,LocalSocketAddress.Namespace.FILESYSTEM))
            if(!lease.current(s))throw IOException("Native test cancelled")
            s.soTimeout=6000
            s.outputStream.write(("GET $base/api/homecam/native?src=$source${if(audio)"&audio=1" else ""} HTTP/1.0\r\nHost: localhost\r\nConnection: close\r\n\r\n").toByteArray(Charsets.US_ASCII))
            val stream=BufferedInputStream(s.inputStream);input=stream
            fun line():String {
                val b=java.io.ByteArrayOutputStream()
                while(b.size()<8192){val n=stream.read();if(n<0)throw IOException("Native stream ended");if(n==10)return b.toString("US-ASCII").trimEnd('\r');b.write(n)}
                throw IOException("Invalid native header")
            }
            if (!line().matches(Regex("HTTP/1\\.[01] 200(?: .*)?")))throw IOException("Native stream unavailable")
            var ended=false
            repeat(64){if(!ended){val h=line();if(h.isEmpty())ended=true else if(h.startsWith("Transfer-Encoding:",true))throw IOException("Unexpected transfer encoding")}}
            if(!ended)throw IOException("Invalid native headers")
            if(!lease.current(s))throw IOException("Native test cancelled")
            startup.headerAt=SystemClock.elapsedRealtime()
            opened=true;transferStarted(spec);return C.LENGTH_UNSET.toLong()
        }catch(e:Exception){close();throw IOException("Private native stream failed",e)}
    }
    override fun read(buffer:ByteArray,offset:Int,length:Int):Int {
        if(length==0)return 0
        val n=input?.read(buffer,offset,length)?:throw IOException("Native stream closed")
        if(n<0)return C.RESULT_END_OF_INPUT
        if(n>0&&startup.firstReadAt==0L)startup.firstReadAt=SystemClock.elapsedRealtime()
        bytesTransferred(n);return n
    }
    override fun getUri():Uri=Uri.parse("homecam-private://video")
    override fun close(){try{socket?.let{lease.release(it)}}finally{socket=null;input=null;if(opened){opened=false;transferEnded()}}}
}

/** Explicit video-only benchmark. The normal player remains the fallback. */
@UnstableApi
internal class NativeVideoTest(private val activity:MainActivity,private val path:String,private val base:String,private val source:String,private val camera:Int,private val control:EngineControl,private val parent:FrameLayout,private val automated:Boolean,private val sampleMs:Long,private val finished:(String)->Unit){
    companion object {
        fun validSource(s:String)=s.matches(Regex("(homecam_(hd|sd)|hc_[0-9a-f]{32}_(hd|sd|q3|qauto))"))
    }
    private val main=Handler(Looper.getMainLooper())
    private var player:ExoPlayer?=null
    private var overlay:FrameLayout?=null
    @Volatile private var closed=false
    private var first=false
    private val lease=NativeSocketLease()
    private val startup=NativeStartup()
    private val generation=Diagnostics.currentEngineGeneration()
    private var firstAt=0L
    private var startedAt=0L
    private var hardware="unknown"
    private var videoWidth=0
    private var videoHeight=0
    private var aspect=0.0
    private var fill=false
    private var endReason=if(automated)"cancelled" else "closed"
    private var renderedAtFirst=-1
    private var droppedAtFirst=-1
    private var cpuAtFirst=-1L
    private var thermalAtFirst=-1
    private var audioSelected=false
    private fun thermalStatus():Int=try{
        if(Build.VERSION.SDK_INT>=29)activity.getSystemService(android.os.PowerManager::class.java)?.currentThermalStatus?.takeIf{it in 0..6}?:-1 else -1
    }catch(_:Exception){-1}
    fun cancelAutomated(){if(automated)close()}
    private var motorReady=false
    private var motorBusy=false
    private var motorLast=0L
    private val motorWorker=java.util.concurrent.Executors.newSingleThreadExecutor()
    private val motorButtons=mutableListOf<Button>()
    private var motorStatus:TextView?=null

    private fun updateMotorButtons(){
        motorButtons.forEach{it.isEnabled=first&&!closed&&motorReady&&!motorBusy}
    }
    private fun motorRequest(direction:String?=null){
        if(automated||closed||!first||motorBusy)return
        if(direction!=null){
            if(!motorReady||direction !in setOf("left","right","up","down")||
                overlay?.hasWindowFocus()!=true)return
            val now=SystemClock.elapsedRealtime()
            if(now-motorLast<650L)return
            motorLast=now
        }
        motorBusy=true;updateMotorButtons()
        try{
            motorWorker.execute{
                if(closed)return@execute
                val code=try{
                    val target="api/homecam/motor?src="+source+(direction?.let{"&direction="+it}?:"")
                    control.request(if(direction==null)"GET" else "POST",target,timeout=2500).status
                }catch(_:Exception){0}
                main.post{
                    if(closed)return@post
                    motorBusy=false
                    if(direction==null){
                        motorReady=code==204
                        motorStatus?.text=if(motorReady)"PTZ ready" else "PTZ unavailable"
                    }else{
                        motorStatus?.text=when(code){204->"PTZ command sent";409,429->"PTZ busy";else->"PTZ unavailable"}
                        Diagnostics.addForRun(generation,"Native motor "+direction+" "+if(code==204)"sent" else "failed")
                    }
                    updateMotorButtons()
                }
            }
        }catch(_:java.util.concurrent.RejectedExecutionException){motorBusy=false;updateMotorButtons()}
    }

    fun show(){
        val frame=FrameLayout(activity).apply{
            setBackgroundColor(Color.BLACK);isClickable=true;isFocusableInTouchMode=true
        }
        overlay=frame
        val viewport=FrameLayout(activity).apply{clipChildren=true;clipToPadding=true}
        frame.addView(viewport,FrameLayout.LayoutParams(-1,-1))
        val surface=SurfaceView(activity)
        viewport.addView(surface,FrameLayout.LayoutParams(-1,-1,android.view.Gravity.CENTER))
        val zoom=NativeZoom()
        fun applyZoom(){
            surface.scaleX=zoom.scale().toFloat();surface.scaleY=zoom.scale().toFloat()
            surface.translationX=zoom.x().toFloat();surface.translationY=zoom.y().toFloat()
        }
        fun resizeVideo(){
            if(viewport.width<=0||viewport.height<=0||aspect<=0.0)return
            val available=viewport.width.toDouble()/viewport.height
            val useWidth=if(fill)available>=aspect else available<=aspect
            val w=if(useWidth)viewport.width else (viewport.height*aspect).toInt().coerceAtLeast(1)
            val h=if(useWidth)(viewport.width/aspect).toInt().coerceAtLeast(1) else viewport.height
            val lp=surface.layoutParams as FrameLayout.LayoutParams
            if(lp.width!=w||lp.height!=h){lp.width=w;lp.height=h;surface.layoutParams=lp}
            zoom.layout(viewport.width.toDouble(),viewport.height.toDouble(),w.toDouble(),h.toDouble())
            applyZoom()
        }
        // Touch coordinates remain in the untransformed viewport. Scale the
        // existing SurfaceView; no new surface/player, camera dial or command.
        var focusX=0.0;var focusY=0.0
        val pinch=android.view.ScaleGestureDetector(activity,object:android.view.ScaleGestureDetector.SimpleOnScaleGestureListener(){
            override fun onScaleBegin(detector:android.view.ScaleGestureDetector):Boolean{
                focusX=detector.focusX.toDouble();focusY=detector.focusY.toDouble()
                return first&&!closed&&aspect>0
            }
            override fun onScale(detector:android.view.ScaleGestureDetector):Boolean{
                val x=detector.focusX.toDouble();val y=detector.focusY.toDouble()
                zoom.zoom(detector.scaleFactor.toDouble(),focusX,focusY,x,y)
                focusX=x;focusY=y;applyZoom();return true
            }
        }).apply{isQuickScaleEnabled=false}
        var multi=false
        val gestures=android.view.GestureDetector(activity,object:android.view.GestureDetector.SimpleOnGestureListener(){
            override fun onDown(e:android.view.MotionEvent)=true
            override fun onScroll(e1:android.view.MotionEvent?,e2:android.view.MotionEvent,dx:Float,dy:Float):Boolean{
                if(first&&!closed&&!multi&&!pinch.isInProgress){zoom.pan(-dx.toDouble(),-dy.toDouble());applyZoom()}
                return true
            }
            override fun onDoubleTap(e:android.view.MotionEvent):Boolean{
                if(!first||closed||multi)return false
                if(zoom.scale()>1.01)zoom.reset()
                else zoom.zoom(2.0,e.x.toDouble(),e.y.toDouble(),e.x.toDouble(),e.y.toDouble())
                applyZoom();return true
            }
            override fun onSingleTapUp(e:android.view.MotionEvent):Boolean{
                viewport.performClick();return true
            }
        })
        viewport.isClickable=true
        viewport.contentDescription="Native video. Pinch to zoom, drag to pan, double tap to zoom or reset."
        viewport.setOnTouchListener{_,event->
            if(event.actionMasked==android.view.MotionEvent.ACTION_DOWN)multi=false
            if(event.pointerCount>1)multi=true
            pinch.onTouchEvent(event)
            if(!multi)gestures.onTouchEvent(event)
            else if(event.actionMasked==android.view.MotionEvent.ACTION_POINTER_DOWN){
                val cancel=android.view.MotionEvent.obtain(event);cancel.action=android.view.MotionEvent.ACTION_CANCEL
                gestures.onTouchEvent(cancel);cancel.recycle()
            }
            true
        }
        viewport.addOnLayoutChangeListener{_,l,t,r,b,ol,ot,or,ob->
            if(r-l!=or-ol||b-t!=ob-ot)resizeVideo()
        }
        val status=TextView(activity).apply{text=if(automated)"Benchmark · Camera $camera · Native 2K connecting" else "Native · connecting";setTextColor(Color.WHITE);setBackgroundColor(0x99000000.toInt());setPadding(16,12,16,12)}
        frame.addView(status,FrameLayout.LayoutParams(-1,-2,android.view.Gravity.TOP))
        val controls=android.widget.LinearLayout(activity).apply{
            orientation=android.widget.LinearLayout.VERTICAL
            gravity=android.view.Gravity.END
            setBackgroundColor(0x99000000.toInt())
        }
        val motorRow=android.widget.LinearLayout(activity).apply{gravity=android.view.Gravity.END}
        for((direction,label) in listOf("left" to "Left","right" to "Right","up" to "Up","down" to "Down")){
            val button=Button(activity).apply{
                text=label;isEnabled=false;contentDescription="Move camera "+direction
                setOnClickListener{motorRequest(direction)}
            }
            motorButtons.add(button);motorRow.addView(button)
        }
        if(!automated)controls.addView(motorRow)
        motorStatus=TextView(activity).apply{text="PTZ checking after first frame";setTextColor(Color.WHITE);setPadding(12,4,12,4)}
        if(!automated)controls.addView(motorStatus)
        val row=android.widget.LinearLayout(activity).apply{gravity=android.view.Gravity.END}
        val fit=Button(activity).apply{text="Fill";setOnClickListener{fill=!fill;zoom.reset();text=if(fill)"Fit" else "Fill";resizeVideo()}}
        val reset=Button(activity).apply{text="1×";contentDescription="Reset digital zoom";setOnClickListener{zoom.reset();applyZoom()}}
        val audioButton=Button(activity).apply{
            text="Audio unavailable";isEnabled=false
            setOnClickListener{
                val p=player?:return@setOnClickListener
                if(closed||automated||!audioSelected)return@setOnClickListener
                if(p.volume==0f){
                    p.setAudioAttributes(androidx.media3.common.AudioAttributes.DEFAULT,true)
                    p.volume=1f;text="Mute"
                }else{
                    p.volume=0f;p.setAudioAttributes(androidx.media3.common.AudioAttributes.DEFAULT,false);text="Unmute"
                }
            }
        }
        val close=Button(activity).apply{text=if(automated)"Stop benchmark" else "WebView";setOnClickListener{close()}}
        if(!automated){row.addView(fit);row.addView(reset);row.addView(audioButton)}
        row.addView(close);controls.addView(row)
        if(automated)viewport.setOnTouchListener(null)
        frame.addView(controls,FrameLayout.LayoutParams(-2,-2,android.view.Gravity.BOTTOM or android.view.Gravity.END))
        // Replace only the surface layer inside the existing Activity.
        parent.addView(frame,FrameLayout.LayoutParams(-1,-1));frame.requestFocus()
        val began=SystemClock.elapsedRealtime()
        startedAt=began
        Diagnostics.addForRun(generation,"Native test started")
        try {
            val p=ExoPlayer.Builder(activity).setLoadControl(DefaultLoadControl.Builder().setBufferDurationsMs(1000,3000,100,500).build()).build();player=p
            p.volume=0f;p.setHandleAudioBecomingNoisy(true);p.setVideoSurfaceView(surface)
            p.addAnalyticsListener(object:AnalyticsListener{
                override fun onVideoDecoderInitialized(eventTime:AnalyticsListener.EventTime,decoderName:String,initializedTimestampMs:Long,initializationDurationMs:Long){
                    if(closed)return
                    if(startup.decoderAt==0L)startup.decoderAt=SystemClock.elapsedRealtime()
                    hardware=if(Build.VERSION.SDK_INT>=29) try{MediaCodecList(MediaCodecList.ALL_CODECS).codecInfos.firstOrNull{it.name==decoderName}?.isHardwareAccelerated?.toString()?:"unknown"}catch(_:Exception){"unknown"}else "unknown"
                    Diagnostics.addForRun(generation,"Native decoder hardware "+hardware+" init "+initializationDurationMs.coerceIn(0,999999)+" ms")
                }
                override fun onDroppedVideoFrames(eventTime:AnalyticsListener.EventTime,droppedFrames:Int,elapsedMs:Long){
                    Diagnostics.addForRun(generation,"Native dropped "+droppedFrames.coerceAtLeast(0)+" frames in "+elapsedMs.coerceAtLeast(0)+" ms")
                }
            })
            p.addListener(object:Player.Listener{
                override fun onRenderedFirstFrame(){
                    if(closed||first)return;first=true
                    firstAt=SystemClock.elapsedRealtime()
                    val elapsed=firstAt-began
                    Diagnostics.addForRun(generation,"Native first frame $elapsed ms")
                    status.text=if(automated)"Benchmark · Camera $camera · Native 2K sampling" else "Native · first frame $elapsed ms · muted"
                    if(automated){
                        val counters=p.videoDecoderCounters
                        counters?.ensureUpdated()
                        renderedAtFirst=counters?.renderedOutputBufferCount?:-1
                        droppedAtFirst=counters?.droppedBufferCount?:-1
                        cpuAtFirst=android.os.Process.getElapsedCpuTime()
                        thermalAtFirst=thermalStatus()
                        main.postDelayed({if(!closed){endReason="sampled";close()}},sampleMs)
                    }else motorRequest()
                }
                override fun onTracksChanged(tracks:androidx.media3.common.Tracks){
                    if(closed||automated)return
                    audioSelected=tracks.isTypeSelected(C.TRACK_TYPE_AUDIO)
                    audioButton.isEnabled=audioSelected
                    audioButton.text=if(!audioSelected)"Audio unavailable" else if(p.volume==0f)"Unmute" else "Mute"
                    Diagnostics.addForRun(generation,if(audioSelected)"Native audio selected" else "Native audio unavailable")
                }
                override fun onVideoSizeChanged(videoSize:VideoSize){
                    if(closed)return
                    videoWidth=videoSize.width.coerceIn(0,99999);videoHeight=videoSize.height.coerceIn(0,99999)
                    if(videoWidth>0&&videoHeight>0){
                        aspect=(videoWidth.toDouble()*videoSize.pixelWidthHeightRatio/videoHeight).takeIf{it.isFinite()&&it in 0.1..10.0}?:0.0
                        resizeVideo()
                    }
                    Diagnostics.addForRun(generation,"Native size "+videoWidth+"x"+videoHeight)
                }
                override fun onPlayerError(error:PlaybackException){
                    if(closed)return
                    endReason="error"
                    Diagnostics.addForRun(generation,"Native test failed code "+error.errorCode)
                    close()
                }
            })
            // Media3 must not open a second camera consumer on an automatic
            // load retry or non-seekable reopen. The owner lease is one-shot.
            val media=ProgressiveMediaSource.Factory{UnixVideoSource(path,base,source,lease,startup,!automated)}
                .setLoadErrorHandlingPolicy(object:androidx.media3.exoplayer.upstream.DefaultLoadErrorHandlingPolicy(){
                    override fun getRetryDelayMsFor(loadErrorInfo:androidx.media3.exoplayer.upstream.LoadErrorHandlingPolicy.LoadErrorInfo):Long=C.TIME_UNSET
                }).createMediaSource(MediaItem.fromUri("homecam-private://video"))
            p.setMediaSource(media);p.prepare();p.playWhenReady=true
            main.postDelayed({if(!first){endReason="timeout";Diagnostics.addForRun(generation,"Native first frame timeout");close()}},12000)
            main.postDelayed({endReason=if(automated)"timeout" else "limit";close()},if(automated)14000L+sampleMs else 85000L)
        } catch(_:Exception){endReason="error";Diagnostics.addForRun(generation,"Native test initialization failed");close()}
    }
    fun close(){
        if(closed)return;closed=true;main.removeCallbacksAndMessages(null)
        motorWorker.shutdownNow()
        // Close the private stream first so a blocked read can exit. No new
        // opens are admitted after this point, even if Media3 retries.
        val cpuAtEnd=android.os.Process.getElapsedCpuTime()
        val thermalAtEnd=if(automated)thermalStatus() else -1
        lease.cancel()
        val p=player;player=null
        try {
            val now=SystemClock.elapsedRealtime()
            val counters=p?.videoDecoderCounters
            counters?.ensureUpdated()
            val profile=when(source.substringAfterLast('_')){"q3"->"3";"qauto"->"auto";"sd"->"sd";"hd"->"hd";else->"unknown"}
            val elapsed=(now-startedAt).coerceIn(0L,999999L)
            val firstMs=startup.offset(firstAt,startedAt,elapsed)
            val rendered=counters?.renderedOutputBufferCount?:-1
            val dropped=counters?.droppedBufferCount?:-1
            val sampleRendered=if(automated)NativeBenchmarkPolicy.delta(renderedAtFirst,rendered) else rendered
            val sampleDropped=if(automated)NativeBenchmarkPolicy.delta(droppedAtFirst,dropped) else dropped
            if(automated&&endReason=="sampled")endReason=NativeBenchmarkPolicy.result(videoWidth,videoHeight,firstMs,elapsed,sampleRendered,sampleMs)
            val hostPss=try{android.os.Debug.getPss().takeIf{it in 1L..99999999L}?:-1L}catch(_:Exception){-1L}
            if(startedAt>0L)Diagnostics.nativeSample(generation,camera,profile,endReason,hardware,videoWidth,videoHeight,
                elapsed,firstMs,sampleRendered,sampleDropped,
                startup.offset(startup.headerAt,startedAt,elapsed),startup.offset(startup.firstReadAt,startedAt,elapsed),
                startup.offset(startup.decoderAt,startedAt,elapsed),hostPss,automated)
            if(automated)Diagnostics.nativeEnergy(generation,camera,
                if(cpuAtFirst>=0&&cpuAtEnd>=cpuAtFirst)cpuAtEnd-cpuAtFirst else -1,
                thermalAtFirst,thermalAtEnd)
        }catch(_:Exception){if(automated&&endReason=="sampled")endReason="failed"}
        try{p?.release()}catch(_:RuntimeException){Diagnostics.addForRun(generation,"Native release failed")}
        try{overlay?.let{parent.removeView(it)}}finally{
            overlay=null
            Diagnostics.addForRun(generation,"Native test ended")
            finished(endReason)
        }
    }
}
