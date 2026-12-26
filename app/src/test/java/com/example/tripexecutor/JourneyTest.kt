package com.example.tripexecutor

import com.example.tripexecutor.domain.*
import com.example.tripexecutor.data.*
import com.example.tripexecutor.provider.*
import org.junit.Test
import org.junit.Assert.*
import java.time.*

class JourneyTest {
    val b=Book(TripEntity("trip","海边",TripStatus.DRAFT,createdAt="",updatedAt=""),
        listOf(DayEntity("day","trip",1,sortOrder=1),DayEntity("tomorrow","trip",2,sortOrder=2)),
        listOf(item("午餐","12:00",45,ItemType.FOOD),item("酒店前台集合","10:00",15),item("车票","15:00",50,ItemType.TRANSIT).copy(purchased=true)))
    @Test fun factsAreNotProposals() {
        val op=Op("stop","午餐",mapOf("status" to "COMPLETED"))
        for (q in listOf("不要打卡","如果我到了","我到了","建议打卡","还没完成","打卡了吗")) {
            assertTrue(runCatching { b.propose(listOf(op),true,q) }.isFailure)
        }
        assertTrue("先给我看方案，不要修改".previewOnly())
        assertFalse("这个延长20分钟，其他别动".previewOnly())
        assertEquals(1,b.propose(listOf(op),true,"午餐已完成").size)
        val context=b.context(setOf("午餐"))
        assertFalse("tomorrow" in context || "酒店前台集合" in context)
    }
    @Test fun linkedDates() {
        val free=b.copy(items=emptyList())
        val ops=free.expandDates(listOf(Op("trip","trip",mapOf("startDate" to "2026-12-31"))))
        val data=free.withChanges(free.propose(ops,true))
        assertEquals("2027-01-01",data.trip.endDate)
        assertEquals(listOf("2026-12-31","2027-01-01"),data.days.map { it.date })
        assertTrue(runCatching { b.propose(ops,true) }.isFailure)
    }
    @Test fun allCandidateFieldsProduceTypedChanges() {
        val book=b.copy(items=listOf(b.items.first()),checks=listOf(ChecklistEntity("check","trip",text="水",sortOrder=1)),
            places=listOf(PlaceEntity("place","南门",createdAt="",updatedAt="")))
        val values=mapOf("editedSteps" to """[{"id":"lunch.0","time":"12:00","action":"点餐"}]""","people" to "3","baseCurrency" to "USD","currency" to "USD","startDate" to "2027-01-01",
            "endDate" to "2027-01-03","date" to "2027-01-02","timezoneId" to "Asia/Tokyo","defaultTimezoneId" to "Asia/Tokyo",
            "type" to "HOTEL","dayId" to "tomorrow","startLocalTime" to "11:30","fixedLevel" to "HARD","priority" to "OPTIONAL",
            "status" to "COMPLETED","purchased" to "true","archived" to "true","checked" to "true","nights" to "2","sortOrder" to "583",
            "lastEntry" to "13:10","closingTime" to "15:05","approach" to "5","gate" to "8","reminderMinutesBefore" to "20")
        val ids=mapOf("trip" to "trip","day" to "day","stop" to "午餐","check" to "check","place" to "place")
        var count=0
        for ((kind,keys) in allowed) for(k in keys) {
            val id=ids.getValue(kind)
            val v=values[k] ?: if(k.endsWith("Minor")) "2600" else if(k.endsWith("Minutes")) "20" else "东侧入口"
            val ops=listOf(Op(kind,id,mapOf(k to v)))
            val candidate=book.propose(ops,true,"已完成 已购买 实付二十六元").single()
            assertEquals("$kind.$k",v,candidate.after!!.str(k))
            assertNotEquals("$kind.$k",candidate.before!!.str(k),candidate.after!!.str(k))
            assertEquals(book.propose(ops,false).single().after!!.str(k),v)
            count++
        }
        assertTrue(count>=60)
    }
    @Test fun margin() {
        val dep=ZonedDateTime.parse("2027-01-01T15:00+08:00[Asia/Shanghai]")
        val now=dep.minusMinutes(65).toInstant()
        val early=connection(dep,now,35,15)!!
        assertEquals("14:10",early.leave.toLocalTime().toString())
        assertEquals(15L,early.slack)
        val late=connection(dep,now.plusSeconds(25*60),35,15)!!
        assertEquals("14:55",late.arrival.toLocalTime().toString())
        assertEquals(-10L,late.slack)
        assertTrue(late.label().contains("已占用"))
        assertEquals(early,connection(dep,now.plusSeconds(59),35,15))
        assertEquals(late,connection(dep,now.plusSeconds(25*60+43),35,15))
        assertEquals(-11L,connection(dep,now.plusSeconds(26*60),35,15)!!.slack)
        assertNull(connection(dep,now,null,15))
        val cross=connection(dep.withHour(0),now,35,15)!!
        assertEquals("2026-12-31",cross.leave.toLocalDate().toString())
    }
    @Test fun multiIntent() {
        val q="这个放到明天中午，原来的店别删，放进备选。把酒店前台集合提醒改到提前二十分钟，其他别动"
        val changes=b.propose(b.local(q,"午餐","day").changes,true,q)
        val after=b.withChanges(changes)
        assertEquals("tomorrow",after.stop("午餐")!!.dayId)
        assertEquals("12:00",after.stop("午餐")!!.startLocalTime)
        assertEquals(20,after.stop("酒店前台集合")!!.reminderMinutesBefore)
        assertEquals(1,after.on(null).size)
        assertEquals(b.stop("车票"),after.stop("车票"))
    }
    @Test fun rejectsInvalidEdits() {
        for(op in listOf(Op("stop","车票",delete=true),Op("stop","午餐",mapOf("title" to "javascript:boom")),
            Op("stop","午餐",mapOf("startLocalTime" to "24:70")),Op("stop","午餐",mapOf("purchased" to "true")),
            Op("stop","午餐",mapOf("status" to "COMPLETED")),Op("stop","午餐",mapOf("dayId" to "foreign")),
            Op("stop","午餐",mapOf("photoUri" to "file:///private")), Op("sql","午餐"))) {
            assertTrue(runCatching { b.propose(listOf(op),true) }.isFailure)
        }
        assertTrue(runCatching { b.propose(listOf(Op("stop","午餐",delete=true)),true,scope=setOf("车票")) }.isFailure)
        assertTrue(runCatching { "23:55".plusMinutesSafe(10) }.isFailure)
    }
    @Test fun endpoints() {
        assertEquals("https://140.83.39.23/along-ai/v1/chat/completions",apiUrl(ALONG))
        assertEquals(apiUrl(ALONG),apiUrl(apiUrl(ALONG)))
        assertTrue(runCatching {apiUrl("http://140.83.39.23")}.isFailure)
        assertTrue(runCatching {apiUrl("https://140.83.39.23@another.test/v1")}.isFailure)
        for(code in listOf(200,301,401,429,500)) assertTrue(runCatching { unpack(code,"bad".toByteArray()) }.isFailure)
        assertTrue(runCatching {unpack(200,ByteArray(140000))}.isFailure)
        assertTrue(runCatching {unpack(200,"""{"choices":[{"finish_reason":"length"}]}""".toByteArray())}.isFailure)
    }
    @Test fun share() {
        val page=html(b.copy(items=listOf(item("上车<script>订单98765","10:00",15,ItemType.TRANSIT).copy(notes="secret",address="private"))).companion(null,false))
        assertFalse(listOf("secret","private","98765","<script>").any { it in page })
        assertTrue("&lt;script&gt;" in page)
    }
}
