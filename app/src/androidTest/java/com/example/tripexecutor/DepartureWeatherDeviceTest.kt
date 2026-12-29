package com.example.tripexecutor

import android.content.Context
import android.os.Build
import androidx.room.Room
import androidx.test.platform.app.InstrumentationRegistry
import androidx.work.WorkManager
import com.example.tripexecutor.data.*
import com.example.tripexecutor.platform.*
import com.example.tripexecutor.provider.CityAtlas
import dagger.hilt.android.EntryPointAccessors
import java.time.*
import java.util.UUID
import kotlinx.coroutines.*
import org.junit.*

class DepartureWeatherDeviceTest {
    private val ctx get()=InstrumentationRegistry.getInstrumentation().targetContext.applicationContext
    private val date="2031-01-02"
    private val trip=TripEntity("fixture","公开目的地",TripStatus.UPCOMING,createdAt="",updatedAt="")
    private val day=DayEntity("d",trip.id,1,date,primaryCity="南京",sortOrder=0)
    private val stop=ItemEntity("i",trip.id,day.id,PoolState.UNSCHEDULED_DAY,ItemType.SIGHTSEEING,
        "测试站",createdAt="",updatedAt="",sortOrder=0)

    @Test fun roomReturnsOnlyPublicCityDays()=runBlocking {
        val db=Room.inMemoryDatabaseBuilder(ctx,AppDatabase::class.java).build()
        try {
            val dao=db.dao()
            suspend fun eligible()=dao.departureDays(date,date).isNotEmpty()
            dao.upsertTrip(trip);dao.upsertDay(day)
            check(!eligible())
            dao.upsertItem(stop)
            check(dao.departureDays(date,date)==listOf(DepartureDay("南京",date)))
            check(dao.departureDays("2031-01-03","2031-01-06").isEmpty())
            val shifted=stop.copy(id="next",city="东京",timezoneId="Asia/Tokyo",dateShift=1)
            dao.upsertItem(shifted)
            check(dao.departureDays(date,"2031-01-03")==listOf(DepartureDay("南京",date),DepartureDay("东京","2031-01-03")))
            dao.upsertItem(stop.copy(status=ItemStatus.COMPLETED))
            check(!eligible())
            check(dao.departureDays("2031-01-03","2031-01-03")==listOf(DepartureDay("东京","2031-01-03")))
            dao.deleteItem(shifted)
            for (item in listOf(stop.copy(sourceType="HTML"),stop.copy(sourceType="导入｜ALONG"),
                stop.copy(sourceType="LOCAL"),stop.copy(sourceText="导入原文"),stop.copy(sourceVisit="原文"))) {
                dao.upsertItem(item)
                check(!eligible())
            }
            for (status in ItemStatus.entries) {
                dao.upsertItem(stop.copy(status=status))
                check(eligible()==(status==ItemStatus.PLANNED || status==ItemStatus.ACTIVE))
            }
            dao.upsertItem(stop)
            for (state in TripStatus.entries) {
                dao.upsertTrip(trip.copy(status=state))
                check(eligible()==(state==TripStatus.UPCOMING || state==TripStatus.IN_PROGRESS))
            }
            for(t in listOf(trip.copy(archived=true),trip.copy(theme="虚构演练"),trip.copy(guideHash="x"),trip.copy(guideInfo="x"))) {
                dao.upsertTrip(t)
                check(!eligible())
            }
            check(!eligible())
        } finally { db.close() }
    }

    /** Explicitly opt in on a disposable emulator. Exercise WorkManager's real
     * worker construction, weekly payload reuse and revocation through the map switch. */
    @Test fun emulatorChecksAndRevokesScheduledWeather()=runBlocking {
        Assume.assumeTrue(InstrumentationRegistry.getArguments().getString("weather61")=="yes")
        check(ctx.packageName.endsWith(".debug") && Build.MODEL.contains("sdk",true))
        val prefs=ctx.getSharedPreferences("layers04",0)
        check(!DepartureChecks.enabled(ctx) && !prefs.contains("weatherCheck61"))
        val original=prefs.all["research"] as? Boolean
        val dao=EntryPointAccessors.fromApplication(ctx,DepartureData::class.java).dao()
        val first=LocalDate.now(ZoneId.of("Asia/Shanghai"))
        val tag=UUID.randomUUID().toString()
        val test=trip.copy(id=tag,startDate=first.toString())
        val manager=WorkManager.getInstance(ctx)
        fun scheduled()=manager.getWorkInfosForUniqueWork("along.public.departure.weather")
            .get().count{!it.state.isFinished}
        try {
            check(scheduled()==0)
            dao.upsertTrip(test)
            repeat(2){i->
                val key="$tag-$i"
                dao.upsertDay(day.copy(id=key,tripId=tag,date=first.plusDays(i.toLong()).toString(),dayIndex=i+1))
                dao.upsertItem(stop.copy(id=key,dayId=key,tripId=tag))
            }
            CityAtlas.index(ctx)
            check(DepartureChecks.city("南京市")?.second=="Asia/Shanghai")
            check(DepartureChecks.city("南京 · 私人说明")==null)
            check(!DepartureChecks.enabled(ctx))
            check(scheduled()==0)
            prefs.edit().putBoolean("research",true).commit()
            check(DepartureChecks.check(ctx,dao)==null)
            DepartureChecks.set(ctx,true)
            withTimeout(90_000){while(DepartureChecks.read(ctx).attempted==0L)delay(250)}
            check(scheduled()==1)
            val check1=DepartureChecks.read(ctx)
            val saved=check1.forecasts.filter{it.city=="南京" && it.date in listOf(first.toString(),first.plusDays(1).toString())}
            println("departure scheduler running with ${check1.obtained}/${check1.wanted} forecasts, target=${saved.size}")
            check(saved.size==2 && saved[0].checked==saved[1].checked)
            val check2=checkNotNull(DepartureChecks.check(ctx,dao))
            check(saved.all{it in check2.forecasts})
            prefs.edit().putBoolean("research",false).commit()
            withTimeout(10_000){while(scheduled()!=0)delay(80)}
            check(!DepartureChecks.enabled(ctx) && !prefs.contains("weatherCheck61"))
            prefs.edit().putBoolean("research",true).commit()
            check(!DepartureChecks.enabled(ctx) && scheduled()==0)
        } finally {
            DepartureChecks.set(ctx,false)
            dao.deleteTrip(test)
            val restore=prefs.edit()
            if (original==null)restore.remove("research") else restore.putBoolean("research",original)
            restore.commit()
        }
    }
}
