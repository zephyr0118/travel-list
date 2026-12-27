package com.example.tripexecutor

import com.example.tripexecutor.data.*
import com.example.tripexecutor.domain.*
import org.junit.Assert.*
import org.junit.Test
import java.util.Base64
import java.util.zip.GZIPInputStream

class PlanHistory85Test {
    private val trip=TripEntity("t","水边",TripStatus.IN_PROGRESS,defaultTimezoneId="Asia/Shanghai",createdAt="0",updatedAt="1")
    private val day=DayEntity("d","t",1,date="2027-01-02",sortOrder=1)
    private val early=ItemEntity("m","t","d",PoolState.SCHEDULED,ItemType.FOOD,"早餐",
        startLocalTime="08:00",durationMinutes=30,sortOrder=1,createdAt="0",updatedAt="1")
    private val next=early.copy(id="b",title="长桥",startLocalTime="09:30",sortOrder=2,type=ItemType.SIGHTSEEING,
        approach=15,sourceType="ALONG｜抵达步行",entranceNote="南口",reminderMinutesBefore=10,reminderEnabled=true)
    private val rail=early.copy(id="r",title="回程",startLocalTime="16:00",sortOrder=5,type=ItemType.TRANSIT,purchased=true)
    private val base=Book(trip,listOf(day),listOf(early,next,rail))

    @Test fun unrelatedOrDamagedSnapshotsCannotBeApplied(){
        val version=base.packVersion("出发",true)
        val changed=base.copy(items=listOf(early,next.copy(approach=60),rail)).packVersion("更改")
        assertThrows(IllegalArgumentException::class.java){base.restorePlan(version.copy(payload=changed.payload))}
        assertThrows(IllegalArgumentException::class.java){base.restorePlan(version.copy(tripId="another"))}
        assertThrows(IllegalStateException::class.java){base.restorePlan(version.copy(payload=version.payload.take(8)))}
        assertEquals(15,base.stop(next.id)?.approach)
    }

    @Test fun restoreOnlyFutureKeepsReceiptsAndMovesAnExtraVisitToPool() {
        val version=base.packVersion("出发时计划",true)
        val checked=early.copy(status=ItemStatus.COMPLETED,actualCompletedAt="finish",arrivedAt="entry",
            photoUri="content://first",actualCostMinor=2130,payer="朋友")
        val changed=next.copy(startLocalTime="11:00",photoUri="content://private",notes="只在本机",notePhotos="photos",
            entranceNote="东口",approach=22,reminderEnabled=false)
        val extra=next.copy(id="x",title="临时加餐",sortOrder=3,startLocalTime="12:00",notes="临时记下")
        val latest=base.copy(items=listOf(checked,changed,extra,rail))
        val proposal=latest.restorePlan(version)
        val goneBack=latest.withChanges(proposal.changes)
        assertEquals(checked,goneBack.stop("m"))
        assertEquals(rail,goneBack.stop("r"))
        val bridge=goneBack.stop("b")!!
        assertEquals(next.startLocalTime,bridge.startLocalTime)
        assertEquals("南口",bridge.entranceNote)
        assertEquals(15,bridge.approach)
        assertTrue(bridge.reminderEnabled)
        assertEquals("只在本机",bridge.notes)
        assertEquals("content://private",bridge.photoUri)
        assertEquals("photos",bridge.notePhotos)
        assertNull(goneBack.stop("x")!!.dayId)
        assertEquals("临时记下",goneBack.stop("x")!!.notes)
        val revived=goneBack.withChanges(goneBack.restorePlan(latest.packVersion("重做")).changes)
        assertEquals("11:00",revived.stop("b")?.startLocalTime)
        assertEquals("d",revived.stop("x")?.dayId)
        assertEquals(checked,revived.stop("m"))
        val raw=GZIPInputStream(Base64.getDecoder().decode(latest.packVersion("检查").payload).inputStream())
            .bufferedReader().use{it.readText()}
        for(secret in listOf("content://","只在本机","临时记下","朋友","2130","entry","finish"))
            assertFalse(secret,secret in raw)
    }

    @Test fun singlePreviewAutomaticallyMergesIndependentPersonalEditsOnly() {
        val delta=base.propose(listOf(Op("stop","b",mapOf("durationMinutes" to "45"))),true)
        val personal=next.copy(notes="今天一起看日落",photoUri="content://local")
        val later=base.copy(items=listOf(early,personal,rail))
        val effective=later.mergePreview(base,delta)
        later.requirePlannerSafe(effective)
        assertEquals("content://local",later.withChanges(effective).stop("b")?.photoUri)
        assertEquals(45,later.withChanges(effective).stop("b")?.durationMinutes)
        val same=base.propose(listOf(Op("stop","b",mapOf("notes" to "另一条"))),false)
        assertThrows(IllegalArgumentException::class.java){later.mergePreview(base,same)}
        for(blocked in listOf(next.copy(purchased=true),next.copy(bookingNote="已预约"),
            next.copy(status=ItemStatus.COMPLETED),next.copy(approach=26))){
            val stale=base.copy(items=listOf(early,blocked,rail))
            assertThrows(IllegalArgumentException::class.java){stale.mergePreview(base,delta)}
        }
    }

    @Test fun replacementRetainsThePreviousPhotoInTheSameAtomicGroup() {
        val source=base.copy(items=listOf(early,next.copy(photoUri="content://mine",notePhotos="photos"),rail))
        val updates=source.propose(listOf(Op("stop","b",mapOf("title" to "室内展馆"))),true,"下雨了，换成室内展馆")
        val nextBook=source.withChanges(updates)
        val saved=nextBook.on(null).single()
        assertEquals("长桥",saved.title)
        assertEquals("content://mine",saved.photoUri)
        assertEquals("photos",saved.notePhotos)
        assertNull(saved.approach)
        assertNull(nextBook.stop("b")!!.photoUri)
        source.requirePlannerSafe(updates)
        assertThrows(IllegalArgumentException::class.java){source.requirePlannerSafe(updates.filterNot{it.preservesOriginal()})}
    }

    @Test fun restoringAnEarlierPlaceCannotLeaveThePreviousTaxiAttachedToATicket(){
        val locked=rail.copy(sourceType="ALONG｜抵达打车 估算",approach=42,gate=30,
            reminderEnabled=true,reminderMinutesBefore=90,photoUri="file:ticket",bookingNote="已出票")
        val current=base.copy(items=listOf(early,next.copy(title="临时展馆"),locked))
        val proposal=current.restorePlan(base.packVersion("出发"))
        val back=current.withChanges(proposal.changes)
        val saved=back.stop(locked.id)!!
        assertEquals("长桥",back.stop(next.id)?.title)
        assertNull(saved.approach)
        assertEquals(locked.copy(sourceType="ALONG",approach=null),saved)
        assertTrue(proposal.changes.single{it.id==locked.id}.clearsLeg())
        assertEquals(42,current.plannedApproach(locked))
        val untouched=current.copy(items=listOf(early,next,locked))
        assertEquals(locked,untouched.withChanges(untouched.restorePlan(base.packVersion("出发")).changes).stop(locked.id))
    }

    @Test fun undoCannotRestoreAFormerApproachToADifferentGateOrDeparture(){
        val bus=next.copy(sourceType="ALONG｜抵达公交")
        val afterAi=bus.copy(sourceType="ALONG",approach=null)
        val proposal=listOf(Delta("stop",bus.id,bus.row(),afterAi.row()))
        val now=base.copy(items=listOf(early,afterAi,rail))
        for(changed in listOf(early.copy(startLocalTime="08:30"),early.copy(entranceNote="东门"))){
            val edit=listOf(Delta("stop",early.id,early.row(),changed.row()))
            val user=now.withChanges(edit)
            val restored=base.copy(items=listOf(changed,bus,rail))
            val blocked=assertThrows(IllegalArgumentException::class.java){
                user.requireCompatibleConnections(restored,proposal,edit)
            }
            assertTrue(blocked.message.orEmpty().contains("接驳"))
        }
        val note=early.copy(notes="在这儿买水",actualCostMinor=350)
        val change=listOf(Delta("stop",early.id,early.row(),note.row()))
        now.withChanges(change).requireCompatibleConnections(base.copy(items=listOf(note,bus,rail)),proposal,change)
        val later=early.copy(startLocalTime="08:10")
        val edit=listOf(Delta("stop",early.id,early.row(),later.row()))
        now.withChanges(edit).requireCompatibleConnections(base.copy(items=listOf(later,next,rail)),
            listOf(Delta("stop",next.id,next.row(),afterAi.row())),edit)
    }

    @Test fun undoCannotMoveANewerRouteToAnotherOrigin(){
        val newName=early.copy(title="新的起点")
        val missing=next.copy(sourceType="ALONG",approach=null)
        val afterAi=listOf(Delta("stop",early.id,early.row(),newName.row()))
        val afterUser=listOf(Delta("stop",next.id,missing.row(),next.row()))
        val current=base.copy(items=listOf(newName,next,rail))
        assertThrows(IllegalArgumentException::class.java){
            current.requireCompatibleConnections(base,afterAi,afterUser)
        }
    }

    @Test fun neverMoveLaterLockedOrPaidVisits() {
        val departure=base.packVersion("出发")
        for(fact in listOf(next.copy(purchased=true),next.copy(actualCostMinor=2000),next.copy(bookingNote="已预约"),
            next.copy(fixedLevel=FixedLevel.HARD),next.copy(priority=Priority.MUST_GO),
            next.copy(status=ItemStatus.ACTIVE,arrivedAt="now"))) {
            val changed=fact.copy(startLocalTime="10:15")
            val b=base.copy(items=listOf(early,changed,rail))
            assertEquals(changed,b.withChanges(b.restorePlan(departure).changes).stop("b"))
        }
    }
}
