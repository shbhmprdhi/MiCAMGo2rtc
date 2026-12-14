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
internal class TimeCapsuleLedger(context:Context):SQLiteOpenHelper(context,"time-capsule.db",null,1){
    override fun onCreate(db:SQLiteDatabase){
        db.execSQL("CREATE TABLE receipts (identity TEXT PRIMARY KEY NOT NULL, payload TEXT NOT NULL)")
        db.execSQL("CREATE TABLE approved (destination TEXT PRIMARY KEY NOT NULL)")
    }
    override fun onUpgrade(db:SQLiteDatabase,oldVersion:Int,newVersion:Int){throw IOException("Unknown receipt schema")}
    fun read(identity:String):JSONObject?=readableDatabase.query("receipts",arrayOf("payload"),"identity=?",arrayOf(identity),null,null,null).use{
        if(it.moveToFirst())JSONObject(it.getString(0))else null
    }
    fun write(identity:String,value:JSONObject){
        val fields=ContentValues().apply{put("identity",identity);put("payload",value.toString())}
        if(writableDatabase.insertWithOnConflict("receipts",null,fields,SQLiteDatabase.CONFLICT_REPLACE)<0)throw IOException("Receipt persistence")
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
internal fun capsuleDigest(input:java.io.InputStream,limit:Long):Pair<Long,String>{
    val digest=MessageDigest.getInstance("SHA-256")
    var count=0L
    val buffer=ByteArray(64*1024)
    while(true){
        if(Thread.currentThread().isInterrupted)throw IOException("cancelled")
        val n=input.read(buffer);if(n<0)break
        count+=n;if(count>limit)throw IOException("Unexpected file size")
        digest.update(buffer,0,n)
    }
    return count to digest.digest().joinToString(""){"%02x".format(it.toInt() and 255)}
}
internal fun capsuleMayPurge(receipt:JSONObject,original:CapsuleOriginal,approved:Boolean):Boolean=
    approved&&original.identity.isNotEmpty()&&receipt.optLong("verified_at")>0&&receipt.optString("state") in setOf("verified","purged")&&receipt.optString("identity")==original.identity&&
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
