package com.example.tripexecutor

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.tripexecutor.data.*
import com.example.tripexecutor.domain.*
import com.example.tripexecutor.platform.ReminderScheduler
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class PlanHistoryRoom85Test {
    @Test fun voluntaryCheckInSummaryExcludesSamplesDraftsSkippedAndPlaceNames()=runBlocking{
        val context=ApplicationProvider.getApplicationContext<Context>()
        val db=Room.inMemoryDatabaseBuilder(context,AppDatabase::class.java).build()
        try{
            val dao=db.dao()
            for((owner,state) in listOf("active" to TripStatus.IN_PROGRESS,"draft" to TripStatus.DRAFT,
                "retired" to TripStatus.ARCHIVED,"demo" to TripStatus.COMPLETED)){
                val trip=TripEntity(owner,"私有地点",state,theme=if(owner=="demo")"虚构演练" else null,
                    createdAt="",updatedAt="",defaultTimezoneId="Asia/Shanghai")
                dao.upsertTrip(trip)
                for(n in 1..3){
                    val date="2026-11-0"+n
                    val day=DayEntity(owner+"-"+n,owner,n,date=date,sortOrder=n)
                    dao.upsertDay(day)
                    val stop=ItemEntity(day.id+"-a",owner,day.id,PoolState.SCHEDULED,ItemType.FOOD,"私人门牌",
                        actualCompletedAt=date+"T01:00:00Z",arrivedAt=date+"T00:15:00Z",status=ItemStatus.COMPLETED,
                        sourceType="ALONG｜抵达步行 地图",notes="私人笔记",createdAt="",updatedAt="",sortOrder=1)
                    dao.upsertItem(stop)
                    dao.upsertItem(stop.copy(id=day.id+"-b",sortOrder=2,status=ItemStatus.SKIPPED))
                }
            }
            val records=dao.checkInSignals()
            assertEquals(3,records.size)
            assertTrue(records.all{it.day.startsWith("active-") && it.selection=="步行 地图"})
            assertFalse(records.toString().contains("私人"))
            assertEquals(2,records.suggestHabits().size)
        }finally{db.close()}
        Unit
    }

    @Test fun laterGateChangeCannotInheritAnObsoleteConnection()=runBlocking {
        val ctx=ApplicationProvider.getApplicationContext<Context>()
        val db=Room.inMemoryDatabaseBuilder(ctx,AppDatabase::class.java).build()
        try{
            val dao=db.dao()
            val store=PlanStore(db,dao,ReminderScheduler(ctx))
            val id=TravelRepository(db,dao).importItinerary(StructuredItinerary(days=listOf(
                ParsedDay(1,"2031-04-12","南京",listOf(ParsedItem("早茶",startTime="08:00",durationMinutes=40),
                    ParsedItem("公园",startTime="10:00",durationMinutes=60,approach=20))))),source="ALONG")
            val base=store.read(id)
            val (first,park)=base.route
            val replace=base.propose(listOf(Op("stop",first.id,mapOf("title" to "书店"))),true,"换成书店")
            store.commit(base,replace,true)
            val changed=store.read(id)
            assertNull(changed.stop(park.id)!!.approach)
            val edit=changed.propose(listOf(Op("stop",park.id,mapOf("entranceNote" to "东门"))),false)
            store.commit(changed,edit,false)
            val latest=store.read(id)
            val failed=runCatching{store.undo(id,true)}
            assertTrue(failed.exceptionOrNull()?.message.orEmpty().contains("接驳"))
            assertEquals(latest,store.read(id))
            assertEquals(2,dao.historyForTrip(id).size)
            store.undo(id,false)
            store.undo(id,true)
            assertEquals(20,store.read(id).stop(park.id)?.approach)
            assertTrue(dao.historyForTrip(id).isEmpty())
        }finally{db.close()}
        Unit
    }

    @Test fun commitAccountUndoReopenRestoreAndDeleteTripAreAtomic()=runBlocking {
        val ctx=ApplicationProvider.getApplicationContext<Context>()
        val file="history85-${java.util.UUID.randomUUID()}.db"
        fun open()=Room.databaseBuilder(ctx,AppDatabase::class.java,file).build()
        var db=open()
        try{
            var dao=db.dao()
            var store=PlanStore(db,dao,ReminderScheduler(ctx))
            val id=TravelRepository(db,dao).importItinerary(StructuredItinerary(days=listOf(
                ParsedDay(1,"2031-04-12","南京",listOf(ParsedItem("早餐",startTime="09:00",durationMinutes=30),
                    ParsedItem("植物园",startTime="11:00",durationMinutes=60,approach=20),
                    ParsedItem("火车站",startTime="17:00",durationMinutes=30,approach=25,locked=true))))),source="ALONG")
            val base=store.read(id)
            val (first,park,train)=base.route
            store.departure(id)
            store.departure(id)
            val departure=dao.planVersions(id).first().single()
            assertTrue(departure.departure)
            val reschedule=base.propose(listOf(Op("stop",park.id,mapOf("durationMinutes" to "45",
                "reminderMinutesBefore" to "15"))),true)
            assertTrue(dao.historyForTrip(id).isEmpty())
            val image=base.propose(listOf(Op("stop",park.id,mapOf("photoUri" to "content://local/park"))),false)
            store.commit(base,image,false)
            var seq=0L
            store.commit(base,reschedule,true){seq=it}
            val changed=store.read(id)
            assertEquals("content://local/park",changed.stop(park.id)?.photoUri)
            assertEquals(45,changed.stop(park.id)?.durationMinutes)
            val adjusted=dao.planVersions(id).first().last()
            assertFalse(adjusted.departure)
            val paid=changed.propose(listOf(Op("stop",first.id,mapOf("actualCostMinor" to "3490","status" to "COMPLETED",
                "notes" to "本机账目"))),false)
            store.commit(changed,paid,false)
            val actual=store.read(id).stop(first.id)
            assertTrue(runCatching{store.undo(id,false,expectedSeq=seq)}.isFailure)
            store.undo(id,true,expectedSeq=seq)
            assertEquals(60,store.read(id).stop(park.id)?.durationMinutes)
            assertEquals(actual,store.read(id).stop(first.id))
            db.close()
            db=open()
            dao=db.dao()
            store=PlanStore(db,dao,ReminderScheduler(ctx))
            val opened=store.read(id)
            val redo=store.previewVersion(opened,adjusted.seq)
            assertTrue(redo.changes.isNotEmpty())
            assertEquals(opened,store.read(id))
            store.commit(opened,redo.changes,false)
            val restored=store.read(id)
            assertEquals(45,restored.stop(park.id)?.durationMinutes)
            assertEquals(true,restored.stop(park.id)?.reminderEnabled)
            assertEquals(train,restored.stop(train.id))
            assertEquals(actual,restored.stop(first.id))
            assertEquals("content://local/park",restored.stop(park.id)?.photoUri)
            val reset=store.previewVersion(restored,departure.seq)
            store.commit(restored,reset.changes,false)
            val home=store.read(id)
            assertEquals(60,home.stop(park.id)?.durationMinutes)
            assertFalse(home.stop(park.id)!!.reminderEnabled)
            assertEquals(actual,home.stop(first.id))
            val records=dao.versions(id,null)
            val repo=TravelRepository(db,dao)
            val removed=repo.deleteTrip(home.trip)
            assertTrue(dao.versions(id,null).isEmpty())
            repo.restoreTrip(removed)
            assertEquals(records,dao.versions(id,null))
            assertEquals(home,store.read(id))
        } finally { db.close();ctx.deleteDatabase(file) }
        Unit
    }
}
