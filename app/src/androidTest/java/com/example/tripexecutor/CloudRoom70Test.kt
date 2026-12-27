package com.example.tripexecutor

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.tripexecutor.data.*
import com.example.tripexecutor.domain.*
import com.example.tripexecutor.platform.ReminderScheduler
import com.example.tripexecutor.ui.*
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.flow.first
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test
import java.time.Instant

/** In-memory Room only, with no server calls or registration. */
class CloudRoom70Test {
    @Test fun explicitPoolMovePreservesPrivateRowsAndUndoesOnlyAsAGroup()=runBlocking{
        val ctx=ApplicationProvider.getApplicationContext<Context>()
        val db=Room.inMemoryDatabaseBuilder(ctx,AppDatabase::class.java).build()
        try{
            val dao=db.dao()
            val store=PlanStore(db,dao,ReminderScheduler(ctx))
            val plan=StructuredItinerary(days=listOf(ParsedDay(1,"2027-04-12","厦门",listOf(
                ParsedItem("黄则和",ItemType.FOOD,"09:00",durationMinutes=60),
                ParsedItem("第八市场",ItemType.SHOPPING,"11:00",durationMinutes=45,notes="家人写下的备忘"),
                ParsedItem("中山路",startTime="13:25",durationMinutes=60),
                ParsedItem("返程列车",ItemType.TRANSIT,"18:00",durationMinutes=90,locked=true)
            ))))
            val trip=TravelRepository(db,dao).importItinerary(plan,source="ALONG")
            val book=store.read(trip)
            val day=book.days.single()
            val old=book.route[1]
            val question="第一天轻松点，酒店和返程别动"
            val basis=book.cloudBasis(day.id,null,question)
            val job=CloudJob("test-j","test-s",question,1L,status="completed",trip=trip,
                intent="revise",focusDay=day.id,dayOnly=true,baseVersion=basis.revision,version=1,resultVersion=1)
            val source=basis.projected.cloudList("days").single().jsonObject
            val rows=basis.projected.cloudRows().filter{it.cloudString("id")!=old.id}.map{row->
                when(row.cloudString("title")){
                    "黄则和"->JsonObject(row+("startTime" to JsonPrimitive("10:45")))
                    "中山路"->JsonObject(row+("startTime" to JsonPrimitive("11:55")))
                    else->row
                }
            }
            val revisedDay=JsonObject(source+("items" to JsonArray(rows)))
            val revised=JsonObject(basis.projected+("days" to JsonArray(listOf(revisedDay))))
            val packet=buildJsonObject{
                put("plan",revised);put("digest",revised.planDigest());put("version",1);put("complete",true)
                put("movedToPool",buildJsonArray{add(old.id)})
            }
            val revision=job.revision(book,basis.local,job.decodeResult(packet))
            assertFalse(revision.readOnly)
            assertFalse(revision.automatic)
            assertTrue(Review(book,revision.changes,true).coupled)
            assertEquals(old.id,revision.changes.single(Delta::movesToPool).id)
            var seq=0L
            store.commit(book,revision.changes,true){seq=it}
            val saved=store.read(trip)
            assertEquals(PoolState.TRIP_POOL,saved.stop(old.id)?.poolState)
            assertEquals(old.notes,saved.stop(old.id)?.notes)
            assertNull(saved.stop(old.id)?.dayId)
            assertEquals(book.route.last(),saved.route.last())
            assertTrue((saved.issues()-book.issues().toSet()).isEmpty())
            assertTrue(runCatching{store.undo(trip,true,target=old.id,expectedSeq=seq)}.isFailure)
            assertEquals(saved,store.read(trip))
            store.undo(trip,true,expectedSeq=seq)
            val restored=store.read(trip)
            assertEquals(book.route.map{it.row()-"updatedAt"},restored.route.map{it.row()-"updatedAt"})
            assertNull(dao.revisionHead(trip,true))
        }finally{db.close()}
    }

    @Test fun v1TicketsSurviveAdoptionRevisionAndTargetedUndo()=runBlocking{
        val ctx=ApplicationProvider.getApplicationContext<Context>()
        val db=Room.inMemoryDatabaseBuilder(ctx,AppDatabase::class.java).build()
        try{
            val dao=db.dao()
            val store=PlanStore(db,dao,ReminderScheduler(ctx))
            val job=CloudJob("test-j","test-s","闽南一日游",1L,status="completed",version=1,resultVersion=1)
            fun receipt(plan:JsonObject)=buildJsonObject{
                put("plan",plan);put("version",1);put("complete",true);put("digest",plan.planDigest())
            }
            val packet=Json.parseToJsonElement("""
                {"tripName":"闽南","startDate":"2027-04-07","timezone":"Asia/Shanghai","days":[
                  {"dayIndex":1,"city":"泉州","date":"2027-04-07","items":[
                    {"title":"市内公交","type":"TRANSIT","startTime":"08:00","durationMinutes":25},
                    {"title":"住宿寄存","type":"HOTEL","startTime":"10:00","durationMinutes":30},
                    {"title":"去程动车","type":"TRANSPORT","subtype":"rail","startTime":"13:00","durationMinutes":50},
                    {"title":"返程轮渡","type":"TRANSPORT","subtype":"ferry","startTime":"18:00","durationMinutes":50,"locked":true}
                  ]}
                ]}
            """).jsonObject
            val draft=requireNotNull(job.decodeResult(receipt(packet)).draft)
            val trip=TravelRepository(db,dao).importItinerary(draft,source="ALONG")
            val book=store.read(trip)
            val ticket=book.route[2]
            assertEquals(listOf(ItemType.TRANSPORT,ItemType.HOTEL,ItemType.TRANSIT,ItemType.TRANSIT),
                book.route.map{it.type})
            assertEquals(FixedLevel.HARD,book.route.last().fixedLevel)
            val basis=book.cloudBasis(null,null,"请把去程动车推迟十分钟")
            assertEquals(listOf("TRANSIT","HOTEL","TRANSPORT","TRANSPORT"),
                basis.projected.cloudRows().map{it.cloudString("type")})
            val changed=Json.parseToJsonElement(basis.projected.toString().replace("13:00","13:10")).jsonObject
            val update=job.copy(question="请把去程动车推迟十分钟",trip=trip,baseVersion=basis.revision,intent="revise")
            val revision=update.revision(book,basis.local,update.decodeResult(receipt(changed)))
            assertFalse(revision.readOnly)
            assertFalse(revision.automatic)
            assertEquals(listOf(ticket.id),revision.changes.map{it.id})
            var seq=0L
            store.commit(book,revision.changes,true){seq=it}
            assertEquals("13:10",store.read(trip).stop(ticket.id)?.startLocalTime)
            store.undo(trip,true,expectedSeq=seq)
            val restored=store.read(trip)
            assertEquals(book.route.map{it.id to it.startLocalTime},restored.route.map{it.id to it.startLocalTime})
            assertEquals(book.route.map{it.type},restored.route.map{it.type})
            assertEquals(book.route.last(),restored.route.last())
            assertEquals(book.route[1],restored.route[1])
            assertNull(dao.revisionHead(trip,true))
        }finally{db.close()}
    }

    @Test fun receiptAndRevisionRollbackTogetherAndUndoUsesTheExactRevision()=runBlocking{
        val ctx=ApplicationProvider.getApplicationContext<Context>()
        val db=Room.inMemoryDatabaseBuilder(ctx,AppDatabase::class.java).build()
        try{
            val dao=db.dao()
            val repo=TravelRepository(db,dao)
            val store=PlanStore(db,dao,ReminderScheduler(ctx))
            val plan=StructuredItinerary(days=listOf(ParsedDay(1,"2027-02-06","成都",
                listOf(ParsedItem("杜甫草堂",startTime="09:00",durationMinutes=60,
                    atlasPoint=AtlasPoint(30.662853,104.026229,"WGS84","杜甫草堂","成都",null,"SUBJECT")),
                    ParsedItem("人民公园",startTime="12:00",durationMinutes=60,pendingPlace=true)))))
            val id=repo.importItinerary(plan,source="ALONG")
            val original=store.read(id)
            val stop=original.route.first()
            assertTrue(stop.cloudAreaMarker())
            assertTrue(original.route.last().unconfirmedCloudPlace())
            assertTrue(repo.highlights(id).first().isEmpty())
            val first=original.propose(listOf(Op("stop",stop.id,mapOf("startLocalTime" to "09:20"))),true)
            val marker="test-cloud-transaction"
            suspend fun record(sequence:Long){
                check(dao.getDraft(marker)==null)
                dao.upsertDraft(ImportDraftEntity(marker,"",ParserType.ALONG,
                    """{"revision":"""+sequence+"}",1,Instant.now().toString()))
            }
            val rolledBack=runCatching{
                store.commit(original,first,true){seq->record(seq);error("cancel transaction")}
            }
            assertTrue(rolledBack.isFailure)
            assertNull(dao.getDraft(marker))
            assertNull(dao.revisionHead(id,true))
            assertEquals(original,store.read(id))
            var sequence=0L
            store.commit(original,first,true){seq->record(seq);sequence=seq}
            assertEquals(sequence,dao.revisionHead(id,true)?.seq)
            assertNotNull(dao.getDraft(marker))
            val current=store.read(id)
            val second=current.propose(listOf(Op("stop",stop.id,mapOf("durationMinutes" to "45"))),true)
            store.commit(current,second,true)
            val after=store.read(id)
            assertTrue(runCatching{store.undo(id,true,expectedSeq=sequence)}.isFailure)
            assertEquals(after,store.read(id))
            store.undo(id,true)
            store.undo(id,true,expectedSeq=sequence)
            assertEquals("09:00",store.read(id).route.first().startLocalTime)
            assertNotNull(dao.getDraft(marker))
            val pending=store.read(id).route.last()
            repo.saveItem(pending.copy(travelEvidence=null))
            assertEquals(listOf(pending.id),repo.highlights(id).first().map{it.id})
        }finally{db.close()}
    }
}
