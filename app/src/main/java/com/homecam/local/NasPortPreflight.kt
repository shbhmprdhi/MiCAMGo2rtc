package com.homecam.local

import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import org.json.JSONArray
import org.json.JSONObject

/** Diagnostic only: never accepts connections or binds a LAN interface. */
internal object NasPortPreflight {
    private val ports=listOf("tcp" to 139,"tcp" to 445,"tcp" to 4450,"udp" to 137,"udp" to 138)
    internal fun bind(kind:String,port:Int):String {
        require(kind=="tcp"||kind=="udp")
        require(port==0||kind to port in ports)
        return try {
            val address=InetSocketAddress(InetAddress.getByAddress(byteArrayOf(127,0,0,1)),port)
            if(kind=="tcp")ServerSocket().use{it.bind(address,1)}
            else DatagramSocket(null).use{it.bind(address)}
            "available"
        }catch(e:SecurityException){"permission-denied"}
        catch(e:java.io.IOException){
            // Only categorized errors leave the check, never exception text.
            val message=(e.message.orEmpty()+" "+e.cause?.message.orEmpty()).lowercase(java.util.Locale.ROOT)
            when{
                "eacces" in message||"eperm" in message||"permission denied" in message||"operation not permitted" in message->"permission-denied"
                "eaddrinuse" in message||"address already in use" in message->"in-use"
                else->"bind-failed"
            }
        }
    }
    internal fun report(api:Int,version:String,probe:(String,Int)->String=::bind):JSONObject{
        val results=JSONArray()
        for((kind,port) in ports){
            val value=probe(kind,port)
            val outcome=if(value in listOf("available","permission-denied","in-use","bind-failed"))value else "bind-failed"
            results.put(JSONObject().put("transport",kind).put("port",port).put("outcome",outcome))
        }
        return JSONObject().put("schema",1).put("androidApi",api).put("appVersion",version)
            .put("scope","ipv4-loopback-bind-only").put("lanListener",false).put("cameraTraffic",false).put("ports",results)
    }
}
