package com.example.tripexecutor

import com.example.tripexecutor.data.*
import com.example.tripexecutor.domain.*
import com.example.tripexecutor.provider.*
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

class PlanningRepairTest {
    private val day=DayEntity("day","trip",2,sortOrder=2)
    private val a=ItemEntity("a","trip","day",PoolState.SCHEDULED,ItemType.SIGHTSEEING,"沿江步道",
        sortOrder=1,startLocalTime="09:00",durationMinutes=30,createdAt="",updatedAt="")
    private val b=a.copy(id="b",title="古塔",startLocalTime="10:00",approach=15,sortOrder=2)
    private val book=Book(TripEntity("trip","观江",TripStatus.DRAFT,createdAt="a",updatedAt="a"),
        listOf(day),listOf(a,b))

    @Test fun compressedContinuationKeepsDatesAndKnownTransfersWithoutRepeatingUnchangedDays(){
        val base=ParsedDay(1,city="北城",items=listOf(ParsedItem("江畔步行",startTime="10:00",durationMinutes=15)))
        val rail=ParsedItem("城际",ItemType.TRANSPORT,startTime="08:00",durationMinutes=40,
            city="北城",boarding="北城南站",dropoff="新城站",gate=35,service="T120",extraMinutes=8,
            address="不应上传的地址",notes="不应上传的私注")
        val gallery=ParsedItem("藏书楼",startTime="10:00",durationMinutes=50,lastEntry="10:15",closingTime="11:00")
        val second=ParsedDay(2,date="2027-05-06",city="新城",items=listOf(rail,gallery))
        val initial=StructuredItinerary(days=listOf(base))
        val complete=initial.copy(days=listOf(base,second))
        val brief=complete.brief(seed=initial)
        assertTrue("江畔步行" !in brief && "D1" !in brief)
        listOf("D2","2027-05-06","北城南站","新城站","进站35","缓冲8","须保留",
            "最晚入场10:15","闭馆11:00","T120").forEach{assertTrue(it in brief)}
        assertFalse("不应上传" in brief)
        val protected=complete.brief(PlanningTask("t",null,"",0,protectedInput=true),initial)
        assertFalse("北城南站" in protected || "T120" in protected)
        val changed=complete.copy(days=listOf(base.copy(city="西城"),second)).brief(seed=initial)
        assertTrue("西城" in changed && "江畔步行" in changed)
    }

    @Test fun dayChecksUseRealArrivalBudgetsAndRecalculateAfterEditing(){
        val one=ParsedItem("门楼",startTime="13:00",durationMinutes=25)
        val two=ParsedItem("陈列馆",startTime="14:00",durationMinutes=50,gate=10,extraMinutes=5,
            lastEntry="14:10",closingTime="15:40",locked=true)
        val three=ParsedItem("古井",startTime="14:55",durationMinutes=20)
        val day=ParsedDay(1,city="中城",items=listOf(one,two,three))
        val plan=StructuredItinerary(days=listOf(day),warnings=listOf("D1 留意正门改造","D10 不应列入第一天"))
            .checkSchedule()
        val first=plan.dayChecks(day)
        assertEquals(2,first.open.count{it.endsWith(missingTravelSuffix)})
        assertTrue(first.open.any{"留意正门" in it})
        assertFalse(first.open.any{"第十天" in it || it.startsWith("D10 ")})
        assertTrue(first.open.any{"可用于转场 20 分钟" in it && "13:25 至 14:00" in it})
        val detail=first.times.single{it.title=="陈列馆"}.detail
        listOf("最晚入场 14:10","结束营业 15:40","时刻锁定","进站 10 分钟","缓冲 5 分钟","实际路程待核")
            .forEach{assertTrue(it in detail)}
        val revised=day.copy(items=listOf(one,two.copy(approach=18),three.copy(approach=6)))
        val edited=plan.copy(days=listOf(revised)).dayChecks(revised)
        assertEquals(listOf("D1 留意正门改造"),edited.open)
        assertTrue("至少缺 1 分钟" in edited.conflicts.single())
        assertTrue("路程 6 分钟" in edited.conflicts.single())
        assertTrue("扣除已知用时后余 2 分钟" in edited.times[1].detail)
    }

    @Test fun crossMidnightMathNeverDisplaysSyntheticDatesOrAnUnverifiedZero(){
        val first=ParsedDay(1,items=listOf(ParsedItem("夜景",startTime="23:20",durationMinutes=25)))
        val next=ParsedDay(2,items=listOf(ParsedItem("接驳站",startTime="00:30",durationMinutes=10,
            locked=true,extraMinutes=15)))
        val plan=StructuredItinerary(days=listOf(first,next))
        val detail=plan.dayChecks(next).times.single().detail
        assertTrue("前一天 23:45" in detail && "转场 30 分钟" in detail && "2000" !in detail)
        val uncertain=plan.copy(days=listOf(first.copy(items=listOf(first.items.single().copy(durationMinutes=null))),next))
        val limited=uncertain.dayChecks(next).times.single().detail
        assertTrue("结束时刻不明" in limited && "转场 45 分钟" !in limited)
    }

    @Test fun delayWithoutPositionAllowsOnlyExplicitlyLabelledPreview(){
        val unknown=book.journeyEvidence(null,day.id)
        assertEquals(a,unknown.pending)
        assertNull(unknown.active)
        val first=Exchange("晚了45分钟，直接改",null,base=book.versionTag(),focusDay=day.id,
            applyRequested=true,patch=listOf(Op("stop","a",mapOf("durationMinutes" to "40"))))
        assertNull(first.reversibleChanges(book))
        assertFalse(Json.parseToJsonElement("""{"intent":"apply","assumption":"按第一站推测","approval_quote":"直接改"}""")
            .jsonObject.explicitChange(first.question))
        val arrived=book.copy(items=listOf(a.copy(status=ItemStatus.ACTIVE),b))
        assertEquals(a.id,arrived.journeyEvidence(null,day.id).active!!.id)
        val done=book.copy(items=listOf(a.copy(status=ItemStatus.COMPLETED),b))
        val next=done.journeyEvidence(null,day.id)
        assertEquals(a.id,next.completed!!.id)
        assertEquals(b.id,next.pending!!.id)
        assertTrue("假设" in next.describe())
        assertEquals("先看路线\n• 预留 30 分钟",readable("### **先看路线**\n- 预留 __30__ 分钟"))
    }

    @Test fun contradictoryPatchReturnsTheActualGapBeforePreviewingTheCorrection()=runBlocking{
        val q="晚了十分钟，帮我调整沿江步道的游览时间"
        val turn=Exchange(q,null,focusDay=day.id,task=PlanningTask("test","trip",book.versionTag(),100L))
        fun proposal(id:String,length:Int)=Answer("",Meter(),listOf(Invocation(id,"propose",
            """{"summary":"先保留后续行程","assumption":"从沿江步道开始调整","intent":"preview","changes":[{"kind":"stop","id":"a","set":{"durationMinutes":"$length"}}]}""")))
        var count=0
        val signals=mutableListOf<PlanningSignal>()
        val planner=PlanningEngine(turn,book,TaskScope(signal={signals.add(it)},changeScope=book.editScope(null,day.id,true)),send={packet,_,_->
            when(count++){
                0->proposal("bad",75)
                1->{
                    assertTrue(packet.toString().contains("缺 30 分钟"))
                    proposal("fixed",40)
                }
                else->error("unexpected repeat")
            }
        },lookup={error("unexpected")})
        val (meta,result)=planner.run(conversationBody(ASTRA,Conversation(),q,book,null,day.id))
        val verified=meta.checkedReply(result,book)
        assertEquals(2,count)
        assertTrue("假设" in verified.answer)
        assertFalse(verified.applyRequested)
        assertEquals("40",verified.patch.single().set["durationMinutes"])
        assertTrue(verified.pendingConflicts(book,book.editScope(null,day.id,true)).isEmpty())
        assertTrue(verified.pendingConflicts(book,book.editScope("b",day.id,true)).isNotEmpty())
        assertTrue(signals.any{"缺 30 分钟" in it.message})
    }

    @Test fun impliedStorageRequiresAnAffirmativeActionAndTheSameHotel(){
        val hotel="江边酒店"
        val out=ParsedItem(hotel,ItemType.HOTEL,"07:30",durationMinutes=15,subtype="check_out")
        val pick=out.copy(title=hotel+"取包",startTime="12:00",subtype="luggage_pickup")
        fun check(text:String,other:ParsedItem=pick)=StructuredItinerary(days=listOf(ParsedDay(1,city="甲城",
            items=listOf(out.copy(notes=text),other)))).checkSchedule().warnings
        listOf("前晚备好早餐，吃完退房并寄包，约11:55取。","退房寄包，先确认能否寄到12点及收费。若不支持则取消早游。",
            "退房后寄存行李。").forEach{assertTrue(check(it).isEmpty())}
        assertTrue(check("退房寄包",pick.copy(title=hotel+"取行李")).isEmpty())
        assertTrue(check("退房寄包",pick.copy(title="另一酒店取包")).any{"未找到对应寄存点" in it})
        assertTrue(check("退房寄包",pick.copy(city="另一城")).any{"未找到对应寄存点" in it})
        listOf("退房后能否寄存行李？","不能退房寄包，直接去车站","问行李寄存条件").forEach{
            assertTrue(check(it).any{warning->"未找到对应寄存点" in warning})
        }
    }

    @Test fun aRecordedHotelPickupRequiresTheRightBranchTownAndAnAffirmativePlan(){
        val hotel=ParsedItem("河边客栈（站前店）",ItemType.HOTEL,"11:10",durationMinutes=20,
            city="中城",subtype="luggage_drop")
        val back=hotel.copy(startTime="19:40",subtype="check_in",notes="取回寄放行李、入住一晚，确认次晨进站入口。")
        fun warnings(next:ParsedItem)=StructuredItinerary(days=listOf(ParsedDay(1,items=listOf(hotel,next))))
            .checkSchedule().warnings.filter{"尚未安排取回行李" in it}
        assertTrue(warnings(back).isEmpty())
        assertTrue(warnings(back.copy(notes="回到酒店取出暂存的行李。")).isEmpty())
        assertTrue(warnings(back.copy(city="东城")).isNotEmpty())
        assertTrue(warnings(back.copy(title="河边客栈（古城店）")).isNotEmpty())
        listOf("是否取回寄放行李？","尚未取回行李。","不能取回行李","次日取包","不取回行李").forEach{
            assertTrue(warnings(back.copy(notes=it)).isNotEmpty())
        }
    }

    @Test fun onBoardDinnerInAnExistingFreeSlotAvoidsAFalseExtraMeal(){
        val prep=ParsedItem("站前商圈",ItemType.FREE_TIME,"15:35",durationMinutes=35,
            notes="提前买好上车吃的简餐和水，避免到站后再找晚饭。")
        val travel=ParsedItem("晚班列车",ItemType.TRANSPORT,"18:40",durationMinutes=70)
        fun meal(stop:ParsedItem)=StructuredItinerary(days=listOf(ParsedDay(1,items=listOf(stop,travel))))
            .planningIssues().any{it.key=="meal/1/晚餐"}
        assertFalse(meal(prep))
        assertTrue(meal(prep.copy(notes="晚饭店不能打包。")))
        assertTrue(meal(prep.copy(notes="提前买水。晚饭还没安排。")))
    }

    @Test fun earlyReviewAddressesTheExactStopAndNeverOverwritesAnAnchoredTime()=runBlocking {
        val turn=Exchange("逛古城",null,task=PlanningTask("r",null,"",100))
        val itinerary="""{"summary":"沿街慢游","plan":{"days":[{"dayIndex":1,"city":"柳州","items":[{"title":"古街","startTime":"14:40","durationMinutes":25},{"title":"古寺","startTime":"15:05","durationMinutes":105,"lastEntry":"17:00"}]}]}}"""
        val revised="""{"summary":"为步行留出空档","retime":[{"dayIndex":1,"slot":2,"title":"古寺","startTime":"15:25","durationMinutes":85}]}"""
        val first=turn.interpret(DraftAssembly(turn).final(Json.parseToJsonElement(itinerary).jsonObject),null).plan!!
        assertEquals(0,first.walkingGaps().single().available)
        val road=RouteResult(listOf(GeoPoint(24.4,109.2),GeoPoint(24.405,109.205)),18,1060,true,"离线 OSM",
            startOffset=0,endOffset=26)
        val signals=mutableListOf<PlanningSignal>()
        var sent=0
        val engine=PlanningEngine(turn,null,TaskScope(signal={signals.add(it)}),send={packet,_,_->
            val data=when(sent++){
                0->itinerary
                1->{
                    assertTrue("地标路网步行估18分" in packet.toString())
                    assertTrue(signals.any{it.plan!=null})
                    revised
                }
                else->error("reviewed the same issue twice")
            }
            Answer("",Meter(),listOf(Invocation("call$sent","propose",data)))
        },lookup={error("unexpected lookup")},review={candidate->
            candidate.withWalks(mapOf(candidate.walkingGaps().single() to road))
        })
        val (meta,raw)=engine.run(conversationBody(ASTRA,Conversation(),turn.question,null,null,null))
        val plan=meta.checkedReply(raw,null).plan!!
        assertEquals(20,plan.walkingGaps().single().available)
        assertEquals(2,sent)
        assertEquals("17:00",plan.days.single().items[1].lastEntry)
        val rows=Json.parseToJsonElement(revised).jsonObject.getValue("retime").jsonArray
        val original=first.days.single()
        val locked=first.copy(days=listOf(original.copy(items=original.items.map{it.copy(locked=true)})))
        assertThrows(IllegalArgumentException::class.java){locked.adjustTimes(rows)}
        assertThrows(IllegalArgumentException::class.java){
            first.adjustTimes(Json.parseToJsonElement(rows.toString().replace("古寺","旧名")).jsonArray)
        }
        assertThrows(IllegalArgumentException::class.java){first.adjustTimes(JsonArray(rows+rows))}
        val blocked=Json.parseToJsonElement(rows.toString().replace("durationMinutes","approach")).jsonArray
        assertThrows(IllegalArgumentException::class.java){first.adjustTimes(blocked)}
        val updated=plan.withWalks(mapOf(plan.walkingGaps().single() to road))
        assertEquals(18,updated.plan.days.single().items[1].approach)
        assertEquals(0,updated.tight)
    }

    @Test fun mealAdviceDistinguishesTransitProvisionsAndUnresolvedAreas(){
        val start=ParsedItem("起点",ItemType.HOTEL,"07:30",durationMinutes=15,notes="前晚备好便携早餐，吃完退房")
        val train=ParsedItem("午间列车",ItemType.TRANSPORT,"10:00",durationMinutes=240,notes="带好午餐，在车上吃。")
        val dinner=ParsedItem("河边晚餐",ItemType.FOOD,"18:00",durationMinutes=55,subtype="food_area")
        fun issues(vararg items:ParsedItem)=StructuredItinerary(days=listOf(ParsedDay(1,items=items.toList()))).planningIssues()
        val open=issues(start,train,dinner).single()
        assertTrue(open.description.contains("片区"))
        val specific=dinner.copy(title="江边茶楼（河东店）",subtype="restaurant")
        assertTrue(issues(start,train,specific).isEmpty())
        assertTrue(issues(start,train.copy(notes=null),specific).single().description.contains("午餐"))
    }

    @Test fun authorizationRequiresTheCurrentActorAndAWholeImperativeClause(){
        fun approved(question:String,quote:String)=buildJsonObject{
            put("intent","apply");put("approval_quote",quote)
        }.explicitChange(question)
        assertTrue(approved("晚了45分钟，直接改。","直接改"))
        assertTrue(approved("把游览改成 15:00！","把游览改成 15:00！"))
        assertFalse(approved("我没说直接改","直接改"))
        assertFalse(approved("我想想，45分钟。","45分钟"))
        assertFalse(approved("他告诉我“直接改”。","直接改"))
        assertFalse(approved("是否能改？直接改","直接改"))
        assertFalse(approved("直接改\n补充要求（优先） 先告诉我需要多久","直接改"))
        assertFalse(approved("继续安排\n默认偏好（以本次明确要求为先）直接改","直接改"))
        assertTrue(approved("原来计划半天\n补充要求（优先） 直接缩短到两小时","直接缩短到两小时"))
        assertTrue("请强制刷新黄山开放情况".requestsFreshFacts())
        assertFalse("这次不要强制刷新".requestsFreshFacts())
        assertFalse("强制刷新\n补充要求（优先） 使用刚才的资料".requestsFreshFacts())
    }

    @Test fun importedHistoryIsIsolatedAndOnlyTheCurrentDraftMayContinue(){
        val plan=StructuredItinerary(days=listOf(ParsedDay(1,items=listOf(
            ParsedItem("码头候车",ItemType.NOTE,"09:00",durationMinutes=20)))))
        val imported=Exchange("订单测试原文",null,answer="导入回显凭据",state="待确认",plan=plan,category="导入")
        val checked=Exchange("识图请求片段",null,answer="图上提取的内容",state="已回答",
            task=PlanningTask("img",null,"",0L,hasImages=true))
        val after=Exchange("上次对话",null,answer="这是普通回复",state="已回答")
        val c=Conversation(turns=listOf(imported,checked,after))
        val body=conversationBody(ASTRA,c,"换个时间",null,null,null).toString()
        listOf(imported.question,imported.answer,checked.question,checked.answer).forEach{assertFalse(it in body)}
        assertTrue("这是普通回复" in body && "码头候车" in body)
        assertTrue(c.pendingDraft()!!.protectedResearchInput())
        val newImport=conversationBody(ASTRA,c,"请提取出发时间",null,null,null,mode="导入").toString()
        assertFalse("这是普通回复" in newImport || "码头候车" in newImport)
        val rejected=c.copy(turns=c.turns+imported.copy(state="已拒绝"))
        assertNull(rejected.pendingDraft())
        assertFalse("码头候车" in conversationBody(ASTRA,rejected,"这次去江边",null,null,null).toString())
    }

    @Test fun importedAndPinnedSourcesCannotMasqueradeAsPublicNames(){
        val personal=a.copy(title="滨江纪念馆",sourceText="图片原文",sourceType=null)
        val cases=listOf(personal,personal.copy(sourceType=""),a.copy(sourceVisit="资料"),
            a.copy(sourceType="手动落点｜抵达 步行"),a.copy(sourceType="导入｜ALONG"),
            a.copy(sourceType="导入｜LOCAL"),a.copy(sourceType="HTML｜抵达 进站"),
            a.copy(sourceType="LOCAL"),a.copy(purchased=true),a.copy(latitude=23.0),
            a.copy(boarding="滨江纪念馆西门"),a.copy(dropoff="滨江纪念馆东门"))
        assertTrue(cases.all{it.protectedResearchSource()})
        assertFalse(a.copy(sourceType="ALONG｜抵达 步行",sourceText="建议").protectedResearchSource())
        val names=book.copy(items=cases).protectedResearchNames()
        listOf("滨 江纪念馆","柳州滨江纪念馆","纪念馆西门","滨江纪念馆西门").forEach{
            assertTrue(names.resemblesProtectedName(it))
        }
        assertFalse(names.resemblesProtectedName("铁路博物馆"))
    }
}
