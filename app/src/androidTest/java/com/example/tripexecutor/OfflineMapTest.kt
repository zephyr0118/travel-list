package com.example.tripexecutor

import android.graphics.Bitmap
import android.os.SystemClock
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.lifecycle.ViewModelProvider
import androidx.test.platform.app.InstrumentationRegistry
import com.example.tripexecutor.data.*
import com.example.tripexecutor.domain.*
import com.example.tripexecutor.ui.*
import androidx.compose.ui.geometry.Offset
import java.io.File
import org.junit.*

/** Disposable keyless emulator profile only. These coordinates are synthetic calibration points. */
class OfflineMapTest {
    @get:Rule val rule=createAndroidComposeRule<MainActivity>()
    @Test fun independentProfile(){
        val inst=InstrumentationRegistry.getInstrumentation()
        Assume.assumeTrue(InstrumentationRegistry.getArguments().getString("geometry")=="yes"
            && android.os.Build.MODEL.contains("sdk",true) && android.os.Process.myUid()>=1000000)
        val ctx=inst.targetContext
        check(android.provider.Settings.Global.getInt(ctx.contentResolver,"airplane_mode_on",0)==1)
        val vm=rule.runOnIdle {ViewModelProvider(rule.activity)[MainViewModel::class.java]}
        val dir=File(ctx.cacheDir,"calibration").apply{mkdirs()}
        fun shot(name:String) {
            rule.waitForIdle();SystemClock.sleep(1050)
            val bmp=inst.uiAutomation.takeScreenshot()
            File(dir,"$name.png").outputStream().use {bmp.compress(Bitmap.CompressFormat.PNG,100,it)}
            bmp.recycle()
        }
        rule.onNodeWithText("新旅行").performClick()
        rule.onAllNodes(hasSetTextAction())[0].performTextReplacement("第一天 苏州\n08:00 早市面馆\n11:30 古镇水巷\n16:00 博物馆\n19:00 水乡夜市")
        rule.onNodeWithText("本地提取").performScrollTo().performClick()
        rule.waitUntil(10000){vm.screen=="导入预览"}
        shot("local-draft")
        rule.onNodeWithText("导入 4 站").performClick()
        rule.waitUntil(10000){vm.screen=="总览" && vm.book.value?.route?.size==4}
        shot("adopted")
        val b=vm.book.value!!
        val ops=b.route.mapIndexed { i,item->Op("stop",item.id,mapOf(
            "title" to "合成 · 校准点 ${i+1}","latitude" to (31.3+listOf(.004,.0,-.002,.001)[i]).toString(),
            "longitude" to (120.62+i*.004).toString(),"datum" to "GCJ-02")) }
        rule.runOnIdle {vm.change(b,ops)}
        rule.waitUntil(12000){vm.book.value?.route?.first()?.datum=="GCJ-02"}
        rule.runOnIdle{vm.locate(vm.book.value!!.route[1]);vm.openMap=true}
        SystemClock.sleep(3600)
        shot("points")
        rule.onRoot().performTouchInput {
            val c=Offset(width*.47f,height*.307f)
            val d=Offset(width*.04f,0f)
            pinch(start0=c-d, end0=c-d*4f, start1=c+d, end1=c+d*4f, durationMillis=540L)
        }
        shot("zoom")
        rule.onRoot().performTouchInput {
            swipe(Offset(width*.67f,height*.31f),Offset(width*.55f,height*.32f),460L)
        }
        shot("pan")
        rule.onNodeWithContentDescription("高德底图").performClick()
        shot("map-consent")
        rule.onNodeWithText("查看底图").performClick()
        rule.waitUntil(12000){rule.onAllNodesWithText("底图不可用",substring=true).fetchSemanticsNodes().isNotEmpty()}
        shot("unavailable")
        rule.onNodeWithText("查上段步行").performClick()
        shot("unknown")
        rule.onNodeWithText("列表").performClick()
        rule.onNodeWithContentDescription("更多").performClick()
        rule.onNodeWithText("紧凑浏览").performClick()
        shot("compact")
        rule.runOnIdle {vm.undo()}
        rule.waitUntil(12000){vm.book.value?.route?.first()?.title==b.route.first().title}
    }
}


