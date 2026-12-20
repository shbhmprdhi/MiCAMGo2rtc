package com.homecam.local

import java.io.InputStream
import java.security.MessageDigest

/** Telegram MTProto FileHash: SHA-256 of exactly [offset, offset + length). */
internal data class CapsuleRemoteHash(val offset:Long,val length:Int,val digest:ByteArray)
internal enum class CapsuleHashResult { MATCH, MISMATCH, INCOMPLETE, INVALID }

/**
 * Offline-only primitive for the future bot-only MTProto verifier.
 * Caller must independently authenticate the source and bind it to the exact uploaded document.
 * Never authorizes deletion by itself. No network, credentials or remote media downloads.
 */
internal fun capsuleCompareRemoteHashes(input:InputStream,size:Long,ranges:List<CapsuleRemoteHash>):CapsuleHashResult{
    if(size !in 1L..16L*1024*1024||ranges.size>4096)return CapsuleHashResult.INVALID
    if(ranges.any{it.offset<0||it.offset>=size||it.length<=0||it.length.toLong()>size-it.offset||it.digest.size!=32})
        return CapsuleHashResult.INVALID
    val ordered=ranges.sortedBy{it.offset}
    var end=0L
    for(range in ordered){
        if(range.offset<end)return CapsuleHashResult.INVALID
        if(range.offset>end)return CapsuleHashResult.INCOMPLETE
        end+=range.length
    }
    if(end!=size)return CapsuleHashResult.INCOMPLETE
    val buffer=ByteArray(64*1024)
    for(range in ordered){
        val digest=MessageDigest.getInstance("SHA-256")
        var left=range.length
        while(left>0){
            if(Thread.currentThread().isInterrupted)throw java.io.InterruptedIOException("Hash verification cancelled")
            val n=input.read(buffer,0,minOf(left,buffer.size))
            if(n<=0)return CapsuleHashResult.INCOMPLETE
            digest.update(buffer,0,n);left-=n
        }
        if(!MessageDigest.isEqual(digest.digest(),range.digest))return CapsuleHashResult.MISMATCH
    }
    return if(input.read()==-1)CapsuleHashResult.MATCH else CapsuleHashResult.INVALID
}
