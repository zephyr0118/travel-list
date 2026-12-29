package com.example.tripexecutor

import com.example.tripexecutor.data.*
import com.example.tripexecutor.domain.*
import com.example.tripexecutor.ui.*
import java.time.Instant
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

class DepartureBrief90Test {
    private val now=Instant.parse("2027-03-02T00:00:00Z")
    private val stamp=now.toEpochMilli()
    private val trip=TripEntity("t","短途",TripStatus.UPCOMING,defaultTimezoneId="Asia/Shanghai",createdAt="",updatedAt="")
    private val day=DayEntity("d","t",1,"2027-03-03",primaryCity="南京",sortOrder=1)
    private val park=ItemEntity("p","t","d",PoolState.SCHEDULED,ItemType.SIGHTSEEING,"南京博物院",
        startLocalTime="09:00",durationMinutes=60,sortOrder=0,createdAt="",updatedAt="",bookingNote="需预约")
    private val boat=park.copy(id="b",title="轮渡",type=ItemType.TRANSIT,purchased=true,
        gate=20,service="B1",bookingNote=null,startLocalTime="10:25",approach=8,durationMinutes=10,sortOrder=1)
    private val b=Book(trip,listOf(day),listOf(park,boat))

    @Test fun distinguishDroppingOffAndPickingUpEvenAtTheSameHotel(){
        fun info(item:ItemEntity):String{
            val copy=item.copy(bookingNote=null)
            return b.copy(items=listOf(copy)).preparations(now).single{it.section==PrepSection.DAY}.detail
        }
        val desk=park.copy(title="酒店前台",type=ItemType.ACTIVITY,subtype="luggage_drop")
        val store=info(desk)
        assertTrue(store, "寄存" in store && "取回行李" !in store)
        val collect=info(desk.copy(type=ItemType.HOTEL,subtype="luggage_pickup"))
        assertTrue(collect, "取回行李" in collect && "确认寄存地点" !in collect)
        assertTrue("取回行李" in info(desk.copy(type=ItemType.HOTEL,subtype=null,title="回酒店取包")))
        assertTrue("寄存" in info(desk.copy(type=ItemType.ACTIVITY,subtype=null,title="寄存行李")))
        val unknown=info(desk.copy(type=ItemType.BUFFER,subtype=null,title="行李办理"))
        assertTrue(unknown,"凭证" in unknown && "取回" !in unknown)
    }

    @Test fun separateLuggageVisitsFromThePreviousNightsPackingNote(){
        val hotel=park.copy(title="酒店",type=ItemType.HOTEL,bookingNote=null)
        val evening=hotel.copy(notes="回酒店休息，收拾好退房后需要寄存的行李。")
        assertNull(evening.bagStep())
        assertTrue(evening.handlesBags())
        assertTrue(b.copy(items=listOf(evening)).preparations(now).isEmpty())
        assertEquals(BagStep.PICKUP,hotel.copy(notes="正式入住并取回早上寄存的箱子").bagStep())
        assertEquals(BagStep.DROP,hotel.copy(notes="办理退房并将大件行李交前台重新寄存，确认下午取回时间").bagStep())
        assertEquals(BagStep.PICKUP,hotel.copy(type=ItemType.BUFFER,notes="凭寄存凭证取回全部行李").bagStep())
        assertEquals(BagStep.CHECK,hotel.copy(notes="寄存一件行李，取回另一件").bagStep())
    }

    @Test fun paidOrFinishedStopsAndCompletedChecksAreNotTasks(){
        val tasks=b.preparations(now)
        assertEquals(listOf("p"),tasks.filter{it.section==PrepSection.ACTION}.map{it.item.id})
        assertTrue(tasks.any{it.section==PrepSection.DONE && it.item==boat})
        assertTrue(tasks.any{it.section==PrepSection.DAY && it.item==boat})
        val revised=b.copy(items=listOf(park.copy(status=ItemStatus.COMPLETED),boat.copy(purchased=false)))
        assertEquals(listOf("b"),revised.preparations(now).filter{it.section==PrepSection.ACTION}.map{it.item.id})
        val checked=ChecklistEntity("x","t",itemId=park.id,text=tasks.single{it.section==PrepSection.ACTION}.label!!,checked=true,sortOrder=1)
        assertTrue(b.copy(checks=listOf(checked)).preparations(now).none{it.section==PrepSection.ACTION})
        assertTrue(b.copy(checks=listOf(checked.copy(text="带水"))).preparations(now).any{it.section==PrepSection.ACTION})
    }

    @Test fun rulesAndQuestionsStayOpenEvenWhenProtected(){
        for(note in listOf("需预约，未预约成功","请确认是否已预约","购票后不可更改","如已购票请出示证件",
            "尚未购票","已预约？","若已付款，持票入场","预约成功后再出发","未出票成功","已购票，后退票",
            "免预约但需购票","已预订，等待确认","预约已取消","已买票吗")){
            val row=park.copy(bookingNote=note)
            val tasks=b.copy(items=listOf(row)).preparations(now)
            assertTrue(note,tasks.single().section==PrepSection.ACTION)
            assertFalse(note,tasks.any{it.section==PrepSection.DONE})
            if(note in setOf("需预约，未预约成功","请确认是否已预约","购票后不可更改","如已购票请出示证件","若已付款，持票入场")){
                assertTrue(note,row.protected())
                assertThrows(IllegalArgumentException::class.java){
                    b.copy(items=listOf(row)).propose(listOf(Op("stop",row.id,mapOf("startLocalTime" to "10:00"))),true)
                }
            }
        }
    }

    @Test fun explicitConfirmationAndStructuredPurchaseAreDistinctFromAUserCheck(){
        for(note in listOf("已购票","已购入","出票成功","预约成功","门票已购买","我已预订。","已预约","已买票","已付款")){
            val row=park.copy(bookingNote=note)
            assertEquals(note,PrepSection.DONE,b.copy(items=listOf(row)).preparations(now).single().section)
            assertTrue("锁定票务 "+note,row.protected())
            assertThrows(IllegalArgumentException::class.java){
                b.copy(items=listOf(row)).propose(listOf(Op("stop",row.id,mapOf("startLocalTime" to "11:45"))),true)
            }
        }
        assertTrue(b.copy(items=listOf(park.copy(bookingNote="无需预约"))).preparations(now).isEmpty())
        assertEquals(PrepSection.ACTION,b.copy(items=listOf(park.copy(bookingNote="已预约",purchased=false))).preparations(now).single().section)
        val locked=boat.copy(bookingNote="购票后不可更改")
        val tasks=b.copy(items=listOf(locked)).preparations(now)
        assertTrue(tasks.any{it.section==PrepSection.DONE} && locked.protected())
    }

    @Test fun ticksApplyOnlyToTheExactDeparture(){
        val todo=b.preparations(now).single{it.section==PrepSection.ACTION}
        for(owner in listOf(null,park.id)){
            val checked=ChecklistEntity("x","t",itemId=owner,text=todo.label!!,checked=true,sortOrder=1)
            val old=b.copy(checks=listOf(checked))
            assertTrue(old.preparations(now).any{it.item==park && it.section==PrepSection.DONE && it.detail=="已在清单核对"})
            for(changed in listOf(old.copy(days=listOf(day.copy(date="2027-03-04"))),
                old.copy(items=listOf(park.copy(startLocalTime="10:20"))),
                old.copy(checks=listOf(checked.copy(text="确认预约"))),
                old.copy(checks=listOf(checked.copy(itemId=boat.id))),
                old.copy(checks=listOf(checked.copy(tripId="other"))))){
                val action=changed.preparations(now).single{it.section==PrepSection.ACTION}
                assertEquals(park.id,action.item.id)
                assertNull(action.check)
                assertTrue(changed.checks.single().checked)
            }
        }
    }

    @Test fun exactNetMarginAndNoFictionalSteps(){
        val load=b.dayLoad(day,now)
        assertEquals(-3L,load.tightest?.second)
        assertEquals(18,load.moving)
        assertNull(load.steps)
        assertEquals(1,load.estimated)
        val unlabeled=b.copy(items=listOf(park,boat.copy(sourceType="ALONG")))
        assertNull(unlabeled.dayLoad(day,now).tightest)
        assertEquals(1,unlabeled.dayLoad(day,now).missing)
        val ride=boat.copy(type=ItemType.TRANSPORT,purchased=null,service=null,gate=null,subtype="metro",dropoff="南门")
        val destination=park.copy(id="next",title="南门",sortOrder=2,startLocalTime="10:50",approach=10)
        assertEquals(18,b.copy(items=listOf(park,ride,destination)).dayLoad(day,now).moving)
    }

    @Test fun transferWalkIsCountedOnceAndHistoricalRoutesCannotBeSafe(){
        fun stop(s:ItemEntity,hash:Char,leg:ConnectionClock?)=s.copy(travelEvidence=StationSources(
            emptyList(),cloudVisit=hash.toString().repeat(64),incomingReceipt=leg?.let{"d".repeat(64)},connectionClock=leg).stored())
        val leg=ConnectionClock("公交","a".repeat(64),b.departureSeconds(park),480,stamp-100,stamp+1000,8600,700)
        val measured=b.copy(items=listOf(stop(park,'a',null),stop(boat,'b',leg)))
        assertEquals(700,measured.dayLoad(day,now).walking)
        assertEquals(1000,measured.dayLoad(day,now).steps)
        assertNull(measured.dayLoad(day,now.plusSeconds(2)).tightest)
        assertEquals(1,measured.dayLoad(day,now.plusSeconds(2)).missing)
    }

    @Test fun aPastStationReceiptNeverInheritsTheBagPickupMargin(){
        val first="a".repeat(64)
        val bag="b".repeat(64)
        val walk=ConnectionClock("步行",first,null,1920,stamp-1000,stamp+1000,1900)
        val previous=park.copy(startLocalTime="13:55",durationMinutes=60,travelEvidence=StationSources(
            emptyList(),cloudVisit=first).stored())
        val pickup=park.copy(id="bag",type=ItemType.BUFFER,title="取行李",sortOrder=1,startLocalTime="15:30",
            bookingNote=null,durationMinutes=25,approach=32,sourceType="ALONG",travelEvidence=StationSources(
                emptyList(),cloudVisit=bag,incomingReceipt="c".repeat(64),connectionClock=walk).stored())
        val old=ConnectionClock("公交",bag,b.departureSeconds(pickup),3242,stamp-60000,stamp)
        val ticket=boat.copy(title="广州南站",type=ItemType.BUFFER,subtype="rail",fixedLevel=FixedLevel.HARD,
            startLocalTime="18:30",durationMinutes=0,gate=45,extraMinutes=35,sortOrder=2,approach=55,
            sourceType="ALONG",travelEvidence=StationSources(emptyList(),cloudVisit="d".repeat(64),
                incomingReceipt="e".repeat(64),connectionClock=old).stored())
        val plan=b.copy(items=listOf(previous,pickup,ticket))
        val load=plan.dayLoad(day,now)
        val hint=plan.ticketApproachHint(ticket,now)
        val caption=load.summary(hint)
        assertEquals(pickup to 3L,load.tightest)
        assertTrue(caption,caption.startsWith("到站路线已过期") && "全天" in caption && "待核" in caption)
        assertFalse(caption,"余" in caption || "55" in caption || "余" in load.summary())
        assertTrue("取行李" in load.tightestDetail.orEmpty() && "余 3 分" in load.tightestDetail.orEmpty())
        val late=plan.copy(items=listOf(previous.copy(durationMinutes=65),pickup,ticket))
        val warning=late.dayLoad(day,now).summary(late.ticketApproachHint(ticket,now))
        assertTrue(warning,"已过期" in warning && "差 2 分" in warning)
        val moved=plan.copy(items=listOf(previous,pickup.copy(durationMinutes=33),ticket))
        val changed=moved.ticketApproachHint(ticket,now).orEmpty()
        assertTrue(changed,"站口" in changed && "过期" !in changed)
    }

    @Test fun aStreetEndpointOrManualBudgetCannotClaimAConfirmedStationTransfer(){
        val key="f".repeat(64)
        val walk=ConnectionClock("步行",key,null,480,stamp-100,stamp+1000,445,streetOnly=true)
        val first=park.copy(travelEvidence=StationSources(emptyList(),cloudVisit=key).stored())
        val gate=boat.copy(sourceType="ALONG",travelEvidence=StationSources(emptyList(),cloudVisit="a".repeat(64),
            incomingReceipt="b".repeat(64),connectionClock=walk).stored())
        val plan=b.copy(items=listOf(first,gate))
        val street=plan.ticketApproachHint(gate,now).orEmpty()
        assertTrue(street,"临街" in street && "站口" in street)
        val manual=b.ticketApproachHint(boat,now).orEmpty()
        assertTrue(manual,"按预留估算" in manual && "已核" !in manual)
        assertTrue("交通估算" in b.dayLoad(day,now).summary(manual))
        assertNull(b.ticketApproachHint(park,now))
    }

    @Test fun consentIsBoundToPlanButNotToPersonalRecords(){
        val revision=b.departureStamp()
        assertEquals(revision,b.copy(items=listOf(park.copy(photoUri="content://private",notes="日记",actualCostMinor=4500),boat)).departureStamp())
        assertNotEquals(revision,b.copy(days=listOf(day.copy(date="2027-03-04"))).departureStamp())
        assertNotEquals(revision,b.copy(items=listOf(park,boat.copy(boarding="东码头"))).departureStamp())
        assertNotEquals(revision,b.copy(items=listOf(park,boat.copy(startLocalTime="11:00"))).departureStamp())
        val alias="1".repeat(32)
        val grant=DepartureGrant("pln_"+alias,alias,1,"2".repeat(64),trip.id,revision,alias,stamp+100000)
        val first=grant.command("start")
        val request=first.request()
        assertEquals("POST",request.method)
        assertEquals(request.idem,first.request().idem)
        assertEquals(setOf("version","digest","grant","action"),Json.parseToJsonElement(request.body!!.decodeToString()).jsonObject.keys)
        assertFalse(request.body!!.decodeToString().contains(park.title))
        assertThrows(IllegalArgumentException::class.java){CloudRequest("DELETE",request.path)}
        assertThrows(IllegalArgumentException::class.java){first.command("supplement")}
    }

    @Test fun noticeRetiresAndDoesNotDuplicateOnANewTimestamp(){
        fun risk(t:Long)=DepartureFact("weather","2027-03-03","Asia/Shanghai","高温",2,city="南京",checkedAt=t,validUntil=t+90)
        val first=risk(stamp/1000)
        assertEquals(first.fingerprint(),risk(stamp/1000+50).fingerprint())
        assertNotEquals(first.fingerprint(),first.copy(message="暴雪").fingerprint())
        assertTrue(first.isRisk(stamp))
        assertFalse(first.isRisk(stamp+90000))
        assertFalse(first.copy(level=0).isRisk(stamp))
        assertFalse(first.copy(zone="not-a-zone").isRisk(stamp))
    }
}
