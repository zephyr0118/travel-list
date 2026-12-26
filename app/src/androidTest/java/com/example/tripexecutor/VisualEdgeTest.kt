package com.example.tripexecutor

import android.graphics.Bitmap
import android.os.SystemClock
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.core.content.FileProvider
import androidx.lifecycle.ViewModelProvider
import androidx.test.platform.app.InstrumentationRegistry
import com.example.tripexecutor.domain.*
import com.example.tripexecutor.ui.*
import kotlinx.coroutines.runBlocking
import java.io.File
import org.junit.*

class VisualEdgeTest {
    @get:Rule val rule=createAndroidComposeRule<MainActivity>()
    @Test fun cropFallbackAndOfflineShare(){
        Assume.assumeTrue(InstrumentationRegistry.getArguments().getString("edge")=="yes" && android.os.Build.MODEL.contains("sdk",true))
        val inst=InstrumentationRegistry.getInstrumentation()
        val ctx=inst.targetContext
        val vm=rule.runOnIdle {ViewModelProvider(rule.activity)[MainViewModel::class.java]}
        rule.waitUntil(10000){vm.book.value?.trip?.name=="沿海到东港"}
        val b=vm.book.value!!
        val dir=File(ctx.cacheDir,"gallery").apply{mkdirs()}
        fun shot(name:String) {
            rule.waitForIdle()
            SystemClock.sleep(900)
            val bmp=inst.uiAutomation.takeScreenshot()
            File(dir,"$name.png").outputStream().use {bmp.compress(Bitmap.CompressFormat.PNG,100,it)}
            bmp.recycle()
        }
        val bytes=java.io.ByteArrayOutputStream()
        runBlocking {Album.load(ctx,b.trip.art(),true,null)!!}.compress(Bitmap.CompressFormat.JPEG,80,bytes)
        val htmlText=html(b.companion(null,false),android.util.Base64.encodeToString(bytes.toByteArray(),android.util.Base64.NO_WRAP))
        check("data:image/jpeg" in htmlText && "content://" !in htmlText && "仅供演练" !in htmlText)
        File(dir,"sample.html").writeText(htmlText)
        val f=File.createTempFile("synthetic-",".jpg",File(ctx.filesDir,"attachments").apply {mkdirs()})
        f.writeBytes(bytes.toByteArray())
        val uri=FileProvider.getUriForFile(ctx,ctx.packageName+".files",f).toString()
        val lunch=b.on(b.days[1].id)[8]
        rule.runOnIdle {vm.edit("stop",lunch.id,mapOf("photoUri" to uri))}
        shot("linked")
        rule.onNodeWithText("裁剪").performClick()
        shot("framing")
        rule.onNode(hasProgressBarRangeInfo(androidx.compose.ui.semantics.ProgressBarRangeInfo(1f,1f..3f))).performTouchInput { swipe(center,centerRight) }
        rule.onNodeWithText("使用裁剪").performClick()
        // JPEG encoding completes off the UI thread. A quiet Compose tree can still be saving.
        rule.waitUntil(10000) {
            rule.onAllNodesWithText("恢复默认").fetchSemanticsNodes().size == 1 &&
                rule.onAllNodesWithText("使用裁剪").fetchSemanticsNodes().isEmpty()
        }
        shot("cropped")
        rule.onNodeWithText("恢复默认").performClick()
        shot("restored")
        rule.runOnIdle {vm.back()}
        rule.waitForIdle()
        check(f.delete())
        rule.runOnIdle {vm.edit("stop",lunch.id,mapOf("photoUri" to uri))}
        shot("broken")
        rule.onNodeWithText("照片不可用 · 主题配图").assertExists()
        rule.runOnIdle {vm.back();vm.go("日程")}
        shot("return")
        rule.runOnIdle { vm.openAssistant(lunch.id,"此项");vm.words="这个换成室内的" }
        rule.onNodeWithText("本地执行").performClick()
        shot("clarify")
        val start=Album.retainedBytes()
        var max=0
        var peak=start
        runBlocking {
            for(large in listOf(false,true)) for(art in Scene.entries) {
                val bitmap=checkNotNull(Album.load(ctx,art,large,null))
                max=maxOf(max,bitmap.allocationByteCount)
                peak=maxOf(peak,Album.retainedBytes())
            }
        }
        check(peak<=22*1024*1024)
        File(dir,"image-memory.txt").writeText("cacheBeforeSweepBytes=$start\nlargestBitmapBytes=$max\npeakCacheBytes=$peak\n")
    }
}
