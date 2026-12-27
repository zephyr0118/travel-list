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
        val args=InstrumentationRegistry.getArguments()
        Assume.assumeTrue(args.getString("studio")=="yes")
        val inst=InstrumentationRegistry.getInstrumentation()
        check(inst.targetContext.packageName.endsWith(".debug") && android.os.Build.MODEL.contains("sdk",true))
        val sandbox=args.getString("studioSandbox80")=="yes"
        check(android.os.Process.myUid()>=1000000 || sandbox){"Use a test profile or an explicitly isolated debug AVD"}
        val vm=rule.runOnIdle {ViewModelProvider(rule.activity)[MainViewModel::class.java]}
        val dir=File(inst.targetContext.cacheDir,"studio").apply{mkdirs()}
        fun shot(name:String) {
            rule.waitForIdle()
            SystemClock.sleep(850)
            val bmp=checkNotNull(inst.uiAutomation.takeScreenshot())
            try {
                File(dir,"$name.png").outputStream().use {check(bmp.compress(Bitmap.CompressFormat.PNG,100,it))}
            } finally {bmp.recycle()}
        }
        fun open(id:String,screen:String="总览"){
            rule.runOnIdle {vm.choose(id);vm.go(screen,true)}
            rule.waitUntil(20000){vm.book.value?.trip?.id==id}
        }
        rule.waitUntil(20_000){vm.libraryReady && vm.cloud.ready}
        rule.waitForIdle()
        if(sandbox)rule.runOnIdle{
            check(!vm.studio.configured && !vm.cloud.authorized && !vm.cloud.privateMode &&
                vm.cloud.history.isEmpty() && vm.trips.value.isEmpty()){
                "studioSandbox80 requires a fresh debug sandbox without accounts or saved trips"
            }
        }
        if(vm.trips.value.isEmpty()) {
            val destination=rule.onNodeWithTag("ai:destination")
            destination.assertIsDisplayed()
            shot("empty")
            destination.performClick().performTextReplacement("去山里")
            destination.assertTextContains("去山里")
            rule.runOnIdle{check(vm.wish=="去山里")}
            shot("intent")
            val request="周末去柳州，早起爬山，午后逛馆"
            destination.performTextReplacement(request)
            shot("keyboard")
            val scenario=rule.activityRule.scenario
            scenario.moveToState(androidx.lifecycle.Lifecycle.State.CREATED)
            scenario.moveToState(androidx.lifecycle.Lifecycle.State.RESUMED)
            destination.assertIsDisplayed().assertTextContains(request)
            rule.runOnIdle{check(vm.wish==request)}
            shot("returned")
            destination.performTextReplacement("柳州")
            rule.onNodeWithContentDescription("添加目的地 柳州").performScrollTo().performClick()
            rule.onNodeWithTag("ai:dates").performScrollTo().performClick()
            rule.onNodeWithText("灵活天数").performClick()
            val wheel=rule.onNodeWithTag("ai:day-wheel")
            wheel.assertIsDisplayed().performScrollToIndex(1)
            rule.onNodeWithText("2").assertIsSelected()
            rule.onNodeWithText("确定").assertIsEnabled().performClick()
            rule.onNodeWithText("2 天").assertExists()
            rule.onNodeWithTag("ai:manual").performClick()
            rule.onNodeWithTag("ai:new-name").performTextReplacement("柳州周末")
            rule.onNodeWithText("确认").assertIsEnabled().performClick()
            rule.waitUntil(20_000){vm.screen=="日程" && vm.book.value?.trip?.name=="柳州周末"}
            rule.runOnIdle{
                val trip=checkNotNull(vm.book.value)
                check(trip.days.size==2 && trip.days.all{it.primaryCity=="柳州" && it.date==null})
                check(trip.items.isEmpty())
            }
            shot("new")
            rule.runOnIdle {vm.back()}
            rule.waitUntil(10_000){vm.screen=="旅行" && vm.trips.value.any{it.name=="柳州周末"}}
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
        val zone=ZoneId.of("Asia/Shanghai")
        val previous=rule.runOnIdle{vm.pinnedTrip to vm.journeyClock}
        try {
            // The home page chooses its pinned or next upcoming trip on entry.
            rule.runOnIdle{vm.pinTrip(id)}
            for(t in listOf("13:55","14:20")){
                val instant=LocalDate.parse(b.days[1].date).atTime(LocalTime.parse(t)).atZone(zone).toInstant()
                rule.runOnIdle {
                    vm.journeyClock=Clock.fixed(instant,zone)
                    vm.go("旅行",true)
                }
                if(t=="13:55")shot("active")
                rule.runOnIdle {
                    check(vm.book.value?.current?.id==s.id)
                    vm.locate(s,"跟走")
                }
                shot(if(t=="13:55")"early" else "late")
            }
            rule.runOnIdle {vm.undo()}
            rule.waitUntil(12000){vm.book.value?.let{it.trip.id==id && it.current?.id!=s.id}==true}
        } finally {
            rule.runOnIdle{vm.journeyClock=previous.second;vm.pinTrip(previous.first)}
        }
        rule.runOnIdle{vm.go("旅行",true)}
        rule.waitUntil(15_000){rule.onAllNodesWithContentDescription("搜索旅行").fetchSemanticsNodes().isNotEmpty()}
        shot("shelf")
        rule.onNodeWithContentDescription("搜索旅行").performClick()
        rule.onNode(hasSetTextAction()).performTextReplacement("成都")
        rule.onAllNodesWithText("成都周末",substring=true).onFirst().assertIsDisplayed()
        shot("search")
        rule.runOnIdle {vm.go("设置",true)}
    }
}
