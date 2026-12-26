package com.example.tripexecutor

import android.graphics.Bitmap
import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import com.example.tripexecutor.ui.*
import com.example.tripexecutor.data.*
import com.example.tripexecutor.provider.*
import com.example.tripexecutor.domain.*
import java.io.File
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.*

/** Reopen only a trip already generated and adopted through Studio on this test emulator. */
class SavedJourneyTest {
 @Test fun inspect(){
    val args=InstrumentationRegistry.getArguments()
    val trip=args.getString("savedTrip")
    Assume.assumeTrue(trip!=null)
    val id=UUID.fromString(trip).toString()
    val inst=InstrumentationRegistry.getInstrumentation()
    val ctx=inst.targetContext
    check(ctx.packageName=="com.example.tripexecutor.debug" && android.os.Build.MODEL.contains("sdk",true))
    val dir=File(ctx.cacheDir,"replay/$id").apply{mkdirs()}
    val scenario=ActivityScenario.launch(MainActivity::class.java)
    lateinit var vm:MainViewModel
    scenario.onActivity{vm=ViewModelProvider(it)[MainViewModel::class.java]}
    fun ui(block:()->Unit)=inst.runOnMainSync{block()}
    fun await(p:()->Boolean){repeat(300){if(p())return;Thread.sleep(100)};error("waiting on "+vm.screen)}
    fun shot(n:String){
        Thread.sleep(2550)
        val bmp=inst.uiAutomation.takeScreenshot() ?: error("display")
        File(dir,"$n.png").outputStream().use{bmp.compress(Bitmap.CompressFormat.PNG,100,it)}
        bmp.recycle()
    }
    await{vm.libraryReady}
    val prefs=ctx.getSharedPreferences("layers04",0)
    val before=prefs.getBoolean("online",false)
    val original=vm.chosen.value
    val book=runBlocking{vm.store.read(id)}
    check(book.trip.people==1 && book.days.size in 3..5 && book.route.isNotEmpty() && book.items.all{it.sourceType=="ALONG"})
    try{
        prefs.edit().putBoolean("online",false).commit()
        ui{vm.choose(id)}
        await{vm.book.value?.trip?.id==id}
        val lines=mutableListOf("day\tstart\tminutes\ttype\tcity\ttitle\tlat\tlon\tref\tsteps")
        for(day in book.days)for(s in book.on(day.id)){
            val city=CityAtlas.city(s.city) ?: CityAtlas.city(day.primaryCity)
            if(city!=null && city in CityAtlas.options)runBlocking{CityAtlas.load(ctx,city)}
            val pt=CityAtlas.point(s,city)
            val ref=s.landmark(city)?.source ?: CityAtlas.resolve(city,s.title)?.id ?: if(pt!=null)"local" else ""
            lines.add(listOf(day.dayIndex,s.startLocalTime,s.durationMinutes,s.type,city,s.title,pt?.latitude,pt?.longitude,ref,s.beats().size).joinToString("\t"))
        }
        File(dir,"locations.tsv").writeText(lines.joinToString("\n"))
        File(dir,"conflicts.txt").writeText(book.issues().joinToString("\n"))
        ui{vm.select(book.days.first().id);vm.go("日程",true)}
        Thread.sleep(1100)
        shot("all")
        for(day in book.days){
            val sights=book.on(day.id).filter{it.type==ItemType.SIGHTSEEING}
            val s=sights.firstOrNull{it.beats().isNotEmpty()} ?: sights.maxByOrNull{it.durationMinutes ?: 0} ?: continue
            ui{vm.select(day.id);vm.openMap=true;vm.anchor++}
            await{vm.screen=="日程" && !vm.openMap && vm.dayId==day.id}
            shot("map"+day.dayIndex)
            ui{vm.locate(s)}
            shot("stop"+day.dayIndex)
            ui{vm.locate(s,"详情")}
            shot("detail"+day.dayIndex)
            ui{vm.back()}
        }
        check(runBlocking{vm.store.read(id)}.versionTag()==book.versionTag())
    } finally{prefs.edit().putBoolean("online",before).commit();ui{if(original!=null)vm.choose(original)};scenario.close()}
 }
}
