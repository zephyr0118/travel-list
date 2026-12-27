package com.example.tripexecutor

import com.example.tripexecutor.data.*
import com.example.tripexecutor.domain.*
import com.example.tripexecutor.provider.*
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*
import kotlinx.serialization.encodeToString
import org.junit.Assert.*
import org.junit.Test
import java.time.LocalDate

class PlannerResearchTest {
    private fun obj(s:String)=Json.parseToJsonElement(s).jsonObject
    private fun calls(id:String,args:String)=Answer("",Meter(),listOf(Invocation(id,"research",args)))
    @Test fun directionalTransferKeysKeepBothCitiesAndRejectPrivateEndpoints(){
        val query=PublicQuestion.parse(obj("""{"place":"北站东广场","city":"厦门市","to":"客运中心","toCity":"泉州","topic":"班次"}""")).forTravel(false)
        val pair=PublicQuestion.parse(obj("""{"place":"北站东广场 → 客运中心","city":"厦门","toCity":"泉州","topic":"班次","date":"日期待定"}"""),false).forTravel(false)
        assertEquals(query.cacheKey,pair.cacheKey)
        assertEquals("厦门 北站东广场 → 泉州 客运中心",query.subject)
        assertNotEquals(query.cacheKey,query.copy(toCity="福州").cacheKey)
        assertNotEquals(query.cacheKey,query.copy(place=query.to!!,to=query.place).cacheKey)
        assertNotEquals(query.cacheKey,query.copy(topic="交通入口").cacheKey)
        assertNotEquals(query.cacheKey,query.copy(date=LocalDate.of(2028,2,18)).cacheKey)
        listOf(
            """{"place":"北站东广场","to":"父母家","topic":"班次"}""" to LookupIssue.PRIVACY,
            """{"place":"北站东广场至我家","topic":"交通入口"}""" to LookupIssue.PRIVACY,
            """{"place":"北站东广场","to":"东路22号","topic":"交通入口"}""" to LookupIssue.PRIVACY,
            """{"place":"公共广场","topic":"展览","date":"明天"}""" to LookupIssue.DATE,
            """{"place":"公共广场","topic":"旅行"}""" to LookupIssue.TOPIC,
            """{"place":"公共广场","topic":"展览","to":"美术馆"}""" to LookupIssue.CONNECTION,
            """{"place":"公共广场","topic":"展览","file":"local"}""" to LookupIssue.FORMAT
        ).forEach{(raw,reason)->
            val failure=assertThrows(LookupRejected::class.java){PublicQuestion.parse(obj(raw))}
            assertEquals(reason,failure.issue)
            assertFalse(failure.message!!.contains("父母家"))
        }
    }

    @Test fun priorCitedTransferIsReturnedBeforeTheAgentSendsAnotherSearch()=runBlocking {
        var reads=0
        var sent=0
        val turn=Exchange("查沿途接驳",null,task=PlanningTask("test",null,"",1000L))
        val engine=PlanningEngine(turn,null,TaskScope(),send={packet,_,_->
            when(sent++){
                0->calls("s1","""{"place":"北站东广场至客运中心","city":"厦门市","topic":"班次"}""")
                1->calls("s2","""{"place":"北站东广场","to":"客运中心","city":"厦门","topic":"班次","date":"2028-02-17"}""")
                2->{
                    val content=packet.getValue("messages").jsonArray.last().jsonObject.str("content").orEmpty()
                    check("原有候车资料" in content && "未再次检索" in content)
                    Answer("以下是已取得的可用线路",Meter())
                }
                else->error("unnecessary round")
            }
        },lookup={
            reads++
            Observation("原有候车资料","取得候车资料",PlanningStage.SEARCH,block="原有候车资料")
        })
        val request=conversationBody(ASTRA,Conversation(),turn.question,null,null,null)
        val result=engine.run(request)
        assertEquals(1,reads)
        assertEquals(3,sent)
        assertEquals("以下是已取得的可用线路",result.second)
    }

    @Test fun continuousHotelAndExplicitPickupDoNotCreateFalseIntercityWarnings(){
        val hotel="江畔假日酒店"
        val drop=ParsedItem(hotel,ItemType.HOTEL,"11:00",durationMinutes=15,city="甲城",subtype="luggage_drop")
        val stay=drop.copy(subtype="check_in",startTime="16:00",notes="取寄存行李入住")
        val dinner=stay.copy(title="$hotel·中餐厅",type=ItemType.FOOD,startTime="17:45",subtype="restaurant",notes=null)
        val meal=drop.copy(type=ItemType.FOOD,subtype="snack",city="甲城县",startTime="07:00")
        val out=meal.copy(type=ItemType.HOTEL,subtype="check_out",startTime="07:30")
        val days=listOf(ParsedDay(1,city="甲城",items=listOf(drop,stay,dinner)),ParsedDay(2,city="乙城",items=listOf(meal,out)))
        val plan=StructuredItinerary(days=days).consistentCities()
        assertEquals("甲城",plan.days.last().items.first().city)
        assertEquals("乙城",plan.days.last().city)
        assertTrue(plan.checkSchedule().warnings.isEmpty())
        assertFalse(sameTown("甲城县","甲城市"))
        assertFalse(sameTown("中县","中"))
        val unknown=plan.copy(days=listOf(days.first().copy(items=listOf(drop,stay.copy(notes="入住")))))
        assertTrue(unknown.checkSchedule().warnings.any{"取回行李" in it})
        val external=dinner.copy(title="江畔假日酒店附近的餐厅")
        assertTrue(stay.needsRouteTo(external,"甲城","甲城"))
    }

    @Test fun onlyARealFootpathWithTimeAndNearbyEndpointsFillsADirectTransfer(){
        val a=ParsedItem("南湖公园",ItemType.SIGHTSEEING,"09:30",durationMinutes=60)
        val b=a.copy(title="沿江步道",startTime="10:55",gate=5,extraMinutes=5)
        val day=ParsedDay(1,city="柳州",items=listOf(a,b))
        val plan=StructuredItinerary(days=listOf(day)).checkSchedule()
        assertTrue(plan.warnings.single().endsWith(missingTravelSuffix))
        val leg=plan.walkingGaps().single()
        assertEquals(15,leg.available)
        val road=RouteResult(listOf(GeoPoint(24.4,109.2),GeoPoint(24.403,109.207)),12,815,true,"离线 OSM",
            startOffset=6,endOffset=4,stairs=true)
        val verified=plan.withWalks(mapOf(leg to road))
        assertEquals(12,verified.plan.days.first().items[1].approach)
        assertTrue(verified.plan.warnings.isEmpty())
        assertTrue(verified.details.single().let{"台阶" in it && "地标" in it})
        assertEquals(1,verified.filled)
        val tight=plan.withWalks(mapOf(leg to road.copy(durationMinutes=21)))
        assertEquals(1,tight.tight)
        assertNull(tight.plan.days.first().items[1].approach)
        assertTrue(tight.plan.warnings.any{"多 6 分钟" in it})
        listOf(road.copy(startOffset=120),road.copy(points=emptyList()),road.copy(source="非路网"),
            road.copy(points=listOf(road.points.first(),road.points.first())),
            road.copy(points=listOf(road.points.first(),GeoPoint(Double.NaN,0.0)))).forEach{
            assertSame(plan,plan.withWalks(mapOf(leg to it)).plan)
        }
        listOf(b.copy(city="桂林"),b.copy(type=ItemType.TRANSPORT),b.copy(approach=7),b.copy(startTime=null)).forEach{
            assertTrue(plan.copy(days=listOf(day.copy(items=listOf(a,it)))).walkingGaps().isEmpty())
        }
    }

    @Test fun activeWorkSurvivesOutOfOrderEventsAndClearsOnInterruption(){
        val start=PlanningTask("concurrent",null,"",1000L)
        fun reading(id:String,title:String)=PlanningSignal(PlanningStage.SEARCH,title,workId=id,workLabel=title)
        val both=start.advance(reading("a","查车站"),1010).advance(reading("b","查入口"),1030)
        val one=both.advance(PlanningSignal(PlanningStage.LOCAL,"已取得入口资料",workId="b"),1040)
        assertEquals(mapOf("a" to "查车站"),one.activeWork)
        val saved=Json.decodeFromString<PlanningTask>(Json.encodeToString(one))
        assertEquals(one,saved)
        val interrupted=Exchange("行程",null,task=saved).afterRestart(1080)
        assertTrue(interrupted.task!!.activeWork.isEmpty())
        assertEquals(PlanningState.INTERRUPTED,interrupted.task.state)
        assertTrue(one.advance(PlanningSignal(PlanningStage.SEARCH,"暂无班次",workId="a"),1050).activeWork.isEmpty())
        assertThrows(IllegalArgumentException::class.java){one.advance(reading("unsafe",""))}
    }

    @Test fun preserveStationSuffixAndDoNotDuplicateHeadersOrInternalLabels(){
        val station=Site("厦门北",GeoPoint(24.6,118.0),"n71",1,"station","集美区")
        assertEquals("厦门北站",namedByUser("20 点前到厦门北站","厦门",station))
        assertEquals("已匹配车站 · 集美区",station.placeDescription("厦门北站"))
        val place=PublicQuestion("三坊七巷","福州","交通入口",null)
        assertEquals("入口在东侧",place.withoutRepeatedSubject("福州三坊七巷：入口在东侧"))
        assertEquals("入口在东侧",place.withoutRepeatedSubject("三坊七巷: 入口在东侧"))
        assertEquals("入场时间：另核",place.withoutRepeatedSubject("入场时间：另核"))
    }

    @Test fun equivalentPublicNamesUseOneKeyOnlyWithReciprocalLocalEvidence(){
        val museum=Site("碑林博物馆",GeoPoint(24.6,118.0),"w31",1,"museum",aliases=listOf("古碑林","碑林西馆"))
        fun resolve(site:Site)=LocalResolution(site,listOf(site),PlaceIssue.READY)
        val q=PublicQuestion("古碑林","柳州","交通入口",null,"东站","另一城")
        val canonical=q.byKnownAliases{city,label->
            if(city=="柳州" && label in listOf(museum.name,"古碑林"))resolve(museum)
            else LocalResolution(null,emptyList(),PlaceIssue.NONE)
        }
        assertEquals(q.copy(place=museum.name).cacheKey,canonical.cacheKey)
        assertEquals("另一城",canonical.toCity)
        val reverseMissing=q.byKnownAliases{_,label->
            if(label=="古碑林")resolve(museum) else resolve(museum.copy(id="w42",name=label))
        }
        assertEquals(q,reverseMissing)
        val branch=q.copy(place="碑林西馆")
        assertEquals(branch,branch.byKnownAliases{_,_->resolve(museum)})
        val hotel=museum.copy(kind="hotel")
        assertEquals(q,q.byKnownAliases{_,_->resolve(hotel)})
        val gate=museum.copy(kind="entrance")
        assertEquals(q,q.byKnownAliases{_,_->resolve(gate)})
        val unrelated=q.copy(place="古城公园")
        assertEquals(unrelated,unrelated.byKnownAliases{_,_->resolve(museum)})
        // Some external feature catalogues classify the link road as the
        // named attraction and index its destination among the aliases.
        for(road in listOf("古碑林園區連接路","古碑林连接线","Beilin Access Road")){
            val candidate=museum.copy(name=road,aliases=listOf(q.place),kind="attraction")
            assertEquals(q,q.byKnownAliases{_,_->resolve(candidate)})
            assertFalse(candidate.distinctRoadAlias(road))
            assertTrue(candidate.distinctRoadAlias(q.place))
        }
    }

    @Test fun directionalGateEvidenceIsBoundToTheSiteAndNeverConfusesExitAndTicketOfficeWithEntry(){
        val site=Site("沿江公园",GeoPoint(24.6,118.0),"w31",1,"park")
        fun gate(id:Int,kind:String,name:String,dx:Double=0.0)=
            Site(name,GeoPoint(24.6+dx,118.0),"n$id",1,kind,parentName=site.name,parentId=site.id)
        val base=LocalResolution(site,listOf(site),PlaceIssue.READY,listOf(
            gate(2,"exit","西闸"),gate(3,"ticket","东亭"),gate(4,"visitor","服务厅"),gate(5,"shop","食杂店")))
        val noEntry=base.publicAccess(site.name)
        assertTrue("未找到入口" in noEntry.note && "出口 西闸" in noEntry.note &&
            "售票点 东亭" in noEntry.note && "游客中心 服务厅" in noEntry.note)
        assertFalse("食杂店" in noEntry.note)
        assertEquals(3,noEntry.links.size)
        val full=base.copy(entrances=base.entrances+listOf(
            gate(6,"entrance","检票闸",.001),gate(7,"entrance","检票闸",-.001))).publicAccess(site.name)
        assertTrue("入口 检票闸" in full.note && "主体北侧" in full.note && "主体南侧" in full.note)
        assertTrue(full.links.any{it.endsWith("/node/6")})
        assertFalse("未找到入口" in full.note)
        assertEquals(MapAccess(),base.copy(issue=PlaceIssue.MULTIPLE).publicAccess(site.name))
        assertEquals(MapAccess(),base.copy(chosen=null).publicAccess(site.name))
    }

    @Test fun webEntitlementFailuresStopFurtherRequestsButANetworkGapDoesNot(){
        listOf(401,402,403,404,429).forEach{code->
            val failure=assertThrows(GatewayFailure::class.java){checkCode(code)}
            assertEquals(true,failure.submitted)
            assertNotNull(failure.blockedSearchReason())
        }
        listOf(400,422,500,502).forEach{code->
            assertNull(assertThrows(GatewayFailure::class.java){checkCode(code)}.blockedSearchReason())
        }
        assertNull(GatewayFailure("等待超时",true,"timeout-response").blockedSearchReason())
    }

    @Test fun adjacentCitiesShareOnlyTheSearchEnvelopeAfterAPublicTransfer(){
        val a=PublicQuestion("滨河步道","甲城","取景",null)
        val b=PublicQuestion("大剧院","乙城","展览",null)
        val c=PublicQuestion("码头","丙城","交通入口",null)
        val first=PublicQuestion("公园站","甲城","班次",null,"河西站","乙城").cityPair()!!
        val second=PublicQuestion("河东站","乙城","班次",null,"高铁站","丙城").cityPair()!!
        assertEquals(listOf(listOf(a),listOf(b)),listOf(a,b).researchGroups())
        assertEquals(listOf(listOf(a,b),listOf(c)),listOf(a,b,c).researchGroups(setOf(first,second)))
        assertEquals(2,listOf(a,b.copy(place=a.place)).researchGroups(setOf(first)).size)
        assertEquals(2,listOf(a,b.copy(date=LocalDate.of(2029,5,1))).researchGroups(setOf(first)).size)
        val fact=Answer("[Q1] 建议东门入。\n[Q2] 另一处从北门入。",Meter(),sources=listOf("https://example.org/source"))
        assertTrue(fact.boundFacts(listOf(a)).isEmpty())
    }

    @Test fun partialCostDisplaysKnownUsageWithoutChargingCachedOrCancelledWorkAgain(){
        val measured=Receipt("s","t","研究","responses","low",512,status="ok",
            submitted=true,meter=Meter(100,20,40,3,120))
        val pending=measured.copy(meter=Meter(),status="timeout-response")
        val cancelled=pending.copy(status="cancelled")
        val group=listOf(measured,pending,cancelled,measured.copy(cache="HIT"),measured.copy(cache="COALESCED"))
        val sum=group.cost()
        assertEquals(120L,sum.knownTotal)
        assertEquals(2,sum.interrupted)
        assertEquals(2,sum.missingTotal)
        assertNull(sum.input)
        val text=group.breakdown().single()
        assertTrue("2 次用量未知" in text)
        assertTrue("输入 100" in text && "未缓存 60" in text && "输出 20" in text)
        assertTrue("中止 1" in text && "中断或结果未知 1" in text)
    }
}
