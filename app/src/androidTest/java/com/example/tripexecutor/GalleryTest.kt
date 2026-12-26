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
import org.junit.*

class GalleryTest {
    @get:Rule val rule=createAndroidComposeRule<MainActivity>()
    @Test fun synthetic(){
        val args=InstrumentationRegistry.getArguments()
        Assume.assumeTrue(args.getString("art")=="yes" && android.os.Build.MODEL.contains("sdk",true))
        val inst=InstrumentationRegistry.getInstrumentation()
        val vm=rule.runOnIdle {ViewModelProvider(rule.activity)[MainViewModel::class.java]}
        val dir=File(inst.targetContext.cacheDir,"gallery").apply{mkdirs()}
        fun shoot(label:String,act:()->Unit={}) {
            rule.runOnIdle(act)
            rule.waitForIdle()
            SystemClock.sleep(650)
            val bmp=inst.uiAutomation.takeScreenshot()
            File(dir,"$label.png").outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG,100,it) }
            bmp.recycle()
        }
        rule.waitUntil(12000) {vm.trips.value.any{it.name=="沿海到东港"}}
        val id=vm.trips.value.first{it.name=="沿海到东港"}.id
        rule.runOnIdle { vm.choose(id) }
        rule.waitUntil(12000){vm.book.value?.trip?.id==id}
        val b=vm.book.value!!
        val stops=b.on(b.days[1].id)
        val lunch=stops[8]
        fun page(route:String)=vm.go(route,true)
        shoot("home"){vm.select(lunch.dayId,lunch.id);page("旅行")}
        shoot("over"){page("总览")}
        shoot("day"){vm.locate(lunch)}
        rule.onNodeWithText("路线").performClick()
        shoot("map")
        rule.onNodeWithContentDescription("调整地图").performClick()
        shoot("wide")
        shoot("follow"){vm.locate(lunch,"跟走")}
        shoot("urgent"){vm.locate(b.route.first(),"跟走")}
        shoot("ticket"){page("票宿")}
        shoot("detail"){vm.locate(lunch,"详情")}
        shoot("create"){page("出发灵感")}
        rule.onNodeWithText("自己排").performClick()
        shoot("manual")
        rule.onNodeWithContentDescription("选择日期").performClick()
        shoot("calendar")
        rule.onNodeWithText("取消").performClick()
        shoot("ai"){vm.openAssistant(lunch.id,"此项");vm.words="第二天下午下雨了，换个室内的，晚上的火车别动"}
        if(args.getString("lite")!="yes"){
            rule.onNodeWithText("在线助手").performScrollTo().performClick()
            rule.onNodeWithText("同意并发送").performScrollTo()
            shoot("consent")
            shoot("waiting"){vm.busy=true}
            val changes=b.propose(listOf(Op("stop",lunch.id,mapOf("title" to "室内陶艺体验馆","type" to "ACTIVITY","durationMinutes" to "25")),Op("stop",stops[9].id,mapOf("durationMinutes" to "20"))),true)
            rule.runOnIdle {vm.busy=false;vm.review=Review(b,changes,true,"模拟建议 · 保留车次与住宿");page("变更预览")}
            rule.onNodeWithText("采纳哪些改动？").assertExists()
            SystemClock.sleep(1000)
            shoot("diff")
            shoot("draft"){
                vm.draft=StructuredItinerary(tripName="太原古城的周末",days=listOf(ParsedDay(1,city="太原",items=listOf("早市面馆","古城南门","晋祠","博物馆").mapIndexed {i,v->ParsedItem(v,if(i==0)ItemType.FOOD else ItemType.SIGHTSEEING,"%02d:00".format(8+i*2),durationMinutes=55,sourceText="模拟草案 · 时间待核",confidence=Confidence.HIGH)})))
                page("导入预览")
            }
            shoot("edit"){vm.edit("stop",lunch.id)}
            shoot("photos"){page("总览")}
            shoot("cover"){vm.edit("trip",b.trip.id)}
            shoot("replan"){page("改计划")}
            shoot("bag"){page("行囊")}
            shoot("places"){page("收藏")}
            shoot("budget"){page("花费")}
            shoot("packing"){page("清单")}
            shoot("pending"){page("待安排")}
            shoot("archive"){page("回顾")}
            shoot("settings"){page("设置")}
            rule.onNodeWithText("导入 JSON").performScrollTo()
            shoot("backup")
            shoot("navigation"){vm.locate(lunch,"详情");vm.selectedNav=lunch}
            rule.runOnIdle {vm.selectedNav=null}
            val city=kotlinx.coroutines.runBlocking { vm.trips.value.firstOrNull {it.name.contains("太原") && vm.db.dao().getTripItems(it.id).size==4} }
            if(city!=null){
                rule.runOnIdle{ vm.choose(city.id);page("旅行") }
                rule.waitUntil(10000){vm.book.value?.trip?.id==city.id}
                shoot("city")
                shoot("city-over"){page("总览")}
                shoot("city-day"){page("日程")}
            }
        }
        rule.runOnIdle {vm.choose(id);vm.select(lunch.dayId,lunch.id);page("旅行")}
    }
}
