package com.homecam.local

import android.app.Dialog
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

/** Non-seekable fragmented MP4 over app-private Unix IPC; no TCP listener. */
@UnstableApi
internal class UnixVideoSource(private val path:String,private val base:String,private val source:String):BaseDataSource(false) {
    private var socket: LocalSocket?=null
    private var input: BufferedInputStream?=null
    private var opened=false
    override fun open(spec:DataSpec):Long {
        require(spec.position==0L && NativeVideoTest.validSource(source))
        transferInitializing(spec)
        try {
            val s=LocalSocket();socket=s
            s.connect(LocalSocketAddress(path,LocalSocketAddress.Namespace.FILESYSTEM))
            s.soTimeout=6000
            s.outputStream.write(("GET $base/api/homecam/native?src=$source HTTP/1.0\r\nHost: localhost\r\nConnection: close\r\n\r\n").toByteArray(Charsets.US_ASCII))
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
            opened=true;transferStarted(spec);return C.LENGTH_UNSET.toLong()
        }catch(e:Exception){close();throw IOException("Private native stream failed",e)}
    }
    override fun read(buffer:ByteArray,offset:Int,length:Int):Int {
        if(length==0)return 0
        val n=input?.read(buffer,offset,length)?:throw IOException("Native stream closed")
        if(n<0)return C.RESULT_END_OF_INPUT
        bytesTransferred(n);return n
    }
    override fun getUri():Uri=Uri.parse("homecam-private://video")
    override fun close(){try{socket?.close()}finally{socket=null;input=null;if(opened){opened=false;transferEnded()}}}
}

/** Explicit video-only benchmark. The normal player remains the fallback. */
@UnstableApi
internal class NativeVideoTest(private val activity:MainActivity,private val path:String,private val base:String,private val source:String,private val finished:()->Unit){
    companion object {
        fun validSource(s:String)=s.matches(Regex("(homecam_(hd|sd)|hc_[0-9a-f]{32}_(hd|sd|q3|qauto))"))
    }
    private val main=Handler(Looper.getMainLooper())
    private var player:ExoPlayer?=null
    private var dialog:Dialog?=null
    private var closed=false
    private var first=false
    fun show(){
        val d=Dialog(activity,android.R.style.Theme_Material_NoActionBar_Fullscreen);dialog=d
        val frame=FrameLayout(activity).apply{setBackgroundColor(Color.BLACK)}
        val surface=SurfaceView(activity);frame.addView(surface,FrameLayout.LayoutParams(-1,-1))
        val status=TextView(activity).apply{text="Native video test · connecting";setTextColor(Color.WHITE);setBackgroundColor(0x99000000.toInt());setPadding(16,12,16,12)}
        frame.addView(status,FrameLayout.LayoutParams(-1,-2,android.view.Gravity.TOP))
        val close=Button(activity).apply{text="Return to normal player";setOnClickListener{close()}}
        frame.addView(close,FrameLayout.LayoutParams(-2,-2,android.view.Gravity.BOTTOM or android.view.Gravity.END))
        d.setContentView(frame);d.setOnDismissListener{close()};d.show()
        d.window?.setLayout(ViewGroup.LayoutParams.MATCH_PARENT,ViewGroup.LayoutParams.MATCH_PARENT)
        val began=SystemClock.elapsedRealtime()
        Diagnostics.add("Native test started")
        try {
            val p=ExoPlayer.Builder(activity).setLoadControl(DefaultLoadControl.Builder().setBufferDurationsMs(1000,3000,250,500).build()).build();player=p
            p.volume=0f;p.setVideoSurfaceView(surface)
            p.addAnalyticsListener(object:AnalyticsListener{
                override fun onVideoDecoderInitialized(eventTime:AnalyticsListener.EventTime,decoderName:String,initializedTimestampMs:Long,initializationDurationMs:Long){
                    val hardware=if(Build.VERSION.SDK_INT>=29) try{MediaCodecList(MediaCodecList.ALL_CODECS).codecInfos.firstOrNull{it.name==decoderName}?.isHardwareAccelerated?.toString()?:"unknown"}catch(_:Exception){"unknown"}else "unknown"
                    Diagnostics.add("Native decoder hardware "+hardware+" init "+initializationDurationMs.coerceIn(0,999999)+" ms")
                }
                override fun onDroppedVideoFrames(eventTime:AnalyticsListener.EventTime,droppedFrames:Int,elapsedMs:Long){
                    Diagnostics.add("Native dropped "+droppedFrames.coerceAtLeast(0)+" frames in "+elapsedMs.coerceAtLeast(0)+" ms")
                }
            })
            p.addListener(object:Player.Listener{
                override fun onRenderedFirstFrame(){
                    if(first)return;first=true
                    val elapsed=SystemClock.elapsedRealtime()-began
                    Diagnostics.add("Native first frame $elapsed ms")
                    status.text="Native video test · first frame $elapsed ms · muted"
                }
                override fun onVideoSizeChanged(videoSize:VideoSize){
                    Diagnostics.add("Native size "+videoSize.width+"x"+videoSize.height)
                }
                override fun onPlayerError(error:PlaybackException){
                    Diagnostics.add("Native test failed code "+error.errorCode)
                    close()
                }
            })
            val media=ProgressiveMediaSource.Factory{UnixVideoSource(path,base,source)}.createMediaSource(MediaItem.fromUri("homecam-private://video"))
            p.setMediaSource(media);p.prepare();p.playWhenReady=true
            main.postDelayed({if(!first){Diagnostics.add("Native first frame timeout");close()}},12000)
            main.postDelayed({close()},85000)
        } catch(_:Exception){Diagnostics.add("Native test initialization failed");close()}
    }
    fun close(){
        if(closed)return;closed=true;main.removeCallbacksAndMessages(null)
        player?.release();player=null
        dialog?.dismiss();dialog=null
        Diagnostics.add("Native test ended")
        finished()
    }
}
