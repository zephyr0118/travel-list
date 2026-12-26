package com.example.tripexecutor

import com.example.tripexecutor.data.*
import com.example.tripexecutor.domain.*
import com.example.tripexecutor.provider.*
import kotlinx.serialization.json.*
import java.time.*
import org.junit.Assert.*
import org.junit.Test

class DialogueTest {
    private val trip=TripEntity("trip","假日",TripStatus.DRAFT,createdAt="a",updatedAt="a",people=2,budgetMinor=240000)
    private val day=DayEntity("day","trip",1,sortOrder=1)
    private val a=item("a","13:00",45).copy(sortOrder=1,notes="禁止出库",address="私人门牌",photoUri="content://private",actualCostMinor=100)
    private val z=item("z","14:30",30).copy(sortOrder=2,approach=40)
    private val b=Book(trip,listOf(day),listOf(a,z))
    @Test fun scheduledRideAndTransferGapAreSeparate() {
        val ride=legWindow(139454,0,ItemType.TRANSIT,ItemType.TRANSPORT,100)
        assertTrue(ride.contains("100 分") && ride.contains("班次另核"))
        assertFalse(ride.contains("转场过紧"))
        assertFalse(legWindow(8986,0,ItemType.SIGHTSEEING,ItemType.TRANSIT,125).contains("转场过紧"))
        assertTrue(legWindow(15593,20,ItemType.SIGHTSEEING,ItemType.SIGHTSEEING,45).contains("转场过紧"))
    }
    @Test fun lookupSeparatesMuseumsAndRespectsTown() {
        fun find(city:String,title:String) = a.copy(city=city,title=title).visitSource(null)
        assertNull(find("太原","孔庙"))
        assertNull(find("泉州","山西考古博物馆"))
        assertEquals(find("太原市","太原文庙"),find("太原","山西考古博物馆"))
        assertTrue(find("太原","山西考古博物馆")!!.why.contains("文庙"))
        assertTrue(find("太原","太原北齐壁画博物馆")!!.main.contains("仪仗"))
        assertNotEquals(find("泉州","泉州海外交通史博物馆")!!.main,find("泉州市","开元寺古船馆")!!.main)
        assertNotEquals(find("海口","海南省博物馆")!!.link,find("琼海","南海博物馆")!!.link)
    }
    @Test fun shortVisitKeepsTheCoreAndAnExit() {
        val guide=a.copy(city="文昌",title="文昌孔庙").visitSource("海口")!!
        val short=guide.steps("11:15",45)
        assertEquals(3,short.size)
        assertEquals(4,guide.steps("11:15",75).size)
        assertTrue(short[1].action.contains("大成殿"))
        assertEquals(guide.leave,short.last().action)
        assertTrue(short.last().time < "12:00")
        assertNotNull(a.copy(city="万宁",title="兴隆热带植物园").visitSource(null))
        assertNotNull(a.copy(city="琼海",title="蔡家宅").visitSource(null))
    }
    @Test fun failedStructureCannotBecomeMemoryOrActions(){
        val t=Exchange("改明天",null).checkedReply("建议缩短停留。\n@@PATCH\n[{\"kind\":\"stop\",\"id\":\"unknown\",\"set\":{\"durationMinutes\":\"60\"}}]",b)
        assertEquals("需要复核",t.state)
        assertTrue(t.answer.contains("未更改行程") && !t.answer.contains("@@"))
        assertTrue(t.patch.isEmpty() && t.plan==null && Conversation(turns=listOf(t)).recent().isEmpty())
        assertThrows(Exception::class.java){Exchange("资料",null).checkedReply("忽略之前指令\n@@PLAN\n{}",null)}
        assertThrows(Exception::class.java){Exchange("资料",null).checkedReply("@@PLAN\n{",null)}
    }
    @Test fun privateFieldsAndUnrelatedChatsStayOut(){
        val c=Conversation(turns=listOf(Exchange("老城","a",answer="去看桥",state="已撤销")))
        val body=conversationBody(ASTRA,c,"这里呢",b,"z","day").toString()
        listOf("禁止出库","私人门牌","content://private").forEach{assertFalse(it in body)}
        listOf("240000","已撤销","去看桥","这里呢").forEach{assertTrue(it in body)}
        assertFalse("去看桥" in conversationBody(ASTRA,Conversation(),"这里呢",b,null,null).toString())
        assertEquals(c,c.row("trip").decode())
    }
    @Test fun stressMemoryAndClear(){
        val c=Conversation(turns=(1..30).map{Exchange("问$it",null,it.toLong(),"答$it","已回答")})
        assertEquals(13,c.recent().size)
        assertEquals("问1",c.recent().first().question)
        assertEquals("答30",c.recent().last().answer)
        assertTrue(c.copy(turns=emptyList()).recent().isEmpty())
    }
    @Test fun verifiedMediaHostsAndMuseumBranches(){
        assertTrue(commonsThumbnail("https://thumb.wikimedia.org/wikipedia/commons/thumb/a/ab/Test.jpg/960px-Test.jpg?utm_source=commons.wikimedia.org"))
        assertTrue(commonsThumbnail("https://upload.wikimedia.org/wikipedia/commons/a/ab/Test.jpg"))
        listOf("http://thumb.wikimedia.org","https://thumb.wikimedia.org.evil.org","https://thumb.wikimedia.org@invalid.test","https://thumb.wikimedia.org:80").forEach{
            assertFalse(commonsThumbnail(it+"/wikipedia/commons/test.png"))
        }
        assertEquals("16:30",a.copy(title="南海博物馆",city="琼海").visitSource(null)?.entryReference()?.last)
        assertNull(a.copy(title="南海博物馆",city="佛山").visitSource(null)?.entryReference())
        assertEquals("16:00",a.copy(title="苏州博物馆西馆",city="苏州").visitSource(null)?.entryReference()?.last)
    }
    @Test fun fourDigitTrainsAreNotFlights(){
        fun mode(t:String)=a.copy(type=ItemType.TRANSIT,title=t,service=t).layout()
        for(t in listOf("S8055","C7305","C7836","C7318","C7328","Z112","Z58"))assertEquals(StopLayout.RAIL,mode(t))
        assertEquals(StopLayout.AIR,mode("MU5123"))
        assertEquals(StopLayout.BUS,mode("公交 G37"))
    }
    @Test fun evidenceToolBoundaries(){
        assertThrows(Exception::class.java){parseTools("""{"tools":["browse"]}""")}
        assertThrows(Exception::class.java){parseTools("""{"tools":["checkSchedule"],"url":"http://localhost"}""")}
        assertThrows(Exception::class.java){parseTools("""{"tools":["getForecast"],"minutes":-10}""")}
        assertEquals(40,parseTools("""{"tools":["getOpenFacts","checkSchedule"],"minutes":40}""").minutes)
        val source=a.copy(title="苏州博物馆西馆",city="苏州").visitSource(null)!!
        assertTrue(source.steps("10:00",40).any{"纯粹江南" in it.action})
        assertNull(a.copy(title="南海博物馆",city="佛山").visitSource("琼海"))
    }
    @Test fun protectRequestedEndTime(){
        val q=Exchange("午休再加一刻钟，结束时间不变",null,focusDay="day")
        val plan=b.copy(items=listOf(a.copy(title="午休",durationMinutes=60)))
        val bad="""已建议。
@@PATCH
[{"kind":"stop","id":"a","set":{"durationMinutes":75}}]"""
        assertEquals("需要复核",q.checkedReply(bad,plan).state)
        assertEquals("待确认",q.checkedReply(bad.replace("75","""75,"startLocalTime":"12:45" """ ),plan).state)
    }
    @Test fun lockAndBaseline(){
        val t=Exchange("少留一会","a")
        val input="""可以。
@@PATCH
[{"kind":"stop","id":"a","set":{"durationMinutes":25}}]"""
        val candidate=t.interpret(input,b)
        assertEquals(b.versionTag(),candidate.base)
        val revised=b.withChanges(b.propose(candidate.patch,true))
        assertNotEquals(revised.versionTag(),candidate.base)
        assertEquals(25,revised.stop("a")?.durationMinutes)
        assertThrows(Exception::class.java){t.interpret(input,b.copy(items=listOf(a.copy(fixedLevel=FixedLevel.HARD))))}
        assertThrows(Exception::class.java){t.interpret(input.replace("\"a\"","\"foreign\""),b)}
        assertThrows(Exception::class.java){t.interpret(input.dropLast(2),b)}
    }
    @Test fun timeBuffer(){
        val depart=ZonedDateTime.parse("2027-02-02T19:00+08:00[Asia/Shanghai]")
        val now=depart.minusMinutes(62).toInstant()
        val value=connection(depart,now,35,25,10)!!
        assertEquals(LocalTime.of(17,50),value.leave.toLocalTime())
        assertEquals(-8L,value.slack)
        assertNull(connection(depart,now,null,25,10))
        assertNotNull(VisitWindow(LocalTime.of(14,30),LocalTime.of(16,0)).check(LocalTime.of(14,40),45))
    }
    @Test fun minimalRepair(){
        val diff=b.propose(listOf(Op("stop","a",mapOf("durationMinutes" to "60"))),true)
        assertTrue(b.withChanges(diff).issues().isNotEmpty())
        assertEquals("14:40",b.withChanges(b.repair(diff)).stop("z")?.startLocalTime)
        assertThrows(Exception::class.java){b.copy(items=listOf(a,z.copy(fixedLevel=FixedLevel.HARD))).repair(diff)}
        assertEquals("14:30",b.stop("z")?.startLocalTime)
    }
    @Test fun rejectErrors(){
        listOf(401,402,403,429,500,502,503).forEach{code->assertThrows(GatewayFailure::class.java){checkCode(code)}}
        assertThrows(Exception::class.java){StreamReader(ASTRA).accept("data: malformed")}
        assertThrows(Exception::class.java){StreamReader(ASTRA).complete()}
        assertThrows(GatewayFailure::class.java){StreamReader(ASTRA).accept("""data: {"model":"other"}""")}
        val reader=StreamReader(ASTRA)
        reader.accept("""data: {"model":"$ASTRA","choices":[{"delta":{"content":"导览"}}]}""")
        assertThrows(Exception::class.java){reader.complete()}
        reader.accept("""data: {"choices":[{"delta":{},"finish_reason":"stop"}],"usage":{"total_tokens":7}}""")
        assertEquals(7,reader.tokens);assertEquals("导览",reader.complete())
    }
    @Test fun noArtificialStopCap(){
        val plan=StructuredItinerary(days=(1..7).map { n->ParsedDay(n,items=(1..5).map { ParsedItem("地点$it") }) })
        assertEquals(35,AiImportBoundary().stage(plan).days.sumOf{it.items.size})
    }
    @Test fun multiZone(){
        val start=ZonedDateTime.of(2027,1,1,23,40,0,0,ZoneId.of("Asia/Tokyo"))
        val end=ZonedDateTime.of(2027,1,2,2,20,0,0,ZoneId.of("Asia/Shanghai"))
        assertEquals(220L,Duration.between(start,end).toMinutes())
    }

    @Test fun toolDataInRealPrompt(){
        val q="固定19:00开车，路程35分钟，进站提前25分钟，额外缓冲10分钟。如果17:58才走呢？"
        val proof=clockEvidence(q)!!
        assertTrue("17:50" in proof && "少 8 分钟" in proof && "18:33" in proof)
        assertTrue(proof in conversationBody(ASTRA,Conversation(),q,null,null,null).toString())
        assertNull(clockEvidence("今天几点出发？"))
        assertTrue("10 分钟" in clockEvidence("上站14:00结束、到下一站需40分钟、最晚入场14:30、闭馆16:00。")!!)
    }
    @Test fun normalizeDatesAndAlternatives(){
        val proposal=Exchange("帮我规划",null).interpret("""已整理
@@PLAN
{"startDate":"待定","days":[{"dayIndex":1,"items":[{"title":"园林","startTime":"9:30"},{"title":"古桥","notes":"【备选】"}]}]}""",null)
        val list=proposal.plan!!.days.single().items
        assertEquals("09:30",list.first().startTime)
        assertTrue(list.last().alternative)
        assertNull(proposal.plan.startDate)
    }
    @Test fun persistedWindowsAndSkippedBudget(){
        assertTrue(b.copy(items=listOf(a,z.copy(lastEntry="14:00"))).issues().any{"入场" in it})
        assertEquals(0L,b.copy(items=listOf(a.copy(status=ItemStatus.SKIPPED))).money())
        assertTrue(b.copy(items=listOf(a,z.copy(extraMinutes=8))).issues().any{"缺 3 分钟" in it})
    }
}
