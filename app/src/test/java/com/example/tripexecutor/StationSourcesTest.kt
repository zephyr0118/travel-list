package com.example.tripexecutor

import com.example.tripexecutor.data.*
import com.example.tripexecutor.domain.*
import java.time.Instant
import org.junit.Assert.*
import org.junit.Test

class StationSourcesTest {
    private val now=Instant.parse("2026-04-01T10:00:00Z").toEpochMilli()
    private val note=TravelEvidence("开放预约","预约｜出示预约凭证","https://example.org/visit",
        "2026-04-01","2026-04-02","来访须知","示例",false,now+60000)
    private val walk=note.copy(topic="步行接驳",fact="步行建议",fromPlace="车站",toPlace="展厅")
    private val trip=TripEntity("trip","资料演练",TripStatus.DRAFT,createdAt="",updatedAt="")
    private val day=DayEntity("day",trip.id,1,date="2026-04-01",primaryCity="本市",sortOrder=1000)
    private val from=ParsedItem("车站",startTime="23:00",city="本市")
    private val destination=ParsedItem("展厅",startTime="00:15",dateShift=1,approach=13,
        bookingNote="出示预约凭证",entranceNote="东入口",evidence=listOf(note,walk,note))
    private val start=from.itineraryRow("a",trip.id,day,1000,"","ALONG")
    private val end=destination.itineraryRow("b",trip.id,day,2000,"","ALONG",previous=from)
    private val book=Book(trip,listOf(day),listOf(start,end))

    private fun Book.check(entry:TravelEvidence,at:Long=now):ReviewReason? {
        val item=requireNotNull(stop("b"))
        return EvidenceReview(this,item,requireNotNull(item.stationSources()),at).reason(entry)
    }

    @Test fun factsAreNotBookingsAndTheServiceDateIncludesDayShift(){
        assertNull(end.purchased)
        assertEquals("东入口",end.entranceNote)
        assertEquals("出示预约凭证",end.bookingNote)
        assertEquals(listOf(note,walk),end.stationSources()!!.entries)
        assertNull(book.check(note))
        assertNull(book.check(walk))
        assertEquals(ReviewReason.EXPIRED,book.check(note,now+60000))
        assertEquals(ReviewReason.NO_DATE,book.copy(days=listOf(day.copy(date=null))).check(note))
        assertEquals(ReviewReason.DATE,book.copy(days=listOf(day.copy(date="2026-04-02"))).check(note))
        assertEquals(ReviewReason.CAUTION,book.check(note.copy(tentative=true)))
        assertEquals(ReviewReason.UNDATED,book.check(note.copy(expiresAt=null)))
        assertFalse(html(book.companion(null,true)).contains("预约凭证"))
        assertFalse(html(book.companion(null,true)).contains("example.org"))
    }

    @Test fun suggestedDirectionsBindBothEndpointsButNeverSetTheTravelTime(){
        val candidate=destination.copy(arrivalHint="沿河步行到展厅东门",approach=null)
            .itineraryRow("b",trip.id,day,2000,"","ALONG",previous=from,previousRow=start)
        assertEquals("沿河步行到展厅东门",candidate.arrivalGuideFrom(start,day))
        assertTrue(candidate.hasValidDirectionRecord())
        assertNull(candidate.approach)
        assertNull(candidate.arrivalGuideFrom(start.copy(title="另一个车站"),day))
        assertNull(candidate.arrivalGuideFrom(start.copy(status=ItemStatus.SKIPPED),day))
        assertNull(candidate.arrivalGuideFrom(start,day.copy(date="2026-04-02")))
        assertNull(candidate.copy(address="新馆").arrivalGuideFrom(start,day))
        assertNull(candidate.copy(sourceType="ALONG｜抵达公交").arrivalGuideFrom(start,day))
        assertNull(candidate.copy(type=ItemType.TRANSPORT).arrivalGuideFrom(start,day))
        assertFalse(candidate.copy(arrivalHint="file:///local").hasValidDirectionRecord())
    }

    @Test fun differentWalkingOriginDoesNotInvalidateTheVenueItself(){
        listOf(book.copy(items=listOf(end)),book.copy(items=listOf(start.copy(status=ItemStatus.SKIPPED),end)),
            book.copy(items=listOf(start.copy(city="另一座城市"),end))).forEach{other->
            assertEquals(ReviewReason.CONNECTION,other.check(walk))
            assertNull(other.check(note))
        }
        val revised=book.withChanges(book.propose(listOf(Op("stop","a",mapOf("title" to "新站"))),false))
        assertEquals(ReviewReason.CONNECTION,revised.check(walk))
        assertNull(revised.stop("b")!!.approach)
    }

    @Test fun changingPlacePreservesPersonalNotesAndUndoFieldsButDoesNotTransferSources(){
        val patch=book.propose(listOf(Op("stop","b",mapOf("title" to "另一座展馆"))),true,"把展厅换成另一座展馆")
        val after=book.withChanges(patch).stop("b")!!
        assertNull(after.bookingNote)
        assertNull(after.entranceNote)
        assertNull(after.travelEvidence)
        assertTrue(after.notes!!.contains("原计划（展厅）"))
        assertTrue(after.notes!!.contains("预约凭证"))
        assertEquals(end,patch.single().before!!.entity<ItemEntity>())
        assertFalse(patch.single().describe(book).contains("example.org"))
        val manual=book.propose(listOf(Op("stop","b",mapOf("entranceNote" to "北门"))),false)
        val corrected=book.withChanges(manual)
        assertEquals("北门",corrected.stop("b")!!.entranceNote)
        assertEquals(ReviewReason.EDITED,corrected.check(note))
        assertTrue(manual.single().describe(book).contains("需复核"))
        val later=book.propose(listOf(Op("stop","b",mapOf("durationMinutes" to "20"))),false)
        assertNull(book.withChanges(later).check(note))
    }

    @Test fun neitherAnOperationNorImportedStateCanClaimVerifiedAuthority(){
        for(isAgent in listOf(true,false)){
            assertTrue(runCatching {
                book.propose(listOf(Op("stop","b",mapOf("travelEvidence" to "[]"))),isAgent)
            }.isFailure)
        }
        assertTrue(runCatching {
            book.propose(listOf(Op("stop","b",mapOf("bookingNote" to "已预约"))),true)
        }.isFailure)
        val imported=book.copy(items=listOf(start,end.copy(travelEvidence=end.importedSources())))
        assertEquals(ReviewReason.RESTORED,imported.check(note))
        assertEquals(ReviewReason.EXPIRED,imported.check(note,now+60000))
        assertEquals(note.expiresAt,imported.stop("b")!!.stationSources()!!.entries.first().expiresAt)
        val hostile=end.copy(travelEvidence=end.travelEvidence!!.replace("https://example.org/visit","file:///local"))
        assertNull(hostile.stationSources())
        assertTrue(runCatching{hostile.importedSources()}.isFailure)
        val malformed=end.copy(travelEvidence="{")
        assertNull(malformed.stationSources())
        val clean=destination.copy(evidence=listOf(note.copy(url="file:///local"),note))
            .itineraryRow("b",trip.id,day,1000,"","ALONG")
        assertEquals(listOf(note),clean.stationSources()!!.entries)
        assertNull(from.itineraryRow("z",trip.id,day,1000,"","ALONG").travelEvidence)
    }
}
