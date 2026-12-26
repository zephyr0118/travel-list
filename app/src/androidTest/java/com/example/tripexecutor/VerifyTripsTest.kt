package com.example.tripexecutor

import android.graphics.Bitmap
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.lifecycle.ViewModelProvider
import androidx.test.platform.app.InstrumentationRegistry
import com.example.tripexecutor.ui.*
import com.example.tripexecutor.domain.*
import com.example.tripexecutor.data.*
import java.io.File
import org.junit.*

class VerifyTripsTest {
    @get:Rule val rule=createAndroidComposeRule<MainActivity>()
    @Test fun offline(){
        Assume.assumeTrue(InstrumentationRegistry.getArguments().getString("regionalReplay")=="yes" && android.os.Build.MODEL.contains("sdk",true))
        val vm=rule.runOnIdle {ViewModelProvider(rule.activity)[MainViewModel::class.java]}
        val inst=InstrumentationRegistry.getInstrumentation()
        val ctx=inst.targetContext
        check(android.provider.Settings.Global.getInt(ctx.contentResolver,"airplane_mode_on",0)==1)
        check(!vm.keys.has("ALONG"))
        val dir=File(ctx.cacheDir,"verification").apply{mkdirs()}
        fun shot(name:String) {
            rule.waitForIdle()
            Thread.sleep(800)
            val bmp=inst.uiAutomation.takeScreenshot()
            File(dir,"$name.png").outputStream().use {bmp.compress(Bitmap.CompressFormat.PNG,100,it)}
            bmp.recycle()
        }
        fun open(id:String){
            rule.runOnIdle {vm.choose(id);vm.go("旅行",true)}
            rule.waitUntil(13000){vm.book.value?.trip?.id==id}
        }
        for((area,label) in listOf("hn" to "椰雕体验馆","ty" to "晋商博物馆","fj" to "闽南木偶剧场")){
            open(File(ctx.cacheDir,"synthetic-$area").readText())
            val b=vm.book.value!!
            check(b.route.size==8 && b.current==b.route[5] && b.route.last().purchased==true)
            val old=b.route[6]
            check(old.title!=label)
            rule.runOnIdle {vm.locate(old,"详情")}
            rule.onNodeWithText("帮我改").performClick()
            val words="下雨了，只把这一站换成室内的$label，晚班车别动。"
            check(!words.previewOnly())
            val changes=b.propose(listOf(Op("stop",old.id,mapOf("title" to label,"type" to "ACTIVITY","durationMinutes" to "40"))),true,words,setOf(old.id))
            rule.runOnIdle {
                vm.review=Review(b,changes,true,"离线复验 · 重新应用同一组目标字段")
                vm.go("变更预览")
            }
            shot("$area-diff")
            rule.onNodeWithText("采纳 1 项").performClick()
            rule.waitUntil(13000){vm.book.value?.stop(old.id)?.title==label}
            val after=vm.book.value!!
            val new=after.stop(old.id)!!
            check(new.durationMinutes==40 && new.startLocalTime==old.startLocalTime && after.route.last()==b.route.last() && after.current==b.current)
            check(new.notes.orEmpty().contains(old.notes.orEmpty()))
            rule.runOnIdle {vm.locate(new,"跟走")}
            shot("$area-changed")
            rule.onNodeWithText("看票").performClick()
            shot("$area-ticket")
            rule.runOnIdle {vm.back()}
            check(vm.focus==old.id)
            rule.runOnIdle {vm.undo(true)}
            rule.waitUntil(13000){vm.book.value?.stop(old.id)?.title==old.title}
            val result=vm.book.value!!
            check(result.current==b.current && result.route.last()==b.route.last() && result.stop(old.id)?.notes==old.notes)
            shot("$area-undo")
        }
        val city=kotlinx.coroutines.runBlocking { vm.trips.value.first {it.name.contains("太原") && vm.db.dao().getTripItems(it.id).size==4} }
        open(city.id)
        val c=vm.book.value!!
        check(c.route.size==4)
        shot("city")
        rule.runOnIdle {vm.go("总览")}
        shot("city-over")
        rule.runOnIdle {vm.locate(c.route[2])}
        shot("city-day")
        open(vm.trips.value.first { it.name=="沿海到东港" }.id)
        val b=vm.book.value!!
        val s=b.on(b.days[1].id)[8]
        rule.runOnIdle{vm.select(s.dayId,s.id)}
    }
}
