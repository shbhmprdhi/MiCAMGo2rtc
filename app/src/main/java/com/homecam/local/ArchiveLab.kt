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
    private val finished: () -> Unit
) {
    private val dir = File(context.noBackupFilesDir, "archive-lab")
    private val worker = Executors.newSingleThreadExecutor()
    private val prefs = context.getSharedPreferences("archive-lab-report", Context.MODE_PRIVATE)
    private fun history(): JSONArray = try { JSONArray(prefs.getString("history", "[]")) } catch (_: Exception) { JSONArray() }
    companion object { private val cameraOperation = AtomicBoolean(false) }
    private data class Camera(val id: String, val name: String)
    private val cameras = mutableListOf<Camera>()
    private val cancelLock = Any()
    private var socket: LocalSocket? = null
    private var cancelled = AtomicBoolean(false)
    private var closed = false
    private var busy = false
    private var selection: String? = null
    private var selectionCamera = ""
    private var selectedFile: File? = null
    private var playing = false
    private var playbackStart = 0L
    private var seekStart = -1L
    private var dialog: AlertDialog? = null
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
        val layout = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            val pad = (16 * resources.displayMetrics.density).toInt()
            setPadding(pad, pad, pad, pad)
        }
        fun label(text: String) = TextView(context).apply { this.text = text; layout.addView(this) }
        fun button(text: String, action: () -> Unit) = Button(context).apply {
            this.text = text; isAllCaps = false; setOnClickListener { action() }; layout.addView(this)
        }
        label("Read-only camera compatibility. No automatic archiving. One index, then one completed clip. Keep camera WAN disabled during physical testing.")
        cameraPicker = Spinner(context); layout.addView(cameraPicker)
        index = button("1 · Retrieve index") { run(false) }
        download = button("2 · Download one completed clip") { run(true) }
        stop = button("Cancel camera operation") { cancel() }
        status = label("Loading registered cameras…")
        status.accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        label("Local original candidates (not a verified archive)")
        files = Spinner(context); layout.addView(files)
        play = button("Play local candidate") { startPlayback() }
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
        video.setOnPreparedListener { player ->
            if (!playing || closed) return@setOnPreparedListener
            player.setOnSeekCompleteListener {
                if (seekStart >= 0 && playing && !closed) {
                    record(JSONObject().put("event","seek-complete").put("elapsedMs",SystemClock.elapsedRealtime()-seekStart))
                    seekStart = -1
                }
            }
            record(JSONObject().put("event","playback-prepared").put("prepareMs",SystemClock.elapsedRealtime()-playbackStart)
                .put("durationMs",video.duration).put("width",player.videoWidth).put("height",player.videoHeight))
            seek.isEnabled = video.duration > 0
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
            if (!closed) { record(JSONObject().put("event","playback-complete")); stopPlayback() }
        }
        button("Stop playback") { stopPlayback() }
        export = button("Export original to Mi Cam Archives") { exportOriginal() }
        remove = button("Delete selected LOCAL candidate") {
            val f = selectedFile ?: return@button
            AlertDialog.Builder(context).setMessage("Delete this phone copy only? Nothing on the camera is changed.")
                .setNegativeButton("Keep",null).setPositiveButton("Delete") { _,_ ->
                    if (!busy && !closed) { stopPlayback(); if (f.delete()) refreshFiles() }
                }.show()
        }
        button("Copy sanitized Archive Lab report") {
            val report = JSONObject().put("schema",1).put("appVersion",BuildConfig.VERSION_NAME).put("events",history())
            context.getSystemService(ClipboardManager::class.java)?.setPrimaryClip(ClipData.newPlainText("Archive Lab report",report.toString(2)))
            Toast.makeText(context,"Archive Lab report copied",Toast.LENGTH_SHORT).show()
        }
        val scroll = ScrollView(context).apply { addView(layout) }
        dialog = AlertDialog.Builder(context).setTitle("Archive Lab").setView(scroll)
            .setNegativeButton("Close") { _,_ -> close() }.create()
        dialog?.setOnDismissListener { close() }
        dialog?.show()
        dialog?.window?.addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        refreshFiles()
        cameraPicker.onItemSelectedListener = object: android.widget.AdapterView.OnItemSelectedListener {
            override fun onNothingSelected(parent: android.widget.AdapterView<*>?) {}
            override fun onItemSelected(parent: android.widget.AdapterView<*>?, view: View?, position: Int, id: Long) {
                if (cameras.getOrNull(position)?.id != selectionCamera) selection = null
                updateButtons()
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
            context.runOnUiThread {
                if (!closed) {
                    cameras.addAll(result)
                    cameraPicker.adapter = ArrayAdapter(context,android.R.layout.simple_spinner_dropdown_item,cameras.map { it.name })
                    busy = false
                    status.text = if (cameras.isEmpty()) "No supported registered camera." else "Choose a camera. Retrieve index explicitly."
                    updateButtons()
                }
            }
        }
    }

    private fun updateButtons() {
        if (closed || !::index.isInitialized) return
        val camera = cameras.getOrNull(cameraPicker.selectedItemPosition)
        cameraPicker.isEnabled = !busy && !playing
        files.isEnabled = !busy && !playing
        index.isEnabled = !busy && !playing && camera != null
        download.isEnabled = !busy && !playing && camera != null && camera.id == selectionCamera && selection != null
        stop.isEnabled = busy && socket != null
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
        files.adapter = ArrayAdapter(context,android.R.layout.simple_spinner_dropdown_item,list.mapIndexed { i,f -> "Candidate ${i+1} · ${f.length()/1024} KiB" })
        files.onItemSelectedListener = object: android.widget.AdapterView.OnItemSelectedListener {
            override fun onNothingSelected(parent: android.widget.AdapterView<*>?) { selectedFile = null; updateButtons() }
            override fun onItemSelected(parent: android.widget.AdapterView<*>?, view: View?, position: Int, id: Long) {
                selectedFile = list.getOrNull(position); updateButtons()
            }
        }
        updateButtons()
    }
    private fun record(event: JSONObject) {
        val history = history()
        while (history.length() >= 24) history.remove(0)
        history.put(event)
        prefs.edit().putString("history",history.toString()).apply()
    }
    private fun run(file: Boolean) {
        if (closed || busy || playing) return
        val camera = cameras.getOrNull(cameraPicker.selectedItemPosition) ?: return
        val token = if (file) selection?.takeIf { selectionCamera == camera.id } ?: return else null
        if (file && (dir.usableSpace < 64L*1024*1024 || (dir.listFiles()?.filter { it.isFile }?.sumOf { it.length() } ?: Long.MAX_VALUE) > 112L*1024*1024)) {
            status.text = "Local storage budget reached. Export or explicitly delete a phone copy first."; return
        }
        if (!cameraOperation.compareAndSet(false,true)) { status.text = "Previous camera operation still closing."; return }
        selection = null
        val part = if (file) File(dir,"sample-${UUID.randomUUID()}.part") else null
        val requestId = UUID.randomUUID().toString().replace("-","")
        val active = LocalSocket()
        val flag = AtomicBoolean(false)
        synchronized(cancelLock) { socket = active; cancelled = flag }
        busy = true; status.text = if (file) "Downloading one completed clip…" else "Reading catalogue…"; updateButtons()
        worker.execute {
            val telemetry = LabTelemetry(context,control)
            var report: JSONObject? = null
            var next: String? = null
            var saved: File? = null
            var outcome = "local-error"
            try {
                telemetry.start()
                val response = active.use {
                    if (flag.get()) throw IOException("cancelled")
                    control.archive(it,camera.id,token,part,flag,requestId)
                }
                val engineReport = response.getJSONObject("report")
                report = engineReport
                next = response.optString("selection").takeIf { it.matches(Regex("[0-9a-f]{32}")) }
                outcome = engineReport.getString("Outcome")
                synchronized(cancelLock) {
                    if (flag.get()) throw IOException("cancelled")
                    if (file && outcome == "ok") {
                        val expected = engineReport.getJSONObject("Candidate").getInt("Bytes")
                        if (part == null || expected <= 0 || part.length() != expected.toLong()) throw IOException("candidate missing")
                        val target = File(dir,part.name.removeSuffix(".part") + ".mp4")
                        if (target.exists() || !part.renameTo(target)) throw IOException("candidate persistence")
                        saved = target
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
            val metrics = try { telemetry.finish() } catch (_: Exception) { JSONObject().put("outcome","unavailable") }
            cameraOperation.set(false)
            val event = JSONObject().put("event",if(file)"download" else "index")
                .put("nativeOutcome",outcome).put("cameraSlot",cameras.indexOf(camera)+1)
                .put("engine",report ?: JSONObject.NULL).put("phone",metrics).put("persisted",saved!=null)
            context.runOnUiThread {
                // Persist sanitized partial results even when the user closes the dialog.
                record(event)
                synchronized(cancelLock) { if (socket === active) socket = null }
                if (!closed) {
                    busy = false
                    if (outcome == "ok" && !file) { selection = next; selectionCamera = camera.id }
                    status.text = when {
                        outcome == "ok" && file -> "Original candidate saved. Play and seek before export."
                        outcome == "ok" -> "Index read: ${report?.optInt("IndexCount")} entries, ${report?.optInt("CompletedCount")} completed. Selection expires in 5 minutes."
                        outcome == "busy" -> "Live or archive work still active. No camera request started; try explicitly after it stops."
                        outcome == "live-closure-unconfirmed" -> "Live teardown uncertain. Restart engine before archive testing."
                        else -> "Archive Lab: $outcome. Copy the report for details."
                    }
                    if (saved != null) refreshFiles()
                    updateButtons()
                }
            }
        }
    }
    private fun cancel() {
        synchronized(cancelLock) {
            cancelled.set(true)
            try { socket?.close() } catch (_: Exception) {}
        }
        if (!closed && busy) status.text = "Cancelling…"
    }
    private fun startPlayback() {
        val f = selectedFile ?: return
        if (busy || playing) return
        playing = true
        playbackStart = SystemClock.elapsedRealtime()
        seekStart = -1
        video.visibility = View.VISIBLE
        video.setVideoPath(f.absolutePath)
        video.start()
        status.text = "Playing local candidate. Check video, audio and seek."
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
        if (!playing) return
        playing = false; seekStart = -1
        video.stopPlayback(); video.visibility = View.GONE
        record(JSONObject().put("event","playback-stopped").put("elapsedMs",SystemClock.elapsedRealtime()-playbackStart))
        updateButtons()
    }
    private fun exportOriginal() {
        val f = selectedFile ?: return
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
                record(JSONObject().put("event","export").put("outcome",if(ok)"verified-copy" else "failed"))
                if (!closed) { busy=false;status.text=if(ok)"Original exported to Download/Mi Cam Archives. Phone candidate retained." else "Export failed; candidate retained.";updateButtons() }
            }
        }
    }
    fun close() {
        if (closed) return
        cancel()
        if (::video.isInitialized) stopPlayback()
        closed = true
        dialog?.dismiss()
        worker.shutdown()
        finished()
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
                .put("hostCpuMs",android.os.Process.getElapsedCpuTime()-cpu).put("engineCpuSampledMs",if(engineCpuStart>=0&&engineCpuEnd>=engineCpuStart)engineCpuEnd-engineCpuStart else -1)
                .put("combinedCpuSamplePeakPercent",cpuPeak)
                .put("samples",samples).put("hostPssPeakKiB",hostPss).put("enginePssPeakKiB",enginePss)
                .put("engineRssPeakKiB",engineRss).put("goHeapPeakKiB",heap).put("phoneThermalPeak",thermal)
                .put("batteryStart",batteryStart).put("batteryEnd",try { battery() } catch (_: Exception) { JSONObject() }).put("cameraTemperature","external-measurement-required")
        }
    }
}
