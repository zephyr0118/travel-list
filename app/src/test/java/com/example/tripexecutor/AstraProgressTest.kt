package com.example.tripexecutor

import com.example.tripexecutor.data.*
import com.example.tripexecutor.domain.*
import com.example.tripexecutor.provider.*
import kotlinx.coroutines.*
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test
import java.io.IOException
import java.time.LocalDate

/** A deterministic transport exercises the production planner without a key. */
class AstraProgressTest {
    private fun start()=Exchange("两天慢游，保留返程",null,at=1000L,
        task=PlanningTask("task",null,"",1000L))
    private fun obj(s:String)=Json.parseToJsonElement(s).jsonObject
    private fun tool(id:String,name:String,args:String)=Invocation(id,name,args)
    private fun calls(vararg c:Invocation)=Answer("",Meter(),c.toList())
    private fun body()=conversationBody(ASTRA,Conversation(),start().question,null,null,null)
    private val d1="""{"dayIndex":1,"city":"柳州","items":[{"title":"龙潭公园","startTime":"09:00","durationMinutes":60,"visit":[[0,"沿湖边走"],[45,"向出口折返"]]}]}"""
    private val d2="""{"dayIndex":2,"city":"柳州","items":[{"title":"柳州博物馆","startTime":"10:00","durationMinutes":90}]}"""
    private fun plan(day:String)="""{"plan":{"days":[$day]}}"""

    @Test fun sequencedCheckpointsSurviveProcessLoss() {
        val task=requireNotNull(start().task)
        val request=PlanningSignal(PlanningStage.REQUEST,"已收到需求")
        val j=task.advance(request,1010L)
        assertSame(j,j.advance(request,1050L,expectedSeq=0L))
        assertSame(j,j.advance(request,1050L,expectedId="other"))
        val signal=PlanningSignal(PlanningStage.DRAFT,"候选路线",route=listOf("旧城","河岸"),artifactId="route")
        val partial=start().copy(task=j).advance(signal,1560L)
        val day=DraftAssembly(partial).publish(obj(plan(d1)))
        val turn=partial.advance(day,1940L).advance(PlanningSignal(PlanningStage.CONSULT,"等待后续资料"),1800L)
        val original=Conversation(turns=listOf(turn))
        val row=original.row(null)
        val reloaded=row.decode().turns.single()
        assertEquals(turn,reloaded)
        val resumed=reloaded.afterRestart(3150L)
        val journal=requireNotNull(resumed.task)
        assertEquals(PlanningState.INTERRUPTED,journal.state)
        assertEquals(10L,journal.firstFeedbackMs)
        assertEquals(560L,journal.firstResultMs)
        assertEquals(940L,journal.firstEditableMs)
        assertNull(journal.firstTextMs)
        assertNull(journal.verifiedMs)
        assertEquals(listOf(1L,2L,3L,4L,5L),journal.events.map{it.seq})
        assertTrue(journal.events.zipWithNext().all{it.first.at<=it.second.at})
        assertEquals(turn.plan,resumed.plan)
        assertSame(resumed,resumed.afterRestart())
        assertSame(resumed,resumed.advance(request))
        assertThrows(IllegalArgumentException::class.java){task.advance(request.copy(completed=4,total=3))}
        assertThrows(IllegalArgumentException::class.java){task.advance(request.copy(message="https://example.org"))}
    }

    @Test fun legacyAndCompressedNotesBothDecode(){
        val row=Conversation().row(null).copy(payload="""{"id":"prior","turns":[{"question":"旧草案","target":null,"at":123,"answer":"沿河走"}],"unknown":123}""")
        val old=row.decode()
        assertNull(old.turns.single().task)
        assertEquals(old,old.row(null).decode())
        val long=Conversation(turns=listOf(start().copy(answer="行程时刻 ".repeat(30000))))
        val packed=long.row(null)
        assertTrue(packed.payload.length<10000)
        assertEquals(long,packed.decode())
    }

    @Test fun incrementalDaysPreserveEarlierVisitsAndCanReplaceOneDay(){
        val assembly=DraftAssembly(start())
        val route=assembly.publish(obj("""{"route":["公园","博物馆"]}"""))
        assertNull(route.plan)
        val first=assembly.publish(obj(plan(d1)))
        assertEquals("09:45",first.plan!!.days.first().items.first().guidance.last().time)
        val next=assembly.publish(obj(plan(d2)))
        assertEquals(first.plan.days[0],next.plan!!.days[0])
        assertThrows(Exception::class.java){assembly.publish(obj(plan(d2)))}
        assertThrows(Exception::class.java){assembly.publish(obj(plan(d2.replace(":2,",":4,"))))}
        val recovered=DraftAssembly(start().advance(first).advance(next))
        val amended=recovered.final(obj("""{"summary":"只调整第二天","plan":{"days":[${d2.replace("10:00","11:15")}]}}"""))
        val result=start().checkedReply(amended,null).plan!!
        assertEquals(2,result.days.size)
        assertEquals("11:15",result.days[1].items[0].startTime)
        assertEquals(first.plan.days[0],result.days[0])
        assertThrows(Exception::class.java){assembly.publish(obj("""{"route":["https://example.org"]}"""))}
    }

    @Test fun toolOnlyTurnsExposeRealProgressAndKeepCallOrder()=runBlocking {
        val events=mutableListOf<PlanningSignal>()
        val task=TaskScope(signal={events.add(it)})
        var round=0
        val lookups=mutableListOf<String>()
        val firstGroupStarted=CompletableDeferred<Unit>()
        val nextGroupStarted=CompletableDeferred<Unit>()
        val engine=PlanningEngine(start(),null,task,send={packet,_,_->
            assertFalse("tool_choice" in packet)
            val history=packet.getValue("messages").jsonArray
            when(++round){
                1->calls(tool("s","publish_partial","""{"route":["湖岸","旧城"]}"""),
                    tool("a","places","""{"city":"柳州","place":"龙潭公园"}"""),
                    tool("b","places","""{"place":"柳州博物馆","city":"柳州"}"""))
                2->{
                    assertEquals(listOf("s","a","b"),history.takeLast(3).map{it.jsonObject.str("tool_call_id")})
                    assertEquals(listOf("b","a"),lookups)
                    calls(tool("d1","publish_partial",plan(d1)))
                }
                3,4,5,6->calls(tool("day$round","inspect","""{"day":$round}"""))
                7->calls(tool("d2","publish_partial",plan(d2)))
                8->calls(tool("end","propose","""{"summary":"保留返程余量"}"""))
                else->error("unexpected repeat")
            }
        },lookup={call->
            withTimeout(2000){
                when(call.id){
                    "a"->{firstGroupStarted.complete(Unit);nextGroupStarted.await()}
                    "b"->{firstGroupStarted.await();nextGroupStarted.complete(Unit)}
                }
            }
            lookups.add(call.id)
            Observation("可用资料","已检查",block="地点资料 ${call.id}",artifact="lookup")
        })
        val (meta,raw)=engine.run(body())
        assertEquals(8,round)
        assertEquals(0L,meta.first)
        assertEquals(2,meta.checkedReply(raw,null).plan!!.days.size)
        assertEquals("route",events.first{it.artifactId!=null}.artifactId)
        assertTrue(events.any{it.plan?.days?.size==1})
        assertTrue(events.any{it.plan?.days?.size==2})
        assertTrue(events.none{'{' in it.message || "tool_call" in it.message})
    }

    @Test fun incompleteArgumentGroupNeverDispatchesAndLostReplyKeepsDay()=runBlocking {
        var dispatched=0
        val invalid=PlanningEngine(start(),null,TaskScope(),send={_,_,_->
            calls(tool("ok","inspect","{}"),tool("broken","places","""{"place":"""))
        },lookup={dispatched++;Observation("x","y")})
        assertTrue(runCatching{invalid.run(body())}.isFailure)
        assertEquals(0,dispatched)
        var saved=start()
        var count=0
        val broken=PlanningEngine(start(),null,TaskScope(signal={saved=saved.advance(it)}),
            send={_,_,_->
                if(count++==0)calls(tool("day","publish_partial",plan(d1))) else throw IOException("stream lost")
            },lookup={error("unexpected")})
        assertTrue(runCatching{broken.run(body())}.exceptionOrNull() is IOException)
        assertEquals("龙潭公园",saved.afterRestart().plan!!.days.single().items.single().title)
    }

    @Test fun deduplicatesReorderedArgumentsWithoutSpinning()=runBlocking{
        var reads=0
        var sent=0
        val repeated=PlanningEngine(start(),null,TaskScope(),send={_,_,_->
            when(sent++){
                0->calls(tool("a","places","""{"city":"柳州","place":"龙潭公园"}"""))
                1->calls(tool("b","places","""{"place":"龙潭公园","city":"柳州"}"""))
                else->error("unbounded repeat")
            }
        },lookup={reads++;Observation("已有资料","已取得资料")})
        assertTrue(runCatching{repeated.run(body())}.exceptionOrNull() is GatewayFailure)
        assertEquals(1,reads)
        assertEquals(2,sent)
    }

    @Test fun singleDayRepairPreservesAcceptedDaysAndAdmissionLimits()=runBlocking{
        val bad=d2.replace(""""durationMinutes":90""",""""durationMinutes":90,"closingTime":"11:00"""")
        var round=0
        val engine=PlanningEngine(start(),null,TaskScope(),send={packet,_,_->
            if(round++==0)calls(tool("c","propose","""{"summary":"两天","plan":{"days":[$d1,$bad]}}"""))
            else {
                val error=packet.getValue("messages").jsonArray.last().jsonObject.str("content")!!
                check("闭馆" in error && "D2" in error)
                calls(tool("r","propose","""{"summary":"调整第二天","plan":{"days":[$d2]}}"""))
            }
        },lookup={error("unexpected")})
        val response=engine.run(body())
        val plan=response.first.checkedReply(response.second,null).plan!!
        assertEquals("龙潭公园",plan.days.first().items.single().title)
        assertEquals(2,plan.days.size)
        assertTrue(plan.warnings.isEmpty())
    }

    @Test fun transferWindowsAcrossMidnightAndMissingRoads(){
        val a=ParsedItem("公园",startTime="23:30",durationMinutes=30,city="河东")
        val b=ParsedItem("博物馆",startTime="00:20",durationMinutes=60,city="河西",extraMinutes=5)
        fun check(first:ParsedItem,second:ParsedItem)=StructuredItinerary(days=
            listOf(ParsedDay(1,items=listOf(first)),ParsedDay(2,items=listOf(second)))).checkSchedule()
        val failure=assertThrows(DraftConflict::class.java){check(a,b.copy(approach=12,gate=10))}
        assertTrue("缺 7 分钟" in failure.feedback)
        assertThrows(DraftConflict::class.java){check(a,b.copy(lastEntry="00:15"))}
        val warnings=check(a.copy(subtype="luggage_drop"),b.copy(locked=true)).warnings.joinToString()
        assertTrue("缺少实际路程" in warnings && "取回行李" in warnings && "跨城" in warnings)
        assertEquals(50,a.copy(durationMinutes=null,endTime="00:20").normalizedTimes().durationMinutes)
        assertEquals(0,check(a.copy(subtype="luggage_drop"),b.copy(city="河东",subtype="luggage_pickup")).warnings.size)
    }

    @Test fun failedDayDoesNotDiscardOtherDaysOrRepeatSuccessfulSuggestions()=runBlocking{
        val days=(1..3).map{i->ParsedDay(i,items=listOf(ParsedItem("沿河步道$i",startTime="10:00",durationMinutes=55)))}
        val turn=start().copy(plan=StructuredItinerary(days=days))
        val successful="""{"visits":[[1,[[0,"先沿河散步"],[42,"走回岔路口"]]]]}"""
        val requests=mutableListOf<String>()
        val signals=mutableListOf<PlanningSignal>()
        val result=completeVisits(turn,null,{signals.add(it)},{},{_,input->
            requests.add(input)
            if("D2" in input)throw IOException("lost")
            successful
        })
        assertEquals(3,requests.size)
        assertEquals(listOf(1),result.plan!!.gaps().map{it.day})
        assertTrue(signals.any{it.retryable && "第 2 天" in it.message})
        assertTrue(result.plan.warnings.single().startsWith("D2 "))
        val repaired=completeVisits(result,null,{},{},{_,input->
            requests.add(input)
            assertTrue("D2" in input)
            successful
        })
        assertEquals(4,requests.size)
        assertTrue(repaired.plan!!.gaps().isEmpty())
        assertTrue(repaired.plan.warnings.isEmpty())
        assertEquals(result.plan.days.last(),repaired.plan.days.last())
    }

    @Test fun cancellationStopsChildRequests()=runBlocking{
        val itinerary=StructuredItinerary(days=(1..3).map{ParsedDay(it,items=listOf(
            ParsedItem("沿河散步",startTime="09:00",durationMinutes=60)))})
        var n=0
        val entered=CompletableDeferred<Unit>()
        val stopped=CompletableDeferred<Unit>()
        val job=launch(start=CoroutineStart.UNDISPATCHED){
            completeVisits(start().copy(plan=itinerary),null,{},{},{_,_->
                n++
                entered.complete(Unit)
                try { awaitCancellation() } finally { stopped.complete(Unit) }
            })
        }
        // Route preparation may suspend before the first child starts.
        withTimeout(10000){ entered.await() }
        job.cancelAndJoin()
        assertEquals(1,n)
        assertTrue(stopped.isCompleted && job.isCancelled)
    }

    @Test fun publicResearchSeparatesCitiesBranchesAndCitedDynamicFacts(){
        val date=LocalDate.of(2027,2,2)
        val q=PublicQuestion("苏州博物馆西馆","苏州","开放预约",date)
        assertNotEquals(q.cacheKey,q.copy(place="苏州博物馆").cacheKey)
        assertNotEquals(q.cacheKey,q.copy(city="无锡").cacheKey)
        assertNotEquals(q.cacheKey,q.copy(date=date.plusDays(1)).cacheKey)
        assertTrue(q.ttl(date)<q.ttl(date.minusDays(12)))
        assertTrue(q.ttl(date)<q.copy(topic="历史文化").ttl(date))
        assertEquals(PublicQuestion("Musée A","Paris","展览",null).cacheKey,
            PublicQuestion("Musée  A","PARIS","展览",null).cacheKey)
        listOf("父母家","xx小区","同事家","康复路72号","电话13800138000","用户名 https://wrong.example","Apt 29").forEach{
            assertFalse(it,publicName(it))
        }
        listOf("http://example.org","https://u:p@example.org","https://127.0.0.1","https://example.org/?token=abc").forEach{
            assertNull(citationHost(it))
        }
        val noLink=Answer("答复",Meter())
        assertNull(PublicFact.verified(noLink))
        val cited=PublicFact.verified(noLink.copy(sources=listOf("https://example.org/page")),100L,date)!!
        assertTrue(cited.valid(q,200L,date))
        assertFalse(cited.valid(q,100L+q.ttl(date),date))
        assertFalse(cited.valid(q,1L,date))
    }

    @Test fun costsDoNotDoubleBillResponseReuseOrReasoning(){
        val r=Receipt("s","t","研究","responses","medium",100,cache="MISS",status="ok",meter=Meter(100,40,75,30,140))
        val rows=listOf(r,r.copy(cache="HIT"),r.copy(cache="COALESCED"))
        val cost=rows.cost()
        assertEquals(140L,cost.knownTotal)
        assertEquals(25L,cost.uncached)
        assertEquals(30L,cost.reasoning)
        assertEquals(300L,cost.bytes)
        assertEquals(1,cost.hits)
        assertEquals(1,cost.coalesced)
        val missing=(rows+r.copy(status="cancelled",meter=Meter(),retry=1)).cost()
        assertEquals(140L,missing.knownTotal)
        assertNull(missing.input)
        assertEquals(1,missing.missingTotal)
        assertEquals(1,missing.interrupted)
        assertTrue(missing.partial)
        assertEquals(1,missing.retries)
    }

    @Test fun confidentDenseTextIsLocalAndUncertainRegionsStayVisual(){
        val text="在河边散步，沿桥头步道到下一个景点"
        val lines=(0..11).map{i->ScanLine(text,.96f,20+80*i,66+80*i,20,900)}
        val dense=reviewScan(1000,1000,lines)
        assertTrue(dense.text.contains(text))
        assertTrue(dense.visualRanges.isEmpty())
        val uncertain=lines.mapIndexed{i,line->if(i==4)line.copy(confidence=.4f) else line}
        val mix=reviewScan(1000,1000,uncertain)
        assertTrue(mix.visualRanges.any{360 in it})
        assertTrue(mix.visualRanges.none{980 in it})
        val foreign=reviewScan(1000,1000,lines.map{it.copy(text="Please verify the visitor entrance")})
        assertEquals(listOf(0..999),foreign.visualRanges)
        val redacted=reviewScan(1000,1000,lines.mapIndexed{i,line->if(i==3)line.copy(text="旅客姓名 赵某") else line})
        assertFalse("赵某" in redacted.text)
        assertTrue(redacted.masks.any{275 in it})
        assertEquals(listOf(0..999),reviewScan(1000,1000,emptyList()).visualRanges)
    }

    @Test fun imageProofIsScopedToConsentAndValidatedImport(){
        val previous=start().copy(category="导入",state="待确认",
            plan=DraftAssembly(start()).publish(obj(plan(d1))).plan,
            task=start().task!!.advance(PlanningSignal(PlanningStage.END,"已完成",PlanningState.FINISHED)))
        val q=previous.question
        val signature=imageProof("s",q,true,true,listOf("abc","def"))
        val imported=previous.copy(imageProof=signature)
        val c=Conversation(id="s",turns=listOf(imported))
        assertEquals(imported,c.priorImport(signature))
        assertNull(c.priorImport(imageProof("s",q,true,false,listOf("abc","def"))))
        assertNull(c.priorImport(imageProof("s",q,false,true,listOf("abc","def"))))
        assertNull(c.priorImport(imageProof("s",q+"按天",true,true,listOf("abc","def"))))
        assertNull(c.priorImport(imageProof("other",q,true,true,listOf("abc","def"))))
        assertNull(c.copy(turns=listOf(imported.copy(state="已拒绝"))).priorImport(signature))
        val rejected=c.copy(turns=listOf(imported,imported.copy(at=imported.at+1,state="已拒绝")))
        assertNull(rejected.priorImport(signature))
        assertTrue(rejected.reusableProofs(q).isEmpty())
        assertEquals(setOf(signature),c.reusableProofs(q))
        assertTrue(c.reusableProofs(q+"附注").isEmpty())
    }

    @Test fun autoChangesRequireExplicitIntentVersionAndReversibility(){
        val trip=TripEntity("trip","城市周末",TripStatus.DRAFT,createdAt="a",updatedAt="a")
        val day=DayEntity("day","trip",1,sortOrder=1)
        val a=ItemEntity("a","trip","day",PoolState.SCHEDULED,ItemType.SIGHTSEEING,"沿江步道",
            sortOrder=1,startLocalTime="09:00",durationMinutes=30,createdAt="",updatedAt="")
        val b=a.copy(id="b",title="城墙",startLocalTime="10:00",approach=15,sortOrder=2)
        val book=Book(trip,listOf(day),listOf(a,b))
        val turn=Exchange("把步道延长到40分钟，直接改",null,base=book.versionTag(),applyRequested=true,
            patch=listOf(Op("stop","a",mapOf("durationMinutes" to "40"))))
        assertEquals(40,book.withChanges(requireNotNull(turn.reversibleChanges(book))).stop("a")?.durationMinutes)
        assertNull(turn.copy(base="stale").reversibleChanges(book))
        assertNull(turn.copy(applyRequested=false).reversibleChanges(book))
        assertNull(turn.copy(question="如果延长到40分钟").reversibleChanges(book))
        assertNull(turn.copy(question="能这样改吗？").reversibleChanges(book))
        assertNull(turn.copy(patch=listOf(Op("stop","a",delete=true))).reversibleChanges(book))
        assertNull(turn.copy(patch=listOf(Op("stop","a",mapOf("status" to "COMPLETED")))).reversibleChanges(book))
        for(immutable in listOf(a.copy(purchased=true),a.copy(status=ItemStatus.COMPLETED),
            a.copy(actualCostMinor=100L),a.copy(fixedLevel=FixedLevel.HARD))){
            val changed=book.copy(items=listOf(immutable,b))
            assertNull(turn.copy(base=changed.versionTag()).reversibleChanges(changed))
        }
        val uncertain=book.copy(items=listOf(a,b.copy(fixedLevel=FixedLevel.HARD,approach=null)))
        assertNull(turn.copy(base=uncertain.versionTag()).reversibleChanges(uncertain))
    }

    @Test fun batchUsesCitationsFromTheCorrectSectionOnly(){
        val asks=listOf(PublicQuestion("南湖公园","厦门","交通入口",null),PublicQuestion("火车站","厦门","寄存",null))
        val a="https://example.org/lake"
        val b="https://example.org/station"
        val sections=listOf("## **[Q1]** 沿南侧步道通行。 [来源]($a)\n","[Q2] **东广场** 有寄存柜。 [来源]($b)")
        val response=ResponsesReader()
        response.accept(buildJsonObject{
            put("model",ASTRA);put("status","completed")
            put("output",buildJsonArray{
                sections.forEachIndexed{i,body->
                    add(buildJsonObject{
                        put("type","message")
                        put("content",buildJsonArray{add(buildJsonObject{
                            put("type","output_text");put("text",body)
                            put("annotations",buildJsonArray{add(buildJsonObject{
                                put("type","url_citation");put("url",if(i==0)a else b)
                                put("start_index",body.indexOf("[来源]"));put("end_index",body.trimEnd().length)
                            })})
                        })})
                    })
                }
            })
        })
        val result=requireNotNull(response.result)
        val first=asks[0].cacheKey
        val second=asks[1].cacheKey
        val mapped=result.boundFacts(asks)
        assertEquals(listOf(a),mapped.getValue(first).links)
        assertEquals(listOf(b),mapped.getValue(second).links)
        assertEquals("沿南侧步道通行。",mapped.getValue(first).digest)
        assertEquals("东广场 有寄存柜。",mapped.getValue(second).digest)
        val text="[Q1] 仅一个地方。①\n[Q2] 另一个地方。"
        assertTrue(result.copy(value=text,citations=emptyList()).boundFacts(asks).isEmpty())
        val pos=text.indexOf('①')
        val one=result.copy(value=text,citations=listOf(CitationRange(a,pos,pos+1)))
        assertEquals(setOf(first),one.boundFacts(asks).keys)
        assertEquals(setOf(first),result.copy(sources=listOf(a),citations=emptyList()).boundFacts(asks).keys)
        assertTrue(one.copy(value=text+"\n[Q1] 重复标题").boundFacts(asks).isEmpty())
        assertTrue(one.copy(citations=listOf(CitationRange(b,pos,text.length))).boundFacts(asks).isEmpty())
    }

    @Test fun onlyRelatedPublicResearchIsCombinedAndNoInventedDatesAreCharged(){
        val date=LocalDate.of(2028,4,1)
        val museum=PublicQuestion("博物馆东馆","厦门","开放预约",date)
        val route=museum.copy(topic="交通入口")
        val later=museum.copy(date=date.plusDays(1))
        val remote=museum.copy(place="美术馆",city="南京",topic="寄存")
        val grouped=listOf(museum,route,museum,later,remote).researchGroups()
        assertEquals(listOf(listOf(museum,route),listOf(later),listOf(remote)),grouped)
        assertNull(museum.forTravel(false).date)
        assertNull(museum.copy(topic="内部路线").forTravel(true).date)
        assertEquals(date,museum.forTravel(true).date)
        assertTrue("无出行日期" in listOf(museum.forTravel(false)).researchPrompt())
        assertTrue("[Q2]" in listOf(museum,route).researchPrompt())
        val scoped=responsesBody(JsonArray(emptyList()),"low",true,true,searchContext="low")
        assertEquals("low",scoped.getValue("tools").jsonArray.single().jsonObject.str("search_context_size"))
        assertFalse(start().hasDates(null))
        assertTrue(start().copy(question="五一节想去海边").hasDates(null))
        val raw="摘要\n@@PLAN\n"+"""{"startDate":"2028-04-01","days":[$d1]}"""
        val undated=start().interpret(raw,null).plan!!
        assertNull(undated.startDate)
        assertNull(undated.days.single().date)
        assertTrue(undated.warnings.any{"未指定" in it})
        assertEquals(date.toString(),start().copy(question="4月1日出游").interpret(raw,null).plan!!.startDate)
        assertTrue("计划2028-04-01出发".hasTravelDates())
        val resumed=start().copy(question="第二天改坐公交",task=start().task!!.copy(dated=true))
        assertEquals(date.toString(),resumed.interpret(raw,null).plan!!.startDate)
    }

    @Test fun concurrentPublicLookupsReturnInCallOrderAndArchiveOnlyClosedGroups()=runBlocking {
        var round=0
        var batches=0
        val a=tool("a","research","""{"city":"厦门","place":"南湖公园","topic":"交通入口"}""")
        val b=tool("b","research","""{"place":"火车站","city":"厦门","topic":"寄存"}""")
        val engine=PlanningEngine(start(),null,TaskScope(),send={packet,_,_->
            val history=packet.getValue("messages").jsonArray
            when(round++){
                0->calls(a,tool("c","inspect","{}"),b,a.copy(id="dup"))
                1->{
                    val replies=history.takeLast(4).map{it.jsonObject}
                    assertEquals(listOf("a","c","b","dup"),replies.map{it.str("tool_call_id")})
                    assertTrue("入口甲" in replies[0].str("content").orEmpty())
                    assertTrue("寄存乙" in replies[2].str("content").orEmpty())
                    assertTrue("已处理同一请求" in replies.last().str("content").orEmpty())
                    calls(tool("d1","publish_partial",plan(d1)))
                }
                else->{
                    assertEquals("d1",history.last().jsonObject.str("tool_call_id"))
                    assertTrue("入口甲" in history.toString() && "寄存乙" in history.toString())
                    assertFalse(history.any{it.jsonObject.str("tool_call_id")=="a"})
                    calls(tool("ok","propose","""{"summary":"第一天安排好了"}"""))
                }
            }
        },lookup={c->assertEquals("inspect",c.name);Observation("可用资料","核对完毕")},
        researchBatch={calls,done->
            batches++
            assertEquals(listOf(a,b),calls)
            done(b,Observation("寄存乙"+"步行".repeat(950),"寄存乙"))
            done(a,Observation("入口甲","入口甲"))
        })
        engine.run(body())
        assertEquals(1,batches)
        assertEquals(3,round)
    }

    @Test fun localCandidateNeedsAnExplicitAndDistinctMention(){
        val q="厦门，先去南湖公园，之后去厦门北站"
        val park=Site("南湖公园",GeoPoint(24.5,118.1),"w1",1,"park")
        assertEquals("南湖公园",namedByUser(q,"厦门",park))
        assertEquals("厦门北站",namedByUser(q,"厦门",park.copy(name="厦门北站",kind="station")))
        assertNull(namedByUser(q,"厦门",park.copy(name="海滨公园")))
        assertNull(namedByUser("去博物馆西馆","厦门",park.copy(name="博物馆",kind="museum")))
        assertNull(namedByUser("去厦门博物馆西馆","厦门",park.copy(name="厦门博物馆",kind="museum")))
        val match=LocalMatch("厦门",park.name,"公园",park,4)
        assertEquals(1,listOf(match,match).uniqueMatches().size)
        val other=park.copy(id="n2",point=GeoPoint(25.2,118.2))
        assertTrue(listOf(match,match.copy(site=other)).uniqueMatches().isEmpty())
    }

    @Test fun unsentNetworkFailuresNeverBecomeUnknownCharges(){
        val issues=listOf(
            java.net.UnknownHostException("secret") to "dns",javax.net.ssl.SSLException("secret") to "tls",
            java.net.SocketTimeoutException("secret") to "timeout-connect",IOException("secret") to "connect")
        for((error,code) in issues){
            val issue=networkIssue(error,Transfer.CONNECTING)
            assertEquals(code,issue.code)
            assertFalse("secret" in issue.toString())
        }
        assertFalse(networkIssue(IOException("secret"),Transfer.RECEIVING).canRetry)
        assertEquals("stream",networkIssue(IOException(),Transfer.RECEIVING).code)
        val receipt=Receipt("s","t","研究","responses","low",120,submitted=false,status="dns")
        val cost=listOf(receipt).cost()
        assertEquals(0L,cost.knownTotal)
        assertEquals(0,cost.missingTotal)
        assertEquals(1,cost.unsent)
        assertEquals(1,listOf(receipt.copy(submitted=true,status="stream")).cost().missingTotal)
    }

    @Test fun streamedToolGroupsAreBoundedByPayloadAndNotByAnArbitraryCount(){
        val stream=StreamReader(ASTRA)
        val items=JsonArray((0..35).map{i->tool("id$i","inspect","""{"day":$i}""").chat()})
        stream.accept("""{"model":"$ASTRA","choices":[{"delta":{"tool_calls":$items}}]}""")
        assertTrue(stream.receivingCall)
        assertThrows(IllegalArgumentException::class.java){stream.calls}
        stream.accept("""{"choices":[{"delta":{},"finish_reason":"tool_calls"}]}""")
        stream.accept("data: [DONE]")
        assertEquals(36,stream.calls.size)
        assertEquals("",stream.complete())
    }

    @Test fun sourceRowsRemainAttachedAndUnsafeLinksNeverBecomeActions(){
        val notes=("开放预约 · 未定日期\n常规场次请查询主办方\n"+
            "https://example.org/visit\nhttps://example.org/visit\nhttps://example.org/visit?token=secret\n"+
            "[R3] checkSchedule · 进站时间已预留\nhttps://example.org/train").researchNotes()
        assertEquals(2,notes.size)
        assertEquals(listOf("https://example.org/visit"),notes.first().links)
        assertEquals(listOf("https://example.org/train"),notes.last().links)
        assertEquals("日程 · 进站时间已预留",notes.last().content)
        assertFalse("token=" in notes.toString())
        assertTrue("正文含 https://example.org/link".researchNotes().none{it.links.isNotEmpty()})
    }

    @Test fun boardingBufferAndLuggageDoNotCreateSpuriousWarningsOrPaidGaps(){
        val morning=ParsedItem("寄存行李",ItemType.ACTIVITY,startTime="09:00",durationMinutes=12,subtype="luggage_drop")
        val afternoon=morning.copy(title="取回行李",startTime="15:00",durationMinutes=10,subtype="luggage_pickup")
        val buffer=ParsedItem("进站候车",ItemType.BUFFER,startTime="15:30",durationMinutes=50)
        val departure=ParsedItem("返程",ItemType.TRANSPORT,startTime="16:20",durationMinutes=80,
            boarding="北站",dropoff="南站",subtype="rail")
        val day=ParsedDay(1,items=listOf(morning,afternoon,buffer,departure))
        val trip=StructuredItinerary(days=listOf(day))
        assertTrue(trip.gaps().isEmpty())
        val warnings=trip.checkSchedule().warnings.joinToString()
        assertFalse("尚未安排取回行李" in warnings || "安检时间" in warnings || "上下车" in warnings)
        val noBuffer=day.copy(items=listOf(morning,afternoon,departure))
        assertTrue(trip.copy(days=listOf(noBuffer)).checkSchedule().warnings.any{"安检时间" in it})
    }

    @Test fun stationDetailReceivesOnlyThatBranchAndTheApplicableDate()=runBlocking {
        val visit=ParsedItem("石刻博物馆",startTime="10:00",durationMinutes=65)
        val d=ParsedDay(1,city="柳州",date="2028-04-01",items=listOf(visit))
        val q=PublicQuestion(visit.title,"柳州","内部路线",null)
        fun report(which:PublicQuestion,detail:String)=PublicFact(123L,"2028-03-20",detail,listOf("https://example.org/info")).report(which)
        val references=listOf(
            report(q,"先看碑刻，再到廊道"),
            report(q.copy(city="宿迁"),"异城无关"),
            report(q.copy(place="石刻博物馆西馆"),"分馆无关"),
            report(q.copy(date=LocalDate.parse("2028-03-28"),topic="展览"),"过时展览")
        ).joinToString("\n")
        val trial=start().copy(plan=StructuredItinerary(days=listOf(d)),research=references)
        var sent=""
        completeVisits(trial,null,{},{},{_,request->
            sent=request
            """{"visits":[[1,[[0,"先看碑刻"],[54,"从廊道折返"]]]]}"""
        })
        assertTrue("先看碑刻，再到廊道" in sent)
        assertTrue(listOf("异城无关","分馆无关","过时展览","https://").none{it in sent})
    }
}
