package com.example.tripexecutor

import android.graphics.Bitmap
import android.os.SystemClock
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.lifecycle.ViewModelProvider
import androidx.test.platform.app.InstrumentationRegistry
import com.example.tripexecutor.ui.*
import com.example.tripexecutor.data.*
import com.example.tripexecutor.domain.*
import java.io.File
import java.time.*
import kotlinx.coroutines.runBlocking
import org.junit.*

class StudioTest {
    @get:Rule val rule=createAndroidComposeRule<MainActivity>()
    @Test fun rehearsal(){
        Assume.assumeTrue(InstrumentationRegistry.getArguments().getString("studio")=="yes" &&
            android.os.Build.MODEL.contains("sdk",true) && android.os.Process.myUid()>=1000000)
        val inst=InstrumentationRegistry.getInstrumentation()
        val vm=rule.runOnIdle {ViewModelProvider(rule.activity)[MainViewModel::class.java]}
        val dir=File(inst.targetContext.cacheDir,"studio").apply{mkdirs()}
        fun shot(name:String) {
            rule.waitForIdle()
            SystemClock.sleep(850)
            val bmp=inst.uiAutomation.takeScreenshot()
            File(dir,"$name.png").outputStream().use {bmp.compress(Bitmap.CompressFormat.PNG,100,it)}
            bmp.recycle()
        }
        fun open(id:String,screen:String="总览"){
            rule.runOnIdle {vm.choose(id);vm.go(screen,true)}
            rule.waitUntil(20000){vm.book.value?.trip?.id==id}
        }
        Thread.sleep(900)
        if(vm.trips.value.isEmpty()) {
            shot("empty")
            rule.onNodeWithText("去山里").performClick()
            check("去山里" in vm.words)
            shot("intent")
            rule.onAllNodes(hasSetTextAction())[0].performTextReplacement("周末去柳州，早起爬山，午后逛馆")
            Thread.sleep(1700)
            shot("keyboard")
            val scenario=rule.activityRule.scenario
            scenario.moveToState(androidx.lifecycle.Lifecycle.State.CREATED)
            Thread.sleep(1100)
            scenario.moveToState(androidx.lifecycle.Lifecycle.State.RESUMED)
            Thread.sleep(1300)
            check("柳州" in vm.words)
            shot("returned")
            rule.onNodeWithText("自己排").performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick)
            rule.onAllNodes(hasSetTextAction())[0].performTextReplacement("柳州周末")
            rule.onAllNodes(hasSetTextAction())[1].performTextReplacement("柳州")
            rule.onAllNodes(hasSetTextAction())[3].performTextReplacement("2")
            rule.onNodeWithText("创建空白行程").performScrollTo().performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick)
            rule.waitUntil(14000){vm.book.value?.trip?.name=="柳州周末"}
            shot("new")
            rule.runOnIdle {vm.back()}
            shot("new-home")
        }
        val id=runBlocking {
            val seen=vm.trips.value.map {it.name}.toSet()
            val repo=vm.repo
            for(i in 1..20){
                val name=listOf("青岛","太原","桂林","福州","成都","开封","山西","广州","苏州","北京")[i%10]+"周末 · $i"
                if(name !in seen) repo.createTrip(name)
            }
            vm.trips.value.find {it.name=="环线 14 天"}?.id ?: vm.db.island(14)
        }
        open(id)
        shot("long")
        val b=vm.book.value!!
        val s=b.on(b.days[1].id)[8]
        rule.runOnIdle {vm.locate(s)}
        shot("many")
        rule.onRoot().performTouchInput {swipeUp()}
        shot("swiped")
        val stamp=LocalDate.parse(b.days[1].date).atTime(12,45).atZone(ZoneId.of("Asia/Shanghai")).toInstant()
        runBlocking {
            vm.store.commit(b,listOf(Delta("stop",s.id,s.row(),s.copy(status=ItemStatus.ACTIVE,arrivedAt=stamp.toString()).row())),false)
        }
        rule.waitUntil(12000){vm.book.value?.current?.id==s.id}
        Thread.sleep(3000)
        val zone=ZoneId.of("Asia/Shanghai")
        for(t in listOf("13:55","14:20")){
            val instant=LocalDate.parse(b.days[1].date).atTime(LocalTime.parse(t)).atZone(zone).toInstant()
            rule.runOnIdle {
                vm.journeyClock=Clock.fixed(instant,zone)
                vm.go("旅行",true)
            }
            if(t=="13:55")shot("active")
            rule.runOnIdle {vm.locate(vm.book.value!!.current!!,"跟走")}
            shot(if(t=="13:55")"early" else "late")
        }
        rule.runOnIdle {vm.undo()}
        rule.waitUntil(12000){vm.book.value?.current?.id!=s.id}
        rule.runOnIdle{vm.go("旅行",true)}
        shot("shelf")
        rule.onNodeWithContentDescription("搜索旅行").performClick()
        rule.onAllNodes(hasSetTextAction())[0].performTextReplacement("成都")
        shot("search")
        rule.runOnIdle {vm.go("设置",true)}
    }
}
