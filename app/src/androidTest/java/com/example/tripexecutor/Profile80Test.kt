package com.example.tripexecutor

import android.graphics.Bitmap
import android.os.Build
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.lifecycle.ViewModelProvider
import androidx.test.platform.app.InstrumentationRegistry
import com.example.tripexecutor.data.*
import com.example.tripexecutor.domain.*
import com.example.tripexecutor.ui.*
import java.io.File
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.*

/** Exercises the same Room projection used by process recreation. On a disposable
 * SDK emulator only. No location, account, external photo or service is required. */
class Profile80Test {
    @get:Rule val rule=createAndroidComposeRule<MainActivity>()
    private val inst get()=InstrumentationRegistry.getInstrumentation()
    private val ctx get()=inst.targetContext

    private fun shot(name:String){
        rule.waitForIdle()
        android.os.SystemClock.sleep(550)
        val out=File(ctx.cacheDir,"profile80").apply{mkdirs()}
        val bmp=checkNotNull(inst.uiAutomation.takeScreenshot())
        try{ File(out,"$name.png").outputStream().use{check(bmp.compress(Bitmap.CompressFormat.PNG,100,it))} }
        finally{bmp.recycle()}
    }

    @Test fun visitStampsPinsAndDrilldown(){
        Assume.assumeTrue(InstrumentationRegistry.getArguments().getString("profile80")=="yes")
        check(ctx.packageName.endsWith(".debug") && Build.MODEL.contains("sdk",true))
        val vm=rule.runOnIdle{ViewModelProvider(rule.activity)[MainViewModel::class.java]}
        rule.waitUntil(20_000){vm.libraryReady}
        val before=rule.runOnIdle{vm.chosen.value}
        val pinned=rule.runOnIdle{vm.pinnedTrip}
        val count=runBlocking{vm.repo.footprints().first().size}
        val made=mutableListOf<String>()
        val saved=mutableListOf<String>()
        val visits=listOf(
            Triple("北京","故宫博物院",39.9163 to 116.3972),
            Triple("西安","大雁塔",34.2183 to 108.9641),
            Triple("南京","明孝陵",32.0575 to 118.8385),
            Triple("杭州","西湖",30.2451 to 120.1424)
        )
        val prefs=ctx.getSharedPreferences("traveller",0)
        val username=prefs.getString("name",null)
        check(username==null || username=="演练旅行者")
        try{
            runBlocking{
                for((i,stop) in visits.withIndex()){
                    val (city,title,pos)=stop
                    val day="2025-10-0"+(i+1)
                    val id=vm.repo.importItinerary(StructuredItinerary(tripName=city+"秋日漫步",startDate=day,
                        days=listOf(ParsedDay(1,date=day,city=city,items=listOf(
                            ParsedItem(title,startTime="09:00",durationMinutes=90,city=city),
                            ParsedItem("待访地点",startTime="11:30",durationMinutes=60,city=city))))))
                    made.add(id)
                    val book=vm.store.read(id)
                    val item=book.route.first()
                    val update=item.copy(status=ItemStatus.COMPLETED,actualCompletedAt=day+"T02:30:00Z",
                        latitude=pos.first,longitude=pos.second,datum="WGS84",countryCode="CN")
                    val ops=mutableListOf(Delta("stop",item.id,item.row(),update.row()))
                    if(i==0)ops.add(Delta("trip",id,book.trip.row(),book.trip.copy(theme="虚构演练").row()))
                    vm.store.commit(book,ops,false)
                }
                val records=vm.repo.footprints().first()
                check(records.size==count+3)
                val own=records.filter{it.tripId in made}
                check(own.size==3 && own.none{it.tripId==made.first()})
                val profile=travelPassport(own)
                check(profile.cities==3 && profile.regions==1 && profile.pins.size==3)
                check(travelPassport(listOf(own.first().copy(unresolved=true))).pins.isEmpty())
                check(travelPassport(listOf(own.first().copy(datum="GCJ-02"))).pins.isEmpty())
                for((city,title,_) in visits.drop(1).take(2))saved.add(vm.repo.newPlace(title,"CN",city))
            }
            rule.runOnIdle{vm.pinTrip(made.last());vm.choose(made.last());vm.go("旅行",true)}
            rule.waitUntil(15000){vm.book.value?.trip?.id==made.last()}
            shot("library")
            rule.onNodeWithContentDescription("管理旅行，杭州秋日漫步").performClick()
            rule.onNodeWithText("删除旅行").performClick()
            rule.onNodeWithText("确认删除").assertIsDisplayed()
            shot("delete")
            rule.onNodeWithText("取消").performClick()
            rule.onAllNodesWithText("我的").onLast().performClick()
            val label="我的打卡 · "+(count+3)
            rule.waitUntil(15000){rule.onAllNodesWithText(label).fetchSemanticsNodes().isNotEmpty()}
            rule.onNodeWithText("我的足迹").assertIsDisplayed()
            shot("visits")
            rule.onNodeWithText("昵称").performClick()
            rule.onNodeWithText("个人资料").assertIsDisplayed()
            rule.onNode(hasSetTextAction()).performTextReplacement("演练旅行者")
            shot("nickname")
            rule.onNodeWithText("保存").performClick()
            rule.waitUntil(8000){prefs.getString("name",null)=="演练旅行者"}
            rule.onNodeWithText(label).performScrollTo().performClick()
            rule.onNodeWithText("打卡记录").assertIsDisplayed()
            shot("journal")
            rule.onAllNodesWithText("明孝陵").onLast().performScrollTo().performClick()
            rule.waitUntil(12000){vm.screen=="日程" && vm.book.value?.trip?.id==made[2]}
            rule.onNodeWithTag("journey-stream").assertIsDisplayed()
            val book=runBlocking{vm.store.read(made[2])}
            check(book.route.first().status==ItemStatus.COMPLETED)
            shot("selected")
        }finally{
            prefs.edit().putString("name",username).apply()
            rule.runOnIdle{vm.pinTrip(pinned);before?.let(vm::choose);vm.go("旅行",true)}
            runBlocking{
                for(id in made){
                    val trip=vm.store.read(id).trip
                    check(trip.id==id && trip.name.endsWith("秋日漫步"))
                    vm.repo.deleteTrip(trip)
                }
                for(id in saved)vm.repo.deletePlace(id)
                check(vm.repo.footprints().first().size==count)
            }
        }
    }
}
