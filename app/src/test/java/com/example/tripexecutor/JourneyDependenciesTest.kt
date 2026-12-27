package com.example.tripexecutor

import com.example.tripexecutor.data.*
import com.example.tripexecutor.provider.*
import java.time.DayOfWeek
import java.time.Instant
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

class JourneyDependenciesTest {
    private val now=Instant.parse("2027-02-01T05:00:00Z").toEpochMilli()
    private val drop=ParsedItem("书院游客中心",ItemType.ACTIVITY,"08:55",durationMinutes=15,
        openingHoursRaw="08:30–16:30",notes="先核对能否寄存及领取地点。",lastEntry="16:10")
    private val collect=ParsedItem("游客中心取包",ItemType.BUFFER,"17:00",durationMinutes=15,
        notes="若已寄存，带好凭证。")
    private fun draft(vararg rows:ParsedItem,date:String?=null)=StructuredItinerary(
        tripName="水乡半日",startDate=date,days=listOf(ParsedDay(1,date,"山城",rows.toList())))
    private val turn=Exchange("带小朋友去书院拍照和看展，想知道在哪能避雨",null,
        task=PlanningTask("journey",null,"",now))
    private val early=ParsedItem("早市早餐",ItemType.FOOD,"07:30",durationMinutes=30)
    private val bus=ParsedItem("早班车",ItemType.TRANSPORT,subtype="bus",boarding="山城客运站",dropoff="书院站",
        travelWindow=TravelWindow("08:20","08:40","09:40"),notes="需核对实际班表。")
    private val hall=ParsedItem("山城书院",ItemType.SIGHTSEEING,"10:00",durationMinutes=90,
        closingTime="16:30",lastEntry="15:00")
    private val mainLine=draft(early,bus,hall)
    private val change="""{"dayIndex":1,"slot":2,"title":"早班车","choice":"前一晚预约衔接，确认上车点和价钱。",
        "condition":"当天确认有合适班次且可携行李",
        "items":[{"title":"预约接驳","type":"TRANSIT","subtype":"taxi","boarding":"早市口",
        "dropoff":"书院站","startTime":"08:30","durationMinutes":60}]}"""
    private fun spec(item:String)=Json.parseToJsonElement("""{"segments":[$item]}""").jsonObject
    private val publicBus=bus.copy(title="62路去书院",boarding="老城公交站（书院方向）",
        dropoff="山城书院站（终点）",service="山城公交62路",travelWindow=null)
    private val source=CitationSubject("山城市","老城广场","交通入口","2027-02-01",to="书院旧址")
    private val evidence=TravelEvidence("交通入口","入口｜老城公交站乘62路（书院方向）→山城书院终点站下车，经侧门入。","https://example.org/bus",
        "2027-02-01",expiresAt=now+60000,tentative=false,fromPlace=source.place,toPlace=source.to)
    private val lead=CitedStatement(source,evidence)

    @Test fun broadQueryCanShowOneDirectStationPairWithoutFillingAnyQuantitativeField(){
        val plan=draft(publicBus,hall)
        val result=plan.withCitedDetails(listOf(lead),now=now)
        val leg=result.days.single().items.first()
        val proof=leg.evidence.single()
        assertTrue(proof.tentative && "沿途站点参考" in proof.basis.orEmpty())
        assertEquals(source.place,proof.fromPlace)
        assertEquals(source.to,proof.toPlace)
        assertEquals(evidence.url,proof.url)
        assertEquals(publicBus,leg.copy(evidence=emptyList()))
        assertEquals(plan,plan.withCitedDetails(listOf(lead),turn.task!!.copy(protectedInput=true),now))
        assertEquals(plan,plan.withCitedDetails(listOf(lead),turn.task!!.copy(editedRows=setOf(publicBus.editorKey(1))),now))
        assertEquals(plan,plan.withCitedDetails(listOf(lead),now=now+60000))
    }
    @Test fun aDirectionalSentenceCannotCertifyADifferentStationLineDateCityOrMode(){
        fun count(leg:ParsedItem=publicBus,entry:CitedStatement=lead,after:String?="山城",date:String?=null)=
            leg.stationReferences("山城",after,date,listOf(entry),now).size
        assertEquals(1,count())
        assertEquals(0,count(after="河城"))
        assertEquals(0,count(date="2027-02-01"))
        assertEquals(0,count(entry=lead.copy(source=source.copy(city="河城"))))
        assertEquals(0,count(entry=lead.copy(source=source.copy(toCity="河城"))))
        assertEquals(0,count(entry=lead.copy(proof=evidence.copy(toPlace="另一处书院"))))
        for(row in listOf(publicBus.copy(boarding="山城书院站",dropoff="老城公交站"),
            publicBus.copy(boarding="老城东站"),publicBus.copy(service="公交64路"),publicBus.copy(subtype="metro"),
            publicBus.copy(boarding="老城地铁站"),publicBus.copy(dropoff="山城书院站（北站方向）")))
            assertEquals(row.toString(),0,count(row))
        for(fact in listOf("【待核】"+evidence.fact,evidence.fact.replace("老城","新老城"),
            evidence.fact.replace("62路","162路"),evidence.fact.replace("下车","附近"),
            evidence.fact.replace("→","换乘12路→"),"此前"+evidence.fact))
            assertEquals(fact,0,count(entry=lead.copy(proof=evidence.copy(fact=fact))))
        val other=CitedStatement(source.copy(place="古城"),evidence.copy(fromPlace="古城"))
        assertTrue(publicBus.stationReferences("山城",null,null,listOf(lead,other),now).isEmpty())
    }
    @Test fun exactMetroEntranceAndNamedLineAreDistinctFromBusAndNearbyAliases(){
        val metro=publicBus.copy(title="2号线到书院",subtype="metro",service="地铁2号线",
            boarding="老城（市府）地铁站",dropoff="书院站")
        val proof=evidence.copy(fact="【个人记录】老城（市府）站上车→地铁2号线→书院站下车。")
        val route=metro.stationReferences("山城",null,null,listOf(lead.copy(proof=proof)),now)
        assertEquals(1,route.size)
        assertTrue(route.single().tentative)
        assertTrue(metro.copy(boarding="老城地铁站").stationReferences("山城",null,null,listOf(lead.copy(proof=proof)),now).isEmpty())
    }
    private fun revise(value:StructuredItinerary=mainLine,row:String=change,request:Exchange=turn):StructuredItinerary{
        val assembly=DraftAssembly(request.copy(plan=value))
        assembly.beginReview()
        return assembly.publish(spec(row)).plan!!
    }

    @Test fun proposedLocalResequenceKeepsTheOldServiceConditionalAndOutsideAllClocks(){
        val revised=revise()
        val items=revised.days.single().items
        assertEquals(listOf("早市早餐","预约接驳","山城书院","早班车"),items.map{it.title})
        assertTrue("前一晚预约" in items[1].notes!!)
        val option=items.last()
        assertTrue(option.alternative)
        assertNull(option.startTime)
        assertNull(option.endTime)
        assertNull(option.travelWindow)
        assertNull(option.approach)
        assertNull(option.gate)
        assertFalse(option.locked)
        assertTrue("替代预约接驳" in option.notes!! && "接回山城书院" in option.notes!!)
        assertTrue("08:20–08:40" in option.notes!! && "需核对" in option.notes!!)
        assertEquals("山城客运站",option.boarding)
        assertEquals("书院站",option.dropoff)
        assertEquals(3,mainLine.days.single().items.size)
        val checked=Conversation(turns=listOf(turn.copy(plan=revised))).row(null).decode().turns.single().plan!!
        assertEquals(revised,checked)
    }
    @Test fun anOrderedAlternativeCanBeAddedWithoutMovingTheMainLine(){
        val offer="""{"dayIndex":1,"slot":3,"title":"山城书院","choice":"先预约书院讲解",
            "condition":"雨天书院闭园","fallback":[{"title":"山城展览馆"},{"title":"展览馆茶铺","type":"FOOD"}]}"""
        val revised=revise(row=offer)
        val rows=revised.days.single().items
        assertEquals("山城书院",rows[2].title)
        assertEquals("10:00",rows[2].startTime)
        assertTrue(rows.take(3).none{it.alternative})
        assertTrue(rows.takeLast(2).all{it.alternative && "雨天书院闭园" in it.notes!!})
        assertTrue("1/2" in rows[3].notes!! && "2/2" in rows[4].notes!!)
        assertThrows(DraftConflict::class.java){revise(row=offer.replace("\"山城展览馆\"","\"山城展览馆\",\"startTime\":\"09:00\""))}
        assertThrows(DraftConflict::class.java){revise(row=offer.replace("\"condition\"","\"why\""))}
        val bag=hall.copy(subtype="luggage_pickup",notes="必须回到书院取行李")
        assertThrows(DraftConflict::class.java){revise(draft(early,bus,bag),offer)}
        assertThrows(DraftConflict::class.java){revise(draft(early,bus,hall.copy(type=ItemType.HOTEL)),offer)}
    }

    @Test fun editorCanPromoteAReliableConnectionWithoutAnotherFullDayRequest()=runBlocking{
        val steps=mutableListOf<PlanningSignal>()
        val phases=mutableListOf<String>()
        val planner=PlanningEngine(turn,null,TaskScope(signal={steps.add(it)}),send={packet,phase,_->
            phases.add(phase)
            val args=when(phases.size){
                1->"""{"summary":"试排早班车","plan":${Json.encodeToString(mainLine)}}"""
                2->{
                    assertEquals(EDITOR_STAGE,phase)
                    assertTrue("segments" in packet.getValue("tools").toString())
                    assertTrue("无对应当日班表" in packet.toString())
                    assertTrue(steps.any{it.plan!=null})
                    """{"summary":"没有查到对应班表，先约接驳。","segments":[$change]}"""
                }
                else->error("不应重买已给出的日期")
            }
            Answer("",Meter(),listOf(Invocation("step"+phases.size,"propose",args)))
        },lookup={error("无需重复研究")},review={null},editor=ItineraryReview())
        val result=planner.run(conversationBody(ASTRA,Conversation(),turn.question,null,null,null))
        val answer=result.first.checkedReply(result.second,null)
        val selected=answer.plan!!.days.single().items
        assertEquals(listOf("对话",EDITOR_STAGE),phases)
        assertEquals(listOf("早市早餐","预约接驳","山城书院"),selected.filterNot{it.alternative}.map{it.title})
        val spare=selected.single{it.alternative}
        assertEquals("早班车",spare.title)
        assertNull(spare.startTime)
        assertTrue("当天确认有合适班次" in spare.notes.orEmpty())
    }

    @Test fun submittingAnEntireDayCannotEraseATicketOrAnExplicitUserClock(){
        val later=draft(early,bus,hall.copy(startTime="10:45"))
        fun retain(original:ParsedItem,question:String):DraftAssembly{
            val assembly=DraftAssembly(turn.copy(question=question,plan=draft(early,bus,original)))
            assembly.beginReview()
            return assembly
        }
        assertThrows(DraftConflict::class.java){
            retain(hall,"约了 10:00 参加讲解").checkReview(later)
        }
        assertEquals(later,retain(hall,"10:00 左右看看").checkReview(later))
        for(note in listOf("已经出票","预订成功","已订妥")){
            assertThrows(DraftConflict::class.java){retain(hall.copy(bookingNote=note),"请复核").checkReview(later)}
        }
    }
    @Test fun aMainLineChangeCannotSpendTheSameTimeTwiceOrOverwriteAnAnchor(){
        val retained=DraftAssembly(turn.copy(plan=mainLine))
        retained.beginReview()
        assertThrows(DraftConflict::class.java){retained.publish(spec(change.replace("08:30","09:30")))}
        assertEquals(mainLine,retained.current)
        for(item in listOf(
            bus.copy(startTime="08:30",locked=true),
            bus.copy(subtype="rail",service="G2701"),bus.copy(notes="已购票，保留原座"),
            bus.copy(dateShift=1),bus.copy(arrivalTimezoneId="Europe/Paris"))){
            assertThrows(DraftConflict::class.java){revise(draft(early,item,hall))}
        }
        for(value in listOf(change.replace("早班车","误用的站名"),
            change.replace("预约接驳","已预订接驳"),
            change.replace("\"早市口\"","\"早市口\",\"bookingNote\":\"已经出票\""),
            change.replace("\"早市口\"","\"早市口\",\"evidence\":[]"),
            change.replace("\"书院站\"","\"书院站\",\"purchased\":true"),
            change.replace("\"早市口\"","\"\"")))assertThrows(DraftConflict::class.java){revise(row=value)}
        assertThrows(DraftConflict::class.java){revise(draft(early,bus,hall.copy(approach=10)))}
        assertThrows(DraftConflict::class.java){revise(row="$change,$change")}
        assertThrows(DraftConflict::class.java){revise(request=turn.copy(task=turn.task!!.copy(editedRows=setOf(bus.editorKey(1)))))}
        assertThrows(DraftConflict::class.java){revise(request=turn.copy(task=turn.task!!.copy(tripId="live")))}
        assertThrows(DraftConflict::class.java){revise(request=turn.copy(task=turn.task!!.copy(protectedInput=true)))}
    }
    @Test fun earlyRideBagsAndLastUnscheduledDepartureFormOneDependency(){
        val returnTrip=bus.copy(title="返程列车",subtype="rail",boarding="北站",dropoff="东站",travelWindow=TravelWindow("18:50"))
        val plan=draft(early,bus,drop.copy(subtype="luggage_drop"),hall,collect,returnTrip)
        val graph=plan.journeyDependencies(turn,now).joinToString()
        assertTrue(graph,"#2" in graph && "#6" in graph && "寄存" in graph && "不能把这些未定条件" in graph)
        assertTrue(graph,"进站准备" in graph && "末入15:00" in graph)
        assertFalse("已确认" in graph)
        val fixed=bus.copy(startTime="08:30",durationMinutes=45,subtype="rail",travelWindow=null,gate=10)
        val ticket=TravelEvidence("班次","当日班表","https://example.org/time","2027-02-01",
            applicableDate="2027-02-01",tentative=false,expiresAt=now+5000,
            fromPlace=fixed.boarding,toPlace=fixed.dropoff)
        fun evaluate(fact:TravelEvidence,date:String?="2027-02-01")=
            draft(fixed.copy(evidence=listOf(fact)),date=date).journeyDependencies(turn,now).joinToString()
        assertEquals("",evaluate(ticket))
        assertTrue("班表" in evaluate(ticket.copy(tentative=true)))
        assertTrue("班表" in evaluate(ticket.copy(fromPlace=fixed.dropoff,toPlace=fixed.boarding)))
        assertTrue("班表" in evaluate(ticket,"2027-02-02"))
        assertTrue("班表" in evaluate(ticket,null))
        assertTrue("班表" in evaluate(ticket.copy(expiresAt=now)))
    }
    @Test fun activeSelectedTopicsAreGroupedByStationAndNeverAppliedToANamesake(){
        val facts=Observation("已查","已查",subject=CitationSubject("山城","山城书院","取景","2027-02-01"))
        fun options(ref:Observation)=mainLine.editorOpportunities(turn,listOf(ref)).joinToString()
        assertTrue("D1 #3 取景" in options(facts))
        assertEquals("",options(facts.copy(subject=facts.subject!!.copy(city="江城"))))
        assertEquals("",options(facts.copy(subject=facts.subject!!.copy(date="2027-02-01"))))
        assertTrue(mainLine.editorOpportunities(turn.copy(category="导入"),listOf(facts)).isEmpty())
    }

    @Test fun earlierVenueConstrainsTheReturnEvenWhenTheCounterIsUnconfirmed(){
        val plan=draft(drop,collect).checkSchedule()
        val warning=plan.warnings.single{HANDOFF_MARKER in it}
        assertTrue(warning,"16:30" in warning && "17:15" in warning && "16:10" !in warning)
        assertTrue(warning,"不代表柜台" in warning && "轻装" in warning)
        assertEquals(1,plan.planningIssues().count{it.key.startsWith("handoff/")})
        val revised=plan.copy(days=listOf(plan.days.single().copy(items=listOf(drop,collect.copy(startTime="15:50")))))
        assertFalse(revised.checkSchedule().warnings.any{HANDOFF_MARKER in it})
        assertFalse(revised.dayChecks(revised.days.single(),false).open.any{HANDOFF_MARKER in it})
    }
    @Test fun userMustFinishBeforeTheEarliestPostedBoundWithoutSubtractingLastAdmission(){
        assertTrue(draft(drop,collect.copy(startTime="16:12")).handoffRisks().isEmpty())
        assertEquals(1,draft(drop,collect.copy(startTime="16:15")).handoffRisks().size)
        assertEquals(1,draft(drop.copy(closingTime="16:00"),collect.copy(startTime="15:50")).handoffRisks().size)
        assertTrue(draft(drop.copy(openingHoursRaw="08:00–11:45，13:00–19:30"),collect).handoffRisks().isEmpty())
        assertTrue(draft(drop.copy(openingHoursRaw="18:30–次日 03:30"),collect).handoffRisks().isEmpty())
        assertTrue(draft(drop.copy(openingHoursRaw=null),collect).handoffRisks().isEmpty())
    }
    @Test fun doNotMatchTwoBranchesOrAnUnrelatedVisitUsingALooseSuffix(){
        for(row in listOf(collect.copy(alternative=true),collect.copy(city="山城新区"),
            collect.copy(title="服务中心取包"),collect.copy(title="中心取包"),collect.copy(dateShift=1),
            collect.copy(timezoneId="Europe/Berlin")))assertTrue(row.title,draft(drop,row).handoffRisks().isEmpty())
        assertTrue(draft(drop.copy(address="甲路1号"),collect.copy(address="甲路2号")).handoffRisks().isEmpty())
        val choices=draft(drop,drop.copy(title="古镇游客中心"),collect).handoffRisks().single()
        assertTrue("同名" in choices.description && "16:30" !in choices.description)
        val place=drop.copy(subtype="luggage_drop",title="塔前广场寄存点",openingHoursRaw="08:00–19:00")
        val pickup=collect.copy(title="塔前广场取包",subtype="luggage_pickup")
        assertTrue(draft(place,pickup).handoffRisks().isEmpty())
        assertEquals(1,draft(place,pickup.copy(startTime="18:55")).handoffRisks().size)
    }
    @Test fun weekdayRangeIsNotAClosureAndConflictingOrLimitedRulesRemainUncertain(){
        for(phrase in listOf("周二至周日09:00–17:00，周一闭馆，节假日另核","周二到周日开放，周一闭馆"))
            assertEquals(phrase,setOf(DayOfWeek.MONDAY),phrase.regularClosures())
        for(phrase in listOf("周二至周日开放，周二闭馆","仅本周二至周日开放，周一闭馆",
            "临时周二至周日09:00–17:00，周一闭馆","周一至周二闭馆","周二到周日开放，周一下午闭馆"))
            assertTrue(phrase,phrase.regularClosures().isEmpty())
    }
    @Test fun datedConditionalClosureProvidesAWhatIfOnlyAndExpires(){
        val entry=TravelEvidence("开放预约","闭馆｜每周一。","https://example.org/closures","2027-02-01",
            tentative=true,expiresAt=now+1000)
        val hall=drop.copy(evidence=listOf(entry),openingHoursRaw="周二至周日09:00–17:00，周一闭馆")
        fun check(plan:StructuredItinerary,time:Long=now)=plan.conditionalClosures(plan.weekdayOptions(time),time)
        val ordinary=draft(hall)
        assertNull(ordinary.weekdayOptions(now).advice())
        assertTrue("例休待核" in check(ordinary)!! && "若属实" in check(ordinary)!!)
        assertTrue("遇到例休" in check(draft(hall,date="2027-02-01"))!!)
        assertNull(check(draft(hall,date="2027-02-02")))
        assertNull(check(draft(hall.copy(openingHoursRaw="周三休馆"))))
        assertNull(check(draft(hall.copy(alternative=true))))
        assertNull(check(ordinary,now+1000))
        assertTrue(draft(hall.copy(evidence=listOf(entry.copy(tentative=false)))).weekdayOptions(now).constraints.isNotEmpty())
    }
}
