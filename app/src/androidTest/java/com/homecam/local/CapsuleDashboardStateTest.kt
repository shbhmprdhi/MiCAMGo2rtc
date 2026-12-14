package com.homecam.local

import org.junit.Assert.*
import org.junit.Test

class CapsuleDashboardStateTest {
    @Test fun unknownProgressIsNeverFabricated(){
        assertNull(capsuleUiProgress(null,100))
        assertNull(capsuleUiProgress(50,null))
        assertNull(capsuleUiProgress(50,0))
        assertNull(capsuleUiProgress(-1,100))
        assertNull(capsuleUiProgress(101,100))
        assertEquals(0f,capsuleUiProgress(0,100)!!,0f)
        assertEquals(.5f,capsuleUiProgress(50,100)!!,0f)
        assertEquals(1f,capsuleUiProgress(100,100)!!,0f)
    }
    @Test fun defaultPresentationCannotStartTransfer(){
        val state=CapsuleDashboardState()
        assertFalse(state.canFetch)
        assertFalse(state.canUploadSaved)
        assertFalse(state.canApprovePlayback)
        assertNull(state.operation.transferred)
        assertNull(state.operation.total)
        assertFalse(state.operation.running)
    }
}
