package com.homecam.local

import android.app.AlertDialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.MediaMetadataRetriever
import android.media.MediaPlayer
import android.net.LocalSocket
import android.os.BatteryManager
import android.os.Build
import android.os.Debug
import android.os.PowerManager
import android.os.SystemClock
import android.provider.MediaStore
import android.view.View
import android.widget.*
import android.graphics.Typeface
import android.os.Handler
import android.os.Looper
import android.view.TextureView
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.PlaybackException
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.util.UUID
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/** Explicit foreground Lab only. No WebView media, cloud or automatic requests. */
internal class ArchiveLab(
    private val context: MainActivity,
    private val control: EngineControl,
    private val timelineMode: Boolean = false,
    private val pageHost: FrameLayout? = null,
    private val navigate: (String) -> Unit = {},
    private val finished: () -> Unit
) {
    private val dir = File(context.noBackupFilesDir, "archive-lab")
    private val worker = Executors.newSingleThreadExecutor()
    private val prefs = context.getSharedPreferences("archive-lab-report", Context.MODE_PRIVATE)
    private fun history(): JSONArray = try { JSONArray(prefs.getString("history", "[]")) } catch (_: Exception) { JSONArray() }
    companion object {
        private val cameraOperation = AtomicBoolean(false)
        private const val CATALOGUE_ATTEMPTS = 5
        private const val THUMBNAIL_ATTEMPTS = 96
    }
    private data class Camera(val id: String, val name: String)
    private val cameras = mutableListOf<Camera>()
    private val cancelLock = Any()
    private var socket: LocalSocket? = null
    private var cancelled = AtomicBoolean(false)
    private var closed = false
    private var busy = false
    private var selection: String? = null
    private var selectionCamera = ""
    private data class Entry(val start: Long, val duration: Long, val flags: Long, val token: String, val day: String)
    private val catalogues = linkedMapOf<String,List<Entry>>()
    private val catalogueDir = File(context.noBackupFilesDir,"archive-catalogues")
    private val cachedAt = mutableMapOf<String,Long>()
    private val expiresAt = mutableMapOf<String,Long>()
    private lateinit var dateStrip: LinearLayout
    private lateinit var calendarButton: Button
    private lateinit var zoomBar: LinearLayout
    private lateinit var syncHost: LinearLayout
    private lateinit var cacheStatus: TextView
    private var visibleEntries = emptyList<Entry>()
    private lateinit var dates: Spinner
    private lateinit var clips: Spinner
    private lateinit var track: ArchiveTimelineStrip
    private val dateFormat = java.text.SimpleDateFormat("EEE, dd MMM yyyy",java.util.Locale.getDefault())
    private val timeFormat = java.text.SimpleDateFormat("HH:mm:ss",java.util.Locale.getDefault())
    private val dateKey = java.text.SimpleDateFormat("yyyy-MM-dd",java.util.Locale.ROOT)
    private val remaining = mutableMapOf<String,Int>()
    private val eventProbed = mutableSetOf<String>()
    private val thumbnailProbed=mutableMapOf<String,MutableSet<String>>()
    private val previewQueue=java.util.ArrayDeque<Entry>()
    private var previewBusy=false
    private var pendingGalleryAction:(()->Unit)?=null
    private var autoPreviewView=""
    private val previewFailed=mutableSetOf<String>()
    private lateinit var galleryCancel: Button
    private lateinit var sdPlay: Button
    private lateinit var sdStopPlayback: Button
    private lateinit var sdVideoHost: LinearLayout
    private var sdPlaying=false
    private lateinit var thumbnailProbeButton: Button
    private lateinit var eventProbeButton: Button
    // Foreground gallery only; independent bounded read-only thumbnail allowance.
    private val cameraThumbs=android.util.LruCache<String,android.graphics.Bitmap>(96)
    private val hourPreviewTiles=mutableMapOf<Int,Pair<ImageView,TextView>>()
    private val clipPreviewTiles=mutableMapOf<String,Pair<ImageView,TextView>>()
    private val previewDir=File(context.noBackupFilesDir,"archive-previews")
    private var previewDayRequest=""
    private lateinit var clipGrid: LinearLayout
    private lateinit var folderTitle: TextView
    private lateinit var folderBack: Button
    private val localThumbs=android.util.LruCache<String,android.graphics.Bitmap>(12)
    private val failedThumbs=linkedSetOf<String>()
    private var fallbackBusy=false
    private lateinit var localPreview: ImageView
    private lateinit var detailsButton: Button
    private lateinit var details: LinearLayout
    private var detailsOpen=false
    private lateinit var hourGrid: LinearLayout
    private lateinit var hourDetail: LinearLayout
    private lateinit var hourPreview: ImageView
    private var hourDetailOpen=false
    private lateinit var minuteButton: Button
    private lateinit var previousClip: Button
    private lateinit var nextClip: Button
    private lateinit var sdSection: LinearLayout
    private lateinit var localSection: LinearLayout
    private lateinit var sdTab: Button
    private lateinit var localTab: Button
    private var selectedHour:Int?=null
    private var selectedDay:String?=null
    private var selectedStart:Long?=null
    private var selectedClipKey:String?=null
    private lateinit var galleryScroll:ScrollView
    private var selectedPlaybackTime:Pair<String,Long>?=null
    private var initialSeekMs=0L
    private var galleryCamera=""
    private var engineBlocked=false
    private var sync: ArchiveLocalSync? = null
    private lateinit var syncButton: Button
    private var dateKeys = emptyList<String>()
    private val localMeta = context.getSharedPreferences("archive-local-metadata",Context.MODE_PRIVATE)
    private var operationId = ""
    private var playbackId = ""
    private var selectedFile: File? = null
    private var playing = false
    private var playbackStart = 0L
    private var seekStart = -1L
    private var dialog: AlertDialog? = null
    private var thumbnailDialog: AlertDialog? = null
    private var telegramLab: TelegramCloudLab? = null
    private var pageView: LinearLayout? = null
    private var destination = "home"
    private var rangeHours = 24
    private var dayStartMs = 0L
    private var dayEndMs = 0L
    private var dayRows = emptyList<ArchiveTimelineRow>()
    private lateinit var status: TextView
    private lateinit var cameraPicker: Spinner
    private lateinit var files: Spinner
    private lateinit var index: Button
    private lateinit var download: Button
    private lateinit var stop: Button
    private lateinit var play: Button
    private lateinit var seek: Button
    private lateinit var export: Button
    private lateinit var remove: Button
    private lateinit var video: VideoView

    fun show() {
        if (!dir.isDirectory && !dir.mkdirs()) throw IOException("Archive storage unavailable")
        // Only abandoned partial candidates, never completed clips.
        if (!cameraOperation.get()) dir.listFiles()?.filter { it.isFile && it.name.matches(Regex("sample-[0-9a-f-]{36}\\.part")) }?.forEach { it.delete() }
        val font=archiveFont(context,500)
        val ui=android.view.ContextThemeWrapper(context,android.R.style.Theme_Material_Light)
        val layout = LinearLayout(ui).apply {
            setBackgroundColor(android.graphics.Color.rgb(242,242,247))
            orientation = LinearLayout.VERTICAL
            val pad = (16 * resources.displayMetrics.density).toInt()
            setPadding(pad, pad, pad, pad)
        }
        fun label(text: String) = TextView(ui).apply { this.text = text; typeface=font; textSize=13f; setTextColor(0xff62626c.toInt()); setPadding(0,dp(5),0,dp(5));layout.addView(this) }
        fun button(text: String, action: () -> Unit) = archiveButton(ui,text,action).also{layout.addView(it,LinearLayout.LayoutParams(-1,dp(46)).apply{bottomMargin=dp(5)})}
        fun compactRow(vararg views:View){
            val at=layout.indexOfChild(views.first());views.forEach{layout.removeView(it)}
            val row=LinearLayout(ui).apply{orientation=LinearLayout.HORIZONTAL;gravity=android.view.Gravity.CENTER_VERTICAL}
            for(v in views)row.addView(v,LinearLayout.LayoutParams(0,dp(44),1f).apply{marginEnd=dp(4)})
            layout.addView(row,at)
        }
        if(!timelineMode)label("Read-only camera compatibility. No automatic archiving. One index, then one completed clip. Keep camera WAN disabled during physical testing.")
        cameraPicker = Spinner(ui); layout.addView(cameraPicker)
        if(timelineMode){
            localTab=button("Local"){showGalleryTab(true)}
            sdTab=button("SD card"){showGalleryTab(false)}
            compactRow(localTab,sdTab)
        }
        status=label("Loading registered cameras…")
        status.accessibilityLiveRegion=View.ACCESSIBILITY_LIVE_REGION_POLITE
        if(timelineMode){galleryCancel=button("Cancel camera request"){cancel()};galleryCancel.visibility=View.GONE}
        val sdStart=layout.childCount
        index = button(if(timelineMode)"Refresh SD" else "1 · Retrieve index") {
            if(timelineMode)browseGallery{cameras.getOrNull(cameraPicker.selectedItemPosition)?.let{previewFailed.remove(it.id)};run(false,loadPreviews=true)} else run(false)
        }
        if(timelineMode){
            dates=Spinner(ui);layout.addView(dates);dates.visibility=View.GONE
            dateStrip=LinearLayout(ui).apply{orientation=LinearLayout.HORIZONTAL}
            layout.addView(HorizontalScrollView(ui).apply{isHorizontalScrollBarEnabled=false;addView(dateStrip)})
            calendarButton=button("Calendar") { browseGallery{showCalendar()} }
            compactRow(index,calendarButton)
            cacheStatus=label("Loading camera recordings…")
            syncHost=LinearLayout(ui).apply{orientation=LinearLayout.VERTICAL;visibility=View.GONE};layout.addView(syncHost)
            hourGrid=LinearLayout(ui).apply{orientation=LinearLayout.VERTICAL};layout.addView(hourGrid)
            val hourStart=layout.childCount
            folderBack=button("‹  All hours"){browseGallery{hourDetailOpen=false;refreshClips();scrollGalleryTop();autoGalleryPreviews()}}
            folderTitle=label("")
            folderTitle.textSize=18f
            clipGrid=LinearLayout(ui).apply{orientation=LinearLayout.VERTICAL};layout.addView(clipGrid)
            hourPreview=ImageView(ui).apply{scaleType=ImageView.ScaleType.FIT_CENTER;setBackgroundColor(0xffe5e5ea.toInt());visibility=View.GONE;contentDescription="Selected recording preview"};layout.addView(hourPreview,LinearLayout.LayoutParams(-1,dp(180)))
            sdVideoHost=LinearLayout(ui).apply{orientation=LinearLayout.VERTICAL;visibility=View.GONE};layout.addView(sdVideoHost)
            sdPlay=button("Play selected clip"){playSelectedSD()};sdPlay.visibility=View.GONE
            sdStopPlayback=button("‹  Back to clips"){stopPlayback();resumeGalleryPreviews()};sdStopPlayback.visibility=View.GONE
            previousClip=button("‹"){stepClip(-1)}
            minuteButton=button("Choose time"){chooseMinute()}
            nextClip=button("›"){stepClip(1)}
            compactRow(previousClip,minuteButton,nextClip)
            (previousClip.parent as View).visibility=View.GONE
            previousClip.contentDescription="Previous recording";nextClip.contentDescription="Next recording"
            previousClip.layoutParams=LinearLayout.LayoutParams(dp(44),dp(44))
            nextClip.layoutParams=LinearLayout.LayoutParams(dp(44),dp(44))
            label("Selected hour coverage").visibility=View.GONE
            track=ArchiveTimelineStrip(context){at ->
                val chosen=visibleEntries.firstOrNull{at>=it.start*1000&&at<(it.start+it.duration)*1000}
                if(chosen!=null){
                    val id=cameras.getOrNull(cameraPicker.selectedItemPosition)?.id ?: return@ArchiveTimelineStrip
                    selectedStart=chosen.start;selectedClipKey=thumbKey(id,chosen);selectedPlaybackTime=thumbKey(id,chosen) to at;refreshClips()
                } else status.text="No completed recording at that time."
            };layout.addView(track,LinearLayout.LayoutParams(-1,dp(86)));track.visibility=View.GONE
            val zoom=LinearLayout(ui).apply{orientation=LinearLayout.HORIZONTAL}
            for(hours in listOf(24,6,1))zoom.addView(archiveButton(ui,if(hours==24)"Day" else "${hours}h"){
                if(!busy&&!playing){rangeHours=hours;renderCoverage(track.marker)}
            },LinearLayout.LayoutParams(0,dp(38),1f).apply{marginEnd=dp(3)})
            zoomBar=zoom;layout.addView(zoom);zoom.visibility=View.GONE
            clips=Spinner(ui);layout.addView(clips);clips.visibility=View.GONE
            hourDetail=LinearLayout(ui).apply{orientation=LinearLayout.VERTICAL}
            while(layout.childCount>hourStart){val child=layout.getChildAt(hourStart);layout.removeView(child);hourDetail.addView(child)}
            layout.addView(hourDetail);hourDetail.visibility=View.GONE
        }
        download = button(if(timelineMode)"Save original" else "2 · Download one completed clip") { run(true) }
        stop = button(if(timelineMode)"Cancel" else "Cancel camera operation") { cancel() }
        if(timelineMode){
            compactRow(download,stop)
            thumbnailProbeButton=button("Load preview") { requestThumbnailTest() }
            eventProbeButton=button("Test events · selected hour (RDT 11)") { requestEventTest() }
            for(v in listOf(download.parent as View,thumbnailProbeButton)){layout.removeView(v);hourDetail.addView(v);v.visibility=View.GONE}
        }
        if(timelineMode){
            sdSection=LinearLayout(ui).apply{orientation=LinearLayout.VERTICAL}
            while(layout.childCount>sdStart){val child=layout.getChildAt(sdStart);layout.removeView(child);sdSection.addView(child)}
            layout.addView(sdSection)
        }
        val localStart=layout.childCount
        if(timelineMode){sdSection.removeView(syncHost);layout.addView(syncHost,LinearLayout.LayoutParams(-1,-2))}
        label(if(timelineMode)"Saved on this phone" else "Local original candidates (not a verified archive)")
        files = Spinner(ui); layout.addView(files)
        if(timelineMode){localPreview=ImageView(ui).apply{adjustViewBounds=true;scaleType=ImageView.ScaleType.FIT_CENTER;visibility=View.GONE;contentDescription="Preview of saved recording"};layout.addView(localPreview,LinearLayout.LayoutParams(-1,dp(180)))}
        play = button(if(timelineMode)"Play original" else "Play local candidate") { startPlayback() }
        if(timelineMode){syncButton=button("Sync two cameras") { startSync() };syncButton.visibility=View.GONE}
        seek = button("Seek to middle") {
            if (playing && video.duration > 0) {
                seekStart = SystemClock.elapsedRealtime()
                video.seekTo(video.duration / 2)
                record(JSONObject().put("event","seek-request").put("target","middle"))
            }
        }
        video = VideoView(context).apply {
            visibility = View.GONE
            layout.addView(this, LinearLayout.LayoutParams(-1,(220 * resources.displayMetrics.density).toInt()))
        }
        if(timelineMode){video.setMediaController(MediaController(ui).apply{setAnchorView(video)})}
        if(timelineMode){layout.removeView(video);layout.addView(video,layout.indexOfChild(localPreview)+1,LinearLayout.LayoutParams(-1,dp(220)))}
        video.setOnPreparedListener { player ->
            if (!playing || closed) return@setOnPreparedListener
            player.setOnSeekCompleteListener {
                if(playing&&!closed&&initialSeekMs>0){
                    initialSeekMs=0L;video.start();status.text=if(sdPlaying)"Playing clip ${visibleEntries.sortedBy{it.start}.indexOfFirst{it.start==selectedStart}+1} of ${visibleEntries.size}" else "Playing recording"
                }
                if (seekStart >= 0 && playing && !closed) {
                    record(JSONObject().put("event","seek-complete").put("elapsedMs",SystemClock.elapsedRealtime()-seekStart))
                    seekStart = -1
                }
            }
            record(JSONObject().put("event","playback-prepared").put("prepareMs",SystemClock.elapsedRealtime()-playbackStart)
                .put("durationMs",video.duration).put("width",player.videoWidth).put("height",player.videoHeight))
            seek.isEnabled = video.duration > 0
            if(initialSeekMs>0){
                if(initialSeekMs>=video.duration.toLong()){
                    val attempt=playbackStart
                    video.post{if(playing&&!closed&&playbackStart==attempt){stopPlayback();status.text="Selected time is outside the playable file."}}
                }else{
                    seekStart=SystemClock.elapsedRealtime()
                    val attempt=playbackStart
                    try{
                        player.seekTo(initialSeekMs,MediaPlayer.SEEK_CLOSEST)
                        video.postDelayed({if(playing&&!closed&&playbackStart==attempt&&initialSeekMs>0){stopPlayback();status.text="Seek timed out; recording retained."}},10000)
                    }catch(_:Exception){
                        video.post{if(playing&&!closed&&playbackStart==attempt){stopPlayback();status.text="Could not seek to selected time; recording retained."}}
                    }
                }
            }
        }
        video.setOnInfoListener { _, what, _ ->
            if (playing && !closed && what == MediaPlayer.MEDIA_INFO_VIDEO_RENDERING_START)
                record(JSONObject().put("event","first-video-frame").put("elapsedMs",SystemClock.elapsedRealtime()-playbackStart))
            false
        }
        video.setOnErrorListener { _, what, extra ->
            if (!closed) {
                record(JSONObject().put("event","playback-error").put("code",what).put("extra",extra))
                stopPlayback(); status.text = "Local playback failed; candidate retained."
            }
            true
        }
        video.setOnCompletionListener {
            if (!closed&&playing) {
                record(JSONObject().put("event","playback-complete"))
                val wasSD=sdPlaying
                stopPlayback();status.text="Recording finished."
                if(wasSD)resumeGalleryPreviews()
            }
        }
        val stopPlaybackButton=button("Stop playback") { stopPlayback() }
        if(timelineMode){compactRow(seek,stopPlaybackButton);seek.visibility=View.GONE}
        export = button(if(timelineMode)"Export original" else "Export original to Mi Cam Archives") { exportOriginal() }
        remove = button(if(timelineMode)"Delete phone copy" else "Delete selected LOCAL candidate") {
            val f = selectedFile ?: return@button
            AlertDialog.Builder(context).setMessage("Delete this phone copy only? Nothing on the camera is changed.")
                .setNegativeButton("Keep",null).setPositiveButton("Delete") { _,_ ->
                    if (!busy && !closed && !CapsuleTransferGate.active.get()) { stopPlayback(); val key=localRecordKey(f); if (f.delete()) { if(key!=null){localThumbs.remove(key);failedThumbs.remove(key)};localMeta.edit().remove(f.name).apply(); refreshFiles() } }
                }.show()
        }
        if(timelineMode){
            compactRow(export,remove)
            localSection=LinearLayout(ui).apply{orientation=LinearLayout.VERTICAL}
            while(layout.childCount>localStart){val child=layout.getChildAt(localStart);layout.removeView(child);localSection.addView(child)}
            layout.addView(localSection)
            showGalleryTab(false)
        }
        button("Time Capsule · Telegram backup") {
            browseGallery{
                if(telegramLab==null&&!closed){
                    val lab=TelegramCloudLab(context,cameras.map{it.id to it.name},if(timelineMode) ::fetchCapsuleOriginal else null){
                        telegramLab=null
                        if(!closed){if(busy)cancel();refreshFiles()}
                    }
                    telegramLab=lab;lab.show()
                }
            }
        }
        val reportButton=button(if(timelineMode)"Copy diagnostic report" else "Copy sanitized Archive Lab report") {
            val report = JSONObject().put("schema",1).put("appVersion",BuildConfig.VERSION_NAME).put("events",history())
            context.getSystemService(ClipboardManager::class.java)?.setPrimaryClip(ClipData.newPlainText("Archive Lab report",report.toString(2)))
            Toast.makeText(context,"Archive Lab report copied",Toast.LENGTH_SHORT).show()
        }
        if(timelineMode){
            detailsButton=button("Diagnostics & tests"){detailsOpen=!detailsOpen;updateDetails()}
            details=LinearLayout(ui).apply{orientation=LinearLayout.VERTICAL}
            (eventProbeButton.parent as? LinearLayout)?.removeView(eventProbeButton)
            layout.removeView(reportButton)
            details.addView(eventProbeButton,LinearLayout.LayoutParams(-1,dp(46)))
            details.addView(reportButton,LinearLayout.LayoutParams(-1,dp(46)))
            layout.addView(details)
            updateDetails()
        }
        val scroll = ScrollView(ui).apply { isFillViewport=true;addView(layout) }
        galleryScroll=scroll
        if(timelineMode && pageHost!=null){
            val screen=LinearLayout(ui).apply{orientation=LinearLayout.VERTICAL;setBackgroundColor(0xfff2f2f7.toInt());isClickable=true;isFocusable=true;keepScreenOn=true}
            val header=TextView(ui).apply{text="Recordings";textSize=28f;typeface=archiveFont(context,700);setTextColor(0xff1c1c1e.toInt());gravity=android.view.Gravity.CENTER_VERTICAL;setPadding(dp(16),dp(8),dp(12),dp(6))}
            screen.addView(header,LinearLayout.LayoutParams(-1,dp(55)))
            screen.addView(scroll,LinearLayout.LayoutParams(-1,0,1f))
            val nav=LinearLayout(ui).apply{orientation=LinearLayout.HORIZONTAL;setBackgroundColor(0xffffffff.toInt());setPadding(dp(6),dp(5),dp(6),dp(5))}
            for((title,target) in listOf("Home" to "home","Recordings" to "timeline","Me" to "settings")){
                nav.addView(TextView(ui).apply{
                    text=title;textSize=10f;gravity=android.view.Gravity.CENTER;typeface=archiveFont(context,if(target=="timeline")700 else 500)
                    val color=if(target=="timeline")0xff007aff.toInt() else 0xff74747d.toInt()
                    setTextColor(color);setCompoundDrawablesWithIntrinsicBounds(null,archiveNavIcon(context,target,color),null,null)
                    compoundDrawablePadding=dp(2);setPadding(dp(6),dp(4),dp(6),dp(3))
                    isSelected=target=="timeline";isClickable=true;isFocusable=true
                    setOnClickListener{if(target!="timeline"){destination=target;close()}}
                },LinearLayout.LayoutParams(0,dp(50),1f))
            }
            screen.addView(nav);pageView=screen;pageHost.addView(screen,FrameLayout.LayoutParams(-1,-1));screen.requestFocus()
        }else{
            dialog = AlertDialog.Builder(context,android.R.style.Theme_Material_Light_Dialog_Alert).setTitle(if(timelineMode)"Calendar & Timeline" else "Archive Lab").setView(scroll)
                .setNegativeButton("Close") { _, _ -> close() }.create()
            dialog?.setOnDismissListener { close() };dialog?.show()
            dialog?.window?.addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
        refreshFiles()
        cameraPicker.onItemSelectedListener = object: android.widget.AdapterView.OnItemSelectedListener {
            override fun onNothingSelected(parent: android.widget.AdapterView<*>?) {}
            override fun onItemSelected(parent: android.widget.AdapterView<*>?, view: View?, position: Int, id: Long) {
                if(timelineMode){browseGallery{refreshDates();updateButtons();autoGalleryPreviews()}}
                else{if(cameras.getOrNull(position)?.id!=selectionCamera)selection=null;updateButtons()}
            }
        }
        busy = true; updateButtons()
        worker.execute {
            val result = try {
                val reply = control.request("GET","api/homecam/cameras",timeout=1800)
                if (reply.status != 200) throw IOException("registry")
                val array = JSONArray(reply.body)
                (0 until minOf(array.length(),8)).mapNotNull { i ->
                    val c = array.getJSONObject(i)
                    val id = c.optString("id")
                    if (c.optString("model") == "chuangmi.camera.029b06" && id.matches(Regex("[0-9a-f]{32}")))
                        Camera(id,c.optString("name","Camera").take(80)) else null
                }
            } catch (_: Exception) { emptyList() }
            val cached=if(timelineMode)result.mapNotNull{c->readCatalogue(c.id)?.let{c.id to it}}.toMap() else emptyMap()
            context.runOnUiThread {
                if (!closed) {
                    for((id,pair) in cached){cachedAt[id]=pair.first;catalogues[id]=pair.second}
                    cameras.addAll(result)
                    cameraPicker.adapter = ArrayAdapter(cameraPicker.context,android.R.layout.simple_spinner_dropdown_item,cameras.map { it.name })
                    busy = false
                    status.text = if (cameras.isEmpty()) "No supported registered camera." else if(timelineMode) "Select a camera and date." else "Choose a camera. Retrieve index explicitly."
                    if(timelineMode)refreshDates()
                    updateButtons()
                    if(timelineMode)autoGalleryPreviews()
                }
            }
        }
    }

    private fun dp(value:Int)=(value*context.resources.displayMetrics.density).toInt()
    private fun dayOf(start:Long):String=java.time.Instant.ofEpochSecond(start).atZone(java.time.ZoneId.systemDefault()).toLocalDate().toString()
    private fun readCatalogue(id:String):Pair<Long,List<Entry>>?{
        if(!id.matches(Regex("[0-9a-f]{32}")))return null
        return try{
            val file=File(catalogueDir,id+".json")
            if(file.length() !in 1L..2097152L)return null
            val json=JSONObject(android.util.AtomicFile(file).readFully().toString(Charsets.UTF_8))
            if(json.getInt("schema")!=1)return null
            val rows=json.getJSONArray("entries")
            if(rows.length()>20000)return null
            val list=(0 until rows.length()).map{i->
                val e=rows.getJSONObject(i);val start=e.getLong("start");val duration=e.getLong("duration");val flags=e.getLong("flags")
                require(start in 1577836800L..4294967295L&&duration in 1L..4294967295L&&flags in 0L..4294967295L)
                Entry(start,duration,flags,"",dayOf(start))
            }
            json.getLong("capturedAt") to list
        }catch(_:Exception){null}
    }
    private fun writeCatalogue(id:String,entries:List<Entry>,at:Long){
        require(id.matches(Regex("[0-9a-f]{32}"))&&entries.size<=20000)
        if(!catalogueDir.isDirectory&&!catalogueDir.mkdirs())throw IOException("Catalogue cache unavailable")
        val data=archiveCatalogueCache(entries.map{Triple(it.start,it.duration,it.flags)},at).toString().toByteArray(Charsets.UTF_8)
        require(data.size<=2097152)
        val file=android.util.AtomicFile(File(catalogueDir,id+".json"))
        val stream=file.startWrite()
        try{stream.write(data);file.finishWrite(stream)}catch(e:Exception){file.failWrite(stream);throw e}
    }
    private fun showGalleryTab(local:Boolean){
        if(!timelineMode||!::sdSection.isInitialized||!::localSection.isInitialized)return
        browseGallery{
            sdSection.visibility=if(local)View.GONE else View.VISIBLE
            localSection.visibility=if(local)View.VISIBLE else View.GONE
            localTab.isSelected=local;sdTab.isSelected=!local
            updateDetails()
            if(local){autoPreviewView="";refreshLocalPreview()} else{refreshClips();autoGalleryPreviews()}
        }
    }
    private fun refreshDates(){
        if(!timelineMode||!::dates.isInitialized)return
        val id=cameras.getOrNull(cameraPicker.selectedItemPosition)?.id ?: ""
        if(galleryCamera!=id){galleryCamera=id;selectedDay=null;selectedHour=null;selectedStart=null;selectedClipKey=null;selectedPlaybackTime=null;hourDetailOpen=false}
        dateKeys=catalogues[id].orEmpty().map{it.day}.distinct().sortedDescending()
        if(selectedDay==null||dateKeys.none{it==selectedDay}){selectedDay=dateKeys.firstOrNull();selectedHour=null;selectedStart=null;selectedClipKey=null;hourDetailOpen=false}
        dates.visibility=View.GONE
        refreshClips()
    }
    private fun refreshClips(){
        if(!timelineMode||!::clips.isInitialized)return
        val id=cameras.getOrNull(cameraPicker.selectedItemPosition)?.id ?: ""
        val day=selectedDay
        val zone=java.time.ZoneId.systemDefault()
        val dayEntries=catalogues[id].orEmpty().filter{it.day==day}
        val hours=archiveHourGroups(dayEntries.map{it.start},zone)
        if(selectedHour==null||hours.keys.none{it==selectedHour}){selectedHour=hours.keys.firstOrNull();selectedStart=null;selectedClipKey=null}
        visibleEntries=dayEntries.filter{archiveHour(it.start,zone)==selectedHour}.sortedByDescending{it.start}
        val chosen=visibleEntries.firstOrNull{thumbKey(id,it)==selectedClipKey}
            ?:visibleEntries.firstOrNull{it.start==selectedStart}
            ?:visibleEntries.minByOrNull{it.start}
        selectedStart=chosen?.start;selectedClipKey=chosen?.let{thumbKey(id,it)}
        if(chosen==null||selectedPlaybackTime?.first!=thumbKey(id,chosen))selectedPlaybackTime=null
        selection=chosen?.token?.takeIf{it.isNotEmpty()}
        selectionCamera=id
        clips.visibility=View.GONE
        calendarButton.text=day?.let{java.time.LocalDate.parse(it).format(java.time.format.DateTimeFormatter.ofPattern("EEE, d MMM",java.util.Locale.getDefault()))} ?: "Calendar"
        dateStrip.removeAllViews()
        day?.let{java.time.LocalDate.parse(it)}?.let{center->
            for(delta in -3L..3L){
                val date=center.plusDays(delta);val key=date.toString()
                val b=archiveButton(dateStrip.context,date.dayOfWeek.getDisplayName(java.time.format.TextStyle.SHORT,java.util.Locale.getDefault())+"\n"+date.dayOfMonth){
                    if(key in dateKeys)browseGallery{if(cameras.getOrNull(cameraPicker.selectedItemPosition)?.id==id){selectedDay=key;selectedHour=null;selectedStart=null;selectedClipKey=null;selectedPlaybackTime=null;hourDetailOpen=false;refreshClips();autoGalleryPreviews()}}
                }.apply{isEnabled=key in dateKeys;isSelected=key==day}
                dateStrip.addView(b,LinearLayout.LayoutParams(dp(44),dp(42)).apply{marginEnd=dp(3)})
            }
        }
        loadDayPreviews(id,day,dayEntries)
        hourGrid.removeAllViews();hourPreviewTiles.clear()
        if(hours.isEmpty()){
            hourGrid.addView(TextView(hourGrid.context).apply{text="Loading recordings or unavailable. Refresh SD if needed.";setTextColor(0xff62626c.toInt())})
        }else for(group in hours.entries.chunked(3)){
            val row=LinearLayout(hourGrid.context).apply{orientation=LinearLayout.HORIZONTAL}
            for((hour,starts) in group){
                val candidates=dayEntries.filter{archiveHour(it.start,zone)==hour}.sortedByDescending{it.start}
                val representative=candidates.firstOrNull{cameraThumbs.get(thumbKey(id,it))!=null}
                    ?:candidates.firstOrNull{localThumbs.get(thumbKey(id,it))!=null}
                    ?:candidates.firstOrNull()
                val key=representative?.let{thumbKey(id,it)}
                val bitmap=key?.let{cameraThumbs.get(it) ?: localThumbs.get(it)}
                val label=String.format(java.util.Locale.ROOT,"%02d:00 · %d clips",hour,starts.size)
                val tile=LinearLayout(hourGrid.context).apply{
                    orientation=LinearLayout.VERTICAL;isClickable=true;isFocusable=true
                    background=android.graphics.drawable.GradientDrawable().apply{cornerRadius=dp(8).toFloat();setColor(0xffe9e9ef.toInt());setStroke(dp(if(hour==selectedHour)2 else 1).coerceAtLeast(1),if(hour==selectedHour)0xff007aff.toInt() else 0xffe5e5ea.toInt())}
                    setPadding(dp(3),dp(3),dp(3),dp(3))
                    contentDescription=label+if(bitmap!=null)", preview at "+timeFormat.format(java.util.Date(representative!!.start*1000)) else ", no preview"
                    setOnClickListener{browseGallery{if(cameras.getOrNull(cameraPicker.selectedItemPosition)?.id==id){selectedHour=hour;selectedStart=candidates.minOfOrNull{it.start};selectedClipKey=null;selectedPlaybackTime=null;hourDetailOpen=true;refreshClips();scrollGalleryTop();autoGalleryPreviews()}}}
                }
                val image=ImageView(hourGrid.context).apply{
                    setBackgroundColor(0xfff2f2f7.toInt());scaleType=if(bitmap!=null)ImageView.ScaleType.CENTER_CROP else ImageView.ScaleType.CENTER_INSIDE
                    if(bitmap!=null)setImageBitmap(bitmap) else setImageResource(android.R.drawable.ic_media_play)
                    importantForAccessibility=View.IMPORTANT_FOR_ACCESSIBILITY_NO
                }
                tile.addView(image,LinearLayout.LayoutParams(-1,dp(64)))
                tile.addView(TextView(hourGrid.context).apply{text=label;textSize=12f;setTextColor(0xff1c1c1e.toInt());gravity=android.view.Gravity.CENTER},LinearLayout.LayoutParams(-1,dp(24)))
                val subtitle=TextView(hourGrid.context).apply{text=if(bitmap!=null)timeFormat.format(java.util.Date(representative!!.start*1000)) else "No preview";textSize=10f;setTextColor(0xff62626c.toInt());gravity=android.view.Gravity.CENTER}
                tile.addView(subtitle,LinearLayout.LayoutParams(-1,dp(18)))
                if(bitmap==null)hourPreviewTiles[hour]=image to subtitle
                row.addView(tile,LinearLayout.LayoutParams(0,dp(116),1f).apply{setMargins(dp(2),dp(2),dp(2),dp(2))})
            }
            repeat(3-group.size){row.addView(View(hourGrid.context),LinearLayout.LayoutParams(0,dp(116),1f))}
            hourGrid.addView(row)
        }
        if(chosen==null)hourDetailOpen=false
        hourGrid.visibility=if(hourDetailOpen)View.GONE else View.VISIBLE
        hourDetail.visibility=if(hourDetailOpen&&chosen!=null)View.VISIBLE else View.GONE
        hourPreview.visibility=View.GONE
        folderTitle.text=String.format(java.util.Locale.ROOT,"%s · %02d:00 · %d clips",day ?: "",selectedHour ?: 0,visibleEntries.size)
        calendarButton.visibility=if(hourDetailOpen)View.GONE else View.VISIBLE
        (dateStrip.parent as View).visibility=if(hourDetailOpen)View.GONE else View.VISIBLE
        renderMinuteGrid(id)
        clipGrid.visibility=if(hourDetailOpen&&!sdPlaying)View.VISIBLE else View.GONE
        folderBack.visibility=if(sdPlaying)View.GONE else View.VISIBLE
        minuteButton.text=chosen?.let{"Time  "+timeFormat.format(java.util.Date(selectedPlaybackTime?.second ?: it.start*1000))+"  ·  "+it.duration+"s"} ?: "Choose time"
        updatePreviewProgress(id)
        val date=day?.let{java.time.LocalDate.parse(it)}
        if(date!=null&&selectedHour!=null){
            val start=date.atTime(selectedHour!!,0).atZone(zone).toInstant().toEpochMilli()
            dayStartMs=start;dayEndMs=start+3600000L
            dayRows=listOf(ArchiveTimelineRow("Selected",true,visibleEntries.map{it.start*1000 to (it.start+it.duration)*1000}))
            rangeHours=1
            renderCoverage(selectedPlaybackTime?.second ?: chosen?.start?.times(1000) ?: -1L)
        }else{dayStartMs=0;dayEndMs=0;dayRows=emptyList();renderCoverage(-1)}
        updateButtons()
        if(hourDetailOpen&&chosen!=null && ::sdSection.isInitialized && sdSection.visibility==View.VISIBLE && !busy && !playing && cameraThumbs.get(thumbKey(id,chosen))==null && localThumbs.get(thumbKey(id,chosen))==null){
            localFiles().firstOrNull{localRecordKey(it)==thumbKey(id,chosen)}?.let{requestLocalThumbnail(it)}
        }
    }
    private fun updatePreviewProgress(id:String){
        if(!::cacheStatus.isInitialized)return
        val entries=catalogues[id].orEmpty().filter{it.day==selectedDay}
        val zone=java.time.ZoneId.systemDefault()
        fun has(entry:Entry)=cameraThumbs.get(thumbKey(id,entry))!=null||localThumbs.get(thumbKey(id,entry))!=null
        val hours=entries.groupBy{archiveHour(it.start,zone)}
        val progress=if(hourDetailOpen)" · ${visibleEntries.count(::has)}/${visibleEntries.size} clip previews"
            else if(hours.isNotEmpty())" · ${hours.values.count{group->group.any(::has)}}/${hours.size} hour previews" else ""
        cacheStatus.text=when{
            engineBlocked->"Engine recovery required. Stop engine and reopen."
            cachedAt[id]==null->"No recordings loaded"
            (expiresAt[id] ?: 0)>SystemClock.elapsedRealtime()->"SD recordings available"
            else->"Saved recording dates"
        }+progress
    }
    private fun showGalleryPreview(id:String,entry:Entry,bitmap:android.graphics.Bitmap){
        if(closed||cameras.getOrNull(cameraPicker.selectedItemPosition)?.id!=id||entry.day!=selectedDay)return
        val key=thumbKey(id,entry)
        clipPreviewTiles.remove(key)?.let{(image,subtitle)->
            image.scaleType=ImageView.ScaleType.CENTER_CROP;image.setImageBitmap(bitmap)
            if(subtitle.text!="Saved")subtitle.text="SD card"
        }
        val hour=archiveHour(entry.start,java.time.ZoneId.systemDefault())
        hourPreviewTiles.remove(hour)?.let{(image,subtitle)->
            image.scaleType=ImageView.ScaleType.CENTER_CROP;image.setImageBitmap(bitmap)
            subtitle.text=timeFormat.format(java.util.Date(entry.start*1000))
            (image.parent as? View)?.contentDescription="Hour $hour, preview at "+subtitle.text
        }
        updatePreviewProgress(id)
    }
    private fun resumeGalleryPreviews(){
        if(closed||busy||playing||!timelineMode)return
        autoPreviewView="";autoGalleryPreviews()
    }
    private fun scrollGalleryTop(){if(::galleryScroll.isInitialized)galleryScroll.post{if(!closed)galleryScroll.scrollTo(0,0)}}
    private fun renderMinuteGrid(id:String){
        clipGrid.removeAllViews();clipPreviewTiles.clear()
        if(!hourDetailOpen||sdPlaying)return
        val saved=localFiles().mapNotNull(::localRecordKey).toSet()
        val zone=java.time.ZoneId.systemDefault()
        for(group in visibleEntries.sortedBy{it.start}.chunked(3)){
            val row=LinearLayout(clipGrid.context).apply{orientation=LinearLayout.HORIZONTAL}
            for(entry in group){
                val key=thumbKey(id,entry)
                val bitmap=cameraThumbs.get(key) ?: localThumbs.get(key)
                val label=archiveClipLabel(entry.start,entry.duration,zone)
                val tile=LinearLayout(clipGrid.context).apply{
                    orientation=LinearLayout.VERTICAL;isClickable=true;isFocusable=true
                    background=android.graphics.drawable.GradientDrawable().apply{cornerRadius=dp(8).toFloat();setColor(0xffffffff.toInt())}
                    setPadding(dp(3),dp(3),dp(3),dp(3))
                    contentDescription=label+if(key in saved)", saved locally" else ", SD recording"
                    setOnClickListener{
                        browseGallery{
                            if(hourDetailOpen&&cameras.getOrNull(cameraPicker.selectedItemPosition)?.id==id){
                                selectedStart=entry.start;selectedClipKey=key;selectedPlaybackTime=null
                                refreshClips()
                                if(selectedClipKey==key)playSelectedSD()
                                else status.text="Recording changed. Select it again."
                            }
                        }
                    }
                }
                val image=ImageView(clipGrid.context).apply{
                    setBackgroundColor(0xffe9e9ef.toInt())
                    scaleType=if(bitmap!=null)ImageView.ScaleType.CENTER_CROP else ImageView.ScaleType.CENTER_INSIDE
                    if(bitmap!=null)setImageBitmap(bitmap) else setImageResource(android.R.drawable.ic_media_play)
                    importantForAccessibility=View.IMPORTANT_FOR_ACCESSIBILITY_NO
                }
                tile.addView(image,LinearLayout.LayoutParams(-1,dp(70)))
                tile.addView(TextView(clipGrid.context).apply{
                    text=label;textSize=11f;setMaxLines(2);setTextColor(0xff1c1c1e.toInt());gravity=android.view.Gravity.CENTER
                },LinearLayout.LayoutParams(-1,dp(25)))
                val subtitle=TextView(clipGrid.context).apply{
                    text=if(key in saved)"Saved" else if(bitmap!=null)"SD card" else "No preview"
                    textSize=10f;setTextColor(0xff62626c.toInt());gravity=android.view.Gravity.CENTER
                }
                tile.addView(subtitle,LinearLayout.LayoutParams(-1,dp(18)))
                if(bitmap==null)clipPreviewTiles[key]=image to subtitle
                row.addView(tile,LinearLayout.LayoutParams(0,dp(122),1f).apply{setMargins(dp(2),dp(3),dp(2),dp(3))})
            }
            repeat(3-group.size){row.addView(View(clipGrid.context),LinearLayout.LayoutParams(0,dp(122),1f))}
            clipGrid.addView(row)
        }
    }
    private fun stepClip(direction:Int){
        if(busy||playing)return
        val ordered=visibleEntries.sortedBy{it.start}
        val at=ordered.indexOfFirst{it.start==selectedStart}
        val next=ordered.getOrNull(at+direction) ?: return
        selectedStart=next.start;selectedClipKey=cameras.getOrNull(cameraPicker.selectedItemPosition)?.id?.let{thumbKey(it,next)};selectedPlaybackTime=null;refreshClips()
    }
    private fun chooseMinute(){
        if(busy||playing||visibleEntries.isEmpty())return
        val zone=java.time.ZoneId.systemDefault()
        val current=java.time.Instant.ofEpochMilli(selectedPlaybackTime?.second ?: (selectedStart ?: visibleEntries.first().start)*1000).atZone(zone)
        android.app.TimePickerDialog(context,{_,hour,minute->
            val date=selectedDay?.let{java.time.LocalDate.parse(it)}
            val id=cameras.getOrNull(cameraPicker.selectedItemPosition)?.id
            if(date!=null&&id!=null){
                val target=date.atTime(hour,minute).atZone(zone).toEpochSecond()
                val candidates=catalogues[id].orEmpty().filter{it.day==selectedDay}
                val chosen=candidates.filter{archivePlaybackOffsetMs(it.start,it.duration,target*1000)!=null}.maxByOrNull{it.start}
                if(chosen==null)status.text="No completed recording at that time." else{
                    selectedHour=archiveHour(chosen.start,zone);selectedStart=chosen.start;selectedClipKey=thumbKey(id,chosen)
                    selectedPlaybackTime=thumbKey(id,chosen) to (target*1000);refreshClips()
                }
            }
        },current.hour,current.minute,true).show()
    }
    private fun eventToken(id:String):String?{
        if(selectedHour==null)return null
        return catalogues[id].orEmpty().firstOrNull{it.day==selectedDay&&archiveHour(it.start,java.time.ZoneId.systemDefault())==selectedHour&&it.token.isNotEmpty()}?.token
    }
    private fun updateDetails(){
        if(!::details.isInitialized)return
        details.visibility=if(detailsOpen)View.VISIBLE else View.GONE
        detailsButton.text=if(detailsOpen)"Hide diagnostics & tests" else "Diagnostics & tests"
        if(::eventProbeButton.isInitialized)eventProbeButton.visibility=if(::sdSection.isInitialized&&sdSection.visibility==View.VISIBLE)View.VISIBLE else View.GONE
    }
    private fun thumbKey(camera:String,entry:Entry)=archiveThumbnailKey(camera,entry.start,entry.duration,entry.flags)
    private fun localRecordKey(file:File):String?{
        val meta=metadata(file)
        if(!meta.optString("sha256").matches(Regex("[0-9a-f]{64}")))return null
        return archiveThumbnailKey(meta.optString("camera"),meta.optLong("start",-1),meta.optLong("duration",-1),meta.optLong("flags",-1)).takeIf{it.isNotEmpty()}
    }
    private fun refreshLocalPreview(){
        if(!timelineMode||!::localPreview.isInitialized||!::localSection.isInitialized)return
        val f=selectedFile
        val key=f?.let{localRecordKey(it)}
        val bitmap=key?.let{cameraThumbs.get(it) ?: localThumbs.get(it)}
        localPreview.setImageBitmap(bitmap)
        localPreview.visibility=if(bitmap!=null&&!playing)View.VISIBLE else View.GONE
        if(f!=null&&bitmap==null&&localSection.visibility==View.VISIBLE)requestLocalThumbnail(f)
    }
    private fun requestLocalThumbnail(file:File){
        if(closed||busy||playing||fallbackBusy)return
        val key=localRecordKey(file) ?: return
        if(cameraThumbs.get(key)!=null||localThumbs.get(key)!=null||key in failedThumbs)return
        val hash=metadata(file).optString("sha256")
        fallbackBusy=true
        worker.execute{
            val bitmap=archiveOpeningFrame(file,hash)
            context.runOnUiThread{
                fallbackBusy=false
                if(closed||!file.isFile||localRecordKey(file)!=key){bitmap?.recycle();return@runOnUiThread}
                if(bitmap!=null)localThumbs.put(key,bitmap)
                else{if(failedThumbs.size>=48)failedThumbs.remove(failedThumbs.first());failedThumbs.add(key)}
                if(!busy&&!playing){refreshLocalPreview();if(sdSection.visibility==View.VISIBLE)refreshClips()}
            }
        }
    }
    private fun loadDayPreviews(id:String,day:String?,entries:List<Entry>){
        if(closed||day==null||id.isEmpty())return
        val hour=selectedHour.takeIf{hourDetailOpen}
        val request="$id:$day:${hour ?: -1}"
        if(previewDayRequest==request)return
        previewDayRequest=request
        worker.execute{
            val zone=java.time.ZoneId.systemDefault()
            val decoded=if(hour!=null){
                entries.filter{archiveHour(it.start,zone)==hour}.sortedBy{it.start}.asSequence().mapNotNull{entry->
                    val key=thumbKey(id,entry)
                    readArchivePreview(previewDir,key)?.let{key to it}
                }.take(72).toList()
            }else entries.groupBy{archiveHour(it.start,zone)}.values.take(24).mapNotNull{group->
                group.sortedByDescending{it.start}.firstNotNullOfOrNull{entry->
                    val key=thumbKey(id,entry)
                    readArchivePreview(previewDir,key)?.let{key to it}
                }
            }
            context.runOnUiThread{
                if(closed||previewDayRequest!=request){decoded.forEach{it.second.recycle()};return@runOnUiThread}
                val byKey=entries.associateBy{thumbKey(id,it)}
                decoded.forEach{(key,bitmap)->
                    cameraThumbs.put(key,bitmap)
                    if(!playing&&pendingGalleryAction==null)byKey[key]?.let{showGalleryPreview(id,it,bitmap)}
                }
            }
        }
    }
    private fun playSelectedSD(){
        if(closed||busy||playing||!timelineMode)return
        val id=cameras.getOrNull(cameraPicker.selectedItemPosition)?.id ?: return
        val entry=visibleEntries.firstOrNull{thumbKey(id,it)==selectedClipKey} ?: return
        val key=thumbKey(id,entry)
        if(key.isEmpty())return
        hourDetailOpen=true
        localFiles().firstOrNull{localRecordKey(it)==key}?.let{startPlayback(it,true);return}
        if(engineBlocked){status.text="Engine recovery required before reading the camera.";return}
        if((expiresAt[id] ?: 0)<=SystemClock.elapsedRealtime()||(remaining[id] ?: 0)<=0||selection.isNullOrEmpty()){
            // One user-initiated catalogue refresh, then only the exact selected recording.
            run(false,playKey=key)
        }else run(true,playKey=key)
    }
    /** User navigation takes precedence at the next confirmed operation boundary. */
    private fun browseGallery(action:()->Unit){
        if(closed||playing)return
        if(previewBusy){
            previewQueue.clear();pendingGalleryAction=action
            status.text="Finishing current preview…"
        }else if(!busy)action()
    }
    private fun autoGalleryPreviews(){
        if(closed||busy||playing||engineBlocked||telegramLab!=null||!timelineMode||sdSection.visibility!=View.VISIBLE)return
        val camera=cameras.getOrNull(cameraPicker.selectedItemPosition) ?: return
        val view="${camera.id}:${selectedDay ?: ""}:${if(hourDetailOpen)selectedHour else -1}"
        if(autoPreviewView==view||camera.id in previewFailed)return
        autoPreviewView=view
        // At most one catalogue request for this foreground navigation, never refresh from a failed queue.
        val missing=galleryPreviewCandidates(camera,false).size
        val remainingPreviews=(THUMBNAIL_ATTEMPTS-thumbnailProbed[camera.id].orEmpty().size).coerceAtLeast(0)
        if((expiresAt[camera.id] ?: 0)<=SystemClock.elapsedRealtime()||missing>remainingPreviews)
            run(false,loadPreviews=true)
        else queueGalleryPreviews(camera)
    }
    private fun queueGalleryPreviews(camera:Camera){
        previewQueue.clear()
        if(closed||busy||playing||engineBlocked||sdSection.visibility!=View.VISIBLE||camera.id in previewFailed)return
        val limit=(THUMBNAIL_ATTEMPTS-thumbnailProbed[camera.id].orEmpty().size).coerceAtLeast(0)
        val candidates=galleryPreviewCandidates(camera,true).take(limit)
        previewQueue.addAll(candidates)
        if(previewQueue.isEmpty()){status.text="No additional previews available in this catalogue.";return}
        nextGalleryPreview(camera)
    }
    private fun galleryPreviewCandidates(camera:Camera,requireToken:Boolean):List<Entry>{
        val entries=catalogues[camera.id].orEmpty().filter{it.day==selectedDay}
        val zone=java.time.ZoneId.systemDefault()
        val attempted=thumbnailProbed[camera.id].orEmpty()
        fun cached(entry:Entry):Boolean {
            val key=thumbKey(camera.id,entry)
            return cameraThumbs.get(key)!=null||localThumbs.get(key)!=null||archivePreviewFile(previewDir,key)?.isFile==true
        }
        fun eligible(entry:Entry)=!cached(entry)&&(!requireToken||(entry.token.isNotEmpty()&&entry.token !in attempted))
        val grouped=entries.groupBy{archiveHour(it.start,zone)}
        return if(hourDetailOpen)grouped[selectedHour].orEmpty().filter(::eligible).sortedBy{it.start}
        else grouped.keys.sortedDescending().mapNotNull{hour->
            val group=grouped[hour].orEmpty()
            if(group.any(::cached))null else group.filter(::eligible).maxByOrNull{it.start}
        }
    }
    private fun nextGalleryPreview(camera:Camera){
        if(closed||busy||playing||engineBlocked||sdSection.visibility!=View.VISIBLE||cameras.getOrNull(cameraPicker.selectedItemPosition)?.id!=camera.id){previewQueue.clear();return}
        val entry=previewQueue.pollFirst() ?: run{status.text="Preview batch complete.";return}
        if(entry.token.isEmpty()||!catalogues[camera.id].orEmpty().contains(entry)||(expiresAt[camera.id] ?: 0)<=SystemClock.elapsedRealtime()){previewQueue.clear();status.text="Preview catalogue expired. Refresh SD to continue.";return}
        run(false,thumbnailProbe=true,previewEntry=entry)
    }
    private fun requestThumbnailTest(){
        val id=cameras.getOrNull(cameraPicker.selectedItemPosition)?.id ?: return
        val entry=visibleEntries.firstOrNull{thumbKey(id,it)==selectedClipKey} ?: return
        if(cameraThumbs.get(thumbKey(id,entry))!=null){status.text="Camera preview available.";return}
        if(engineBlocked){status.text="Engine recovery required. Copy report.";return}
        val attempted=thumbnailProbed[id].orEmpty()
        if(attempted.size>=THUMBNAIL_ATTEMPTS||entry.token in attempted){status.text="Refresh SD to load another preview.";return}
        if((expiresAt[id] ?: 0)<=SystemClock.elapsedRealtime()||entry.token.isEmpty()){status.text="Refresh SD to load previews.";return}
        previewQueue.clear()
        run(false,thumbnailProbe=true,previewEntry=entry)
    }
    private fun requestEventTest(){
        val id=cameras.getOrNull(cameraPicker.selectedItemPosition)?.id ?: return
        if(engineBlocked){status.text="Stop the engine, reopen app, then refresh SD.";return}
        if((expiresAt[id] ?: 0)<=SystemClock.elapsedRealtime()||eventToken(id)==null){
            status.text="Refresh SD first. Your selected date and hour will be kept if still available."
            return
        }
        if(id in eventProbed){status.text="Already tested this catalogue. Copy report; do not repeat.";return}
        val hour=selectedHour ?: return
        AlertDialog.Builder(context).setTitle("Test events · "+String.format(java.util.Locale.ROOT,"%02d:00",hour))
            .setMessage("One experimental read-only RDT 11 request for this recorded hour (IST). No retries.")
            .setNegativeButton("Cancel",null).setPositiveButton("Test once"){_,_->run(false,true)}.show()
    }
    private fun renderCoverage(marker:Long){
        if(!::track.isInitialized)return
        track.visibility=View.GONE
        if(::zoomBar.isInitialized)zoomBar.visibility=View.GONE
        val window=archiveCoverageWindow(dayStartMs,dayEndMs,marker,rangeHours)
        track.update(window.first,window.second,dayRows,marker)
    }
    private fun showCalendar(){
        if(busy||playing||dateKeys.isEmpty())return
        val date=java.time.LocalDate.parse(selectedDay ?: dateKeys.first())
        val picker=android.app.DatePickerDialog(context,{_,y,m,d ->
            val key=java.time.LocalDate.of(y,m+1,d).toString()
            val i=dateKeys.indexOf(key)
            if(i>=0){selectedDay=key;selectedHour=null;selectedStart=null;selectedClipKey=null;selectedPlaybackTime=null;hourDetailOpen=false;refreshClips();autoGalleryPreviews()} else status.text="No completed catalogue recording on this date."
        },date.year,date.monthValue-1,date.dayOfMonth)
        val zone=java.time.ZoneId.systemDefault()
        picker.datePicker.minDate=java.time.LocalDate.parse(dateKeys.minOrNull()!!).atStartOfDay(zone).toInstant().toEpochMilli()
        picker.datePicker.maxDate=java.time.LocalDate.parse(dateKeys.maxOrNull()!!).atStartOfDay(zone).toInstant().toEpochMilli()
        picker.show()
    }
    private fun metadata(file:File):JSONObject=try{JSONObject(localMeta.getString(file.name,"{}") ?: "{}")}catch(_:Exception){JSONObject()}
    private fun syncSource(file:File):ArchiveSyncSource?{
        val m=metadata(file)
        val id=m.optString("camera")
        val start=m.optLong("start",-1)
        val duration=m.optLong("duration",-1)
        if(!id.matches(Regex("[0-9a-f]{32}"))||start<1577836800||duration<=0||!file.isFile)return null
        return ArchiveSyncSource(file,id,start*1000,duration*1000,m.optInt("slot"),m.optString("operationId"))
    }
    private fun peer(first:ArchiveSyncSource):ArchiveSyncSource?=localFiles().asSequence().mapNotNull(::syncSource)
        .filter{it.camera!=first.camera&&archiveOverlap(first.start,first.duration,it.start,it.duration)!=null}
        .maxByOrNull{ val range=archiveOverlap(first.start,first.duration,it.start,it.duration)!!;range.second-range.first }
    @UnstableApi
    private fun startSync(){
        if(busy||playing||closed)return
        val a=selectedFile?.let(::syncSource) ?: return
        val b=peer(a) ?: return
        val id=UUID.randomUUID().toString()
        playing=true;updateButtons()
        val player=ArchiveLocalSync(context,a,b,id,{record(it)},syncHost) {
            sync=null;playing=false
            if(!closed){status.text="Synchronized local playback stopped.";updateButtons()}
        }
        sync=player
        try{player.show()}catch(_:Exception){player.close()}
    }
    private fun updateButtons() {
        if (closed || !::index.isInitialized) return
        val camera = cameras.getOrNull(cameraPicker.selectedItemPosition)
        cameraPicker.isEnabled = (!busy||previewBusy) && !playing
        files.isEnabled = !busy && !playing
        if(timelineMode && ::dates.isInitialized){dates.isEnabled=!busy&&!playing&&dateKeys.isNotEmpty();clips.isEnabled=!busy&&!playing&&visibleEntries.isNotEmpty();track.isEnabled=!busy&&!playing}
        index.isEnabled = !busy && !playing && camera != null && !engineBlocked
        if(timelineMode)index.text="Refresh SD"
        if(timelineMode&&::minuteButton.isInitialized){
            minuteButton.isEnabled=!busy&&!playing&&visibleEntries.isNotEmpty()
            val ordered=visibleEntries.sortedBy{it.start};val at=ordered.indexOfFirst{it.start==selectedStart}
            previousClip.isEnabled=!busy&&!playing&&at>0
            nextClip.isEnabled=!busy&&!playing&&at>=0&&at<ordered.lastIndex
        }
        if(timelineMode&&::localTab.isInitialized){localTab.isEnabled=(!busy||previewBusy)&&!playing;sdTab.isEnabled=(!busy||previewBusy)&&!playing}
        download.isEnabled = !busy && !playing && !engineBlocked && camera != null && camera.id == selectionCamera && selection != null && (!timelineMode || ((remaining[camera.id] ?: 0)>0&&(expiresAt[camera.id] ?: 0)>SystemClock.elapsedRealtime()))
        if(timelineMode&&::sdPlay.isInitialized){
            val entry=visibleEntries.firstOrNull{it.start==selectedStart}
            val key=if(camera!=null&&entry!=null)thumbKey(camera.id,entry) else ""
            val saved=key.isNotEmpty()&&localFiles().any{localRecordKey(it)==key}
            sdPlay.isEnabled=!busy&&!playing&&entry!=null&&(saved||!engineBlocked)
            sdPlay.text="Play selected clip"
            sdPlay.visibility=View.GONE
            sdStopPlayback.visibility=if(sdPlaying)View.VISIBLE else View.GONE
        }
        if(timelineMode&&::thumbnailProbeButton.isInitialized){
            val entry=visibleEntries.firstOrNull{it.start==selectedStart}
            val attempted=camera?.let{thumbnailProbed[it.id]}.orEmpty()
            val cached=camera!=null&&entry!=null&&cameraThumbs.get(thumbKey(camera.id,entry))!=null
            thumbnailProbeButton.isEnabled=!busy&&!playing&&camera!=null&&entry!=null&&!cached&&!engineBlocked&&entry.token.isNotEmpty()&&entry.token !in attempted&&attempted.size<THUMBNAIL_ATTEMPTS&&(expiresAt[camera.id] ?: 0)>SystemClock.elapsedRealtime()
            thumbnailProbeButton.text=if(cached)"Preview available" else "Load preview"
            thumbnailProbeButton.visibility=View.GONE
        }
        if(timelineMode&&::eventProbeButton.isInitialized){eventProbeButton.isEnabled=!busy&&!playing&&camera!=null&&selectedHour!=null;eventProbeButton.text=when{engineBlocked->"Events · engine recovery required";camera==null->"Test events";camera.id in eventProbed->"Events tested · copy report";(expiresAt[camera.id] ?: 0)<=SystemClock.elapsedRealtime()||eventToken(camera.id)==null->"Events · refresh SD first";else->"Test events · selected hour (RDT 11)"}}
        if(timelineMode&&::calendarButton.isInitialized)calendarButton.isEnabled=(!busy||previewBusy)&&!playing&&dateKeys.isNotEmpty()
        if(timelineMode&&::zoomBar.isInitialized)for(i in 0 until zoomBar.childCount)zoomBar.getChildAt(i).isEnabled=!busy&&!playing
        if(timelineMode&&::dateStrip.isInitialized)for(i in 0 until dateStrip.childCount)dateStrip.getChildAt(i).isClickable=(!busy||previewBusy)&&!playing
        if(timelineMode&&::syncButton.isInitialized)syncButton.isEnabled=!busy&&!playing&&selectedFile?.let(::syncSource)?.let(::peer)!=null
        stop.isEnabled = busy && socket != null
        if(timelineMode&&::galleryCancel.isInitialized){galleryCancel.isEnabled=stop.isEnabled;galleryCancel.visibility=if(busy)View.VISIBLE else View.GONE}
        play.isEnabled = !busy && !playing && selectedFile != null
        seek.isEnabled = playing && video.duration > 0
        export.isEnabled = !busy && !playing && selectedFile != null && Build.VERSION.SDK_INT >= 29
        remove.isEnabled = !busy && !playing && selectedFile != null
    }
    private fun localFiles(): List<File> = dir.listFiles()?.filter { it.isFile && it.name.matches(Regex("sample-[0-9a-f-]{36}\\.mp4")) }
        ?.sortedByDescending { it.lastModified() } ?: emptyList()
    private fun refreshFiles() {
        val list = localFiles()
        selectedFile = list.firstOrNull()
        files.adapter = ArrayAdapter(cameraPicker.context,android.R.layout.simple_spinner_dropdown_item,list.mapIndexed { i,f ->
            val meta=try{JSONObject(localMeta.getString(f.name,"{}") ?: "{}")}catch(_:Exception){JSONObject()}
            val start=meta.optLong("start",-1)
            if(start>0) "Camera "+meta.optInt("slot")+" · "+dateFormat.format(java.util.Date(start*1000))+" "+timeFormat.format(java.util.Date(start*1000))+" · "+f.length()/1024+" KiB"
            else "Candidate ${i+1} · ${f.length()/1024} KiB"
        })
        files.onItemSelectedListener = object: android.widget.AdapterView.OnItemSelectedListener {
            override fun onNothingSelected(parent: android.widget.AdapterView<*>?) { selectedFile = null; updateButtons() }
            override fun onItemSelected(parent: android.widget.AdapterView<*>?, view: View?, position: Int, id: Long) {
                selectedFile = list.getOrNull(position); updateButtons();refreshLocalPreview()
            }
        }
        updateButtons();refreshLocalPreview()
    }
    private fun record(event: JSONObject) {
        val history = history()
        while (history.length() >= 120) history.remove(0)
        if(!event.has("operationId") && playbackId.isNotEmpty() && event.optString("event") in listOf("seek-request","seek-complete","playback-prepared","first-video-frame","playback-error","playback-complete","playback-stopped","media-metadata")) event.put("operationId",playbackId)
        history.put(event)
        prefs.edit().putString("history",history.toString()).apply()
    }
    private fun fetchCapsuleOriginal(cameraId:String,cutoff:Long,excluded:Set<String>,fresh:Boolean,done:(Boolean,String,String?)->Unit){
        if(closed||telegramLab==null||busy||playing||engineBlocked||!timelineMode||!capsuleHasInternet(context)){
            done(false,"Internet or camera operation unavailable.",null);return
        }
        val camera=cameras.firstOrNull{it.id==cameraId}?:run{done(false,"Camera unavailable.",null);return}
        if(fresh){
            telegramLab?.cameraStage("Reading camera SD catalogue",null)
            run(false,capsuleCamera=camera,capsuleDone={ok->
                if(ok)fetchCapsuleOriginal(cameraId,cutoff,excluded,false,done) else done(false,"Catalogue request stopped; no automatic retry.",null)
            })
            if(!busy)done(false,"Catalogue request not admitted.",null)
            return
        }
        if((expiresAt[cameraId]?:0)<=SystemClock.elapsedRealtime()||(remaining[cameraId]?:0)<=0){done(false,"Current five-original catalogue batch finished.",null);return}
        val existing=localFiles().mapNotNull(::localRecordKey).toSet()
        val entry=catalogues[cameraId].orEmpty().filter{it.start>=cutoff&&it.token.isNotEmpty()&&thumbKey(cameraId,it) !in excluded&&thumbKey(cameraId,it) !in existing}.minByOrNull{it.start}
        if(entry==null){done(false,"No additional eligible recordings in this catalogue.",null);return}
        val key=thumbKey(cameraId,entry)
        telegramLab?.cameraStage("Downloading fresh camera SD recording",entry.start)
        run(true,capsuleCamera=camera,capsuleEntry=entry,capsuleDone={ok->done(ok,if(ok)"Original saved from camera." else "Camera download stopped; no automatic retry.",if(ok)key else null)})
        if(!busy)done(false,"Original download not admitted.",null)
    }
    private fun run(file: Boolean,eventProbe: Boolean = false,thumbnailProbe: Boolean = false,previewEntry:Entry?=null,playKey:String?=null,loadPreviews:Boolean=false,capsuleCamera:Camera?=null,capsuleEntry:Entry?=null,capsuleDone:((Boolean)->Unit)?=null) {
        if (closed || busy || playing || engineBlocked || CapsuleTransferGate.active.get()) return
        val camera = capsuleCamera ?: cameras.getOrNull(cameraPicker.selectedItemPosition) ?: return
        val token = if(file&&capsuleEntry!=null) capsuleEntry.token.takeIf{it.isNotEmpty()&&catalogues[camera.id].orEmpty().contains(capsuleEntry)} ?: return else if(eventProbe) eventToken(camera.id) ?: return else if(thumbnailProbe&&previewEntry!=null)previewEntry.token.takeIf{it.isNotEmpty()&&catalogues[camera.id].orEmpty().contains(previewEntry)} ?: return else if (file||thumbnailProbe) selection?.takeIf { selectionCamera == camera.id && it.isNotEmpty() } ?: return else null
        if(thumbnailProbe&&(!timelineMode||file||eventProbe||thumbnailProbed[camera.id].orEmpty().size>=THUMBNAIL_ATTEMPTS||(token!=null&&token in thumbnailProbed[camera.id].orEmpty())||(expiresAt[camera.id] ?: 0)<=SystemClock.elapsedRealtime())){previewQueue.clear();return}
        if(eventProbe&&(!timelineMode||file||camera.id in eventProbed||(expiresAt[camera.id] ?: 0)<=SystemClock.elapsedRealtime()))return
        if(timelineMode&&file&&((expiresAt[camera.id] ?: 0)<=SystemClock.elapsedRealtime()||(remaining[camera.id] ?: 0)<=0)){status.text="Catalogue selection expired or exhausted. Refresh explicitly.";updateButtons();return}
        // No aggregate Lab quota for manually requested originals. Reserve actual disk
        // headroom plus the bounded maximum transfer; never silently delete footage.
        if (file && !archiveHasDownloadSpace(dir.usableSpace)) {
            status.text = "Phone storage is low. Free space or delete a phone copy first."; return
        }
        if (!cameraOperation.compareAndSet(false,true)) { previewQueue.clear();status.text = "Previous camera operation still closing."; return }
        val entry=if(timelineMode&&(file||thumbnailProbe))catalogues[camera.id].orEmpty().firstOrNull{it.token==token} else null
        if(timelineMode&&(file||thumbnailProbe)&&(entry==null||(file&&playKey!=null&&thumbKey(camera.id,entry)!=playKey))){cameraOperation.set(false);previewQueue.clear();status.text="Recording no longer available. Choose it again.";return}
        if(timelineMode&&file){catalogues[camera.id]=catalogues[camera.id].orEmpty().map{if(it.token==token)it.copy(token="") else it};remaining[camera.id]=maxOf(0,(remaining[camera.id] ?: 0)-1)}
        if(thumbnailProbe)thumbnailProbed.getOrPut(camera.id){mutableSetOf()}.add(token!!) else if(eventProbe)eventProbed.add(camera.id) else selection = null
        val part = if (file) File(dir,"sample-${UUID.randomUUID()}.part") else null
        val requestId = UUID.randomUUID().toString().replace("-","")
        val diagnosticId = UUID.randomUUID().toString()
        operationId=diagnosticId
        val active = LocalSocket()
        val flag = AtomicBoolean(false)
        synchronized(cancelLock) { socket = active; cancelled = flag }
        previewBusy=thumbnailProbe
        busy = true; status.text = if(thumbnailProbe) "Loading camera previews · ${previewQueue.size+1} remaining…" else if(eventProbe) "Testing one RDT 11 hour…" else if (file) "Downloading one completed clip…" else "Reading catalogue…"; updateButtons()
        val requestStarted = SystemClock.elapsedRealtime()
        worker.execute {
            val telemetry = LabTelemetry(context,control)
            var report: JSONObject? = null
            var next: String? = null
            var entries: List<Entry>? = null
            var saved: File? = null
            var preview: android.graphics.Bitmap? = null
            var outcome = "local-error"
            try {
                telemetry.start()
                val response = active.use {
                    if (flag.get()) throw IOException("cancelled")
                    control.archive(it,camera.id,token,part,flag,requestId,timelineMode&&!file&&!eventProbe&&!thumbnailProbe,eventProbe,thumbnailProbe,if(thumbnailProbe) { original ->
                        val bitmap=android.graphics.BitmapFactory.decodeByteArray(original,0,original.size) ?: throw IOException("Thumbnail decode")
                        if(bitmap.width!=640||bitmap.height!=360){bitmap.recycle();throw IOException("Thumbnail dimensions")}
                        preview=android.graphics.Bitmap.createScaledBitmap(bitmap,320,180,true).also{if(it!==bitmap)bitmap.recycle()}
                    } else null)
                }
                val engineReport = response.getJSONObject("report")
                report = engineReport
                next = response.optString("selection").takeIf { it.matches(Regex("[0-9a-f]{32}")) }
                outcome = engineReport.getString("Outcome")
                if(timelineMode&&!file&&!eventProbe&&!thumbnailProbe&&outcome=="ok"){
                    val array=response.getJSONArray("catalogue")
                    entries=(0 until array.length()).map{ i -> val e=array.getJSONObject(i);Entry(e.getLong("start"),e.getLong("duration"),e.getLong("flags"),e.getString("token"),dayOf(e.getLong("start"))) }
                    // Cache contains metadata only, never private selection tokens.
                    try{writeCatalogue(camera.id,entries.orEmpty(),System.currentTimeMillis())}catch(_:Exception){/* usable in-memory snapshot; report cache status separately */}
                }
                synchronized(cancelLock) {
                    if (flag.get()) throw IOException("cancelled")
                    if (file && outcome == "ok") {
                        val expected = engineReport.getJSONObject("Candidate").getInt("Bytes")
                        if (part == null || expected <= 0 || part.length() != expected.toLong()) throw IOException("candidate missing")
                        val target = File(dir,part.name.removeSuffix(".part") + ".mp4")
                        if (target.exists() || !part.renameTo(target)) throw IOException("candidate persistence")
                        saved = target
                        if(entry!=null){
                            val meta=JSONObject().put("camera",camera.id).put("slot",cameras.indexOf(camera)+1).put("start",entry.start).put("duration",entry.duration).put("flags",entry.flags).put("sha256",engineReport.getJSONObject("Candidate").getString("SHA256")).put("operationId",diagnosticId)
                            if(!localMeta.edit().putString(target.name,meta.toString()).commit())throw IOException("local metadata persistence")
                        }
                    }
                }
            } catch (_: Exception) {
                outcome = if (flag.get()) "cancelled" else "local-error"
                next = null
            } finally {
                try { active.close() } catch (_: Exception) {}
                part?.delete()
            }
            if (report == null) {
                // Bounded report-only recovery, no camera retry. Keep native
                // failure/cancellation outcome even if engine report is recovered.
                val until = SystemClock.elapsedRealtime()+5000L
                while (report == null && SystemClock.elapsedRealtime()<until) {
                    report = try { control.archiveReport(requestId) } catch (_: Exception) { null }
                    if(report==null)try { Thread.sleep(200) } catch (_: InterruptedException) { break }
                }
            }
            if(thumbnailProbe&&outcome=="jpeg-observed"&&!flag.get()&&entry!=null&&preview!=null&&report?.optString("LocalTeardown")=="local-closed"){
                writeArchivePreview(previewDir,thumbKey(camera.id,entry),preview!!)
            }
            val metrics = try { telemetry.finish() } catch (_: Exception) { JSONObject().put("outcome","unavailable") }
            cameraOperation.set(false)
            val event = JSONObject().put("event",if(thumbnailProbe)"thumbnail-probe" else if(eventProbe)"event-probe" else if(file)"download" else if(timelineMode)"catalogue" else "index").put("operationId",diagnosticId)
                .put("nativeOutcome",outcome).put("cameraSlot",cameras.indexOf(camera)+1)
                .put("engine",report ?: JSONObject.NULL).put("phone",metrics).put("persisted",saved!=null)
                .put("nativeElapsedMs",SystemClock.elapsedRealtime()-requestStarted)
                .put("persistedBytes",saved?.length() ?: 0L)
            context.runOnUiThread {
                // Persist sanitized partial results even when the user closes the dialog.
                record(event)
                synchronized(cancelLock) { if (socket === active) socket = null }
                if (!closed) {
                    busy = false;previewBusy=false
                    if(outcome=="live-closure-unconfirmed")engineBlocked=true
                    if (outcome == "ok" && !file&&!eventProbe&&!thumbnailProbe) { selection = next; selectionCamera = camera.id }
                    if(timelineMode&&!eventProbe&&!thumbnailProbe){
                        if(!file){
                            if(outcome=="ok"){
                                // Engine keeps only two fresh capability snapshots. Preserve other metadata as offline coverage.
                                val activeIds=expiresAt.keys.filter{it!=camera.id&&(expiresAt[it] ?: 0)>SystemClock.elapsedRealtime()}
                                if(activeIds.size>=2){val old=activeIds.minByOrNull{expiresAt[it] ?: 0}!!;expiresAt.remove(old);remaining.remove(old);catalogues[old]=catalogues[old].orEmpty().map{it.copy(token="")}}
                                catalogues[camera.id]=entries.orEmpty();cachedAt[camera.id]=System.currentTimeMillis();expiresAt[camera.id]=SystemClock.elapsedRealtime()+15*60*1000
                            }else{expiresAt.remove(camera.id);catalogues[camera.id]=catalogues[camera.id].orEmpty().map{it.copy(token="")}}
                            remaining[camera.id]=if(outcome=="ok")CATALOGUE_ATTEMPTS else 0
                            if(outcome=="ok"){eventProbed.remove(camera.id);thumbnailProbed.remove(camera.id)}
                        }
                        if(file&&outcome!="ok"){catalogues[camera.id]=catalogues[camera.id].orEmpty().map{it.copy(token="")};expiresAt.remove(camera.id);remaining[camera.id]=0}
                        refreshDates()
                    }
                    status.text = when {
                        outcome == "live-closure-unconfirmed" -> "Live connection closure uncertain. Force stop app or use engine Stop notification; reopen and refresh SD. Do not retry until restarted."
                        thumbnailProbe -> if(outcome=="jpeg-observed")"Camera preview loaded." else "Preview unavailable · $outcome"
                        eventProbe -> "RDT 11: $outcome. Copy diagnostic report. No event labels enabled yet."
                        outcome == "ok" && file -> if(timelineMode)"Original saved." else "Original candidate saved. Play and seek before export."
                        outcome == "ok" && timelineMode -> "${entries?.size ?: 0} recordings available."
                        outcome == "ok" -> "Index read: ${report?.optInt("IndexCount")} entries, ${report?.optInt("CompletedCount")} completed. Selection expires in 5 minutes."
                        outcome == "busy" -> "Live or archive work still active. No camera request started; try explicitly after it stops."
                        else -> "Archive Lab: $outcome. Copy the report for details."
                    }
                    if (saved != null) refreshFiles()
                    updateButtons()
                    if(capsuleDone!=null){
                        telegramLab?.cameraResult(file,outcome,report,saved?.length() ?: 0L,SystemClock.elapsedRealtime()-requestStarted)
                        capsuleDone(!flag.get()&&outcome=="ok"&&report?.optString("LocalTeardown")=="local-closed"&&(!file||saved!=null))
                    }else if(thumbnailProbe){
                        val success=outcome=="jpeg-observed"&&!flag.get()&&entry!=null&&preview!=null&&report?.optString("LocalTeardown")=="local-closed"
                        if(success&&entry!=null&&preview!=null){
                            val bitmap=preview!!;cameraThumbs.put(thumbKey(camera.id,entry),bitmap);preview=null
                            if(pendingGalleryAction==null)showGalleryPreview(camera.id,entry,bitmap)
                        }
                        else{previewQueue.clear();previewFailed.add(camera.id)}
                        val pending=pendingGalleryAction;pendingGalleryAction=null
                        if(pending!=null)pending()
                        else if(success){nextGalleryPreview(camera)}
                    }else if(playKey!=null&&!flag.get()&&outcome=="ok"&&report?.optString("LocalTeardown")=="local-closed"){
                        if(file){
                            val exact=saved
                            if(exact!=null&&localRecordKey(exact)==playKey)startPlayback(exact,true)
                            else status.text="Recording could not be saved safely."
                        }else{
                            val chosen=visibleEntries.firstOrNull{thumbKey(camera.id,it)==selectedClipKey}
                            if(chosen!=null&&thumbKey(camera.id,chosen)==playKey&&chosen.token.isNotEmpty())run(true,playKey=playKey)
                            else status.text="Selected recording no longer available."
                        }
                    }else if(loadPreviews&&!file&&!eventProbe&&!flag.get()&&outcome=="ok"&&report?.optString("LocalTeardown")=="local-closed"){
                        autoPreviewView="${camera.id}:${selectedDay ?: ""}:${if(hourDetailOpen)selectedHour else -1}"
                        queueGalleryPreviews(camera)
                    }else if(loadPreviews&&!file&&!eventProbe){previewFailed.add(camera.id)}
                }
                preview?.recycle()
            }
        }
    }
    private fun showThumbnailPreview(camera:Camera,entry:Entry,bitmap:android.graphics.Bitmap){
        thumbnailDialog?.dismiss()
        val view=ImageView(context).apply{setImageBitmap(bitmap);adjustViewBounds=true;scaleType=ImageView.ScaleType.FIT_CENTER;contentDescription="Camera thumbnail returned for selected time"}
        val label="${camera.name} · ${dateFormat.format(java.util.Date(entry.start*1000))} ${timeFormat.format(java.util.Date(entry.start*1000))}"
        val panel=LinearLayout(context).apply{orientation=LinearLayout.VERTICAL;setPadding(dp(12),dp(8),dp(12),dp(8));addView(TextView(context).apply{text=label+"\nCheck this matches the selected recording."});addView(view,LinearLayout.LayoutParams(-1,-2))}
        val d=AlertDialog.Builder(context).setTitle("Recording thumbnail").setView(panel).setNegativeButton("Close",null)
            .setPositiveButton("Matches · use in gallery"){_,_->
                val copy=bitmap.copy(android.graphics.Bitmap.Config.ARGB_8888,false)
                val key=thumbKey(camera.id,entry)
                if(copy!=null&&key.isNotEmpty()&&!closed){
                    cameraThumbs.put(key,copy)
                    record(JSONObject().put("event","thumbnail-match").put("outcome","user-confirmed"))
                    status.text="Thumbnail added for this session."
                    refreshClips()
                }else copy?.recycle()
            }.create()
        thumbnailDialog=d
        d.setOnDismissListener{view.setImageDrawable(null);bitmap.recycle();if(thumbnailDialog===d)thumbnailDialog=null}
        try{d.show()}catch(_:Exception){view.setImageDrawable(null);if(!bitmap.isRecycled)bitmap.recycle();thumbnailDialog=null}
    }
    private fun cancel() {
        previewQueue.clear();pendingGalleryAction=null
        synchronized(cancelLock) {
            cancelled.set(true)
            try { socket?.close() } catch (_: Exception) {}
        }
        if (!closed && busy) status.text = "Cancelling…"
    }
    private fun startPlayback(file:File?=selectedFile,fromSD:Boolean=false) {
        val f = file?.takeIf{it.isFile} ?: return
        if (busy || playing || closed || CapsuleTransferGate.active.get()) return
        initialSeekMs=0L
        if(fromSD){
            val m=metadata(f)
            selectedPlaybackTime?.takeIf{it.first==localRecordKey(f)}?.let{target->
                initialSeekMs=archivePlaybackOffsetMs(m.optLong("start",-1),m.optLong("duration",-1),target.second) ?: run{
                    status.text="Selected time is outside this recording.";return
                }
            }
        }
        if(timelineMode){
            if(fromSD){hourDetailOpen=true;hourGrid.visibility=View.GONE;hourDetail.visibility=View.VISIBLE}
            val host=if(fromSD)sdVideoHost else localSection
            (video.parent as? android.view.ViewGroup)?.removeView(video)
            if(fromSD){host.addView(video,LinearLayout.LayoutParams(-1,dp(220)));host.visibility=View.VISIBLE;hourPreview.visibility=View.GONE;clipGrid.visibility=View.GONE;folderBack.visibility=View.GONE}
            else host.addView(video,host.indexOfChild(localPreview)+1,LinearLayout.LayoutParams(-1,dp(220)))
            sdPlaying=fromSD
        }
        playing = true
        playbackStart = SystemClock.elapsedRealtime()
        playbackId=try{JSONObject(localMeta.getString(f.name,"{}") ?: "{}").optString("operationId")}catch(_:Exception){""}
        seekStart = -1
        video.visibility = View.VISIBLE
        if(::localPreview.isInitialized)localPreview.visibility=View.GONE
        video.setVideoPath(f.absolutePath)
        if(initialSeekMs==0L)video.start()
        status.text = if(initialSeekMs>0)"Preparing selected time…" else if(timelineMode&&fromSD)"Playing clip ${visibleEntries.sortedBy{it.start}.indexOfFirst{it.start==selectedStart}+1} of ${visibleEntries.size}" else if(timelineMode)"Playing recording" else "Playing local candidate. Check video, audio and seek."
        if(timelineMode)video.post{if(playing&&!closed&&video.isShown)video.requestRectangleOnScreen(android.graphics.Rect(0,0,video.width,video.height),true)}
        updateButtons()
        worker.execute {
            val data = JSONObject().put("event","media-metadata")
            val reader = MediaMetadataRetriever()
            try {
                reader.setDataSource(f.absolutePath)
                fun number(key: Int): Long = reader.extractMetadata(key)?.toLongOrNull() ?: -1
                data.put("durationMs",number(MediaMetadataRetriever.METADATA_KEY_DURATION))
                    .put("width",number(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH))
                    .put("height",number(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT))
                    .put("audio",when(reader.extractMetadata(MediaMetadataRetriever.METADATA_KEY_HAS_AUDIO)){"yes"->"present";null->"unknown";else->"absent"})
                    .put("containerMime",reader.extractMetadata(MediaMetadataRetriever.METADATA_KEY_MIMETYPE)?.takeIf { it in listOf("video/mp4","application/mp4","video/quicktime") } ?: "unknown")
                val extractor = android.media.MediaExtractor()
                try {
                    extractor.setDataSource(f.absolutePath)
                    var codec = "unknown"; var audio = "unknown"; var fps = -1
                    for(i in 0 until extractor.trackCount) {
                        val format = extractor.getTrackFormat(i)
                        val mime = format.getString(android.media.MediaFormat.KEY_MIME)
                        if (mime in listOf("video/hevc","video/avc","video/av01")) {
                            codec = mime ?: "unknown"
                            fps = try { format.getInteger(android.media.MediaFormat.KEY_FRAME_RATE) } catch (_: Exception) { -1 }
                        }
                        if (mime in listOf("audio/mp4a-latm","audio/opus","audio/g711-alaw","audio/g711-mlaw","audio/raw")) audio = mime ?: "unknown"
                    }
                    data.put("videoCodec",codec).put("audioCodec",audio).put("frameRate",fps)
                } finally { extractor.release() }
            } catch (_: Exception) { data.put("outcome","unavailable") } finally { reader.release() }
            context.runOnUiThread { record(data) }
        }
    }
    private fun stopPlayback() {
        sync?.let{it.close();return}
        if (!playing) return
        playing = false; seekStart = -1;initialSeekMs=0L
        video.stopPlayback(); video.visibility = View.GONE
        if(timelineMode&&sdPlaying){sdPlaying=false;sdVideoHost.visibility=View.GONE;if(!closed){refreshClips();scrollGalleryTop()}}
        record(JSONObject().put("event","playback-stopped").put("elapsedMs",SystemClock.elapsedRealtime()-playbackStart))
        updateButtons();refreshLocalPreview()
    }
    private fun exportOriginal() {
        val f = selectedFile ?: return
        val exportId=metadata(f).optString("operationId")
        if (busy || playing || Build.VERSION.SDK_INT < 29) return
        busy = true; updateButtons(); status.text = "Exporting original bytes…"
        worker.execute {
            var ok = false
            val resolver = context.contentResolver
            var uri: android.net.Uri? = null
            try {
                val values = ContentValues().apply {
                    put(MediaStore.Downloads.DISPLAY_NAME,"MiCam-" + UUID.randomUUID() + ".mp4")
                    put(MediaStore.Downloads.MIME_TYPE,"video/mp4")
                    put(MediaStore.Downloads.RELATIVE_PATH,"Download/Mi Cam Archives")
                    put(MediaStore.Downloads.IS_PENDING,1)
                }
                val target = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI,values) ?: throw IOException("export")
                uri = target
                resolver.openOutputStream(target,"w")?.use { out -> f.inputStream().use { it.copyTo(out) } } ?: throw IOException("export")
                // Re-read the exported bytes before publishing the MediaStore entry.
                fun hash(stream: java.io.InputStream): ByteArray = stream.use {
                    val digest = java.security.MessageDigest.getInstance("SHA-256")
                    val b = ByteArray(65536)
                    while (true) { val n=it.read(b); if(n<0)break; digest.update(b,0,n) }
                    digest.digest()
                }
                val actual = resolver.openInputStream(target) ?: throw IOException("export readback")
                if (!hash(actual).contentEquals(hash(f.inputStream()))) throw IOException("export checksum")
                if (resolver.update(target,ContentValues().apply { put(MediaStore.Downloads.IS_PENDING,0) },null,null)!=1) throw IOException("export publish")
                ok = true
            } catch (_: Exception) { uri?.let { try { resolver.delete(it,null,null) } catch (_: Exception) {} } }
            context.runOnUiThread {
                record(JSONObject().put("event","export").put("operationId",exportId).put("outcome",if(ok)"verified-copy" else "failed"))
                if (!closed) { busy=false;status.text=if(ok)"Original exported to Download/Mi Cam Archives. Phone candidate retained." else "Export failed; candidate retained.";updateButtons() }
            }
        }
    }
    fun close() {
        if (closed) return
        cancel()
        if (::video.isInitialized) stopPlayback()
        closed = true
        telegramLab?.close();telegramLab=null
        thumbnailDialog?.dismiss()
        dialog?.dismiss()
        cameraThumbs.evictAll();localThumbs.evictAll();hourPreviewTiles.clear();clipPreviewTiles.clear()
        val hadPage=pageView!=null
        pageView?.let{pageHost?.removeView(it)};pageView=null
        worker.shutdown()
        finished()
        if(hadPage)navigate(destination)
    }
}

/** Bounded observation of the phone, never camera temperature or SD activity. */
private class LabTelemetry(private val context: Context, private val control: EngineControl) {
    private val sampler = Executors.newSingleThreadScheduledExecutor()
    private val lock = Any()
    private val cpu = android.os.Process.getElapsedCpuTime()
    private val started = SystemClock.elapsedRealtime()
    private var hostPss = -1L
    private var enginePss = -1L
    private var engineRss = -1L
    private var heap = -1L
    private var thermal = -1
    private var samples = 0
    private val batteryStart = try { battery() } catch (_: Exception) { JSONObject() }
    private var engineCpuStart = -1L
    private var engineCpuEnd = -1L
    private var previousAt = -1L
    private var previousHost = -1L
    private var previousEngine = -1L
    private var cpuPeak = -1L
    private fun battery(): JSONObject {
        val i = context.registerReceiver(null,IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        return JSONObject().put("level",i?.getIntExtra(BatteryManager.EXTRA_LEVEL,-1) ?: -1)
            .put("scale",i?.getIntExtra(BatteryManager.EXTRA_SCALE,-1) ?: -1)
            .put("temperatureTenthsC",i?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE,-1) ?: -1)
            .put("chargeMicroAh",context.getSystemService(BatteryManager::class.java)?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CHARGE_COUNTER)?.takeIf { it>=0 } ?: -1)
    }
    fun start() {
        sampler.scheduleWithFixedDelay({
            try {
                val h = Debug.getPss().toLong()
                val t = if(Build.VERSION.SDK_INT>=29)context.getSystemService(PowerManager::class.java)?.currentThermalStatus ?: -1 else -1
                val response = control.request("GET","api/homecam/benchmark-memory",timeout=600)
                val e = if(response.status==200)JSONObject(response.body) else JSONObject()
                synchronized(lock) {
                    hostPss=maxOf(hostPss,h);thermal=maxOf(thermal,t);samples++
                    enginePss=maxOf(enginePss,e.optLong("enginePssKiB",-1))
                    engineRss=maxOf(engineRss,e.optLong("engineRssKiB",-1))
                    heap=maxOf(heap,e.optLong("goHeapKiB",-1))
                    val engineCpu=e.optLong("engineCpuMs",-1)
                    val hostCpu=android.os.Process.getElapsedCpuTime()
                    val at=SystemClock.elapsedRealtime()
                    if(engineCpu>=0){if(engineCpuStart<0)engineCpuStart=engineCpu;engineCpuEnd=engineCpu}
                    if(previousAt>=0&&at>previousAt&&engineCpu>=previousEngine&&previousEngine>=0&&hostCpu>=previousHost){
                        cpuPeak=maxOf(cpuPeak,100*(hostCpu-previousHost+engineCpu-previousEngine)/(at-previousAt))
                    }
                    previousAt=at;previousHost=hostCpu;previousEngine=engineCpu
                }
            } catch (_: Exception) {}
        },0,1,TimeUnit.SECONDS)
    }
    fun finish(): JSONObject {
        sampler.shutdownNow()
        try { sampler.awaitTermination(800,TimeUnit.MILLISECONDS) } catch (_: InterruptedException) {}
        return synchronized(lock) {
            JSONObject().put("elapsedMs",SystemClock.elapsedRealtime()-started)
                .put("hostCpuMs",android.os.Process.getElapsedCpuTime()-cpu).put("engineCpuSampledMs",if(samples>=2&&engineCpuStart>=0&&engineCpuEnd>=engineCpuStart)engineCpuEnd-engineCpuStart else -1)
                .put("combinedCpuSamplePeakPercent",cpuPeak)
                .put("samples",samples).put("hostPssPeakKiB",hostPss).put("enginePssPeakKiB",enginePss)
                .put("engineRssPeakKiB",engineRss).put("goHeapPeakKiB",heap).put("phoneThermalPeak",thermal)
                .put("batteryStart",batteryStart).put("batteryEnd",try { battery() } catch (_: Exception) { JSONObject() }).put("cameraTemperature","external-measurement-required")
        }
    }
}


/** Only immutable, already persisted local originals. No camera or network API. */
internal data class ArchiveSyncSource(val file:File,val camera:String,val start:Long,val duration:Long,val slot:Int,val operationId:String)
internal fun archiveOverlap(aStart:Long,aDuration:Long,bStart:Long,bDuration:Long):Pair<Long,Long>? {
    if(aStart<0||bStart<0||aDuration<=0||bDuration<=0||aStart>Long.MAX_VALUE-aDuration||bStart>Long.MAX_VALUE-bDuration)return null
    val start=maxOf(aStart,bStart);val end=minOf(aStart+aDuration,bStart+bDuration)
    return if(end-start>=1000)start to end else null
}

@UnstableApi
private class ArchiveLocalSync(
    private val context:MainActivity, private val a:ArchiveSyncSource, private val b:ArchiveSyncSource,
    private val id:String, private val record:(JSONObject)->Unit,private val host:LinearLayout,private val finished:()->Unit
){
    private val handler=Handler(Looper.getMainLooper())
    private val players=mutableListOf<ExoPlayer>()
    private val textures=mutableListOf<TextureView>()
    private var closed=false
    private var wantsPlay=false
    private var initialAligned=false
    private var aligning=false
    private var seekPending=false
    private var corrections=0
    private var peakDrift=0L
    private var driftSamples=0
    private var speed=1f
    private var audio=0
    private val started=SystemClock.elapsedRealtime()
    private val firstFrames=longArrayOf(-1,-1)
    private var seekAt=-1L
    private var seekCount=0
    private var peakSeekMs=-1L
    private var overlap=archiveOverlap(a.start,a.duration,b.start,b.duration)
    private lateinit var slider:SeekBar
    private lateinit var status:TextView
    private lateinit var toggle:Button
    private val sources=listOf(a,b)
    private val tick=object:Runnable{
        override fun run(){
            if(closed)return
            val window=overlap
            if(players.size==2&&initialAligned&&window!=null&&!aligning){
                val p=players[0];val q=players[1]
                val at=a.start+p.currentPosition
                val other=b.start+q.currentPosition
                if(at>=window.second-30||other>=window.second-30){pause();status.text="End of overlapping recordings."}
                else if(wantsPlay&&p.playbackState==Player.STATE_READY&&q.playbackState==Player.STATE_READY&&!aligning){
                    val drift=kotlin.math.abs(at-other)
                    driftSamples++;peakDrift=maxOf(peakDrift,drift)
                    if(drift>250){corrections++;align(at,false)}
                }
                if(!seekPending){slider.progress=((at-window.first).coerceIn(0L,window.second-window.first)/100).toInt();if(wantsPlay)status.text="Shared playback · "+java.text.SimpleDateFormat("HH:mm:ss",java.util.Locale.getDefault()).format(java.util.Date(at))}
            }
            handler.postDelayed(this,300)
        }
    }
    fun show(){
        val layout=LinearLayout(host.context).apply{orientation=LinearLayout.VERTICAL;setPadding(8,8,8,8);setBackgroundColor(0xffffffff.toInt())}
        val font=archiveFont(context,500)
        fun label(s:String)=TextView(host.context).apply{text=s;typeface=font;setTextColor(0xff1c1c1e.toInt());layout.addView(this)}
        for(i in sources.indices){
            label("Camera "+sources[i].slot+" · saved original")
            val texture=TextureView(context)
            textures.add(texture);layout.addView(texture,LinearLayout.LayoutParams(-1,(180*context.resources.displayMetrics.density).toInt()))
            val player=ExoPlayer.Builder(context).build()
            players.add(player);player.volume=if(i==0)1f else 0f
            player.setVideoTextureView(texture)
            player.setMediaItem(MediaItem.fromUri(android.net.Uri.fromFile(sources[i].file)))
            player.addListener(object:Player.Listener{
                override fun onPlaybackStateChanged(state:Int){ready()}
                override fun onRenderedFirstFrame(){if(firstFrames[i]<0)firstFrames[i]=SystemClock.elapsedRealtime()-started}
                override fun onPlayerError(error:PlaybackException){if(!closed){pause();status.text="Local decoder error; recordings retained.";record(JSONObject().put("event","sync-error").put("operationId",id).put("code",error.errorCode))}}
            })
        }
        status=label("Preparing both local recordings…")
        slider=SeekBar(context);layout.addView(slider);slider.isEnabled=false
        toggle=Button(host.context).apply{text="Play";isEnabled=false;setOnClickListener{if(wantsPlay)pause() else {wantsPlay=true;val w=overlap;if(w!=null&&players[0].currentPosition+a.start>=w.second-100)align(w.first,true) else ready()}}}
        val buttons=LinearLayout(host.context).apply{orientation=LinearLayout.HORIZONTAL};layout.addView(buttons)
        fun action(text:String,run:()->Unit)=Button(host.context).apply{this.text=text;isAllCaps=false;typeface=font;setOnClickListener{run()};buttons.addView(this,LinearLayout.LayoutParams(0,-2,1f))}
        action("−10s"){jump(-10000)};buttons.addView(toggle,LinearLayout.LayoutParams(0,-2,1f));action("+10s"){jump(10000)}
        val rates=LinearLayout(host.context).apply{orientation=LinearLayout.HORIZONTAL};layout.addView(rates)
        for(rate in listOf(1f,2f,4f)){rates.addView(Button(host.context).apply{text="${rate.toInt()}×";setOnClickListener{speed=rate;players.forEach{it.setPlaybackSpeed(rate)};for(i in 0 until rates.childCount)rates.getChildAt(i).isSelected=rates.getChildAt(i)===this}},LinearLayout.LayoutParams(0,-2,1f))}
        Button(host.context).apply{text="Audio: Camera "+a.slot;setOnClickListener{audio=1-audio;players.forEachIndexed{i,p->p.volume=if(i==audio)1f else 0f};text="Audio: Camera "+sources[audio].slot};layout.addView(this)}
        slider.setOnSeekBarChangeListener(object:SeekBar.OnSeekBarChangeListener{
            override fun onProgressChanged(bar:SeekBar?,value:Int,fromUser:Boolean){}
            override fun onStartTrackingTouch(bar:SeekBar?){seekPending=true;players.forEach{it.pause()}}
            override fun onStopTrackingTouch(bar:SeekBar?){
                seekPending=false;val w=overlap ?: return
                align((w.first+slider.progress*100L).coerceAtMost(w.second-100),true)
            }
        })
        Button(host.context).apply{text="Close synchronized playback";setOnClickListener{close()};layout.addView(this)}
        host.removeAllViews();host.addView(layout);host.visibility=View.VISIBLE
        host.post{host.requestRectangleOnScreen(android.graphics.Rect(0,0,host.width,host.height.coerceAtMost(600)),true)}
        players.forEach{it.prepare()}
        handler.post(tick)
    }
    private fun ready(){
        if(closed||!::status.isInitialized||players.size!=2||aligning||seekPending)return
        if(players.any{it.playbackState!=Player.STATE_READY}){
            players.forEach{it.pause()}
            return
        }
        if(!initialAligned){
            // Refine source duration with real local media duration. Never bridge gaps.
            val da=minOf(a.duration,players[0].duration)
            val db=minOf(b.duration,players[1].duration)
            overlap=archiveOverlap(a.start,da,b.start,db)
            val w=overlap
            if(w==null){status.text="No overlapping playable time.";return}
            initialAligned=true;slider.max=((w.second-w.first)/100).toInt();slider.isEnabled=true;toggle.isEnabled=true
            status.text="Shared recording interval · "+((w.second-w.first)/1000)+" seconds"
            align(w.first,false);return
        }
        if(seekAt>=0){peakSeekMs=maxOf(peakSeekMs,SystemClock.elapsedRealtime()-seekAt);seekAt=-1}
        if(wantsPlay){players.forEach{it.play()};toggle.text="Pause"}
    }
    private fun jump(delta:Long){val w=overlap ?: return;if(!initialAligned||aligning)return;align((a.start+players[0].currentPosition+delta).coerceIn(w.first,w.second-100),true)}
    private fun align(at:Long,user:Boolean){
        if(closed||aligning)return
        if(user){seekAt=SystemClock.elapsedRealtime();seekCount++}
        aligning=true
        players.forEachIndexed{i,p->p.pause();p.seekTo((at-sources[i].start).coerceAtLeast(0))}
        // Media3 reports buffering/READY after seeks; start only once both are ready.
        handler.postDelayed({if(!closed){aligning=false;ready()}},250)
    }
    private fun pause(){
        wantsPlay=false;players.forEach{it.pause()};if(::toggle.isInitialized)toggle.text="Play"
    }
    fun close(){
        if(closed)return
        closed=true;handler.removeCallbacksAndMessages(null)
        players.forEachIndexed{i,p->try{p.clearVideoTextureView(textures[i]);p.release()}catch(_:Exception){}}
        record(JSONObject().put("event","sync-session").put("operationId",id).put("firstOperationId",a.operationId).put("secondOperationId",b.operationId).put("peakSampledDriftMs",if(driftSamples>0)peakDrift else -1).put("driftSamples",driftSamples).put("corrections",corrections).put("firstFrame1Ms",firstFrames[0]).put("firstFrame2Ms",firstFrames[1]).put("seekCount",seekCount).put("peakSeekReadyMs",peakSeekMs).put("lastSpeed",speed.toDouble()).put("localOnly",true))
        host.removeAllViews();host.visibility=View.GONE;finished()
    }
}


private data class ArchiveTimelineRow(val label:String,val selected:Boolean,val ranges:List<Pair<Long,Long>>)
/** Availability only; raw flags are never interpreted as motion or AI events. */
private class ArchiveTimelineStrip(context:Context,private val choose:(Long)->Unit):View(context){
    private val paint=android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG)
    private val font=try{Typeface.createFromAsset(context.assets,"player/sn-pro.ttf")}catch(_:Exception){Typeface.DEFAULT}
    private var start=0L
    private var end=0L
    private var rows=emptyList<ArchiveTimelineRow>()
    var marker=-1L
    private val d=resources.displayMetrics.density
    private val trackLeft get()=48*d
    private val trackRight get()=width-10*d
    fun update(start:Long,end:Long,rows:List<ArchiveTimelineRow>,marker:Long){
        this.start=start;this.end=end;this.rows=rows;this.marker=marker
        contentDescription="Recorded time coverage, local day. Use recording selector for accessible clip selection."
        invalidate()
    }
    override fun onDraw(canvas:android.graphics.Canvas){
        super.onDraw(canvas)
        if(end<=start||trackRight<=trackLeft)return
        paint.typeface=font;paint.textSize=10*d
        val x:(Long)->Float={t->trackLeft+(trackRight-trackLeft)*((t-start).toDouble()/(end-start)).coerceIn(0.0,1.0).toFloat()}
        paint.color=0xff62626c.toInt()
        val format=java.text.SimpleDateFormat("HH:mm",java.util.Locale.getDefault())
        for(i in 0..4){
            val at=start+(end-start)*i/4
            val label=format.format(java.util.Date(at))
            canvas.drawText(label,(x(at)-paint.measureText(label)/2).coerceIn(0f,maxOf(0f,width-paint.measureText(label))),13*d,paint)
        }
        rows.take(2).forEachIndexed{i,row->
            val y=(24+i*33)*d
            paint.color=0xff62626c.toInt();canvas.drawText(row.label,3*d,y+16*d,paint)
            paint.color=0xffe9e9ef.toInt();canvas.drawRoundRect(trackLeft,y,trackRight,y+22*d,4*d,4*d,paint)
            paint.color=if(row.selected)0xff007aff.toInt() else 0xff9dc9ff.toInt()
            row.ranges.filter{(a,b)->a<end&&b>start}.forEach{(a,b)->canvas.drawRect(x(a),y,maxOf(x(a)+1f,x(b)).coerceAtMost(trackRight),y+22*d,paint)}
        }
        if(marker in start..end){paint.color=0xff007aff.toInt();paint.strokeWidth=2*d;canvas.drawLine(x(marker),18*d,x(marker),height.toFloat()-6*d,paint)}
    }
    override fun onTouchEvent(event:android.view.MotionEvent):Boolean{
        if(!isEnabled||end<=start||trackRight<=trackLeft)return false
        if(event.action==android.view.MotionEvent.ACTION_UP){
            performClick()
            if(event.x>=trackLeft&&event.x<=trackRight)choose(start+((event.x-trackLeft)/(trackRight-trackLeft)*(end-start)).toLong())
            return true
        }
        return event.action==android.view.MotionEvent.ACTION_DOWN
    }
    override fun performClick():Boolean{super.performClick();return true}
}


/** A saved catalogue cannot be used as a camera capability after restart. */
internal fun archiveCatalogueCache(entries:List<Triple<Long,Long,Long>>,capturedAt:Long):JSONObject{
    val rows=JSONArray()
    for((start,duration,flags) in entries)rows.put(JSONObject().put("start",start).put("duration",duration).put("flags",flags))
    return JSONObject().put("schema",1).put("capturedAt",capturedAt).put("entries",rows)
}

// Shared light controls for the normal Timeline and separate Lab.
private fun archiveFont(context:Context,weight:Int):Typeface{
    val base=Typeface.create("sans-serif",Typeface.NORMAL)
    return if(Build.VERSION.SDK_INT>=28)Typeface.create(base,weight,false) else Typeface.create(base,if(weight>=700)Typeface.BOLD else Typeface.NORMAL)
}
private fun archiveButton(context:Context,title:String,action:()->Unit):Button=Button(context).apply{
    text=title;isAllCaps=false;typeface=archiveFont(context,600);textSize=13f
    minHeight=0;minimumHeight=0;minWidth=0;minimumWidth=0
    val d=resources.displayMetrics.density
    setPadding((8*d).toInt(),(4*d).toInt(),(8*d).toInt(),(4*d).toInt())
    fun bg(color:Int)=android.graphics.drawable.GradientDrawable().apply{cornerRadius=10*d;setColor(color)}
    background=android.graphics.drawable.StateListDrawable().apply{addState(intArrayOf(android.R.attr.state_selected),bg(0xff007aff.toInt()));addState(intArrayOf(),bg(0xffffffff.toInt()))}
    val states=arrayOf(intArrayOf(-android.R.attr.state_enabled),intArrayOf(android.R.attr.state_selected),intArrayOf())
    setTextColor(android.content.res.ColorStateList(states,intArrayOf(0xff9b9ba5.toInt(),0xffffffff.toInt(),0xff1c1c1e.toInt())))
    setOnClickListener{action()}
}
internal fun archiveCoverageWindow(dayStart:Long,dayEnd:Long,marker:Long,hours:Int):Pair<Long,Long>{
    if(dayEnd<=dayStart)return 0L to 0L
    if(hours==24)return dayStart to dayEnd
    val span=minOf(dayEnd-dayStart,hours.coerceIn(1,24)*3600000L)
    val center=if(marker in dayStart until dayEnd)marker else dayStart
    val start=(center-span/2).coerceIn(dayStart,dayEnd-span)
    return start to start+span
}

internal fun archiveHour(start:Long,zone:java.time.ZoneId):Int=java.time.Instant.ofEpochSecond(start).atZone(zone).hour
internal fun archiveHourGroups(starts:List<Long>,zone:java.time.ZoneId):Map<Int,List<Long>> = starts.groupBy{archiveHour(it,zone)}.toSortedMap(compareByDescending{it})

/** Half-open recorded interval; no nearest-clip substitution for a gap. */
internal fun archivePlaybackOffsetMs(startSeconds:Long,durationSeconds:Long,targetMs:Long):Long?{
    if(startSeconds<0||durationSeconds<=0||startSeconds>Long.MAX_VALUE/1000||durationSeconds>Long.MAX_VALUE/1000)return null
    val start=startSeconds*1000;val duration=durationSeconds*1000
    if(start>Long.MAX_VALUE-duration||targetMs<start||targetMs>=start+duration)return null
    return targetMs-start
}

/** No network or new dependency. Never match across cameras, times, durations or flags. */
internal fun archiveThumbnailKey(camera:String,start:Long,duration:Long,flags:Long):String{
    if(!camera.matches(Regex("[0-9a-f]{32}"))||start !in 1577836800L..4294967295L||duration !in 1L..4294967295L||flags !in 0L..4294967295L)return ""
    return "$camera:$start:$duration:$flags"
}
/** Display actual catalogue intervals in the selected local timezone. */
internal fun archiveClipLabel(start:Long,duration:Long,zone:java.time.ZoneId):String{
    val format=java.time.format.DateTimeFormatter.ofPattern("HH:mm:ss",java.util.Locale.ROOT)
    val first=java.time.Instant.ofEpochSecond(start).atZone(zone)
    val last=first.plusSeconds(duration)
    return first.format(format)+"–"+last.format(format)
}

/** Private derived preview cache; no video bytes or reusable capabilities. */
internal fun archivePreviewFile(dir:File,key:String):File?{
    if(!key.matches(Regex("[0-9a-f]{32}:[0-9]{1,10}:[0-9]{1,10}:[0-9]{1,10}")))return null
    return File(dir,key+".jpg")
}
internal fun readArchivePreview(dir:File,key:String):android.graphics.Bitmap?{
    val file=archivePreviewFile(dir,key) ?: return null
    if(!file.isFile)return null
    if(file.length() !in 1L..524288L){file.delete();return null}
    return try{
        val bounds=android.graphics.BitmapFactory.Options().apply{inJustDecodeBounds=true}
        android.graphics.BitmapFactory.decodeFile(file.absolutePath,bounds)
        if(bounds.outWidth!=320||bounds.outHeight!=180){file.delete();null} else android.graphics.BitmapFactory.decodeFile(file.absolutePath) ?: run{file.delete();null}
    }catch(_:Exception){null}
}
internal fun writeArchivePreview(dir:File,key:String,bitmap:android.graphics.Bitmap){
    val target=archivePreviewFile(dir,key) ?: return
    try{
        if(!dir.isDirectory&&!dir.mkdirs())return
        val scaled=android.graphics.Bitmap.createScaledBitmap(bitmap,320,180,true)
        val bytes=java.io.ByteArrayOutputStream()
        try{if(!scaled.compress(android.graphics.Bitmap.CompressFormat.JPEG,70,bytes))return}finally{if(scaled!==bitmap)scaled.recycle()}
        if(bytes.size() !in 1..131072)return
        val atomic=android.util.AtomicFile(target)
        val output=atomic.startWrite()
        try{output.write(bytes.toByteArray());atomic.finishWrite(output)}catch(e:Exception){atomic.failWrite(output);throw e}
        val cached=dir.listFiles()?.filter{it.isFile&&archivePreviewFile(dir,it.name.removeSuffix(".jpg"))?.name==it.name}?.sortedByDescending{it.lastModified()}.orEmpty()
        var retainedBytes=0L
        cached.forEachIndexed{i,file->
            retainedBytes+=file.length()
            if(i>=384||retainedBytes>48L*1024*1024)file.delete()
        }
    }catch(_:Exception){/* Preview cache failure must not affect original playback. */}
}

/** Derived UI frame only, from a bounded locally verified original. */
internal fun archiveOpeningFrame(file:File,expectedHash:String):android.graphics.Bitmap?{
    if(!expectedHash.matches(Regex("[0-9a-f]{64}"))||!file.isFile||file.length() !in 1L..(16L*1024*1024))return null
    return try{
        val digest=java.security.MessageDigest.getInstance("SHA-256")
        file.inputStream().use{input->
            val buf=ByteArray(65536);var total=0L
            while(true){val n=input.read(buf);if(n<0)break;total+=n;if(total>16L*1024*1024)throw IOException("thumbnail source too large");digest.update(buf,0,n)}
        }
        val actual=digest.digest().joinToString(""){"%02x".format(it.toInt() and 255)}
        if(actual!=expectedHash)return null
        val reader=MediaMetadataRetriever()
        try{
            reader.setDataSource(file.absolutePath)
            val raw=if(Build.VERSION.SDK_INT>=27)reader.getScaledFrameAtTime(0,MediaMetadataRetriever.OPTION_CLOSEST_SYNC,640,360)
                else reader.getFrameAtTime(0,MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
            raw?.let{
                if(it.width<=640&&it.height<=360)it
                else{
                    val scale=minOf(640f/it.width,360f/it.height)
                    android.graphics.Bitmap.createScaledBitmap(it,(it.width*scale).toInt().coerceAtLeast(1),(it.height*scale).toInt().coerceAtLeast(1),true).also{out->if(out!==it)it.recycle()}
                }
            }
        }finally{reader.release()}
    }catch(_:Exception){null}
}

/** Matches the web navigation without a bundled icon library. */
private fun archiveNavIcon(context:Context,target:String,color:Int):android.graphics.drawable.Drawable{
    val size=(23*context.resources.displayMetrics.density).toInt().coerceAtLeast(1)
    val bitmap=android.graphics.Bitmap.createBitmap(size,size,android.graphics.Bitmap.Config.ARGB_8888)
    bitmap.density=context.resources.displayMetrics.densityDpi
    val canvas=android.graphics.Canvas(bitmap)
    canvas.scale(size/24f,size/24f)
    val paint=android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply{this.color=color;style=android.graphics.Paint.Style.STROKE;strokeWidth=1.8f;strokeCap=android.graphics.Paint.Cap.ROUND;strokeJoin=android.graphics.Paint.Join.ROUND}
    val path=android.graphics.Path()
    when(target){
        "home"->{path.moveTo(3f,10f);path.lineTo(12f,3f);path.lineTo(21f,10f);path.lineTo(21f,21f);path.lineTo(15f,21f);path.lineTo(15f,14f);path.lineTo(9f,14f);path.lineTo(9f,21f);path.lineTo(3f,21f);path.close();canvas.drawPath(path,paint)}
        "timeline"->{canvas.drawRoundRect(3f,5f,21f,21f,3f,3f,paint);canvas.drawLine(7f,3f,7f,8f,paint);canvas.drawLine(17f,3f,17f,8f,paint);canvas.drawLine(3f,10f,21f,10f,paint);for(y in listOf(14f,18f))for(x in listOf(7f,13f))canvas.drawLine(x,y,x+3f,y,paint)}
        else->{canvas.drawCircle(12f,7f,4f,paint);canvas.drawArc(4f,13f,20f,27f,180f,180f,false,paint)}
    }
    return android.graphics.drawable.BitmapDrawable(context.resources,bitmap).apply{setBounds(0,0,size,size)}
}

/** Actual free disk only: 64 MiB reserve plus one maximum-size RDT original. */
internal fun archiveHasDownloadSpace(available:Long):Boolean = available >= 80L*1024*1024
