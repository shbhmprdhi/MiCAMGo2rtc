package com.homecam.local

import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.ByteArrayInputStream
import java.security.MessageDigest

class CapsuleRemoteHashTest {
    private val bytes="abcdefgh".toByteArray()
    private fun range(start:Int,end:Int)=CapsuleRemoteHash(start.toLong(),end-start,
        MessageDigest.getInstance("SHA-256").digest(bytes.copyOfRange(start,end)))
    private fun check(ranges:List<CapsuleRemoteHash>,source:ByteArray=bytes,size:Long=bytes.size.toLong())=
        capsuleCompareRemoteHashes(ByteArrayInputStream(source),size,ranges)
    @Test fun requiresCompleteCoverageAndExactBytes(){
        assertEquals(CapsuleHashResult.MATCH,check(listOf(range(4,8),range(0,4))))
        assertEquals(CapsuleHashResult.MATCH,check(listOf(range(0,8))))
        assertEquals(CapsuleHashResult.INCOMPLETE,check(emptyList()))
        assertEquals(CapsuleHashResult.INCOMPLETE,check(listOf(range(0,3),range(4,8))))
        assertEquals(CapsuleHashResult.INCOMPLETE,check(listOf(range(0,4))))
        assertEquals(CapsuleHashResult.INVALID,check(listOf(range(0,5),range(4,8))))
        assertEquals(CapsuleHashResult.INVALID,check(listOf(range(0,4),range(0,4),range(4,8))))
        assertEquals(CapsuleHashResult.MISMATCH,check(listOf(range(0,8)), "abcdefgi".toByteArray()))
        assertEquals(CapsuleHashResult.INCOMPLETE,check(listOf(range(0,8)),bytes.copyOf(7)))
        assertEquals(CapsuleHashResult.INVALID,check(listOf(range(0,8)),bytes+byteArrayOf(1)))
    }
    @Test fun rejectsMalformedRanges(){
        val valid=range(0,8)
        for(bad in listOf(valid.copy(offset=-1),valid.copy(offset=Long.MAX_VALUE),valid.copy(length=0),valid.copy(length=Int.MAX_VALUE),valid.copy(digest=ByteArray(31)))){
            assertEquals(CapsuleHashResult.INVALID,check(listOf(bad)))
        }
        assertEquals(CapsuleHashResult.INVALID,check(listOf(valid),size=0))
        assertEquals(CapsuleHashResult.INVALID,check(listOf(valid),size=Long.MAX_VALUE))
        assertEquals(CapsuleHashResult.INVALID,check(List(4097){valid}))
    }
}
