package com.example.tripexecutor.ui

import com.example.tripexecutor.data.*
import com.example.tripexecutor.domain.*
import com.example.tripexecutor.provider.*
import java.time.Instant
import org.junit.Assert.*
import org.junit.Test

class RoadPreview90Test {
    private val now=Instant.parse("2027-01-20T03:15:00Z")
    private val trip=TripEntity("t","顺德",TripStatus.IN_PROGRESS,defaultTimezoneId="Asia/Shanghai",createdAt="",updatedAt="")
    private val day=DayEntity("d","t",2,date="2027-01-20",sortOrder=2)
    private val first=ItemEntity("a","t","d",PoolState.SCHEDULED,ItemType.SIGHTSEEING,"清晖园",
        startLocalTime="09:00",durationMinutes=90,status=ItemStatus.ACTIVE,sortOrder=1,createdAt="",updatedAt="")
    private val early=listOf(first,first.copy(id="1",title="街区",sortOrder=2,status=ItemStatus.PLANNED),
        first.copy(id="2",title="栈道",sortOrder=3,status=ItemStatus.PLANNED),
        first.copy(id="3",title="金榜",sortOrder=4,status=ItemStatus.PLANNED))
    private val bag=first.copy(id="bag",title="取回行李",type=ItemType.ACTIVITY,sortOrder=5,status=ItemStatus.PLANNED,
        startLocalTime="15:30",durationMinutes=25,sourceType="ALONG",
        travelEvidence=StationSources(emptyList(),cloudVisit="b".repeat(64)).stored())
    private val rail=first.copy(id="z",title="广州南站",type=ItemType.BUFFER,sortOrder=6,status=ItemStatus.PLANNED,
        startLocalTime="18:30",durationMinutes=0,subtype="rail",purchased=true,
        fixedLevel=FixedLevel.HARD,gate=45,extraMinutes=35,approach=55,sourceType="ALONG",
        travelEvidence=StationSources(emptyList(),cloudVisit="c".repeat(64),incomingReceipt="d".repeat(64),
            connectionClock=ConnectionClock("公交","b".repeat(64),Instant.parse("2027-01-20T07:55:00Z").epochSecond,
                3300,now.minusSeconds(60).toEpochMilli(),now.plusSeconds(120).toEpochMilli(),30000,1200)).stored())
    private val book=Book(trip,listOf(day),early+bag+rail)
    private val gaps=early.zipWithNext().map{(a,b)->ChangedConnection(a,b,ConnectionCause.TIMING,null,15,null,false)}
    private val arrival=ChangedConnection(bag,rail,ConnectionCause.DEPARTURE,null,155,null,false)
    private fun reply(leg:ChangedConnection)=ReviewedRoad(leg,"步行",RouteResult(emptyList(),8,445,true),LegRevision(0,0),null,null)

    @Test fun finalTransferComesBeforeTheThreeGapsAndIsNotTheirOrigin(){
        val preview=RoadPreview(gaps,null,emptySet())
        val firstLine=preview.ticketDetail(book,rail,now).lines()
        assertTrue(firstLine[0].startsWith("到站段") && "15:55" in firstLine[0] && "清晖园" !in firstLine[0])
        assertTrue(firstLine[1].startsWith("前序 3 段待核") && "暂不能确认" in firstLine[1])
        val stale=preview.ticketDetail(book,rail,now.plusSeconds(180))
        assertTrue("历史" in stale && "55 分钟" in stale && "最晚" !in stale)
        assertEquals(3,preview.pendingCount)
        assertEquals(3,preview.queue.size)
    }
    @Test fun onlyExactReviewedCandidatesAreReportedAndTheyNeverCountAsApplied(){
        val row=gaps.first()
        val mismatch=reply(row.copy(gap=9))
        val options=listOf(reply(row),reply(row),mismatch,reply(arrival))
        val preview=RoadPreview(gaps+arrival,options,emptySet())
        val text=preview.ticketDetail(book,rail,now)
        assertTrue(text.startsWith("到站段 · 步行约 8 分钟，已核未采纳"))
        assertTrue("前序 2 段待核、1 段已核未采纳" in text)
        assertEquals(2,preview.pendingCount)
        assertEquals("2 段已核未采纳 · 2 段待核",preview.summary)
        assertEquals(arrival,preview.queue.first())
        assertEquals(55,book.plannedApproach(rail))
        assertEquals(3,RoadPreview(gaps,listOf(mismatch),emptySet()).pendingCount)
        val draft=RoadPreview(listOf(row.copy(planned=8))+gaps.drop(1),options,setOf(row.to.id))
        assertEquals("1 段已加入预览 · 2 段待核",draft.summary)
    }
    @Test fun unknownFinalTransferCannotUseTheLastValidScheduledArrival(){
        val preview=RoadPreview(gaps+arrival,null,emptySet())
        val detail=preview.ticketDetail(book,rail,now)
        assertEquals("到站段 · 出发时间有变，请核对班次或路况",detail.lines().first())
        assertTrue("前序 3 段待核" in detail)
        assertEquals(4,preview.pendingCount)
    }
    @Test fun previewWalkIsCurrentForItsOwnVisitsButTheMissingDoorIsStillVisible(){
        val receipt=StationSources(emptyList(),cloudVisit="c".repeat(64),incomingReceipt="d".repeat(64))
        val blank=rail.copy(type=ItemType.FOOD,subtype=null,fixedLevel=FixedLevel.FLEXIBLE,gate=null,
            extraMinutes=null,purchased=null,startLocalTime="16:35",durationMinutes=45,approach=null,
            travelEvidence=receipt.stored())
        val before=book.copy(items=listOf(bag,blank))
        val later=bag.copy(startLocalTime="15:40")
        val checkedAt=System.currentTimeMillis()-1000
        val proof=ConnectionClock("步行","b".repeat(64),null,480,checkedAt,checkedAt+86400000,445,streetOnly=true)
        fun change(p:ConnectionClock):ChangedConnection{
            val row=blank.copy(sourceType="ALONG｜抵达步行",approach=8,travelEvidence=receipt.copy(connectionClock=p).stored())
            return before.connectionChanges(before.copy(items=listOf(later,row))).single()
        }
        val leg=change(proof)
        assertTrue(leg.renewed && leg.streetOnly && !leg.needsCheck)
        assertTrue("仅到临街侧" in leg.reviewText && "余 " !in leg.reviewText)
        assertTrue("仅临街段就缺 1 分钟" in leg.copy(net=-1).reviewText)
        assertTrue(change(proof.copy(validUntil=checkedAt+500)).needsCheck)
        assertTrue(change(proof.copy(fromVisit="a".repeat(64))).needsCheck)
        val preview=RoadPreview(listOf(gaps[0].copy(streetOnly=true,planned=8,net=2)),null,setOf("1"))
        assertTrue("前序 1 段只核到临街侧" in preview.ticketDetail(book,rail,now))
    }

    @Test fun stationPanelAndGuideUseAFrontageOnlyAsALowerBound(){
        val partial=rail.copy(approach=8,sourceType="ALONG｜抵达步行",
            travelEvidence=StationSources(emptyList(),cloudVisit="c".repeat(64),incomingReceipt="d".repeat(64),
                connectionClock=ConnectionClock("步行","b".repeat(64),null,480,now.minusSeconds(60).toEpochMilli(),
                    now.plusSeconds(120).toEpochMilli(),445,streetOnly=true)).stored())
        val reader=book.copy(items=listOf(bag,partial))
        val timing=reader.legTiming(bag,partial,8)
        assertEquals(8L,timing.travel)
        assertNull(timing.latestStart)
        assertNull(timing.spare)
        assertNull(timing.arrival)
        val view=reader.connectionView(bag,partial,"步行",445,8)
        val caption=timing.caption(view,true,bag,partial)
        assertTrue(caption,"仅到临街侧" in caption && "8 分钟" in caption)
        assertTrue(reader.legTiming(bag,partial,8,late=70).conflict)
        assertNotNull(reader.legTiming(bag,partial,8,otherEndpoint=true).spare)
    }

    @Test fun streetReceiptsRevealShortfallsButNeverPromiseDoorToDoorSlack(){
        val food=rail.copy(type=ItemType.FOOD,subtype=null,fixedLevel=FixedLevel.FLEXIBLE,gate=null,
            extraMinutes=null,purchased=null,startLocalTime="16:35",durationMinutes=45,approach=40,
            travelEvidence=StationSources(emptyList(),cloudVisit="c".repeat(64),incomingReceipt="d".repeat(64),
                connectionClock=ConnectionClock("步行","b".repeat(64),null,2520,
                    now.minusSeconds(60).toEpochMilli(),now.plusSeconds(120).toEpochMilli(),2509,streetOnly=true)).stored())
        val draft=book.copy(items=listOf(bag,food))
        val only=draft.draftTransfers().single()
        assertTrue(only.streetOnly)
        assertEquals(2L,only.short)
        assertEquals(42,only.minutes)
        assertTrue(draft.issues().any{"缺 2 分钟" in it})
        val more=food.copy(startLocalTime="17:00")
        val shifted=draft.copy(items=listOf(bag,more))
        assertTrue(shifted.issues().isEmpty())
        assertNull(shifted.usableGap(bag,more,now))
        val advice=checkNotNull(shifted.departureAdvice(bag,now))
        assertNull(advice.latest)
        assertTrue("临街" in advice.reason)
    }
}
