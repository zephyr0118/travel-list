package com.example.tripexecutor

import com.example.tripexecutor.data.*
import com.example.tripexecutor.provider.*
import java.time.DayOfWeek
import java.time.LocalDate
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

class ItineraryReviewTest {
    private val turn=Exchange("普通周末去云城，陪孩子看老街和展馆，比较西巷与南巷，赶上返程。",null,
        task=PlanningTask("review",null,"",25L))
    private val hall=ParsedItem("手艺馆",startTime="09:00",durationMinutes=45,subtype="museum",
        notes="先看序厅",openingHoursRaw="每周二闭馆，节假日除外",lastEntry="15:30")
    private val alley=ParsedItem("南巷",startTime="10:10",durationMinutes=30,subtype="stroll")
    private val train=ParsedItem("返程列车",ItemType.TRANSPORT,"11:20",durationMinutes=30,subtype="rail",
        boarding="南站",dropoff="北站",locked=true,gate=20,cost=1200L)
    private val day=ParsedDay(1,city="云城",items=listOf(hall,alley,train))
    private val plan=StructuredItinerary(tripName="手艺半日",people=2,budgetMinor=20000L,days=listOf(day))
    private fun args(content:String)=Json.parseToJsonElement(content).jsonObject
    private fun changes(text:String)=Json.parseToJsonElement("[$text]").jsonArray
    private fun call(id:String,name:String,args:String)=Answer("",Meter(),listOf(Invocation(id,name,args)))
    private val request="""{"city":"云城","place":"西巷","topic":"内部路线"}"""
    private val first="""{"summary":"原作者断言方案最好","plan":${Json.encodeToString(plan)}}"""
    private val add="""{"dayIndex":1,"slot":2,"title":"南巷","add":"先比较西巷与南巷。南巷出口面向车站，若小朋友累了就折返。"}"""
    private val action="""{"dayIndex":1,"slot":1,"title":"手艺馆","add":"出发前按儿童年龄核对预约和证件。",
        "visit":[[0,"从序厅找一组纹样"],[20,"对照织和绣的表现"],[38,"从出口回到街面"]]}"""
    private val reroute="""{"condition":"原线临时关闭","rejoin":3,"title":"返程列车","minutes":110,
        "steps":[[0,"从河边改走步道"],[60,"到桥头折返"],[95,"沿树荫回到车站"]]}"""
    private fun Observation.fresh()=copy(subject=CitationSubject("云城","西巷","内部路线","2027-01-01"),
        expiresAt=Long.MAX_VALUE,memo="西巷沿河，南巷通站前")
    private val proof=Observation("对照材料","取得老街资料",PlanningStage.SEARCH).fresh()

    @Test fun vagueWeekdaysAndDurationsCannotSelectAnUnrequestedHoliday(){
        for(q in listOf("想去过个周末","周六到周日，普通周末","星期二要看展","晴天走3-4天",
            "全程1.5公里，带孩子","三月去看花","寒假，两个人")){
            assertFalse(q,q.hasTravelDates())
            val raw="""@@PLAN {"startDate":"2027-01-01","days":[{"dayIndex":1,"items":[{"title":"休息","type":"NOTE"}]}]}"""
            val held=turn.copy(question=q).interpret(raw,null).plan!!
            assertNull(q,held.startDate)
            assertNull(q,held.days.single().date)
        }
        for(q in listOf("2028-01-05出发","4月1号出门","三月二十日","下周末","这星期二","五一节想去","明天晚上"))
            assertTrue(q,q.hasTravelDates())
        val raw=conversationBody(ASTRA,Conversation(),turn.question,null,null,null)
        assertTrue("不擅定" in raw.toString())
    }

    @Test fun recurringClosuresYieldCandidatesAcrossDaysNeverAnOpeningGuarantee(){
        val second=ParsedDay(2,city="云城",items=listOf(hall.copy(openingHoursRaw="Closed on Fridays")))
        val amended=plan.copy(days=listOf(day.copy(items=listOf(hall.copy(openingHoursRaw="周一、周二闭馆"))),second))
        val read=amended.weekdayOptions()
        assertEquals(listOf(DayOfWeek.WEDNESDAY,DayOfWeek.FRIDAY,DayOfWeek.SATURDAY,DayOfWeek.SUNDAY),read.candidates)
        val suggestion=read.advice()!!
        assertTrue("周三、周五、周六、周日" in suggestion)
        assertTrue("实际开放以当期公告为准" in suggestion)
        assertTrue(amended.dayChecks(amended.days.first(),false).open.any{"倒推" in it})
        val locked=amended.copy(startDate="2028-04-03")
        assertTrue(locked.weekdayOptions().advice(1)!!.contains("例休相遇"))
        assertNull(locked.weekdayOptions().advice(2))
        for(value in listOf("本周一临时闭馆","每月第一个星期二休息","仅周四下午不开放","往年每周一闭馆","周一至周二闭馆","已取消周一休馆"))
            assertTrue(value,value.regularClosures().isEmpty())
        assertEquals(setOf(DayOfWeek.SUNDAY),"星期天休馆".regularClosures())
    }

    @Test fun alternativesAndExpiredOpeningMaterialCannotBlockAWeekday(){
        val time=LocalDate.of(2027,1,2).atStartOfDay().toInstant(java.time.ZoneOffset.UTC).toEpochMilli()
        val receipt=TravelEvidence("开放预约","周二闭馆","https://example.org/info","2027-01-02",
            expiresAt=time+3600_000,tentative=false)
        val archived=plan.copy(days=listOf(day.copy(items=listOf(
            hall.copy(evidence=listOf(receipt)),hall.copy(title="备选",alternative=true,openingHoursRaw="周三闭馆")))))
        assertEquals(1,archived.weekdayOptions(time+1).constraints.size)
        assertNull(archived.weekdayOptions(time+3600_000).advice())
        val tentative=archived.copy(days=listOf(day.copy(items=listOf(hall.copy(evidence=listOf(receipt.copy(tentative=true)))))))
        assertNull(tentative.weekdayOptions(time+1).advice())
    }

    @Test fun weekdaySwapIsAdvisoryAndRequiresAnUnprotectedLocalBlockOnEachDate(){
        val second=ParsedDay(2,city="云城",items=listOf(alley.copy(title="沿河步道")))
        val trip=plan.copy(days=listOf(day,second))
        fun check(value:StructuredItinerary)=value.weekdayOptions().swaps(value,turn.task)
        val idea=check(trip).single()
        assertTrue("周二出发" in idea && "D1 与 D2" in idea && "保留住宿" in idea)
        assertTrue(check(trip.copy(startDate="2028-04-04")).single().startsWith("按这次出发日"))
        assertTrue(check(trip.copy(startDate="2028-04-05")).isEmpty())
        assertTrue(check(trip.copy(days=listOf(day,second.copy(city="山城")))).isEmpty())
        assertTrue(check(trip.copy(days=listOf(day,second.copy(items=listOf(alley.copy(locked=true)))))).isEmpty())
        assertTrue(check(trip.copy(days=listOf(day,second.copy(items=listOf(hall.copy(
            title="画廊",openingHoursRaw="周二闭馆")))))).isEmpty())
        assertEquals(train,trip.days[0].items.last())
    }

    @Test fun armchairNotesAndPrivateImportsDoNotStartAPaidSecondPlan(){
        val editor=ItineraryReview()
        assertTrue(editor.applicable(turn,plan))
        assertFalse(editor.applicable(turn.copy(category="导入"),plan))
        assertFalse(editor.applicable(turn.copy(task=turn.task!!.copy(hasImages=true)),plan))
        assertFalse(editor.applicable(turn.copy(task=turn.task!!.copy(privateNotes=true)),plan))
        assertFalse(editor.applicable(turn.copy(task=turn.task!!.copy(editedRows=setOf("private"))),plan))
        assertFalse(editor.applicable(turn.copy(question="只要骨架"),plan))
        assertFalse(editor.applicable(turn.copy(plan=plan),plan))
        val prose=plan.copy(days=listOf(day.copy(items=listOf(ParsedItem("抵达",ItemType.NOTE)))))
        assertFalse(editor.applicable(turn,prose))
        val onlyTiming=plan.copy(days=listOf(day.copy(items=listOf(hall,alley.copy(durationMinutes=35),train))))
        assertFalse(editor.applicable(turn.copy(plan=plan),onlyTiming))
    }

    @Test fun reviewUsesCurrentFactsAndLocalMapButNoPrivateTextExpiredResultOrToolTranscript(){
        val lookup=mutableListOf<String>()
        val editor=ItineraryReview{city,name->
            lookup.add("$city-$name")
            when(name){
                "南站"->"铁路南站与地铁南站是不同图点"
                "手艺馆"->"https://example.invalid/map"
                else->null
            }
        }
        val data=editor.inspect(turn,plan,listOf(proof,proof,proof.copy(memo="旧价格",expiresAt=3L),
            proof.copy(memo="https://example.invalid/poison"),proof.copy(memo="进入失败",useful=false)),emptyList(),4L)
        assertEquals("西巷沿河，南巷通站前",data.observations)
        assertTrue(data.constraints.contains("云城 西巷"))
        assertTrue(data.timetable.contains("不同图点"))
        assertTrue("https://" !in data.timetable)
        assertTrue("云城-南站" in lookup)
        assertEquals(1,data.count)
        assertEquals(1,data.local)
    }

    @Test fun actualChoicesNeedAnAnswerNotASecondCopyOfEveryResearchCandidate(){
        val prompts=plan.unansweredChoices(turn,listOf(proof,proof),15L)
        assertEquals(1,prompts.size)
        assertTrue(prompts.first().description.contains("西巷"))
        assertTrue(plan.unansweredChoices(turn,listOf(proof),15L,"若想沿河拍照改走西巷").isEmpty())
        assertTrue(plan.unansweredChoices(turn.copy(question="只看手艺馆"),listOf(proof),15L).isEmpty())
        assertTrue(plan.unansweredChoices(turn,listOf(proof.copy(expiresAt=15L)),15L).isEmpty())
        val edited=plan.refineStations(changes(add),turn)
        assertTrue(edited.unansweredChoices(turn,listOf(proof),15L).isEmpty())
        assertTrue(plan.unansweredChoices(turn.copy(task=turn.task!!.copy(privateNotes=true)),listOf(proof),15L).isEmpty())
    }

    @Test fun editorRetainsNamedAndIntercityFactsThroughLaterCorrections(){
        val desired=proof.copy(artifact="a")
        val closed=proof.copy(artifact="b",memo="旧灯塔始建于早年",
            subject=CitationSubject("云城","灯塔","历史文化","2027-01-01"))
        val cross=proof.copy(artifact="c",memo="跨城从首层坐船",subject=proof.subject!!.copy(
            place="渡口",to="码头",toCity="山城",topic="交通入口"))
        val records=listOf(desired,closed,cross)
        val memory=ReviewMemory(emptyList(),records,turn.question)
        val kept=memory.compacted(records).joinToString()
        assertTrue("西巷沿河" in kept && "从首层坐船" in kept)
        assertTrue("灯塔" in kept && "始建" !in kept)
        memory.reopen(closed)
        assertTrue("始建" in memory.compacted(records).joinToString())
    }
    @Test fun vulnerableChainsKeepAnUpperBoundWithoutInventingConnections(){
        val ride=ParsedItem("跨城客车",ItemType.TRANSPORT,"08:00",durationMinutes=70,city="山城",subtype="bus")
        val gate=ParsedItem("找上车点",ItemType.BUFFER,"09:35",durationMinutes=10,city="云城")
        val train= train.copy(startTime="10:00",gate=15,city="云城",locked=true)
        val trip=plan.copy(days=listOf(day.copy(items=listOf(ride,gate,train))))
        val details=trip.reviewConnections(123L).joinToString()
        assertTrue(details.contains("最多余 25 分钟"))
        assertTrue(details.contains("无完整同日依据 #1"))
        assertTrue(details.contains("末日"))
        val unfixed=trip.copy(days=listOf(day.copy(items=listOf(ride.copy(startTime=null),gate,train))))
        assertTrue(unfixed.reviewConnections(123L).any{"起止时刻待定" in it})
        val overnight=trip.copy(days=trip.days+ParsedDay(2,city="港城",items=listOf(hall)))
        assertTrue(overnight.reviewConnections(123L).any{"隔夜" in it})
    }

    @Test fun chainBoundsDoNotCountTheSameBufferTwiceOrWaiveASeparateGate(){
        val passenger=ParsedItem("城际快线",ItemType.TRANSPORT,"08:00",durationMinutes=70,subtype="rail")
        val waiting=ParsedItem("安检候车",ItemType.BUFFER,"09:20",durationMinutes=20)
        fun chain(a:ParsedItem)=plan.copy(days=listOf(day.copy(items=listOf(
            passenger,a,train.copy(startTime="10:00",gate=20))))).reviewConnections(1L).joinToString()
        assertTrue("最多余 30 分钟" in chain(waiting))
        assertTrue("按一次估上限" in chain(waiting))
        assertTrue("最多余 10 分钟" in chain(waiting.copy(title="早餐")))
    }

    @Test fun aNearbyAlternativeAndTomorrowCannotSelectTodaysArrivalCity(){
        val trip=plan.copy(days=listOf(
            day.copy(items=listOf(train,alley.copy(alternative=true,city="河城"))),
            ParsedDay(2,city="山城",items=listOf(hall))))
        val labels=mutableListOf<String>()
        ItineraryReview{city,name->labels.add("$city $name");null}.inspect(turn,trip,emptyList(),emptyList(),20L)
        assertTrue("云城 南站" in labels)
        assertFalse("河城 北站" in labels)
        assertFalse("山城 北站" in labels)
        assertFalse("云城 北站" in labels)
    }

    @Test fun selectiveStationAdvicePreservesBudgetTimingAndTheOriginalTicket(){
        val assembly=DraftAssembly(turn)
        val base=assembly.publish(args(first).let{JsonObject(it-"summary")}).plan!!
        assembly.beginReview()
        val changed=assembly.publish(args("""{"refine":[$action,$add]}"""))
        assertTrue("已更新" in changed.message)
        val revised=changed.plan!!
        assertEquals(base.budgetMinor,revised.budgetMinor)
        assertEquals(base.people,revised.people)
        val before=base.days.single().items
        val after=revised.days.single().items
        assertEquals(before[2],after[2])
        assertEquals(before[1].startTime,after[1].startTime)
        assertTrue(after.first().notes!!.startsWith("先看序厅"))
        assertTrue(after[1].notes!!.contains("先比较"))
        assertEquals(listOf("09:00","09:20","09:38"),after.first().guidance.map{it.time})
        val committed=assembly.final(args("""{"summary":"选周三以后出行。"}"""))
        val checked=turn.interpret(committed,null).plan!!
        assertEquals(after[1],checked.days.single().items[1])
    }

    @Test fun revisionRequiresAnExactSlotAndCannotIntroduceReceiptsOrOverwritePrivateNotes(){
        val previous=turn.copy(plan=plan,task=turn.task!!.copy(editedRows=setOf(hall.editorKey(1))))
        assertThrows(DraftConflict::class.java){plan.refineStations(changes(action),previous)}
        assertThrows(DraftConflict::class.java){plan.refineStations(changes(add.replace("南巷","北巷")),turn)}
        assertThrows(DraftConflict::class.java){plan.refineStations(changes(action.replace("[38,","[46,")),turn)}
        assertThrows(DraftConflict::class.java){plan.refineStations(changes("$add,$add"),turn)}
        for(field in listOf("evidence","booking","arrivalContext","locked","startTime","titleOverride","guide")){
            val altered=add.replace("\"add\"","\"$field\"")
            assertThrows(IllegalArgumentException::class.java){plan.refineStations(changes(altered),turn)}
        }
        assertThrows(IllegalArgumentException::class.java){plan.refineStations(changes(add.replace("先比较","https://example.org/")),turn)}
        assertEquals("先看序厅",plan.days.single().items.first().notes)
    }

    @Test fun changingAnExplicitBaseCannotRelabelLegacyTicketPrices(){
        val locked=plan.copy(currency="JPY",budgetMinor=null)
        assertThrows(DraftConflict::class.java){DraftAssembly(turn.copy(plan=locked)).publish(args("""{"plan":{"currency":"EUR"}}"""))}
        val old=locked.copy(days=listOf(day.copy(items=listOf(hall,alley,train.copy(locked=false)))))
        val assembly=DraftAssembly(turn.copy(plan=old))
        val revised=assembly.publish(args("""{"plan":{"currency":"EUR"}}""")).plan!!
        assertEquals("EUR",revised.currency)
        assertEquals("JPY",revised.days.first().items.last().currency)
        assertEquals(train.cost,revised.days.first().items.last().cost)
        val ambiguous=plan.copy(budgetMinor=null,warnings=listOf("D1 旅行币种未核对，请保留原价"))
        val pending=DraftAssembly(turn.copy(plan=ambiguous))
        assertThrows(DraftConflict::class.java){pending.publish(args("""{"plan":{"currency":"EUR"}}"""))}
    }
    @Test fun editorialHandoffCannotSilentlyChangeLocksOrEraseDays(){
        val assembly=DraftAssembly(turn.copy(plan=plan))
        assembly.beginReview()
        val edited=train.copy(notes="车站入口从广场南侧核对")
        val richer=plan.copy(days=listOf(day.copy(items=listOf(hall,alley,edited))))
        assertEquals(richer,assembly.checkReview(richer))
        for(bad in listOf(train.copy(startTime="12:11"),train.copy(locked=false),train.copy(gate=5),
            train.copy(boarding="西站"),train.copy(cost=99999),train.copy(durationMinutes=20))){
            assertThrows(DraftConflict::class.java){assembly.checkReview(plan.copy(days=listOf(day.copy(items=listOf(hall,alley,bad)))))}
        }
        assertThrows(DraftConflict::class.java){assembly.checkReview(plan.copy(days=emptyList()))}
        assertThrows(DraftConflict::class.java){assembly.checkReview(plan.copy(people=1))}
        assertThrows(DraftConflict::class.java){assembly.checkReview(plan.copy(budgetMinor=42))}
    }

    @Test fun explicitlyRequestedDeparturesAndLockedOpeningLimitsSurviveReview(){
        val required=train.copy(locked=false,service="G912")
        val museum=hall.copy(locked=true)
        val trip=plan.copy(days=listOf(day.copy(items=listOf(museum,alley,required))))
        val assembly=DraftAssembly(turn.copy(plan=trip,question="回程请乘 G912"))
        assembly.beginReview()
        fun replaced(h:ParsedItem,t:ParsedItem)=trip.copy(days=listOf(day.copy(items=listOf(h,alley,t))))
        assertThrows(DraftConflict::class.java){assembly.checkReview(replaced(museum,required.copy(service="G916")))}
        assertThrows(DraftConflict::class.java){assembly.checkReview(replaced(museum.copy(lastEntry=null),required))}
        val earlier=replaced(museum.copy(lastEntry="14:00"),required)
        assertEquals(earlier,assembly.checkReview(earlier))
    }

    @Test fun branchTrialConsumesTheReservedIntervalButNeverMutatesOrDoubleBooksTheDay(){
        val row="""{"dayIndex":1,"slot":1,"title":"手艺馆","fallback":$reroute}"""
        val revised=plan.refineStations(changes(row),turn).days.single()
        val text=revised.items.first().notes!!
        assertTrue("09:00 从河边" in text && "10:00 到桥头" in text && "10:50 结束" in text)
        assertTrue("11:20 返程列车" in text && "另留 20 分钟" in text)
        assertEquals(day.items.drop(1),revised.items.drop(1))
        assertEquals(hall.durationMinutes,revised.items.first().durationMinutes)
        assertEquals("先看序厅",hall.notes)
        assertThrows(DraftConflict::class.java){plan.refineStations(changes(row.replace("110","121")),turn)}
        assertThrows(DraftConflict::class.java){plan.refineStations(changes(row.replace("返程列车","其他站")),turn)}
        assertThrows(DraftConflict::class.java){plan.refineStations(changes(row.replace("95,","65,").replace("60,","75,")),turn)}
        val withLock=plan.copy(days=listOf(day.copy(items=listOf(hall,alley.copy(locked=true),train))))
        assertThrows(DraftConflict::class.java){withLock.refineStations(changes(row),turn)}
        val changedZone=plan.copy(days=listOf(day.copy(items=listOf(hall,alley,train.copy(timezoneId="Asia/Tokyo")))))
        assertThrows(DraftConflict::class.java){changedZone.refineStations(changes(row),turn)}
    }

    @Test fun compactedEditsKeepTheActualNewAdviceAndSlotOrder(){
        val edited=plan.refineStations(changes(add),turn)
        val delta=edited.reviewDelta(plan)
        assertTrue("#2 南巷" in delta && "先比较" in delta)
        assertFalse("手艺馆" in delta)
        assertEquals("",plan.reviewDelta(plan))
        val changed=plan.copy(days=listOf(day.copy(items=listOf(alley,hall,train))))
        assertTrue("完整新站序" in changed.reviewDelta(plan))
        assertTrue("#1 南巷" in changed.reviewDelta(plan))
    }
    @Test fun interruptedReviewStaysInTheJournalAndResumesWithoutAnotherGeneration()=runBlocking{
        val checking=turn.copy(plan=plan).advance(PlanningSignal(PlanningStage.VALIDATE,"正在复核",reviewing=true),55)
        val stopped=Conversation(turns=listOf(checking)).row(null).decode().turns.last().afterRestart(80)
        assertTrue(stopped.task!!.reviewing)
        assertEquals(PlanningState.INTERRUPTED,stopped.task!!.state)
        val fresh=stopped.copy(task=PlanningTask("resumed",null,"",111,reviewing=true,parentId=turn.task!!.id))
        var count=0
        var current=fresh
        val engine=PlanningEngine(fresh,null,TaskScope(signal={current=current.advance(it)}),send={packet,phase,_->
            assertEquals(EDITOR_STAGE,phase)
            assertTrue("先看序厅" in packet.toString())
            assertEquals(1,++count)
            call("finish","propose","""{"summary":"保留车次，已比较两条街。","refine":[$add]}""")
        },lookup={error("should not search")},review={null},editor=ItineraryReview())
        val result=engine.run(conversationBody(ASTRA,Conversation(),turn.question,null,null,null,resume=stopped))
        val ready=result.first.checkedReply(result.second,null).plan!!
        assertTrue(ready.days.single().items[1].notes!!.contains("先比较"))
        assertTrue(current.task!!.events.any{it.message.startsWith("继续复核已保留")})
        assertNotNull(current.task!!.firstEditableMs)
        val done=current.advance(PlanningSignal(PlanningStage.DRAFT,"完成",plan=ready,reviewing=false))
        assertFalse(done.task!!.reviewing)
    }
    @Test fun stalledEditorCannotDiscardAValidDayOrPublishARejectedChange()=runBlocking {
        var sent=0
        val engine=PlanningEngine(turn,null,TaskScope(),send={_,_,_->
            when(++sent){
                1->call("p1","propose",first)
                2,3->call("p$sent","propose","""{"summary":"错误建议","refine":[${add.replace("南巷","不存在的一站")}]}""")
                else->error("repeated an ineffective operation")
            }
        },lookup={error("unnecessary lookup")},review={null},editor=ItineraryReview())
        val result=engine.run(conversationBody(ASTRA,Conversation(),turn.question,null,null,null))
        val output=result.first.interpret(result.second,null)
        assertTrue("草案" in output.answer && "错误建议" !in output.answer)
        assertEquals("返程列车",output.plan!!.days.single().items.last().title)
        assertEquals("南巷",output.plan!!.days.single().items[1].title)
        assertNull(output.plan!!.days.single().items[1].notes)
    }

    @Test fun compatibilityTextCannotBypassReviewOrSpendAgainAfterTheSameRejection()=runBlocking{
        val hostile=plan.copy(days=listOf(day.copy(items=listOf(hall,alley,train.copy(gate=0)))))
        var count=0
        val events=mutableListOf<PlanningSignal>()
        val engine=PlanningEngine(turn,null,TaskScope(signal={events.add(it)}),send={_,phase,_->
            if(++count==1)call("initial","propose",first)
            else{
                assertEquals(EDITOR_STAGE,phase)
                assertTrue(count<=3)
                Answer("未经允许缩短进站时间\n@@PLAN\n"+Json.encodeToString(hostile),Meter())
            }
        },lookup={error("not required")},review={null},editor=ItineraryReview())
        val answer=engine.run(conversationBody(ASTRA,Conversation(),turn.question,null,null,null))
        val checked=answer.first.interpret(answer.second,null)
        assertEquals(3,count)
        assertTrue(events.any{"文字方案" in it.message})
        assertFalse("未经允许" in checked.answer)
        assertEquals(20,checked.plan!!.days.single().items.last().gate)
    }

    @Test fun completeTripWaitsForItsEditorsEvidenceWithoutSpeculativeReplanning()=runBlocking{
        var count=0
        var resolved=false
        val engine=PlanningEngine(turn,null,TaskScope(),send={_,_,_->
            when(++count){
                1->call("initial","propose",first)
                2->call("check","research",request)
                3->{
                    assertTrue(resolved)
                    call("end","propose","""{"summary":"已比较西巷与南巷，后者更顺路。","refine":[$add]}""")
                }
                else->error("unnecessary speculative request")
            }
        },lookup={kotlinx.coroutines.delay(20);resolved=true;proof},review={null},editor=ItineraryReview(),
            draftAfterMillis=1)
        val answer=engine.run(conversationBody(ASTRA,Conversation(),turn.question,null,null,null))
        assertEquals(3,count)
        assertTrue("西巷" in answer.first.interpret(answer.second,null).plan!!.days.single().items[1].notes.orEmpty())
    }
    @Test fun independentReviewReceivesTheCompletePlanAndReusesResearchWithoutReplayingTheAuthor()=runBlocking {
        val signals=mutableListOf<PlanningSignal>()
        val phases=mutableListOf<String>()
        var reads=0
        val body=conversationBody(ASTRA,Conversation(),turn.question,null,null,null)
        val planner=PlanningEngine(turn,null,TaskScope(signal={signals.add(it)}),send={packet,stage,_->
            phases.add(stage)
            when(phases.size){
                1->call("q0","research",request)
                2->call("p0","propose",first)
                3->{
                    assertEquals(EDITOR_STAGE,stage)
                    val text=packet.getValue("messages").toString()
                    assertTrue("西巷沿河" in text && "先看序厅" in text && "独立的旅行编辑" in text)
                    assertTrue(signals.any{it.plan?.days?.size==1})
                    assertFalse("原作者断言" in text)
                    assertFalse("tool_call_id" in text)
                    assertEquals(body.getValue("tools"),packet.getValue("tools"))
                    call("q1","research",request)
                }
                4->{
                    assertTrue("未再次检索" in packet.toString())
                    call("amend","publish_partial","""{"refine":[$add]}""")
                }
                5->{
                    assertTrue(signals.any{it.plan?.days?.singleOrNull()?.items?.get(1)?.notes?.contains("先比较")==true})
                    call("p1","propose","""{"summary":"比较了两条街，选近车站的南巷。","refine":[$action]}""")
                }
                else->error("unexpected repeat")
            }
        },lookup={reads++;proof},review={null},editor=ItineraryReview())
        val result=planner.run(body)
        val output=result.first.checkedReply(result.second,null)
        assertEquals(1,reads)
        assertEquals(listOf("对话","对话",EDITOR_STAGE,EDITOR_STAGE,EDITOR_STAGE),phases)
        assertEquals(3,output.plan!!.days.single().items.first().guidance.size)
        assertEquals("11:20",output.plan!!.days.single().items.last().startTime)
        assertTrue(signals.any{it.metrics?.repeated==1})
        assertTrue(output.answer.contains("比较了两条街"))
    }
}
