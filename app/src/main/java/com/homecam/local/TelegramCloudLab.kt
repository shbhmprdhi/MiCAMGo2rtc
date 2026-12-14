package com.homecam.local

import android.app.AlertDialog
import androidx.activity.ComponentDialog
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.core.widget.doAfterTextChanged
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.text.InputType
import android.view.View
import android.view.WindowManager
import android.widget.*
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.net.Proxy
import java.net.URL
import javax.net.ssl.HttpsURLConnection
import java.util.UUID
import java.util.concurrent.Executors

/** Native-only, explicit setup and foreground backup. No listeners, webhooks or WebView bridge. */
internal class TelegramCloudLab(
    private val context:Context,
    private val cameras:List<Pair<String,String>>,
    private val fetchOriginal:((String,Long,Set<String>,Boolean,(Boolean,String,String?)->Unit)->Unit)?=null,
    private val finished:()->Unit
){
    private val vault=CredentialVault(File(context.noBackupFilesDir,"telegram-credentials.v1"),"homecam.telegram.credentials.v1")
    private val worker=Executors.newSingleThreadExecutor()
    private val main=Handler(Looper.getMainLooper())
    private val lock=Any()
    @Volatile private var closed=false
    private var active:HttpsURLConnection?=null
    private var busy=false
    private var loaded=false
    private var config:JSONObject?=null
    private var challenge:Challenge?=null
    private var candidate:Candidate?=null
    private var dialog:ComponentDialog?=null
    private lateinit var dashboardView:ComposeView
    private lateinit var setupScroll:ScrollView
    private val dashboardState=mutableStateOf(CapsuleDashboardState())
    private val uiStages=java.util.ArrayDeque<CapsuleUiStage>()
    private lateinit var token:EditText
    private lateinit var status:TextView
    private lateinit var summary:TextView
    private lateinit var selector:Spinner
    private lateinit var connect:Button
    private lateinit var pair:Button
    private lateinit var check:Button
    private lateinit var confirm:Button
    private lateinit var copy:Button
    private lateinit var command:TextView
    private lateinit var backup:Button
    private lateinit var playbackConfirmed:Button
    private lateinit var wlanBackup:Button
    private var pilotCamera:String?=null
    private var pilotCount=0
    private var freshKey:String?=null
    private var singleFresh=false
    private lateinit var freshTest:Button
    private lateinit var monitor:TextView
    private lateinit var meter:ProgressBar
    private lateinit var trace:TextView
    private var stageLabel=""
    private var stageStarted=0L
    private var stageBytes=0L
    private var stageTotal=0L
    private val stages=java.util.ArrayDeque<String>()
    private val ticker=object:Runnable{override fun run(){if(!closed&&stageStarted>0){renderStage();main.postDelayed(this,250)}}}
    @Volatile private var transferNetwork:android.net.Network?=null
    private data class Challenge(val camera:String,val text:String,val expiry:Long,var offset:Long=0)
    private data class Candidate(val camera:String,val chat:Long,val thread:Long,val title:String)

    fun show(){
        val panel=LinearLayout(context).apply{orientation=LinearLayout.VERTICAL;setPadding(28,12,28,12)}
        fun text(value:String)=TextView(context).apply{text=value;setPadding(0,8,0,8);panel.addView(this)}
        fun button(value:String,action:()->Unit)=Button(context).apply{text=value;setOnClickListener{action()};panel.addView(this)}
        text("Telegram setup").apply{textSize=24f;setTypeface(null,android.graphics.Typeface.BOLD)}
        button("Back to Time Capsule"){if(!busy)showSetup(false)}
        button("Close Time Capsule"){close()}
        text("Use a dedicated BotFather bot in your private forum group. No footage is sent by setup.")
        token=EditText(context).apply{
            hint="Bot token";inputType=InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            isSingleLine=true;isSaveEnabled=false;setFreezesText(false)
            if(android.os.Build.VERSION.SDK_INT>=26)importantForAutofill=View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
            panel.addView(this)
        }
        connect=button("Validate and save bot"){connectBot()}
        summary=text("Reading secure setup…")
        selector=Spinner(context).apply{adapter=ArrayAdapter(context,android.R.layout.simple_spinner_dropdown_item,cameras.map{it.second});panel.addView(this)}
        selector.onItemSelectedListener=object:android.widget.AdapterView.OnItemSelectedListener{
            override fun onNothingSelected(parent:android.widget.AdapterView<*>?){}
            override fun onItemSelected(parent:android.widget.AdapterView<*>?,view:View?,position:Int,id:Long){if(::backup.isInitialized)refresh()}
        }
        pair=button("Generate topic pairing command"){newChallenge()}
        command=text("")
        copy=button("Copy pairing command"){
            challenge?.takeIf{SystemClock.elapsedRealtime()<it.expiry}?.let{
                context.getSystemService(ClipboardManager::class.java)?.setPrimaryClip(ClipData.newPlainText("Time Capsule pairing command",it.text))
                status.text="Paste the command into the matching Telegram topic."
            }
        }
        check=button("Find pairing message"){findPair()}
        confirm=button("Confirm camera topic"){confirmPair()}
        status=text("")
        // Keep the existing native setup and controller; transfer controls are now Compose-only.
        monitor=TextView(context);meter=ProgressBar(context,null,android.R.attr.progressBarStyleHorizontal).apply{max=1000}
        trace=TextView(context)
        freshTest=Button(context);backup=Button(context);playbackConfirmed=Button(context);wlanBackup=Button(context)
        setupScroll=ScrollView(context).apply{addView(panel);visibility=View.GONE}
        dashboardView=ComposeView(context).apply{
            setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
            setContent {
                CapsuleDashboard(dashboardState.value,
                    onCamera={index->if(!closed&&!busy&&index in cameras.indices){selector.setSelection(index);refresh()}},
                    onFresh={if(freshTest.isEnabled&&!closed)startPilot(true)},
                    onWlan={if(wlanBackup.isEnabled&&!closed)startPilot()},
                    onSaved={if(backup.isEnabled&&!closed)startBackup(false)},
                    onApprove={if(playbackConfirmed.isEnabled&&!closed)startBackup(true)},
                    onSetup={if(!busy&&!closed)showSetup(true)},
                    onClose={close()})
            }
        }
        status.doAfterTextChanged{publishDashboard()}
        val root=FrameLayout(context).apply{
            addView(dashboardView,FrameLayout.LayoutParams(-1,-1))
            addView(setupScroll,FrameLayout.LayoutParams(-1,-1))
        }
        val night=context.resources.configuration.uiMode and android.content.res.Configuration.UI_MODE_NIGHT_MASK
        val theme=if(night==android.content.res.Configuration.UI_MODE_NIGHT_YES)android.R.style.Theme_Material_NoActionBar else android.R.style.Theme_Material_Light_NoActionBar
        val d=ComponentDialog(context,theme)
        dialog=d;d.setOnDismissListener{close()}
        d.window?.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        d.setContentView(root)
        d.show()
        d.window?.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        d.window?.setLayout(-1,-1)
        refresh()
        task("Reading encrypted setup…",{
            val raw=vault.read()
            if(raw==null)null else try{JSONObject(String(raw,Charsets.UTF_8)).also{validateConfig(it)}}finally{raw.fill(0)}
        }){loaded=true;config=it;restoreChallenge();status.text=if(it==null)"Enter your dedicated bot token." else if(challenge!=null)"Pairing command restored. Find the message you sent." else "Saved setup loaded locally.";if(it==null||challenge!=null)showSetup(true)}
    }
    private fun showSetup(show:Boolean){
        if(closed||busy)return
        if(!show){token.text.clear();(context.getSystemService(Context.INPUT_METHOD_SERVICE) as? android.view.inputmethod.InputMethodManager)?.hideSoftInputFromWindow(token.windowToken,0)}
        setupScroll.visibility=if(show)View.VISIBLE else View.GONE
        dashboardView.visibility=if(show)View.GONE else View.VISIBLE
        publishDashboard()
    }
    private fun publishDashboard(){
        if(closed||!::dashboardView.isInitialized||!::wlanBackup.isInitialized)return
        val topics=config?.optJSONObject("topics")
        val running=stageStarted>0
        val elapsed=if(running)(SystemClock.elapsedRealtime()-stageStarted).coerceAtLeast(1L)else null
        val operation=CapsuleUiOperation(
            title=if(running)stageLabel else if(busy)"Working…" else "Ready",
            elapsedMs=elapsed,
            transferred=if(running&&stageTotal>0)stageBytes else null,
            total=if(running&&stageTotal>0)stageTotal else null,
            running=running)
        val rows=uiStages.toList()+if(running)listOf(CapsuleUiStage(stageLabel,"In progress",CapsuleStageState.ACTIVE))else emptyList()
        dashboardState.value=CapsuleDashboardState(
            cameras=cameras.map{CapsuleUiCamera(it.second,topics?.has(it.first)==true)},
            selected=selector.selectedItemPosition.coerceAtLeast(0),operation=operation,stages=rows,
            status=status.text.toString(),busy=busy,
            canFetch=wlanBackup.isEnabled,canUploadSaved=backup.isEnabled,canApprovePlayback=playbackConfirmed.isEnabled)
    }
    private fun refresh(){
        if(closed)return
        val c=config;val topics=c?.optJSONObject("topics")?:JSONObject()
        summary.text=if(c==null)"Bot not connected" else "@"+c.getString("username")+" · "+cameras.count{topics.has(it.first)}+"/"+cameras.size+" topics linked\n"+
            cameras.joinToString("\n"){it.second+": "+if(topics.has(it.first))"Linked" else "Not linked"}
        token.visibility=if(c==null)View.VISIBLE else View.GONE
        connect.visibility=token.visibility
        val linked=cameras.getOrNull(selector.selectedItemPosition)?.let{topics.has(it.first)}==true
        val pairingVisible=c!=null&&!linked
        for(view in listOf(pair,command,copy,check,confirm))view.visibility=if(pairingVisible)View.VISIBLE else View.GONE
        token.isEnabled=!busy&&loaded&&c==null
        connect.isEnabled=!busy&&loaded&&c==null
        selector.isEnabled=!busy
        pair.isEnabled=!busy&&c!=null&&cameras.isNotEmpty()&&cameras.getOrNull(selector.selectedItemPosition)?.let{!topics.has(it.first)}==true
        backup.isEnabled=!busy&&c!=null&&topics.length()>0
        playbackConfirmed.isEnabled=!busy&&c!=null&&cameras.getOrNull(selector.selectedItemPosition)?.let{topics.has(it.first)}==true
        wlanBackup.isEnabled=!busy&&fetchOriginal!=null&&c!=null&&cameras.getOrNull(selector.selectedItemPosition)?.let{topics.has(it.first)}==true
        freshTest.isEnabled=wlanBackup.isEnabled
        val valid=challenge?.let{SystemClock.elapsedRealtime()<it.expiry}==true
        copy.isEnabled=!busy&&valid
        check.isEnabled=!busy&&valid
        confirm.isEnabled=!busy&&valid&&candidate!=null
        publishDashboard()
    }
    private fun <T> task(message:String,work:()->T,done:(T)->Unit){
        if(closed||busy)return
        busy=true;status.text=message;refresh()
        worker.execute{
            try{
                val result=work()
                main.post{if(!closed){busy=false;done(result);refresh()}}
            }catch(_:Exception){
                main.post{if(!closed){busy=false;pilotCamera=null;freshKey=null;finishStage("Failed · local original retained if present",CapsuleStageState.FAILED);status.text="Request failed or was rejected. Unverified phone originals retained. No automatic retry.";refresh()}}
            }
        }
    }
    private fun validateConfig(c:JSONObject){
        require(c.getInt("schema")==1&&telegramTokenValid(c.getString("token")))
        require(c.getLong("bot")>0&&c.getString("username").matches(Regex("[A-Za-z0-9_]{5,32}")))
        require(c.getLong("chat")<=0)
        val topics=c.getJSONObject("topics")
        val ids=mutableSetOf<Long>()
        for(key in topics.keys()){
            require(key.matches(Regex("[0-9a-f]{32}")))
            val thread=topics.getLong(key)
            require(thread>1&&ids.add(thread)&&c.getLong("chat")<0)
        }
    }
    private fun save(c:JSONObject){
        validateConfig(c)
        val bytes=c.toString().toByteArray(Charsets.UTF_8)
        try{synchronized(lock){if(closed)throw IOException("closed");vault.write(bytes)}}finally{bytes.fill(0)}
    }
    private fun connectBot(){
        if(!loaded||config!=null)return
        val value=token.text.toString().trim()
        token.text.clear()
        if(!telegramTokenValid(value)){status.text="Invalid bot token format.";return}
        task("Checking bot with Telegram…",{
            val me=call(value,"getMe",JSONObject()) as JSONObject
            require(me.optBoolean("is_bot")&&me.optLong("id")>0)
            val webhook=call(value,"getWebhookInfo",JSONObject()) as JSONObject
            require(webhook.optString("url").isEmpty())
            JSONObject().put("schema",1).put("token",value).put("bot",me.getLong("id")).put("username",me.getString("username"))
                .put("chat",0L).put("topics",JSONObject()).also{save(it)}
        }){config=it;status.text="Bot verified and saved securely. Select a camera to link its topic."}
    }
    private fun newChallenge(){
        if(busy)return
        val c=config?:return
        val camera=cameras.getOrNull(selector.selectedItemPosition)?:return
        if(c.getJSONObject("topics").has(camera.first))return
        val code=UUID.randomUUID().toString().replace("-","").take(24)
        val text="/pair_"+code+"@"+c.getString("username")
        val updated=JSONObject(c.toString()).put("pairing",JSONObject().put("camera",camera.first).put("text",text).put("expires",System.currentTimeMillis()+300000L).put("elapsed",SystemClock.elapsedRealtime()+300000L))
        task("Saving expiring pairing command…",{save(updated);updated}){
            config=it;candidate=null;restoreChallenge();status.text="Send the command, then return here and tap Find pairing message."
        }
    }
    private fun restoreChallenge(){
        challenge=null;command.text=""
        val c=config?:return;val p=c.optJSONObject("pairing")?:return
        val remaining=p.optLong("expires")-System.currentTimeMillis()
        val elapsed=p.optLong("elapsed")-SystemClock.elapsedRealtime()
        val camera=cameras.firstOrNull{it.first==p.optString("camera")}?:return
        val text=p.optString("text")
        if(remaining !in 1L..300000L||elapsed !in 1L..300000L||c.getJSONObject("topics").has(camera.first)||!text.matches(Regex("/pair_[0-9a-f]{24}@[A-Za-z0-9_]{5,32}"))||!text.endsWith("@"+c.getString("username")))return
        challenge=Challenge(camera.first,text,SystemClock.elapsedRealtime()+minOf(remaining,elapsed))
        command.text="Send this command in "+camera.second+" before it expires:\n"+text
    }
    private fun findPair(){
        val c=config?:return;val p=challenge?:return
        if(SystemClock.elapsedRealtime()>=p.expiry){status.text="Pairing expired. Generate another command.";refresh();return}
        val offset=p.offset
        task("Checking pairing message…",{
            val args=JSONObject().put("timeout",0).put("limit",100).put("allowed_updates",JSONArray().put("message"))
            if(offset>0)args.put("offset",offset)
            val updates=call(c.getString("token"),"getUpdates",args) as JSONArray
            var next=offset;var match:Candidate?=null
            for(i in 0 until updates.length()){
                val u=updates.getJSONObject(i);next=maxOf(next,u.getLong("update_id")+1)
                val m=u.optJSONObject("message")?:continue
                if(m.optString("text")!=p.text||!m.optBoolean("is_topic_message")||m.optJSONObject("from")?.optBoolean("is_bot")!=false)continue
                val chat=m.optJSONObject("chat")?:continue
                val chatId=chat.optLong("id");val thread=m.optLong("message_thread_id")
                if(chatId>=0||thread<=1||chat.optString("type")!="supergroup"||!chat.optBoolean("is_forum"))continue
                if(c.getLong("chat")!=0L&&c.getLong("chat")!=chatId)continue
                val topics=c.getJSONObject("topics")
                if(topics.keys().asSequence().any{it!=p.camera&&topics.getLong(it)==thread})continue
                val info=call(c.getString("token"),"getChat",JSONObject().put("chat_id",chatId)) as JSONObject
                if(!telegramPrivateForum(info,chatId))continue
                val member=call(c.getString("token"),"getChatMember",JSONObject().put("chat_id",chatId).put("user_id",c.getLong("bot"))) as JSONObject
                if(!telegramCanPost(member,info))continue
                require(match==null)
                match=Candidate(p.camera,chatId,thread,info.optString("title").take(100))
            }
            next to match
        }){(next,match)->
            if(challenge!==p||SystemClock.elapsedRealtime()>=p.expiry){candidate=null;status.text="Pairing expired. Generate another command."}
            else{
                p.offset=next;candidate=match
                status.text=if(match==null)"No valid pairing found yet. Send the exact command in the private topic, then check again." else
                    "Confirm "+(cameras.firstOrNull{it.first==match.camera}?.second?:"camera")+" in group "+match.title+". Verify you sent the command in the correct topic."
            }
        }
    }
    private fun confirmPair(){
        val c=config?:return;val p=challenge?:return;val m=candidate?:return
        if(SystemClock.elapsedRealtime()>=p.expiry||p.camera!=m.camera){status.text="Pairing expired.";refresh();return}
        if(busy)return
        val updated=JSONObject(c.toString())
        updated.put("chat",m.chat);updated.getJSONObject("topics").put(m.camera,m.thread);updated.remove("pairing")
        task("Saving topic mapping…",{save(updated);updated}){
            config=it;candidate=null;challenge=null;command.text="";status.text="Topic linked. No media has been sent."
        }
    }
    private fun call(secret:String,method:String,args:JSONObject):Any{
        require(telegramTokenValid(secret))
        require(method in setOf("getMe","getWebhookInfo","getUpdates","getChat","getChatMember","getFile"))
        val conn=openTelegramConnection(URL("https://api.telegram.org/bot"+secret+"/"+method))
        synchronized(lock){if(closed){conn.disconnect();throw IOException("closed")};active=conn}
        try{
            conn.instanceFollowRedirects=false;conn.connectTimeout=10000;conn.readTimeout=15000
            conn.requestMethod="POST";conn.doOutput=true;conn.useCaches=false
            conn.setRequestProperty("Content-Type","application/json")
            val body=args.toString().toByteArray(Charsets.UTF_8)
            conn.setFixedLengthStreamingMode(body.size)
            conn.outputStream.use{it.write(body)}
            if(conn.responseCode!=200)throw IOException("Telegram request rejected")
            val data=conn.inputStream.use{input->
                val out=java.io.ByteArrayOutputStream();val buffer=ByteArray(8192)
                while(true){val n=input.read(buffer);if(n<0)break;if(out.size()+n>2*1024*1024)throw IOException("response too large");out.write(buffer,0,n)}
                out.toByteArray()
            }
            val reply=JSONObject(String(data,Charsets.UTF_8));require(reply.optBoolean("ok"))
            return reply.get("result")
        }finally{synchronized(lock){if(active===conn)active=null};conn.disconnect()}
    }
    private fun formatBytes(bytes:Long):String=java.lang.String.format(java.util.Locale.ROOT,"%.2f MB",bytes/1000000.0)
    private fun beginStage(label:String,total:Long=0L){
        if(closed)return
        if(stageStarted>0)finishStage("Completed")
        stageLabel=label;stageStarted=SystemClock.elapsedRealtime();stageBytes=0;stageTotal=total
        meter.visibility=View.VISIBLE;meter.isIndeterminate=total<=0;meter.progress=0
        renderStage();main.removeCallbacks(ticker);main.postDelayed(ticker,250)
    }
    private fun renderStage(){
        if(closed||stageStarted<=0)return
        val ms=(SystemClock.elapsedRealtime()-stageStarted).coerceAtLeast(1L)
        val detail=if(stageTotal>0) " · "+formatBytes(stageBytes)+" / "+formatBytes(stageTotal)+" · "+formatBytes(capsuleRate(stageBytes,ms)?:0)+"/s" else ""
        monitor.text=stageLabel+" · "+(ms/1000)+"s"+detail
        if(stageTotal>0)meter.progress=(stageBytes.coerceIn(0L,stageTotal)*1000/stageTotal).toInt()
        publishDashboard()
    }
    private fun finishStage(result:String,state:CapsuleStageState=CapsuleStageState.COMPLETE){
        if(closed||stageStarted<=0)return
        val ms=(SystemClock.elapsedRealtime()-stageStarted).coerceAtLeast(1L)
        val detail=if(stageTotal>0)" · "+formatBytes(stageBytes)+" · avg "+formatBytes(capsuleRate(stageBytes,ms)?:0)+"/s" else ""
        if(stages.size>=14)stages.removeFirst()
        stages.addLast(stageLabel+" · "+java.lang.String.format(java.util.Locale.ROOT,"%.2fs",ms/1000.0)+detail+" · "+result)
        trace.text=stages.joinToString("\n");monitor.text=result
        if(uiStages.size>=14)uiStages.removeFirst()
        uiStages.addLast(CapsuleUiStage(stageLabel,java.lang.String.format(java.util.Locale.ROOT,"%.2fs",ms/1000.0)+detail+" · "+result,state))
        stageStarted=0;main.removeCallbacks(ticker);meter.visibility=View.GONE
        publishDashboard()
    }
    private fun resetMonitor(){
        finishStage("Stopped",CapsuleStageState.FAILED);stages.clear();uiStages.clear();trace.text="";monitor.text="Transfer testbench · preparing";publishDashboard()
    }
    private fun workerStage(label:String,total:Long=0L){main.post{if(!closed)beginStage(label,total)}}
    private fun workerProgress(bytes:Long){main.post{if(!closed&&stageStarted>0){stageBytes=bytes;renderStage()}}}
    private fun workerFinish(result:String,state:CapsuleStageState=CapsuleStageState.COMPLETE){main.post{if(!closed)finishStage(result,state)}}
    fun cameraStage(label:String,start:Long?){
        val stamp=start?.let{java.time.Instant.ofEpochSecond(it).atZone(java.time.ZoneId.systemDefault()).format(java.time.format.DateTimeFormatter.ofPattern("dd MMM HH:mm:ss",java.util.Locale.ENGLISH))}
        beginStage(label+if(stamp!=null)" · "+stamp else "")
    }
    fun cameraResult(file:Boolean,outcome:String,report:JSONObject?,bytes:Long,elapsed:Long){
        val bps=report?.optLong("BytesPerSecond",-1)?:-1
        val timing=report?.optJSONObject("Stats")?.optJSONObject("Timing")
        val handshake=timing?.optLong("HandshakeMS",-1)?:-1
        val fileMs=timing?.optLong("FileMS",-1)?:-1
        val result=if(file&&outcome=="ok")"RDT saved "+formatBytes(bytes)+(if(bps>0)" · camera avg "+formatBytes(bps)+"/s" else "")+(if(fileMs>=0)" · file "+fileMs+"ms" else "")+(if(handshake>=0)" · handshake "+handshake+"ms" else "")+" · total "+elapsed+"ms"
            else if(!file&&outcome=="ok")"Catalogue · "+(report?.optInt("CompletedCount")?:0)+" completed"
            else "Camera stopped · "+outcome
        finishStage(result,if(outcome=="ok")CapsuleStageState.COMPLETE else CapsuleStageState.FAILED)
    }
    private fun startPilot(freshOnly:Boolean=false){
        val c=config?:return;val camera=cameras.getOrNull(selector.selectedItemPosition)?:return
        if(busy||fetchOriginal==null||!c.getJSONObject("topics").has(camera.first))return
        if(!capsuleHasInternet(context)){status.text="Connect to the internet using Wi-Fi or mobile data first.";return}
        AlertDialog.Builder(context).setTitle((if(freshOnly)"Fresh camera test · " else "Start WLAN backup · ")+camera.second)
            .setMessage(if(freshOnly)"Read the camera catalogue and download exactly one new SD recording, then upload and verify it. Saved originals are not selected for this test. Wi-Fi or mobile data is used for Telegram. The initial playback approval still applies." else "Back up saved originals for this camera, then retrieve the oldest missing completed recordings one by one (up to five new originals per pilot). Use smart verification (initial and periodic full checks, otherwise matching file metadata) and automatically delete each approved original before downloading the next. No retention window. Camera must be locally reachable (including this phone's hotspot). Telegram uses Wi-Fi or mobile data; upload and verification consume data. Stop on failure or lost internet.")
            .setNegativeButton("Cancel",null).setPositiveButton("Start"){_,_->
                if(!closed&&!busy&&capsuleHasInternet(context)){
                    resetMonitor();pilotCamera=camera.first;pilotCount=0;singleFresh=freshOnly;freshKey=null
                    if(freshOnly){
                        task("Checking previous receipts…",{
                            TimeCapsuleLedger(context).use{ledger->
                                val pending=capsuleOriginals(context).any{it.camera==camera.first&&ledger.read(it.identity)?.optString("state") in setOf("uploading","remote","verified")}
                                pending to ledger.identities()
                            }
                        }){(pending,excluded)->if(pending){pilotCamera=null;status.text="Finish existing pending upload or playback confirmation first."}else fetchPilot(excluded)}
                    }else backupTask(c,c.getJSONObject("topics"),cameras.toMap(),false)
                }
            }.show()
    }
    private fun fetchPilot(excluded:Set<String>){
        val camera=pilotCamera?:return
        val fetch=fetchOriginal?:return
        if(closed)return
        if(!capsuleHasInternet(context)){pilotCamera=null;freshKey=null;status.text="Internet lost; backup stopped.";refresh();return}
        if(pilotCount>=(if(singleFresh)1 else 5)){pilotCamera=null;freshKey=null;status.text=if(singleFresh)"Fresh camera test finished." else "WLAN pilot batch finished.";refresh();return}
        busy=true;status.text="Reading next original from camera…";refresh()
        fetch(camera,0L,excluded,pilotCount==0){ok,message,key->
            if(!closed){
                busy=false
                if(ok&&key!=null){
                    freshKey=key;pilotCount++
                    val c=config
                    if(c!=null&&capsuleHasInternet(context))backupTask(c,c.getJSONObject("topics"),cameras.toMap(),false)
                    else{pilotCamera=null;status.text="Internet lost; saved original retained.";refresh()}
                }else{pilotCamera=null;freshKey=null;finishStage(message,CapsuleStageState.FAILED);status.text=message;refresh()}
            }
        }
    }
    private fun startBackup(approvePlayback:Boolean){
        val c=config?:return
        if(busy)return
        if(!capsuleHasInternet(context)){status.text="Connect to the internet before backup (Wi-Fi or mobile data).";return}
        // A dedicated bot may upload only to the saved private forum and camera topic.
        val topics=c.getJSONObject("topics")
        val cameraNames=cameras.toMap()
        val selected=cameras.getOrNull(selector.selectedItemPosition)
        pilotCamera=null;freshKey=null;singleFresh=false
        if(approvePlayback){
            if(selected==null||!topics.has(selected.first))return
            AlertDialog.Builder(context).setTitle("Confirm playback · "+selected.second)
                .setMessage("Only confirm after opening the test video in the correct Telegram topic and checking picture, audio and seeking. The verified phone copy will then be deleted automatically.")
                .setNegativeButton("Cancel",null).setPositiveButton("I checked playback"){_,_->resetMonitor();backupTask(c,topics,cameraNames,true,selected.first)}.show()
        }else{
            AlertDialog.Builder(context).setTitle("Back up saved originals")
                .setMessage("Send existing verified phone recordings one at a time to their linked private topics using Wi-Fi or mobile data. Upload and verification consume data. After native playback is approved and smart verification passes, delete the local copy automatically. Routine metadata checks do not prove byte-for-byte equality. Unverified recordings are retained.")
                .setNegativeButton("Cancel",null).setPositiveButton("Start"){_,_->resetMonitor();backupTask(c,topics,cameraNames,false)}.show()
        }
    }
    private fun backupTask(c:JSONObject,topics:JSONObject,names:Map<String,String>,approvePlayback:Boolean,approvalCamera:String?=null){
        val pilot=pilotCamera
        val exactFresh=freshKey
        val uplink=capsuleInternetNetwork(context)?:run{pilotCamera=null;status.text="Internet disconnected.";return}
        task("Checking saved originals…",{
            if(!CapsuleTransferGate.active.compareAndSet(false,true))throw IOException("Another transfer closing")
            try{
                transferNetwork=uplink
                TimeCapsuleLedger(context).use{ledger->
                    val secret=c.getString("token");val chat=c.getLong("chat");val bot=c.getLong("bot")
                    val originals=capsuleOriginals(context).filter{topics.has(it.camera)&&names.containsKey(it.camera)&&(pilot==null||it.camera==pilot)&&(!approvePlayback||it.camera==approvalCamera)&&(exactFresh==null||it.identity==exactFresh)}
                    var continuePilot=true
                    var removed=0
                    var result="No eligible saved originals."
                    if(exactFresh!=null&&originals.size!=1){continuePilot=false;result="Fresh original unavailable or ambiguous; stopped."}
                    for(original in if(continuePilot)originals else emptyList()){
                        if(closed||Thread.currentThread().isInterrupted||capsuleInternetNetwork(context)!=uplink)throw IOException("cancelled")
                        val thread=topics.getLong(original.camera)
                        val destination="$bot:$chat:$thread:${original.camera}:video"
                        val previous=ledger.read(original.identity)
                        if(approvePlayback&&(previous?.optString("state")!="verified"||ledger.approved(destination)))continue
                        val length=original.file.length()
                        workerStage(if(exactFresh==original.identity)"Fresh camera original · local SHA-256" else "Saved phone original · local SHA-256")
                        val local=original.file.inputStream().use{capsuleDigest(it,16L*1024*1024)}
                        require(local.first==length&&local.second==original.hash)
                        workerFinish("Local original · "+formatBytes(length))
                        workerStage("Checking approved private Telegram destination")
                        val info=call(secret,"getChat",JSONObject().put("chat_id",chat)) as JSONObject
                        require(telegramPrivateForum(info,chat))
                        val member=call(secret,"getChatMember",JSONObject().put("chat_id",chat).put("user_id",bot)) as JSONObject
                        require(telegramCanPost(member,info))
                        workerFinish("Group and media permissions checked")
                        val receipt=previous ?: JSONObject().put("identity",original.identity).put("camera",original.camera)
                            .put("start",original.start).put("duration",original.duration).put("flags",original.flags)
                            .put("sha256",original.hash).put("bytes",length).put("chat",chat).put("thread",thread).put("bot",bot)
                            .put("media","video").put("state","uploading")
                        require(receipt.getString("sha256")==original.hash&&receipt.getLong("bytes")==length&&receipt.getLong("chat")==chat&&receipt.getLong("thread")==thread&&receipt.getLong("bot")==bot)
                        if(previous==null){
                            if(approvePlayback)continue
                            if(pilot!=null&&!capsuleHasInternet(context))throw IOException("Internet lost")
                            // Probe the original locally before writing an upload intent. No media bytes are changed.
                            workerStage("Reading video metadata and thumbnail")
                            val presentation=capsuleReadVideoMetadata(original.file)
                            workerFinish("${presentation.width} × ${presentation.height} · ${presentation.duration}s · "+if(presentation.thumbnail!=null)"JPEG preview prepared" else "No local preview available")
                            receipt.put("presentation_version",1).put("local_video_duration",presentation.duration)
                                .put("local_video_width",presentation.width).put("local_video_height",presentation.height)
                            // Persist intent before POST. A lost response must not trigger duplicate media.
                            ledger.write(original.identity,receipt)
                            workerStage("Telegram upload · "+(names[original.camera]?:"Camera"),length)
                            main.post{if(!closed)status.text="Uploading original · "+names[original.camera]}
                            val message=uploadVideo(secret,chat,thread,original,names[original.camera]?:"Camera",presentation)
                            require(message.getJSONObject("chat").getLong("id")==chat&&message.optLong("message_thread_id")==thread)
                            val video=message.getJSONObject("video")
                            receipt.put("message",message.getLong("message_id")).put("file_id",video.getString("file_id"))
                                .put("file_unique_id",video.optString("file_unique_id")).put("reported_size",video.optLong("file_size",-1)).put("state","remote")
                            receipt.put("remote_video_duration",video.optInt("duration",0)).put("remote_video_width",video.optInt("width",0))
                                .put("remote_video_height",video.optInt("height",0)).put("remote_has_thumbnail",video.optJSONObject("thumbnail")!=null)
                                .put("presentation_ok",capsuleVideoPresentationMatches(presentation.duration,presentation.width,presentation.height,video))
                            ledger.write(original.identity,receipt)
                            workerFinish("Telegram accepted video · ${video.optInt("duration",0)}s · ${video.optInt("width",0)} × ${video.optInt("height",0)}"+if(video.optJSONObject("thumbnail")!=null)" · preview present" else " · no preview reported")
                        }
                        if(receipt.optInt("presentation_version",0)==1&&receipt.optString("state")!="uploading"&&!receipt.optBoolean("presentation_ok")){
                            continuePilot=false;result="Telegram video duration or dimensions disagree with local MP4. Original retained; no automatic re-upload.";break
                        }
                        when(receipt.getString("state")){
                            "uploading"->{continuePilot=false;result="An earlier upload has an uncertain result. Phone original retained; no duplicate sent.";break}
                            "remote","verified","purged"->{
                                workerStage("Telegram file metadata")
                                val remote=call(secret,"getFile",JSONObject().put("file_id",receipt.getString("file_id"))) as JSONObject
                                val path=validatedRemotePath(remote)
                                val reported=receipt.optLong("reported_size",-1)
                                if(!capsuleMetadataMatches(length,receipt.optString("file_unique_id"),reported,remote)){
                                    continuePilot=false;result="Telegram file identity or size differs. Original retained.";workerFinish(result,CapsuleStageState.FAILED);break
                                }
                                val complete=capsuleCompleteMetadata(length,reported,remote)
                                val prior=receipt.optString("verification")
                                val newlyVerified=receipt.optString("state")=="remote"||prior !in setOf("sha256","metadata")
                                val full=if(newlyVerified) capsuleFullVerificationRequired(ledger.verificationCount(destination),ledger.approved(destination),complete)||receipt.optString("state")!="remote"
                                    else prior=="metadata"&&!complete
                                if(full){
                                    workerFinish("Metadata received")
                                    workerStage("Telegram sample download · SHA-256",length)
                                    main.post{if(!closed)status.text="Sample verification · checking full SHA-256…"}
                                    val digest=remoteDigest(secret,path,length)
                                    if(digest.first!=length||digest.second!=original.hash){
                                        continuePilot=false;result="Remote checksum differs. Original retained; no automatic duplicate or conversion.";workerFinish(result,CapsuleStageState.FAILED);break
                                    }
                                    workerFinish("SHA-256 matched")
                                }else workerFinish(if(prior=="sha256")"Prior full hash + metadata matched" else "Metadata matched · no video re-download")
                                if(newlyVerified||full){
                                    receipt.put("state","verified").put("verified_at",System.currentTimeMillis())
                                        .put("verification",if(full)"sha256" else "metadata")
                                    ledger.recordVerification(destination,original.identity,receipt)
                                }
                            }
                            else->throw IOException("Unknown receipt state")
                        }
                        if(capsuleInternetNetwork(context)!=uplink)throw IOException("Internet connection changed")
                        if(approvePlayback){
                            // Only approve the verified test found in the selected camera's topic.
                            ledger.approve(destination)
                        }
                        if(!ledger.approved(destination)){
                            workerStage("Native playback approval");workerFinish("Waiting for your confirmation; original retained",CapsuleStageState.PENDING)
                            continuePilot=false
                            result="Verified test in "+names[original.camera]+". Open the video in Telegram, then return and confirm native playback. Phone copy retained until confirmation."
                            break
                        }
                        if(!capsuleMayPurge(receipt,original,true))throw IOException("Deletion admission")
                        // Re-check actual local bytes and persist the receipt before deletion.
                        val finalHash=original.file.inputStream().use{capsuleDigest(it,length)}
                        require(finalHash.first==length&&finalHash.second==original.hash)
                        workerStage("Phone cleanup")
                        synchronized(lock){
                            if(closed)throw IOException("closed")
                            ledger.write(original.identity,receipt)
                            if(!original.file.delete())throw IOException("Phone deletion failed")
                            receipt.put("state","purged")
                            ledger.write(original.identity,receipt)
                            context.getSharedPreferences("archive-local-metadata",Context.MODE_PRIVATE).edit().remove(original.file.name).commit()
                        }
                        removed++;result="Backed up and automatically removed $removed phone copies."
                        workerFinish("Deleted "+formatBytes(length)+" · "+receipt.optString("verification"))
                        if(approvePlayback)break
                        // Stay below the documented group message-rate limit.
                        Thread.sleep(4000)
                    }
                    Triple(result,continuePilot,ledger.identities())
                }
            }finally{transferNetwork=null;CapsuleTransferGate.active.set(false)}
        }){(result,canContinue,excluded)->
            status.text=result
            if(pilot!=null&&canContinue&&!approvePlayback){freshKey=null;fetchPilot(excluded)} else{pilotCamera=null;freshKey=null}
        }
    }
    private fun openTelegramConnection(url:URL):HttpsURLConnection{
        require(url.protocol=="https"&&url.host=="api.telegram.org"&&url.port==-1&&url.userInfo==null)
        val network=transferNetwork
        if(network!=null&&capsuleInternetNetwork(context)!=network)throw IOException("Internet connection changed")
        return (if(network!=null)network.openConnection(url,Proxy.NO_PROXY) else url.openConnection(Proxy.NO_PROXY)) as HttpsURLConnection
    }
    private fun <T> connected(url:URL,work:(HttpsURLConnection)->T):T{
        val conn=openTelegramConnection(url)
        synchronized(lock){if(closed){conn.disconnect();throw IOException("closed")};active=conn}
        try{
            conn.instanceFollowRedirects=false;conn.connectTimeout=15000;conn.readTimeout=60000
            conn.useCaches=false
            return work(conn)
        }finally{synchronized(lock){if(active===conn)active=null};conn.disconnect()}
    }
    private fun uploadVideo(secret:String,chat:Long,thread:Long,original:CapsuleOriginal,name:String,presentation:CapsuleVideoMetadata):JSONObject{
        require(telegramTokenValid(secret)&&chat<0&&thread>1)
        val boundary="Capsule"+UUID.randomUUID().toString().replace("-","")
        val caption=capsuleCaption(original,name,java.time.ZoneId.systemDefault())
        val fields=linkedMapOf("chat_id" to chat.toString(),"message_thread_id" to thread.toString(),"caption" to caption.html,"parse_mode" to "HTML","disable_notification" to "true","supports_streaming" to "true")
        fields["duration"]=presentation.duration.toString();fields["width"]=presentation.width.toString();fields["height"]=presentation.height.toString()
        val thumbnail=presentation.thumbnail
        if(thumbnail!=null)fields["thumbnail"]="attach://preview"
        val thumbnailHeader=if(thumbnail!=null)("\r\n--"+boundary+"\r\nContent-Disposition: form-data; name=\"preview\"; filename=\"preview.jpg\"\r\nContent-Type: image/jpeg\r\n\r\n").toByteArray(Charsets.UTF_8)else ByteArray(0)
        val prefix=buildString{
            for((k,v) in fields){append("--"+boundary+"\r\nContent-Disposition: form-data; name=\""+k+"\"\r\n\r\n"+v+"\r\n")}
            append("--"+boundary+"\r\nContent-Disposition: form-data; name=\"video\"; filename=\""+caption.filename+"\"\r\nContent-Type: video/mp4\r\n\r\n")
        }.toByteArray(Charsets.UTF_8)
        val suffix=("\r\n--"+boundary+"--\r\n").toByteArray(Charsets.UTF_8)
        return connected(URL("https://api.telegram.org/bot"+secret+"/sendVideo")){conn->
            conn.requestMethod="POST";conn.doOutput=true
            conn.setRequestProperty("Content-Type","multipart/form-data; boundary="+boundary)
            conn.setFixedLengthStreamingMode(prefix.size.toLong()+original.file.length()+thumbnailHeader.size+(thumbnail?.size?:0)+suffix.size)
            conn.outputStream.use{out->
                out.write(prefix)
                original.file.inputStream().use{input->
                    val buffer=ByteArray(64*1024)
                    var bytes=0L;var last=0L
                    while(true){if(closed||Thread.currentThread().isInterrupted||capsuleInternetNetwork(context)!=transferNetwork)throw IOException("cancelled");val n=input.read(buffer);if(n<0)break;out.write(buffer,0,n);bytes+=n
                        val now=SystemClock.elapsedRealtime();if(now-last>=250){workerProgress(bytes);last=now}}
                    workerProgress(bytes)
                }
                if(thumbnail!=null){out.write(thumbnailHeader);out.write(thumbnail)}
                out.write(suffix)
            }
            if(conn.responseCode!=200)throw IOException("Upload not confirmed")
            val reply=conn.inputStream.use{input->
                val bytes=java.io.ByteArrayOutputStream();val buffer=ByteArray(8192)
                while(true){val n=input.read(buffer);if(n<0)break;if(bytes.size()+n>2*1024*1024)throw IOException("response too large");bytes.write(buffer,0,n)}
                JSONObject(String(bytes.toByteArray(),Charsets.UTF_8))
            }
            require(reply.optBoolean("ok"));reply.getJSONObject("result")
        }
    }
    private fun validatedRemotePath(file:JSONObject):String{
        val path=file.getString("file_path")
        require(path.length in 1..512&&path.split('/').all{it.matches(Regex("[A-Za-z0-9_-][A-Za-z0-9_.-]*"))&&it!="."&&it!=".."})
        return path
    }
    private fun remoteDigest(secret:String,path:String,size:Long):Pair<Long,String>{
        require(size in 1L..16L*1024*1024)
        return connected(URL("https://api.telegram.org/file/bot"+secret+"/"+path)){conn->
            if(conn.responseCode!=200)throw IOException("Verification failed")
            conn.inputStream.use{input->
                var last=0L
                capsuleDigest(input,size){bytes->val now=SystemClock.elapsedRealtime();if(now-last>=250||bytes==size){workerProgress(bytes);last=now}}
            }
        }
    }
    fun close(){
        synchronized(lock){if(closed)return;closed=true;active?.disconnect();active=null}
        if(::token.isInitialized)token.text.clear()
        challenge=null;candidate=null;config=null
        main.removeCallbacks(ticker);worker.shutdownNow();dialog?.dismiss();dialog=null;finished()
    }
}

internal fun telegramTokenValid(token:String):Boolean=token.matches(Regex("[0-9]{5,20}:[A-Za-z0-9_-]{20,100}"))
internal fun telegramPrivateForum(info:JSONObject,chat:Long):Boolean=
    chat<0&&info.optLong("id")==chat&&info.optString("type")=="supergroup"&&info.optBoolean("is_forum")&&
        info.optString("username").isEmpty()&&(info.optJSONArray("active_usernames")?.length()?:0)==0
internal fun telegramCanPost(member:JSONObject,chat:JSONObject):Boolean=when(member.optString("status")){
    "administrator","creator"->true
    "member"->chat.optJSONObject("permissions")?.let{it.optBoolean("can_send_videos")&&it.optBoolean("can_send_documents")}==true
    "restricted"->member.optBoolean("is_member")&&member.optBoolean("can_send_videos")&&member.optBoolean("can_send_documents")
    else->false
}
