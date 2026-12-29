package com.example.tripexecutor.ui

import com.example.tripexecutor.data.*
import com.example.tripexecutor.domain.*
import com.example.tripexecutor.provider.*
import org.junit.Assert.*
import org.junit.Test
import java.time.Instant
import kotlinx.serialization.json.Json

class TravelOffline90Test {
    @Test fun pauseKeepsTheCurrentPhotoAndStopsNewAdmissionsUntilResume(){
        var paused=false
        val received=mutableMapOf("first" to "saved")
        val sent=mutableListOf<String>()
        fun one(id:String){
            val bytes=offlinePicture(received[id],{paused}){
                sent.add(id)
                if(id=="current")paused=true // already in flight when the pause arrives
                "verified"
            }
            if(bytes!=null)received[id]=bytes
        }
        listOf("current","first","next","next").forEach(::one)
        assertEquals(listOf("current"),sent)
        assertEquals(mapOf("first" to "saved","current" to "verified"),received)
        for(missing in listOf(0,1)){
            val text=offlineSaveMessage(2,missing,paused)
            assertTrue("暂停" in text)
            assertFalse("就绪" in text)
        }
        paused=false
        listOf("first","current","next","next").forEach(::one)
        assertEquals(listOf("current","next"),sent)
        assertTrue("待续存" in offlineSaveMessage(2,1,paused))
        assertTrue("就绪" in offlineSaveMessage(2,0,paused))
    }

    private val now=Instant.parse("2027-01-20T03:15:00Z")
    private val trip=TripEntity("t","广东",TripStatus.IN_PROGRESS,defaultTimezoneId="Asia/Shanghai",createdAt="",updatedAt="")
    private val d=DayEntity("d","t",2,date="2027-01-20",sortOrder=2)
    private val site=ItemEntity("s","t","d",PoolState.SCHEDULED,ItemType.SIGHTSEEING,"庭园",
        startLocalTime="09:00",durationMinutes=90,status=ItemStatus.ACTIVE,sortOrder=1,
        travelEvidence=StationSources(emptyList(),cloudVisit="a".repeat(64)).stored(),createdAt="",updatedAt="")
    private val bag=site.copy(id="a",title="取回行李",type=ItemType.ACTIVITY,sortOrder=2,status=ItemStatus.PLANNED,
        startLocalTime="15:30",durationMinutes=25,approach=null,sourceType="ALONG",
        travelEvidence=StationSources(emptyList(),cloudVisit="b".repeat(64)).stored())
    private val rail=site.copy(id="z",title="广州南站",type=ItemType.BUFFER,sortOrder=3,status=ItemStatus.PLANNED,
        startLocalTime="18:30",durationMinutes=0,subtype="rail",address="番禺区车站路",purchased=true,
        fixedLevel=FixedLevel.HARD,gate=45,extraMinutes=35,approach=55,sourceType="ALONG",
        travelEvidence=StationSources(emptyList(),cloudVisit="c".repeat(64),incomingReceipt="d".repeat(64),
            connectionClock=ConnectionClock("公交","b".repeat(64),Instant.parse("2027-01-20T07:55:00Z").epochSecond,
                3300,now.minusSeconds(60).toEpochMilli(),now.plusSeconds(120).toEpochMilli(),30000,1200)).stored())
    private val b=Book(trip,listOf(d),listOf(site,bag,rail))

    @Test fun liveRoomDataWinsAndAStaleRouteCannotPromiseAnOnTimeArrival(){
        val brief=b.offlineDay(d,now)
        assertEquals(site,brief.first)
        assertEquals(bag,brief.next)
        assertEquals(rail,brief.last)
        assertEquals("15:55",brief.ticketClock?.latest?.toLocalTime()?.toString())
        assertNull(b.departureAdvice(site,now,true)?.remaining)
        assertEquals(1,brief.verifiedLegs)
        val expired=b.offlineDay(d,now.plusSeconds(120))
        assertEquals(0,expired.verifiedLegs)
        assertNull(expired.ticketClock?.latest)
        assertEquals(1,expired.historical)
        assertEquals("15:55",b.historicalTicket(rail,now.plusSeconds(120))?.scheduled)
        assertNull(b.historicalTicket(rail,now))
        assertNull(b.copy(items=listOf(site,bag.copy(durationMinutes=26),rail)).historicalTicket(rail,now.plusSeconds(120)))
        val changed=b.copy(items=listOf(site,bag.copy(startLocalTime="15:50"),rail)).offlineDay(d,now)
        assertNull(changed.ticketClock?.latest)
        assertNotEquals(brief.stamp,changed.stamp)
        assertEquals(brief.stamp,b.offlineDay(d,now).stamp)
    }

    private val zone=java.time.ZoneId.of("Asia/Shanghai")
    private val limit="仅到临街侧，进出另计"
    private fun walk(from:String,street:Boolean)=ConnectionClock("步行",from.repeat(64),null,480,
        now.minusSeconds(60).toEpochMilli(),now.plusSeconds(120).toEpochMilli(),445,streetOnly=street)

    @Test fun offlineNextStopRetainsScopeWithoutChangingAnOrdinaryWalk(){
        for(street in listOf(false,true)){
            val next=bag.copy(approach=8,travelEvidence=StationSources(emptyList(),cloudVisit="b".repeat(64),
                incomingReceipt="e".repeat(64),connectionClock=walk("a",street)).stored())
            val trip=b.copy(items=listOf(site,next,rail))
            val text=trip.offlineDay(d,now).nextText(trip,zone)
            assertTrue(text,"步行约 8 分钟" in text && "445 米" in text && "核对于" in text)
            assertEquals(street,limit in text)
            if(street){
                assertNull(trip.usableGap(site,next,now))
                assertNull(trip.departureAdvice(site,now,true)?.latest)
                val imported=trip.copy(items=trip.items.map{it.copy(travelEvidence=it.importedSources())})
                val restored=imported.offlineDay(d,now)
                assertTrue(limit in restored.nextText(imported,zone))
                assertTrue("导入" in restored.nextText(imported,zone))
                assertTrue(restored.legs.isEmpty())
                assertNull(restored.ticketClock?.latest)
            }
            val stale=trip.offlineDay(d,now.plusSeconds(120))
            assertFalse(stale.legs.containsKey(next.id))
            val message=stale.nextText(trip,zone)
            assertTrue("445 米" !in message && "8 分钟" !in message)
            assertEquals(street,limit in message)
        }
    }

    @Test fun expiredStreetTicketStaysHistoricalBothInThePackAndChangePreview(){
        val ticket=rail.copy(approach=8,travelEvidence=StationSources(emptyList(),cloudVisit="c".repeat(64),
            incomingReceipt="d".repeat(64),connectionClock=walk("b",true)).stored())
        val updated=b.copy(items=listOf(site,bag,ticket))
        val fresh=checkNotNull(updated.offlineDay(d,now).ticketClock)
        assertNull(fresh.latest)
        assertTrue(limit in fresh.reason)
        val later=now.plusSeconds(120)
        val history=checkNotNull(updated.historicalTicket(ticket,later))
        assertTrue(history.streetOnly)
        val summary=history.offlineText(zone)
        assertTrue(summary,"原计划 15:55" in summary && "历史路线" in summary && limit in summary)
        val preview=RoadPreview(emptyList(),null,emptySet()).ticketDetail(updated,ticket,later)
        assertTrue(preview,limit in preview && "历史，待重核" in preview && "最晚 " !in preview)
        assertNull(updated.offlineDay(d,later).ticketClock?.latest)
        assertTrue(limit !in checkNotNull(b.historicalTicket(rail,later)).offlineText(zone))
        assertTrue(limit !in RoadPreview(emptyList(),null,emptySet()).ticketDetail(b,rail,later))
    }

    @Test fun offlineAddressRequiresTheExactBoardingStationTownAndPin(){
        val central=rail.copy(address=null,city="广州市",latitude=22.9914,longitude=113.2640,datum="WGS84")
        val address=central.stationAddress()!!
        assertTrue("南站北路" in address.address)
        assertEquals("www.gz.gov.cn",publicSourceHost(address.url))
        assertNull(central.copy(city="广州路").stationAddress())
        assertNull(central.copy(title="广州南站酒店").stationAddress())
        assertNull(central.copy(address="我的地址").stationAddress())
        assertNull(central.copy(dropoff="广州南站",boarding="其他车站").stationAddress())
        assertNull(central.copy(longitude=113.29).stationAddress())
        val japan=central.copy(title="東京駅",city="東京",latitude=35.681,longitude=139.767)
        assertTrue(japan.stationAddress()!!.address.contains("千代田区"))
        assertNull(japan.copy(title="京都駅",city="京都").stationAddress())
        assertTrue(japan.copy(title="京都駅",city="京都",latitude=34.9855,longitude=135.7586)
            .stationAddress()!!.address.contains("下京区"))
    }

    @Test fun privateBitsNeverEnterTheIndexAndOnlyChangedDaysAreUpdated(){
        val second=d.copy(id="other",dayIndex=3,date="2027-01-21")
        val next=site.copy(dayId=second.id,id="new")
        val original=b.copy(days=listOf(d,second),items=b.items+next)
        val prior=original.offlineDay(d,now)
        val changed=original.copy(items=b.items+next.copy(address="新地址"))
        assertEquals(prior.stamp,changed.offlineDay(d,now).stamp)
        val hash="1".repeat(64)
        val pin=OfflinePin(prior.stamp,setOf(hash),1L)
        assertTrue(pin.matches(prior.stamp,setOf(hash)))
        assertFalse(pin.matches("2".repeat(64),setOf(hash)))
        assertTrue(pin.valid())
        assertFalse(pin.copy(images=setOf("../alice.jpg")).valid())
        val raw=Json.encodeToString(OfflinePin.serializer(),pin)
        for(text in listOf(site.title,rail.title,rail.address!!,"18:30"))assertFalse(text in raw)
    }

    @Test fun lowStorageNeverStartsAnotherDownloadAndMissingFilesAreTheOnlyWork(){
        val a="a".repeat(64)
        val b="b".repeat(64)
        val c="c".repeat(64)
        val photos=offlineDownloads(listOf(a,b,c,b,"image"),setOf(a),true,48L*1024*1024)
        assertEquals(listOf(b,c),photos)
        assertTrue(offlineDownloads(listOf(a,b),emptySet(),true,5L*1024*1024).isEmpty())
        assertTrue(offlineDownloads(listOf(a,b),emptySet(),false,64L*1024*1024).isEmpty())
    }
}
