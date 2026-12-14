package com.homecam.local

import android.content.Context
import android.content.ContentValues
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicBoolean

/** App-private durable receipt. An uncertain POST is never automatically repeated. */
internal class TimeCapsuleLedger(context:Context):SQLiteOpenHelper(context,"time-capsule.db",null,2){
    override fun onCreate(db:SQLiteDatabase){
        db.execSQL("CREATE TABLE receipts (identity TEXT PRIMARY KEY NOT NULL, payload TEXT NOT NULL)")
        db.execSQL("CREATE TABLE approved (destination TEXT PRIMARY KEY NOT NULL)")
        createVerificationTable(db)
    }
    private fun createVerificationTable(db:SQLiteDatabase){db.execSQL("CREATE TABLE verification_progress (destination TEXT PRIMARY KEY NOT NULL, count INTEGER NOT NULL)")}
    override fun onUpgrade(db:SQLiteDatabase,oldVersion:Int,newVersion:Int){
        if(oldVersion==1&&newVersion==2)createVerificationTable(db) else throw IOException("Unknown receipt schema")
    }
    fun read(identity:String):JSONObject?=readableDatabase.query("receipts",arrayOf("payload"),"identity=?",arrayOf(identity),null,null,null).use{
        if(it.moveToFirst())JSONObject(it.getString(0))else null
    }
    fun write(identity:String,value:JSONObject){
        val fields=ContentValues().apply{put("identity",identity);put("payload",value.toString())}
        if(writableDatabase.insertWithOnConflict("receipts",null,fields,SQLiteDatabase.CONFLICT_REPLACE)<0)throw IOException("Receipt persistence")
    }
    fun verificationCount(destination:String):Long=readableDatabase.query("verification_progress",arrayOf("count"),"destination=?",arrayOf(destination),null,null,null).use{
        if(it.moveToFirst())it.getLong(0)else 0L
    }
    /** Commit receipt and sampling progress together; resume cannot advance the counter twice. */
    fun recordVerification(destination:String,identity:String,value:JSONObject){
        require(value.optString("state")=="verified"&&value.optString("verification") in setOf("sha256","metadata"))
        val db=writableDatabase
        db.beginTransaction()
        try{
            val old=read(identity)
            require(old!=null&&old.optString("state") in setOf("remote","verified","purged"))
            if(old.optString("state")=="remote"||old.optString("verification").isEmpty()){
                val count=verificationCount(destination)
                require(count in 0L until Long.MAX_VALUE)
                val fields=ContentValues().apply{put("destination",destination);put("count",count+1)}
                if(db.insertWithOnConflict("verification_progress",null,fields,SQLiteDatabase.CONFLICT_REPLACE)<0)throw IOException("Progress persistence")
            }
            write(identity,value)
            db.setTransactionSuccessful()
        }finally{db.endTransaction()}
    }
    fun identities():Set<String> = readableDatabase.query("receipts",arrayOf("identity"),null,null,null,null,null).use{cursor->
        buildSet{while(cursor.moveToNext())add(cursor.getString(0))}
    }
    fun approved(destination:String):Boolean=readableDatabase.query("approved",arrayOf("destination"),"destination=?",arrayOf(destination),null,null,null).use{it.moveToFirst()}
    fun approve(destination:String){
        if(writableDatabase.insertWithOnConflict("approved",null,ContentValues().apply{put("destination",destination)},SQLiteDatabase.CONFLICT_REPLACE)<0)throw IOException("Approval persistence")
    }
}

internal data class CapsuleOriginal(val file:File,val camera:String,val start:Long,val duration:Long,val flags:Long,val hash:String){
    val identity:String get()=archiveThumbnailKey(camera,start,duration,flags)
}
internal fun capsuleOriginals(context:Context):List<CapsuleOriginal>{
    val dir=File(context.noBackupFilesDir,"archive-lab")
    val prefs=context.getSharedPreferences("archive-local-metadata",Context.MODE_PRIVATE)
    return dir.listFiles().orEmpty().mapNotNull{f->
        try{
            if(!f.isFile||!f.name.matches(Regex("sample-[0-9a-f-]{36}\\.mp4")))return@mapNotNull null
            val m=JSONObject(prefs.getString(f.name,"{}")?:"{}")
            val candidate=CapsuleOriginal(f,m.getString("camera"),m.getLong("start"),m.getLong("duration"),m.getLong("flags"),m.getString("sha256"))
            if(candidate.identity.isEmpty()||!candidate.hash.matches(Regex("[0-9a-f]{64}"))||f.length() !in 1L..16L*1024*1024)null else candidate
        }catch(_:Exception){null}
    }.sortedWith(compareBy<CapsuleOriginal>{it.start}.thenBy{it.camera}.thenBy{it.flags})
}
internal fun capsuleDigest(input:java.io.InputStream,limit:Long,progress:((Long)->Unit)?=null):Pair<Long,String>{
    val digest=MessageDigest.getInstance("SHA-256")
    var count=0L
    val buffer=ByteArray(64*1024)
    while(true){
        if(Thread.currentThread().isInterrupted)throw IOException("cancelled")
        val n=input.read(buffer);if(n<0)break
        count+=n;if(count>limit)throw IOException("Unexpected file size")
        digest.update(buffer,0,n);progress?.invoke(count)
    }
    return count to digest.digest().joinToString(""){"%02x".format(it.toInt() and 255)}
}
/** First three newly verified clips per destination, then every 100th; missing metadata requires full bytes. */
internal fun capsuleFullVerificationRequired(count:Long,approved:Boolean,completeMetadata:Boolean):Boolean =
    !approved||!completeMetadata||count<3||count%100L==99L

/** Optional sizes may be absent but contradictory sizes are never accepted. */
internal fun capsuleMetadataMatches(expectedSize:Long,expectedUnique:String,reportedSize:Long,remote:JSONObject):Boolean =
    expectedSize>0&&expectedUnique.isNotEmpty()&&remote.optString("file_unique_id")==expectedUnique&&
        (!remote.has("file_size")||remote.optLong("file_size",-1)==expectedSize)&&
        (reportedSize==-1L||reportedSize==expectedSize)

internal fun capsuleCompleteMetadata(expectedSize:Long,reportedSize:Long,remote:JSONObject):Boolean =
    expectedSize>0&&reportedSize==expectedSize&&remote.optLong("file_size",-1)==expectedSize

internal fun capsuleMayPurge(receipt:JSONObject,original:CapsuleOriginal,approved:Boolean):Boolean=
    approved&&receipt.optString("verification") in setOf("sha256","metadata")&&original.identity.isNotEmpty()&&receipt.optLong("verified_at")>0&&receipt.optString("state") in setOf("verified","purged")&&receipt.optString("identity")==original.identity&&
        receipt.optString("sha256")==original.hash&&receipt.optLong("bytes")==original.file.length()&&
        receipt.optLong("chat")<0&&receipt.optLong("thread")>1&&receipt.optLong("message")>0&&
        receipt.optLong("bot")>0&&receipt.optString("file_id").isNotEmpty()

/** Separate from camera operations: one native Telegram transfer across dialog lifetimes. */
internal object CapsuleTransferGate{val active=AtomicBoolean(false)}

/** The phone can be the camera LAN access point while using cellular internet.
 * This is only Telegram uplink admission, never proof of camera LAN reachability.
 */
internal fun capsuleInternetAllowed(internet:Boolean,validated:Boolean,wifi:Boolean,cellular:Boolean):Boolean =
    internet&&validated&&(wifi||cellular)

internal fun capsuleInternetNetwork(context:Context):android.net.Network? = try{
    val manager=context.getSystemService(android.net.ConnectivityManager::class.java)
    val network=manager?.activeNetwork
    network?.takeIf{
        val c=manager?.getNetworkCapabilities(it)
        c!=null&&capsuleInternetAllowed(
            c.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_INTERNET),
            c.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_VALIDATED),
            c.hasTransport(android.net.NetworkCapabilities.TRANSPORT_WIFI),
            c.hasTransport(android.net.NetworkCapabilities.TRANSPORT_CELLULAR))
    }
}catch(_:Exception){null}
internal fun capsuleHasInternet(context:Context):Boolean = capsuleInternetNetwork(context)!=null

/** Searchable captions use recording time, not message time. Hidden digest describes local source only. */
internal data class CapsuleCaption(val html:String,val filename:String)
internal fun capsuleCaption(original:CapsuleOriginal,name:String,zone:java.time.ZoneId):CapsuleCaption{
    fun fmt(t:java.time.ZonedDateTime,p:String)=t.format(java.time.format.DateTimeFormatter.ofPattern(p,java.util.Locale.ENGLISH))
    fun escape(s:String)=s.replace("&","&amp;").replace("<","&lt;").replace(">","&gt;").replace("\"","&quot;")
    require(original.hash.matches(Regex("[0-9a-f]{64}"))&&original.identity.isNotEmpty()&&original.duration>0)
    val start=java.time.Instant.ofEpochSecond(original.start).atZone(zone)
    val end=start.plusSeconds(original.duration)
    val day=fmt(start,"yyyyMMdd");val hour=fmt(start,"HH");val minute=fmt(start,"HHmm")
    val endLabel=if(start.toLocalDate()==end.toLocalDate())fmt(end,"hh:mm:ss a")else fmt(end,"dd MMM yyyy, hh:mm:ss a")
    val offset=start.offset.id
    val zoneLabel=if(zone.id in setOf("Asia/Kolkata","Asia/Calcutta")&&offset=="+05:30")"IST" else if(offset=="Z")"UTC" else "UTC"+offset
    val id=MessageDigest.getInstance("SHA-256").digest(original.identity.toByteArray(Charsets.UTF_8)).joinToString(""){"%02x".format(it.toInt() and 255)}.take(16)
    val utc=fmt(start.withZoneSameInstant(java.time.ZoneOffset.UTC),"yyyyMMdd'T'HHmmss'Z'")
    val safeName=escape(name.take(80).replace(Regex("[\\p{Cntrl}]")," "))
    val html="<b>"+safeName+"</b> · "+fmt(start,"EEE, dd MMM yyyy")+"\n"+
        "<b>"+fmt(start,"hh:mm:ss a")+" – "+endLabel+"</b> ("+zoneLabel+") · "+original.duration+"s\n"+
        "#D"+day+" #H"+hour+" #D"+day+"_H"+hour+" #D"+day+"_T"+minute+"\n"+
        "<tg-spoiler>Source SHA-256: "+original.hash+" · Clip: "+id+"</tg-spoiler>"
    return CapsuleCaption(html,"MC_"+utc+"_"+original.duration+"s_"+id+".mp4")
}
internal fun capsuleRate(bytes:Long,elapsedMs:Long):Long? =
    if(bytes<0||elapsedMs<=0)null else (bytes.toDouble()*1000/elapsedMs).toLong()

/** Measured from the local MP4, not guessed from the catalogue or camera model. */
internal data class CapsuleVideoMetadata(val duration:Int,val width:Int,val height:Int,val thumbnail:ByteArray?)
internal fun capsuleVideoDuration(ms:Long):Int? =
    if(ms in 1L..86_400_000L)((ms+500)/1000).coerceAtLeast(1).toInt() else null
internal fun capsuleVideoPresentationMatches(duration:Int,width:Int,height:Int,remote:JSONObject):Boolean{
    val rd=remote.optInt("duration",0);val rw=remote.optInt("width",0);val rh=remote.optInt("height",0)
    return duration>0&&width>0&&height>0&&rd>0&&kotlin.math.abs(rd.toLong()-duration)<=2L&&
        ((rw==width&&rh==height)||(rw==height&&rh==width))
}
internal fun capsuleReadVideoMetadata(file:File):CapsuleVideoMetadata{
    val reader=android.media.MediaMetadataRetriever()
    try{
        reader.setDataSource(file.absolutePath)
        val duration=capsuleVideoDuration(reader.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull()?:-1)
            ?:throw IOException("Local video duration unavailable")
        val w=reader.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull()?:0
        val h=reader.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull()?:0
        require(w in 1..8192&&h in 1..8192)
        val rotation=reader.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)?.toIntOrNull()?:0
        val (width,height)=if(rotation==90||rotation==270)h to w else w to h
        val thumbnail=try{
            val scale=minOf(320.0/width,320.0/height,1.0)
            val tw=(width*scale).toInt().coerceAtLeast(1);val th=(height*scale).toInt().coerceAtLeast(1)
            val raw=if(android.os.Build.VERSION.SDK_INT>=27)
                reader.getScaledFrameAtTime(0,android.media.MediaMetadataRetriever.OPTION_CLOSEST_SYNC,tw,th)
            else reader.getFrameAtTime(0,android.media.MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
            raw?.let{bitmap->
                try{
                    val ratio=minOf(320.0/bitmap.width,320.0/bitmap.height,1.0)
                    val small=if(ratio<1.0)android.graphics.Bitmap.createScaledBitmap(bitmap,(bitmap.width*ratio).toInt().coerceAtLeast(1),(bitmap.height*ratio).toInt().coerceAtLeast(1),true)else bitmap
                    try{
                        val out=java.io.ByteArrayOutputStream()
                        if(small.compress(android.graphics.Bitmap.CompressFormat.JPEG,75,out)&&out.size() in 1..199999)out.toByteArray()else null
                    }finally{if(small!==bitmap)small.recycle()}
                }finally{bitmap.recycle()}
            }
        }catch(_:Exception){null}
        return CapsuleVideoMetadata(duration,width,height,thumbnail)
    }finally{reader.release()}
}
