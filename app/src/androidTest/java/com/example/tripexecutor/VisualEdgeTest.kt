package com.example.tripexecutor

import android.graphics.Bitmap
import android.os.SystemClock
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.core.content.FileProvider
import androidx.lifecycle.ViewModelProvider
import androidx.test.platform.app.InstrumentationRegistry
import com.example.tripexecutor.data.island
import com.example.tripexecutor.domain.*
import com.example.tripexecutor.ui.*
import kotlinx.coroutines.runBlocking
import java.io.File
import org.junit.*

class VisualEdgeTest {
    @get:Rule val rule=createAndroidComposeRule<MainActivity>()
    private lateinit var vm:MainViewModel
    private var previous:String?=null
    private var fixture:String?=null

    @After fun cleanup(){
        val id=fixture ?: return
        rule.runOnIdle {
            previous?.let(vm::choose)
            vm.go("旅行",true)
        }
        runBlocking {
            val saved=vm.store.read(id).trip
            check(saved.id==id && saved.name=="沿海到东港" && saved.theme=="虚构演练")
            vm.repo.deleteTrip(saved)
        }
    }

    @Test fun cropFallbackAndOfflineShare(){
        Assume.assumeTrue(InstrumentationRegistry.getArguments().getString("edge")=="yes" && android.os.Build.MODEL.contains("sdk",true))
        val inst=InstrumentationRegistry.getInstrumentation()
        val ctx=inst.targetContext
        check(ctx.packageName.endsWith(".debug"))
        vm=rule.runOnIdle {ViewModelProvider(rule.activity)[MainViewModel::class.java]}
        rule.waitUntil(20_000){vm.libraryReady}
        previous=rule.runOnIdle{
            check(!vm.studio.busy && !vm.cloud.active)
            vm.chosen.value
        }
        // A test-owned sample keeps this check independent of test order and
        // cannot collide with a traveller's copy of the same bundled trip.
        val id=runBlocking{vm.db.island()}
        fixture=id
        rule.runOnIdle {vm.choose(id);vm.go("日程",true)}
        rule.waitUntil(20_000){vm.book.value?.trip?.id==id}
        val b=vm.book.value!!
        val dir=File(ctx.cacheDir,"gallery").apply{mkdirs()}
        fun shot(name:String) {
            rule.waitForIdle()
            SystemClock.sleep(900)
            val bmp=checkNotNull(inst.uiAutomation.takeScreenshot())
            try {
                File(dir,"$name.png").outputStream().use {check(bmp.compress(Bitmap.CompressFormat.PNG,100,it))}
            } finally {bmp.recycle()}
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
        fun photoEditor(preview:String){
            rule.runOnIdle {vm.edit("stop",lunch.id,mapOf("photoUri" to uri))}
            rule.onNodeWithText("改天、照片和其他资料").performScrollTo().performClick()
            rule.waitUntil(15_000){
                rule.onAllNodesWithContentDescription(preview).fetchSemanticsNodes().isNotEmpty()
            }
            // The photo buttons are inside a horizontal strip. Bring their
            // surrounding vertical form into view after image decoding first.
            rule.onNodeWithContentDescription(preview).performScrollTo().assertIsDisplayed()
            rule.onNodeWithText("地点与入口").performScrollTo()
            rule.onNodeWithText("裁剪").performScrollTo().assertIsDisplayed()
        }
        photoEditor("选中的照片")
        rule.waitUntil(10_000) {
            rule.onAllNodesWithContentDescription("选中的照片").fetchSemanticsNodes().size==1
        }
        shot("linked")
        rule.onNodeWithText("裁剪").performClick()
        rule.waitUntil(10_000) {
            rule.onAllNodesWithText("使用裁剪").fetchSemanticsNodes().isNotEmpty()
        }
        rule.onNodeWithText("使用裁剪").performScrollTo()
        shot("framing")
        rule.onNode(hasProgressBarRangeInfo(androidx.compose.ui.semantics.ProgressBarRangeInfo(1f,1f..3f)))
            .performScrollTo().performTouchInput { swipe(center,centerRight) }
        rule.onNodeWithText("使用裁剪").performScrollTo().performClick()
        // JPEG encoding completes off the UI thread. A quiet Compose tree can still be saving.
        rule.waitUntil(10000) {
            rule.onAllNodesWithText("恢复默认").fetchSemanticsNodes().size == 1 &&
                rule.onAllNodesWithText("使用裁剪").fetchSemanticsNodes().isEmpty()
        }
        rule.onNodeWithText("恢复默认").performScrollTo()
        shot("cropped")
        rule.onNodeWithText("恢复默认").performClick()
        rule.onNodeWithText("选照片").performScrollTo().assertIsDisplayed()
        rule.onNodeWithContentDescription("选中的照片").assertDoesNotExist()
        shot("restored")
        rule.runOnIdle {vm.back()}
        rule.waitForIdle()
        check(f.delete())
        photoEditor("重新加载图片")
        // The revoked URI must not show the previously decoded bitmap. Retry
        // the read and check the replacement action is still available.
        val retry="重新加载图片"
        rule.waitUntil(10_000){rule.onAllNodesWithContentDescription(retry).fetchSemanticsNodes().size==1}
        rule.onNodeWithContentDescription(retry).performScrollTo().assertIsDisplayed().performClick()
        rule.waitUntil(10_000){rule.onAllNodesWithContentDescription(retry).fetchSemanticsNodes().size==1}
        rule.onNodeWithContentDescription("选中的照片").assertDoesNotExist()
        rule.onNodeWithText("换照片").performScrollTo().assertIsDisplayed()
        shot("broken")
        rule.runOnIdle {vm.back();vm.go("日程")}
        shot("return")
        val offline=rule.runOnIdle{vm.cloud.privateMode}
        try {
            rule.runOnIdle {
                vm.cloud.privateMode(true)
                vm.openAssistant(lunch.id,"此项")
            }
            rule.waitUntil(15_000){vm.studio.ready && vm.cloud.privateMode && vm.assistantTarget==lunch.id}
            rule.onNodeWithTag("ai:input").performTextReplacement("这个换成室内的")
            rule.onNodeWithContentDescription("发送").assertIsEnabled().performClick()
            rule.waitUntil(10_000){!vm.busy && vm.answer.contains("请点开想换的景点")}
            rule.onNodeWithText("请点开想换的景点",substring=true).assertIsDisplayed()
            rule.runOnIdle {
                check(vm.cloud.privateMode && vm.review==null && vm.book.value?.stop(lunch.id)==lunch)
            }
            shot("clarify")
        } finally {
            rule.runOnIdle {if(!offline)vm.cloud.privateMode(false)}
        }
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
