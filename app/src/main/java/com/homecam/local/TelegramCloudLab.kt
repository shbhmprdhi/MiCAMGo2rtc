package com.homecam.local

import android.app.AlertDialog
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

/** Native-only, explicitly initiated setup. No uploads, listeners, webhooks or WebView bridge. */
internal class TelegramCloudLab(
    private val context:Context,
    private val cameras:List<Pair<String,String>>,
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
    private var dialog:AlertDialog?=null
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
    private data class Challenge(val camera:String,val text:String,val expiry:Long,var offset:Long=0)
    private data class Candidate(val camera:String,val chat:Long,val thread:Long,val title:String)

    fun show(){
        val panel=LinearLayout(context).apply{orientation=LinearLayout.VERTICAL;setPadding(28,12,28,12)}
        fun text(value:String)=TextView(context).apply{text=value;setPadding(0,8,0,8);panel.addView(this)}
        fun button(value:String,action:()->Unit)=Button(context).apply{text=value;setOnClickListener{action()};panel.addView(this)}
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
        text("Automatic backup is off. Original video upload and remote verification are the next milestone.")
        val scroll=ScrollView(context).apply{addView(panel)}
        val d=AlertDialog.Builder(context).setTitle("Time Capsule · Telegram").setView(scroll).setNegativeButton("Close",null).create()
        dialog=d;d.setOnDismissListener{close()}
        d.window?.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        d.show();d.window?.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        task("Reading encrypted setup…",{
            val raw=vault.read()
            if(raw==null)null else try{JSONObject(String(raw,Charsets.UTF_8)).also{validateConfig(it)}}finally{raw.fill(0)}
        }){loaded=true;config=it;status.text=if(it==null)"Enter your dedicated bot token." else "Saved setup loaded locally."}
    }
    private fun refresh(){
        if(closed)return
        val c=config;val topics=c?.optJSONObject("topics")?:JSONObject()
        summary.text=if(c==null)"Bot not connected" else "@"+c.getString("username")+" · "+cameras.count{topics.has(it.first)}+"/"+cameras.size+" topics linked\n"+
            cameras.joinToString("\n"){it.second+": "+if(topics.has(it.first))"Linked" else "Not linked"}
        token.isEnabled=!busy&&loaded&&c==null
        connect.isEnabled=!busy&&loaded&&c==null
        selector.isEnabled=!busy
        pair.isEnabled=!busy&&c!=null&&cameras.isNotEmpty()
        val valid=challenge?.let{SystemClock.elapsedRealtime()<it.expiry}==true
        copy.isEnabled=!busy&&valid
        check.isEnabled=!busy&&valid
        confirm.isEnabled=!busy&&valid&&candidate!=null
    }
    private fun <T> task(message:String,work:()->T,done:(T)->Unit){
        if(closed||busy)return
        busy=true;status.text=message;refresh()
        worker.execute{
            try{
                val result=work()
                main.post{if(!closed){busy=false;done(result);refresh()}}
            }catch(_:Exception){
                main.post{if(!closed){busy=false;status.text="Setup request failed or was rejected. Check bot, network and group permissions. No automatic retry.";refresh()}}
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
        val code=UUID.randomUUID().toString().replace("-","").take(24)
        val text="/pair_"+code+"@"+c.getString("username")
        candidate=null;challenge=Challenge(camera.first,text,SystemClock.elapsedRealtime()+5*60*1000)
        command.text="Send this command in the "+camera.second+" topic within 5 minutes:\n"+text
        status.text="Send the command, then tap Find pairing message.";refresh()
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
        updated.put("chat",m.chat);updated.getJSONObject("topics").put(m.camera,m.thread)
        task("Saving topic mapping…",{save(updated);updated}){
            config=it;candidate=null;challenge=null;command.text="";status.text="Topic linked. No media has been sent."
        }
    }
    private fun call(secret:String,method:String,args:JSONObject):Any{
        require(telegramTokenValid(secret))
        require(method in setOf("getMe","getWebhookInfo","getUpdates","getChat","getChatMember"))
        val conn=URL("https://api.telegram.org/bot"+secret+"/"+method).openConnection(Proxy.NO_PROXY) as HttpsURLConnection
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
    fun close(){
        synchronized(lock){if(closed)return;closed=true;active?.disconnect();active=null}
        if(::token.isInitialized)token.text.clear()
        challenge=null;candidate=null;config=null
        worker.shutdownNow();dialog?.dismiss();dialog=null;finished()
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
