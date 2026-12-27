package com.example.tripexecutor

import androidx.compose.ui.geometry.Offset
import com.example.tripexecutor.ui.boundedPhotoPan
import org.junit.Assert.*
import org.junit.Test

class PhotoViewportTest {
    private val push=Offset(8000f,-8000f)

    @Test fun letterboxingDoesNotLetThePhotoSlideOffScreen() {
        // Compare coordinates exactly. Packed Offset distinguishes -0f from +0f.
        val wide=boundedPhotoPan(push,360f,792f,1.5f,2.5f)
        val tall=boundedPhotoPan(push,792f,360f,.66f,2.5f)
        assertEquals(270f,wide.x,0f)
        assertEquals(0f,wide.y,0f)
        assertEquals(0f,tall.x,0f)
        assertEquals(-270f,tall.y,0f)
        assertEquals(Offset.Zero,boundedPhotoPan(push,360f,792f,4f,1f))
        assertEquals(Offset.Zero,boundedPhotoPan(push,360f,792f,0f,5f))
        assertEquals(Offset.Zero,boundedPhotoPan(push,360f,792f,Float.NaN,5f))
    }

    @Test fun panningSurvivesOrientationAndScaleChangesWithinRealEdges(){
        for(w in listOf(220f,360f,792f,1440f))for(h in listOf(320f,792f,1280f))
            for(ratio in listOf(.1f,.5f,1f,1.52f,10f))for(scale in listOf(1f,1.1f,1.75f,3f,6f)) {
                val p=boundedPhotoPan(push,w,h,ratio,scale)
                val dw=(minOf(w,h*ratio)*scale-w).coerceAtLeast(0f)
                val dh=(minOf(h,w/ratio)*scale-h).coerceAtLeast(0f)
                assertEquals(dw/2,p.x,.001f)
                assertEquals(-dh/2,p.y,.001f)
                assertEquals(p,boundedPhotoPan(p,w,h,ratio,scale))
            }
    }
}
