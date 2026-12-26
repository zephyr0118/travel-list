package com.example.tripexecutor

import android.os.SystemClock
import android.graphics.Bitmap
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.lifecycle.ViewModelProvider
import androidx.test.platform.app.InstrumentationRegistry
import com.example.tripexecutor.ui.*
import java.io.File
import org.junit.*

/** Only enabled on the isolated emulator, with a synthetic journey already loaded. */
class TripFilmTest {
    @get:Rule val rule=createAndroidComposeRule<MainActivity>()
    private fun rest(){rule.waitForIdle();SystemClock.sleep(1100)}
    private fun tap(t:String){
        rule.onNodeWithText(t).performClick()
        rest()
    }
    private fun icon(t:String){
        rule.onNodeWithContentDescription(t).performClick()
        rest()
    }
    private fun shot(name:String) {
        val inst=InstrumentationRegistry.getInstrumentation()
        val f=File(inst.targetContext.cacheDir,"gallery/$name.png")
        f.parentFile?.mkdirs()
        val bmp=inst.uiAutomation.takeScreenshot()
        f.outputStream().use {bmp.compress(Bitmap.CompressFormat.PNG,100,it)}
        bmp.recycle()
    }
    @Test fun route(){
        val args=InstrumentationRegistry.getArguments()
        Assume.assumeTrue(args.getString("film")=="yes" && android.os.Build.MODEL.contains("sdk",true))
        val vm=rule.runOnIdle {ViewModelProvider(rule.activity)[MainViewModel::class.java]}
        rule.waitUntil(10000) {vm.trips.value.any{it.name=="沿海到东港"}}
        val id=vm.trips.value.first{it.name=="沿海到东港"}.id
        rule.runOnIdle {vm.choose(id)}
        rule.waitUntil(10000){vm.book.value?.trip?.id==id}
        val b=vm.book.value!!
        val original=b.on(b.days[1].id)[8]
        rule.runOnIdle {vm.select(original.dayId,original.id)}
        rest()
        if(args.getString("new")=="yes"){
            tap("新旅行")
            tap("自己排")
            rule.onAllNodes(hasSetTextAction())[0].performTextReplacement("海口与万宁的三天")
            rule.onAllNodes(hasSetTextAction())[1].performTextReplacement("海口、万宁")
            rule.onAllNodes(hasSetTextAction())[3].performTextReplacement("3")
            rest()
            rule.onNodeWithText("创建空白行程").performScrollTo().performClick()
            rest()
            rule.waitUntil(10000){vm.book.value?.trip?.name=="海口与万宁的三天"}
            shot("new-over")
            icon("返回")
            shot("new-home")
            tap("沿海到东港")
            icon("返回")
        }
        tap("日程")
        tap("路线")
        shot("step-map")
        icon("帮我改")
        rule.onAllNodes(hasSetTextAction())[0].performTextReplacement("这个换成室内陶艺馆")
        rest()
        tap("本地执行")
        rule.waitUntil(12000){vm.screen=="变更预览"}
        rest()
        shot("step-preview")
        tap("采纳 1 项")
        rule.waitUntil(8000){vm.book.value?.stop(original.id)?.title=="室内陶艺馆"}
        rest()
        shot("step-after")
        tap("从这走")
        shot("step-departure")
        rule.onNodeWithText("看票").performClick()
        rest()
        shot("step-tickets")
        rule.onAllNodesWithText("15:00")[0].performClick()
        rest()
        shot("step-train")
        icon("返回")
        icon("返回")
        check(vm.screen=="跟走" && vm.focus==original.id)
        icon("返回")
        check(vm.screen=="日程" && vm.focus==original.id)
        icon("撤销")
        rule.waitUntil(12000){vm.book.value?.stop(original.id)?.title==original.title}
        rest()
        shot("step-undo")
        tap("从这走")
        shot("step-resume")
        check(vm.book.value!!.current==b.current)
        Assert.assertEquals(b.on(b.days[1].id)[10],vm.book.value!!.on(b.days[1].id)[10])
    }
}

