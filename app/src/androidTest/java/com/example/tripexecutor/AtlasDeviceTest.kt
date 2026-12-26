package com.example.tripexecutor

import androidx.test.platform.app.InstrumentationRegistry
import com.example.tripexecutor.data.*
import com.example.tripexecutor.provider.*
import com.example.tripexecutor.ui.gallery
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.*

class AtlasDeviceTest {
    @Test fun publicSample()=runBlocking {
        Assume.assumeTrue(InstrumentationRegistry.getArguments().getString("public04")=="yes")
        val ctx=InstrumentationRegistry.getInstrumentation().targetContext
        check(ctx.packageName.endsWith(".debug") && android.os.Build.MODEL.contains("sdk",true))
        CityAtlas.index(ctx)
        val table=File(ctx.cacheDir,"online04.tsv")
        table.writeText("city\tname\tlat\tlon\tentity\tphoto\tterms\tresult\n")
        for(row in File(ctx.cacheDir,"sample04.txt").readLines()){
            val city=row.substringBefore(" ")
            if(city in CityAtlas.options)CityAtlas.load(ctx,city)
            for(name in row.substringAfter(" ").split(" ")){
                val s=ItemEntity("a","b",poolState=PoolState.TRIP_POOL,type=ItemType.SIGHTSEEING,title=name,city=city,createdAt="",updatedAt="",sortOrder=1)
                val key=s.lookupKey(city)
                val here=CityAtlas.point(s,city)
                val state=if(key==null)"local" else try{PublicData.find(ctx,key,here);"checked"}catch(e:Exception){e.javaClass.simpleName + if(e is java.io.IOException)e.message?.takeIf{it.matches(Regex("HTTP [0-9]{3}|source paused|MIME"))}.orEmpty() else ""}
                val ev=PublicData.cached(ctx,key)
                table.appendText(listOf(city,name,here?.latitude ?: ev?.lat,here?.longitude ?: ev?.lon,ev?.entity,ev?.image,ev?.page,state).joinToString("\t")+"\n")
            }
        }
    }
    @Test fun offlineCitiesAndSample()=runBlocking {
        val ctx=InstrumentationRegistry.getInstrumentation().targetContext
        val sample=File(ctx.cacheDir,"sample04.txt")
        CityAtlas.index(ctx)
        check(CityAtlas.city("成都三日游")=="成都" && CityAtlas.center("太原")!=null)
        val table=File(ctx.cacheDir,"sites04.tsv")
        table.writeText("city\tname\tlat\tlon\tsource\tphoto\tms\n")
        CityAtlas.options.forEach { city->
            val start=android.os.SystemClock.elapsedRealtime()
            val sheet=CityAtlas.load(ctx,city)
            check(sheet.names.isNotEmpty() && !sheet.paths[6].isEmpty)
            val ms=android.os.SystemClock.elapsedRealtime()-start
            val names=if(sample.exists())sample.readLines().firstOrNull{it.startsWith("$city ")}?.split(" ")?.drop(1).orEmpty() else emptyList()
            for(name in names){
                val s=ItemEntity("a","b",poolState=PoolState.TRIP_POOL,type=ItemType.SIGHTSEEING,title=name,city=city,createdAt="",updatedAt="",sortOrder=1)
                val point=CityAtlas.point(s,city)
                val trip=TripEntity("b",city,TripStatus.DRAFT,createdAt="",updatedAt="")
                val id=s.landmark(city)?.source ?: CityAtlas.resolve(city,name)?.id
                table.appendText(listOf(city,name,point?.latitude,point?.longitude,id,s.gallery(ctx,trip,city).firstOrNull()?.label,ms).joinToString("\t")+"\n")
            }
            if(city=="太原"){
                check(CityAtlas.resolve(city,"晋祠")?.kind=="museum")
                check(CityAtlas.resolve(city,"太原南站 高铁")?.kind in setOf("station","train_station"))
            }
            if(city=="扬州"){
                check(CityAtlas.resolve(city,"扬州东站")?.kind=="station")
                check(CityAtlas.resolve(city,"当地小吃")==null)
                check(CityAtlas.resolve(city,"车站附近的酒店")==null)
            }
        }
    }
}
