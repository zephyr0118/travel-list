package com.example.tripexecutor

import com.example.tripexecutor.domain.str
import com.example.tripexecutor.provider.*
import kotlinx.coroutines.*
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

class AstraConcurrentTest {
    private fun task()=Exchange("按段安排沿江多日慢游",null,task=PlanningTask("concurrent",null,"",100L))
    private fun request()=conversationBody(ASTRA,Conversation(),task().question,null,null,null)
    private fun answer(vararg calls:Invocation)=Answer("",Meter(),calls.toList())
    private fun route()=Invocation("route","publish_partial","""{"route":["滨江公园","会展中心"]}""")
    private fun query(id:String="web")=Invocation(id,"research","""{"place":"滨江公园","city":"柳州","topic":"交通入口"}""")
    private fun day(i:Int)="""{"dayIndex":$i,"city":"柳州","items":[{"title":"江边慢游$i","startTime":"09:00","durationMinutes":45}]}"""
    private fun partial(i:Int)=Invocation("d$i","publish_partial","""{"plan":{"days":[${day(i)}]}}""")
    private fun end()=Invocation("end","propose","""{"summary":"保留沿江慢游方案"}""")
    private fun JsonObject.results()=getValue("messages").jsonArray.map{it.jsonObject}.filter{it.str("role")=="tool"}

    @Test fun coldRegionalIndexNeverDelaysTheFirstRequestOrCandidateRoute()=runBlocking {
        withTimeout(5000){
            val ready=CompletableDeferred<Boolean>()
            val waiting=CompletableDeferred<Unit>()
            val events=mutableListOf<PlanningSignal>()
            val scoped=TaskScope(regionalIndex=ready,signal={event->
                events.add(event)
                if(event.stage==PlanningStage.VALIDATE && "城市库" in event.message)waiting.complete(Unit)
            })
            var requests=0
            val planner=PlanningEngine(task(),null,scoped,send={_,_,_->
                when(++requests){
                    1->{assertFalse(ready.isCompleted);answer(route())}
                    2->{assertFalse(ready.isCompleted);answer(partial(1))}
                    3->{assertTrue(ready.isCompleted);answer(end())}
                    else->error("不能因索引等待重发请求")
                }
            },lookup={error("无需检索")})
            val job=async{planner.run(request())}
            waiting.await()
            assertTrue(events.any{it.route==listOf("滨江公园","会展中心")})
            assertFalse(events.any{it.plan!=null})
            assertFalse(events.any{"已发送" in it.message})
            assertEquals(2,requests)
            ready.complete(true)
            assertTrue("@@PLAN" in job.await().second)
            assertEquals(1,events.count{"城市库" in it.message})
            assertEquals(3,requests)
        }
    }

    @Test fun textCanFinishWithoutAnIndexAndARejectedIndexIsReportedJustOnce()=runBlocking {
        withTimeout(5000){
            val ready=CompletableDeferred<Boolean>()
            val events=mutableListOf<PlanningSignal>()
            val scoped=TaskScope(regionalIndex=ready,signal={event->events.add(event)})
            val result=PlanningEngine(task(),null,scoped,send={_,_,_->Answer("建议先确认同行人数",Meter())},
                lookup={error("无需检索")}).run(request())
            assertEquals("建议先确认同行人数",result.second)
            assertFalse(ready.isCompleted)
            ready.complete(false)
            scoped.awaitRegions()
            scoped.awaitRegions()
            assertEquals(1,events.count{"城市库暂不可用" in it.message && it.retryable})
        }
    }

    @Test fun historySavingsAreSerializedUtf8BytesWithTheOriginalPrefixPreserved(){
        val original=JsonArray(listOf(message("system","规则"),message("user","保留这段提问")))
        val full=JsonArray(original+message("assistant","车站入口和检票口的说明。".repeat(32))+
            message("tool","有换行与引号\n\"东门\"。".repeat(16)))
        var savings=0
        val shortened=closedHistory(original,full,"路线摘要 🛤"){savings=it}
        assertTrue(savings>384)
        assertEquals(full.toString().encodeToByteArray().size-shortened.toString().encodeToByteArray().size,savings)
        assertEquals(original,JsonArray(shortened.take(original.size)))
        val wrongPrefix=JsonArray(listOf(message("system","其他指令")))
        assertSame(full,closedHistory(wrongPrefix,full,"摘要"){error("different prefix")})
        assertSame(full,closedHistory(original,full,""){error("missing summary")})
        assertSame(shortened,closedHistory(original,shortened,"路线摘要"){error("no gain")})
    }

    @Test fun concurrentBatchesOnlyPayForTheirNewQuestionsAndKeepOwnCompletionIds()=runBlocking {
        withTimeout(5000){
            val pool=SharedResearch(java.time.Clock.systemUTC())
            val park=PublicQuestion("沿江公园","柳州","交通入口",null)
            val street=park.copy(place="沿江古街")
            val museum=park.copy(place="沿江博物馆")
            val began=CompletableDeferred<Unit>()
            val finish=CompletableDeferred<Unit>()
            val first=mutableMapOf<PublicQuestion,Observation>()
            val next=mutableMapOf<PublicQuestion,Observation>()
            val a=launch{
                pool.lookup(listOf(park,street),{q,r->first[q]=r}){requested,done->
                    assertEquals(listOf(park,street),requested)
                    began.complete(Unit)
                    finish.await()
                    done(park,Observation("公园南门","入口",PlanningStage.SEARCH,finishes="taskA"))
                    done(street,Observation("未获完整回复","中断",PlanningStage.SEARCH,false,retryable=true))
                }
            }
            began.await()
            val b=launch{
                pool.lookup(listOf(street,museum,park),{q,r->next[q]=r}){requested,done->
                    assertEquals(listOf(museum),requested)
                    done(museum,Observation("展馆西侧","入口",PlanningStage.SEARCH,finishes="taskB"))
                    finish.complete(Unit)
                }
            }
            joinAll(a,b)
            assertEquals(2,first.size)
            assertEquals(3,next.size)
            assertEquals("taskA",first.getValue(park).finishes)
            assertEquals("taskB",next.getValue(museum).finishes)
            assertNull(next.getValue(park).finishes)
            assertEquals("公园南门",next.getValue(park).result)
            assertEquals(1,next.getValue(park).metrics?.repeated)
            assertFalse(next.getValue(street).useful)
            pool.lookup(listOf(street),{_,r->assertFalse(r.useful)}){_,_->error("不得重发结果未知的请求")}
        }
    }

    @Test fun offlinePlanningWaitsForConfirmationWithoutStartingTheSearchAgain()=runBlocking{
        withTimeout(5000){
            val release=CompletableDeferred<Unit>()
            val waiting=CompletableDeferred<Unit>()
            val confirmed=CompletableDeferred<Unit>()
            var requests=0
            var lookups=0
            var saved=task()
            val scope=TaskScope(signal={saved=saved.advance(it)},reconnect={
                waiting.complete(Unit)
                confirmed.await()
            })
            val planner=PlanningEngine(task(),null,scope,send={body,_,_->
                when(++requests){
                    1->answer(partial(1),query())
                    2->throw GatewayFailure("离线",false,"offline")
                    3->{
                        assertTrue(confirmed.isCompleted && "pending" in body.results().toString())
                        release.complete(Unit)
                        answer(partial(2))
                    }
                    4->{
                        assertTrue("核对完成" in body.results().toString())
                        answer(end())
                    }
                    else->error("unexpected repeat")
                }
            },lookup={
                lookups++
                release.await()
                Observation("核对完成","已核对",PlanningStage.SEARCH,block="核对完成")
            },draftAfterMillis=10L)
            val result=async{planner.run(request())}
            waiting.await()
            assertEquals(2,requests)
            assertEquals(1,saved.plan!!.days.size)
            assertTrue("离线" in saved.task!!.events.last().message)
            confirmed.complete(Unit)
            val (meta,raw)=result.await()
            assertEquals(2,meta.checkedReply(raw,null).plan!!.days.size)
            assertEquals(1,lookups)
            assertEquals(4,requests)
        }
    }

    @Test fun anOlderResultArrivingFirstKeepsItsEvidenceButCannotRetryUnattended()=runBlocking{
        withTimeout(5000){
            val waiting=CompletableDeferred<Unit>()
            val closed=CompletableDeferred<Unit>()
            var requests=0
            var saved=task()
            val scope=TaskScope(signal={saved=saved.advance(it)},reconnect={
                waiting.complete(Unit)
                try{awaitCancellation()}finally{closed.complete(Unit)}
            })
            val planner=PlanningEngine(task(),null,scope,send={_,_,_->
                when(++requests){
                    1->answer(partial(1),query())
                    2->throw GatewayFailure("离线",false,"offline")
                    else->error("unattended resubmission")
                }
            },lookup={
                waiting.await()
                Observation("原检索结果","核对完成",PlanningStage.SEARCH,block="原检索结果")
            },draftAfterMillis=10L)
            val lost=runCatching{planner.run(request())}.exceptionOrNull() as GatewayFailure
            assertEquals(false,lost.submitted)
            assertTrue(closed.isCompleted)
            assertEquals(2,requests)
            assertEquals(1,saved.plan!!.days.size)
            assertEquals("原检索结果",saved.research)
        }
    }

    @Test fun loadingSeveralMapIndexesNeverBlocksTheFirstPlannerRequestOrDuplicatesItsFacts()=runBlocking{
        withTimeout(5000){
            val requested=CompletableDeferred<Unit>()
            val mapped=CompletableDeferred<Unit>()
            val signals=mutableListOf<PlanningSignal>()
            var sent=0
            val planner=PlanningEngine(task(),null,TaskScope(signal={
                signals.add(it)
                if(it.artifactId=="atlas")mapped.complete(Unit)
            }),send={body,_,_->
                val copies=Regex("两岸展馆").findAll(body.toString()).count()
                when(++sent){
                    1->{
                        assertEquals(0,copies)
                        requested.complete(Unit)
                        mapped.await()
                        answer(partial(1))
                    }
                    2->{assertEquals(1,copies);answer(partial(2))}
                    3->{assertEquals(1,copies);answer(end())}
                    else->error("planner sent again just to report local progress")
                }
            },lookup={error("unused")},matchLocal={
                requested.await()
                val site=Site("两岸展馆",GeoPoint(24.4,109.2),"fixture",1,"museum")
                listOf(LocalMatch("柳州",site.name,"北岸",site,0))
            })
            val (result,raw)=planner.run(request())
            assertEquals(2,result.checkedReply(raw,null).plan!!.days.size)
            assertEquals(1,signals.count{it.artifactId=="atlas"})
            val local=signals.single{it.artifactId=="atlas"}
            assertTrue("北岸" in local.message && "24.4" !in local.sourceBlock.orEmpty())
        }
    }

    @Test fun aLateMapResultCannotOverwriteAFinishedTask()=runBlocking{
        withTimeout(5000){
            val began=CompletableDeferred<Unit>()
            val ended=CompletableDeferred<Unit>()
            val planner=PlanningEngine(task(),null,TaskScope(),send={_,_,_->
                began.await()
                Answer("先列出核实办法。",Meter())
            },lookup={error("unused")},matchLocal={
                began.complete(Unit)
                try{awaitCancellation()}finally{ended.complete(Unit)}
            })
            assertEquals("先列出核实办法。",planner.run(request()).second)
            assertTrue(ended.isCompleted)
        }
    }

    @Test fun originalSearchRunsOnceAndRejoinsItsOwnSlotAfterDraft()=runBlocking {
        withTimeout(5000){
            val began=CompletableDeferred<Unit>()
            val draft=CompletableDeferred<Unit>()
            val events=mutableListOf<PlanningSignal>()
            var started=0
            var prompts=0
            val job=TaskScope(signal={
                events.add(it)
                if(it.plan?.days?.size==1)draft.complete(Unit)
            })
            val planner=PlanningEngine(task(),null,job,send={packet,_,_->
                when(prompts++){
                    0->answer(route(),query())
                    1->{
                        began.await()
                        assertFalse(draft.isCompleted)
                        val pending=packet.results().single{it.str("tool_call_id")=="web"}
                        assertTrue("pending" in pending.str("content").orEmpty())
                        answer(partial(1),query("alias"))
                    }
                    2->{
                        val receipts=packet.results()
                        assertEquals(listOf("route","web","d1","alias"),receipts.map{it.str("tool_call_id")})
                        assertEquals(1,receipts.count{"东门开放" in it.str("content").orEmpty()})
                        assertTrue("东门开放" in receipts[1].str("content").orEmpty())
                        assertFalse("pending" in receipts.toString())
                        answer(partial(2))
                    }
                    3->answer(end())
                    else->error("unexpected duplicate")
                }
            },lookup={error("must be grouped")},researchBatch={calls,emit->
                started++
                began.complete(Unit)
                draft.await()
                emit(calls.single(),Observation("东门开放","已核对",PlanningStage.SEARCH,
                    block="东门开放",artifact="reference"))
            },draftAfterMillis=10L)
            val (turn,raw)=planner.run(request())
            assertEquals(1,started)
            assertEquals("东门开放",turn.research)
            assertEquals(2,turn.checkedReply(raw,null).plan!!.days.size)
            assertTrue(events.indexOfFirst{it.plan!=null}<events.indexOfFirst{it.artifactId=="reference"})
        }
    }

    @Test fun provisionalFinalRequiresReconciliationAndCancellationReleasesReaders()=runBlocking {
        withTimeout(5000){
            val draft=CompletableDeferred<Unit>()
            val ended=CompletableDeferred<Unit>()
            var count=0
            val planner=PlanningEngine(task(),null,TaskScope(signal={if(it.plan!=null)draft.complete(Unit)}),
                send={packet,_,_->
                    when(count++){
                        0->answer(route(),query())
                        1->answer(Invocation("early","propose","""{"summary":"先排靠江的位置","plan":{"days":[${day(1)}]}}"""))
                        2->{
                            assertTrue(ended.isCompleted)
                            assertTrue("东门临时关闭" in packet.results().toString())
                            answer(end())
                        }
                        else->error("duplicate")
                    }
                },lookup={
                    draft.await()
                    ended.complete(Unit)
                    Observation("东门临时关闭","公告已返回",PlanningStage.SEARCH)
                },draftAfterMillis=10L)
            planner.run(request())
            assertEquals(3,count)
            val reading=CompletableDeferred<Unit>()
            val cancelled=CompletableDeferred<Unit>()
            val second=PlanningEngine(task(),null,TaskScope(),send={_,_,_->
                if(!reading.isCompleted)answer(route(),query()) else awaitCancellation()
            },lookup={
                reading.complete(Unit)
                try{awaitCancellation()}finally{cancelled.complete(Unit)}
            },draftAfterMillis=10L)
            val child=launch{second.run(request())}
            reading.await()
            child.cancelAndJoin()
            assertTrue(cancelled.isCompleted)
        }
    }

    @Test fun aDisconnectKeepsEveryValidatedDayAndDoesNotReplay()=runBlocking {
        for(retained in listOf(1,3,6)){
            var saved=task()
            var calls=0
            val planner=PlanningEngine(saved,null,TaskScope(signal={saved=saved.advance(it)}),send={_,_,_->
                if(++calls<=retained)answer(partial(calls))
                else throw GatewayFailure("断流",true,"stream")
            },lookup={error("unexpected tool")})
            val problem=runCatching{planner.run(request())}.exceptionOrNull()
            assertEquals("stream",(problem as GatewayFailure).statusCode)
            assertEquals(retained+1,calls)
            val resume=saved.afterRestart()
            assertEquals(PlanningState.INTERRUPTED,resume.task!!.state)
            assertEquals((1..retained).toList(),resume.plan!!.days.map{it.dayIndex})
            val body=conversationBody(ASTRA,Conversation(),resume.question,null,null,null,resume=resume)
            assertTrue("江边慢游$retained" in body.toString())
            val assembly=DraftAssembly(resume)
            val resumed=assembly.publish(Json.parseToJsonElement(partial(retained+1).args).jsonObject)
            assertEquals(retained+1,resumed.plan!!.days.size)
        }
    }

    @Test fun keepOnlyAContiguousFullyValidatedPrefixOfABrokenBatch()=runBlocking{
        val first=day(1)
        val second=day(2)
        val invalid=day(3).replace("45","-2")
        val batch="""{"plan":{"days":[$first,$second,$invalid,${day(4)}]}}"""
        var saved=task()
        var sends=0
        val planner=PlanningEngine(saved,null,TaskScope(signal={saved=saved.advance(it)}),send={packet,_,_->
            when(sends++){
                0->answer(Invocation("multi","publish_partial",batch))
                1->{
                    assertEquals(2,saved.plan!!.days.size)
                    assertTrue("保留前 2 天" in packet.results().toString())
                    throw GatewayFailure("断流",true,"stream")
                }
                else->error("retried")
            }
        },lookup={error("unexpected")})
        assertTrue(runCatching{planner.run(request())}.exceptionOrNull() is GatewayFailure)
        assertEquals(2,saved.afterRestart().plan!!.days.size)
        assertFalse(saved.task!!.events.any{"-2" in it.message})
        val other=DraftAssembly(saved)
        assertNull(other.keepValidPrefix(Json.parseToJsonElement(batch).jsonObject))
        val badFirst="""{"plan":{"days":[$invalid,${day(4)}]}}"""
        assertNull(other.keepValidPrefix(Json.parseToJsonElement(badFirst).jsonObject))
        assertEquals(2,other.current!!.days.size)
    }

    @Test fun hardTimeConflictKeepsLaterDatesOnlyUntilACompleteRepairIsValidated(){
        val overlap=day(2).replace("45}","""45},{"title":"抵达下一站","startTime":"09:35","durationMinutes":20}""")
        val broken="""{"plan":{"days":[${day(1)},$overlap,${day(3)}]}}"""
        val args=Json.parseToJsonElement(broken).jsonObject
        val assembly=DraftAssembly(task())
        assertThrows(DraftConflict::class.java){assembly.publish(args)}
        assembly.retainForRepair()
        assertEquals(1,assembly.keepValidPrefix(args)!!.plan!!.days.size)
        assertEquals(1,assembly.current!!.days.size)
        val repaired=assembly.publish(Json.parseToJsonElement(partial(2).args).jsonObject)
        assertEquals(listOf(1,2,3),repaired.plan!!.days.map{it.dayIndex})
    }
}
