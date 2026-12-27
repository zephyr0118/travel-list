package com.example.tripexecutor

import com.example.tripexecutor.data.*
import com.example.tripexecutor.domain.*
import com.example.tripexecutor.provider.*
import kotlinx.coroutines.*
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test
import java.time.*

class AstraEvidenceTest {
    private val checked=ZonedDateTime.parse("2030-06-12T20:30:00+08:00")
    private val original=checked.toInstant().toEpochMilli()
    private val query=PublicQuestion("古桥陈列馆","柳州","展览",checked.toLocalDate().plusDays(2))
    private val links=listOf("https://example.org/exhibits")
    private fun signal(q:PublicQuestion,detail:String,recorded:Long=original):PlanningSignal{
        val fact=PublicFact(recorded,checked.toLocalDate().toString(),detail,links)
        return PlanningSignal(PlanningStage.SEARCH,"取得公开资料",artifactId=q.cacheKey,
            sourceBlock=fact.report(q),evidence=fact.links,factTime=recorded)
    }

    @Test fun originalCheckTimeSurvivesCacheHitsRestartAndCrossingMidnight(){
        val task=PlanningTask("fixture",null,"",original)
        val t=Exchange("出发前再确认",null,task=task)
            .advance(signal(query,"北厅有展陈"),original)
            .advance(signal(query.copy(topic="内部路线",date=null),"南门经长廊"),original+2000L)
            .advance(signal(query,"北厅有展陈"),original+3_600_000L)
        val recovered=Conversation(turns=listOf(t)).row(null).decode().turns.single().afterRestart(original+7_200_000L)
        fun prompt(at:ZonedDateTime,refresh:Boolean=false)=conversationBody(ASTRA,Conversation(),
            "继续安排",null,null,null,now=at,resume=recovered,refresh=refresh).toString()
        assertEquals(2,recovered.task!!.observedFacts.size)
        assertTrue("北厅有展陈" in prompt(checked.plusHours(3)))
        val tomorrow=prompt(checked.plusHours(4))
        // The same fact would normally live for 12 hours. It is now the day
        // before visiting so only a 2-hour-old exhibition report is usable.
        assertFalse("北厅有展陈" in tomorrow)
        assertTrue("南门经长廊" in tomorrow)
        assertTrue("北厅有展陈" in recovered.research)
        assertTrue("南门经长廊" in recovered.research)
        assertFalse("南门经长廊" in prompt(checked.plusDays(15)))
        assertFalse("南门经长廊" in prompt(checked.minusMinutes(1)))
        assertFalse("南门经长廊" in prompt(checked.plusMinutes(3),true))
        assertEquals(PlanningState.INTERRUPTED,recovered.task?.state)
    }

    @Test fun supersededAndUnverifiedSourcesCannotReviveAfterRecheck(){
        val task=PlanningTask("fixture",null,"",original)
        val t=Exchange("查展览",null,task=task)
            .advance(signal(query,"旧展陈在西区"),original)
            .advance(signal(query,"新展陈在东区",original+60_000L),original+60_000L)
            .advance(PlanningSignal(PlanningStage.SEARCH,"本机天气",sourceBlock="Open-Meteo 预报 · 暂时晴朗"),original+80_000L)
        val input=t.usableResearch(original+120_000L,checked.toLocalDate())
        assertTrue(input.single().content.contains("新展陈在东区"))
        assertFalse(input.single().content.contains("旧展陈在西区"))
        assertTrue(t.copy(task=null).usableResearch(original+120_000L,checked.toLocalDate()).isEmpty())
        assertTrue("暂时晴朗" in t.research)
        assertFalse(input.any{"暂时晴朗" in it.content})
    }

    @Test fun evenStableFactsWithoutOriginalEvidenceTimesRemainReadableOnly(){
        val stable=query.copy(topic="导览地图",date=null)
        val t=Exchange("继续",null,task=PlanningTask("fixture",null,"",original))
            .advance(signal(stable,"北门经长廊").copy(factTime=null),original)
        assertTrue("北门经长廊" in t.research)
        assertTrue(t.usableResearch(original+100L,checked.toLocalDate()).isEmpty())
    }

    @Test fun unresolvedResearchSurvivesExitAndLocalOnlyTurnsWithoutStoringQuestions(){
        val first=query.cacheKey
        val second=query.copy(place="沿江展馆").cacheKey
        val task=PlanningTask("fixture","t1","",original)
        val t=Exchange("继续安排",null,task=task).advance(PlanningSignal(PlanningStage.SEARCH,
            "正在核对公开资料",openPublic=setOf(first,second)),original)
        val row=Conversation(turns=listOf(t)).row("t1")
        val restored=row.decode().turns.single()
        assertFalse("古桥陈列馆" in row.toString())
        assertFalse("沿江展馆" in row.toString())
        val complete=restored.advance(PlanningSignal(PlanningStage.SEARCH,"已有第一项资料",
            closedPublic=first),original+1000L).afterRestart(original+2000L)
        val conversation=Conversation(turns=listOf(complete,Exchange("本地试算",null)))
        assertEquals(setOf(second),conversation.unresolvedPublic("t1"))
        assertTrue(conversation.unresolvedPublic(null).isEmpty())
        assertTrue(conversation.unresolvedPublic("t2").isEmpty())
        assertTrue(runCatching{task.advance(PlanningSignal(PlanningStage.SEARCH,"未发出",
            openPublic=setOf("不允许原始参数入库")))}.isFailure)
        assertEquals(setOf(second),complete.advance(PlanningSignal(PlanningStage.SEARCH,"过时回调",
            closedPublic=second)).task!!.unresolvedPublic)
    }

    @Test fun summariesAndDayAdviceNeverCutTheRestrictionOffACitation(){
        val content="步行导览沿江前行。".repeat(105)+"末段临时封闭，必须按现场指引原路折返。"
        val response=Answer(content,Meter(),sources=links)
        val answer=requireNotNull(PublicFact.verified(response))
        assertEquals(content,answer.digest)
        assertTrue(sequenceOf(content,"另一个主题").completeExcerpts(620,"。").endsWith("原路折返。"))
        assertEquals("短资料\n另一小段",sequenceOf("短资料",content,"短资料","另一小段").completeExcerpts(25,"\n"))
        val detail=Gap(0,0,ParsedItem(query.place),"柳州",null,null)
        val ref=answer.report(query.copy(topic="内部路线",date=null)).researchNotes()
        assertTrue(ref.forVisit(detail,null).endsWith("原路折返。"))
        assertNull(PublicFact.verified(response.copy(value=content.repeat(6))))
    }

    @Test fun distinctRouteAndExhibitMaterialSurviveALongAdmissionNoticeWithoutDuplicatingOtherSources(){
        val visit=Gap(0,0,ParsedItem(query.place),query.city,null,null)
        val date=query.date!!.toString()
        fun cited(topic:String,body:String,day:LocalDate?=null)=
            PublicFact(original,"2030-06-12",body,links).report(query.copy(topic=topic,date=day))
        val notice="分时预约按场次核验。".repeat(110)+"维修通道暂时封闭。"
        val line="从石牌楼入，经旧桥后原路折返。"
        val exhibit="桥梁模型对比不同年代的拱券。"
        val research=listOf(
            cited("内部路线","一般从旧桥东边进入。"),
            cited("开放预约",notice),
            cited("导览地图",line,query.date),
            cited("内部路线",line,query.date),
            cited("历史文化","常规背景资料。"),
            cited("展览",exhibit,query.date),
            cited("临时公告","另一日整馆闭馆。",query.date!!.plusDays(1))
        ).joinToString("\n").researchNotes()
        val material=research.forVisit(visit,date)
        assertTrue(notice in material && line in material && exhibit in material)
        assertEquals(material.indexOf(line),material.lastIndexOf(line))
        assertFalse("常规背景" in material || "一般从旧桥" in material || "另一日" in material)
    }

    @Test fun adjacentRideLabelsAreUsedOnlyForOrdinaryAuthenticatedGuidance()=runBlocking{
        val tour=ParsedItem("古桥陈列馆",startTime="09:10",durationMinutes=65,entranceNote="建议走北门")
        val day=ParsedDay(1,city="柳州",items=listOf(
            ParsedItem("沿江班车",ItemType.TRANSIT,dropoff="望江街站"),
            ParsedItem("非主线",ItemType.TRANSIT,dropoff="旧巷站",alternative=true),
            tour,
            ParsedItem("非主线",ItemType.TRANSIT,boarding="偏门站",alternative=true),
            ParsedItem("返程接驳",ItemType.TRANSPORT,boarding="白玉桥站")))
        val itinerary=StructuredItinerary(days=listOf(day),people=3)
        val gap=itinerary.gaps().single()
        val task=PlanningTask("ordinary",null,"",original)
        suspend fun prompt(t:PlanningTask,justDay:Int?=null):String{
            var sent=""
            completeVisits(Exchange("请增加导览",null,task=t,plan=itinerary),justDay,{},{},{_,request->
                sent=request
                """{"visits":[[1,[[0,"按导览牌找旧桥模型"],[50,"准备返程"]]]]}"""
            })
            return sent
        }
        val ordinary=prompt(task)
        assertTrue(listOf("望江街站","建议走北门","白玉桥站","同行共 3 人").all{it in ordinary})
        assertFalse("偏门站" in ordinary || "旧巷站" in ordinary)
        val privateDay=day.copy(items=day.items.dropLast(1)+day.items.last().copy(boarding="我家旁边"))
        assertFalse("我家旁边" in privateDay.guideApproach(gap,true))
        for(restricted in listOf(prompt(task,0),prompt(task.copy(protectedInput=true)),
            prompt(task.copy(privateNotes=true)),prompt(task.copy(editedRows=setOf("local"))))){
            assertFalse("望江街站" in restricted || "建议走北门" in restricted || "白玉桥站" in restricted)
        }
    }

    @Test fun cityAndBranchEvidenceCannotBeOverriddenByFreeFormPlaceHints(){
        val branch=query.copy(place="石刻博物馆西馆",city="甲城",topic="内部路线",date=null)
        val visit=Gap(0,0,ParsedItem(branch.place,placeHints=listOf("石刻博物馆","石刻博物馆东馆")),branch.city,null,null)
        fun report(q:PublicQuestion,text:String)=PublicFact(original,"2030-06-12",text,links).report(q)
        val notes=listOf(
            report(branch,"西侧廊道进"),
            report(branch.copy(city=null),"城市不明"),
            report(branch.copy(city="乙城"),"别处路线"),
            report(branch.copy(place="石刻博物馆"),"误配总馆"),
            report(branch.copy(place="石刻博物馆东馆"),"误配分馆")
        ).joinToString("\n").researchNotes()
        assertEquals("西侧廊道进",notes.forVisit(visit,null))
        val local=Site("石刻博物馆",GeoPoint(31.0,120.0),"w56",1,"museum","市区",
            aliases=listOf("Stone Carvings West Wing","石の博物館 本館","Stone Carvings Annexe"))
        for(variant in local.aliases){
            val q=branch.copy(place=variant)
            assertEquals(q,q.byKnownAliases{_,_->LocalResolution(local,listOf(local),PlaceIssue.READY)})
        }
    }

    @Test fun localMidnightExpiresAnApproachingExhibitionAfterRestartWithoutResettingOnAHit(){
        val clock=Clock.fixed(checked.toInstant(),ZoneOffset.UTC)
        val local=checked.zone
        val expiry=query.expiry(original,clock,local)
        assertEquals(checked.toLocalDate().plusDays(1).atStartOfDay(local).toInstant().toEpochMilli(),expiry)
        val event=signal(query,"展陈资料").copy(expiresAt=expiry)
        val initial=Exchange("时区示例",null,task=PlanningTask("fixed",null,"",original))
            .advance(event,original).advance(event,original+3_600_000L)
        val restored=Conversation(turns=listOf(initial)).row(null).decode().turns.single().afterRestart(expiry)
        assertTrue(restored.usableResearch(expiry-1,checked.toLocalDate()).isNotEmpty())
        assertTrue(restored.usableResearch(expiry,checked.toLocalDate()).isEmpty())
        assertTrue("展陈资料" in restored.research)
    }

    @Test fun replacedResponseCannotKeepProvisionalLinks(){
        fun finish(final:String,replacement:Boolean):Answer{
            val reader=ResponsesReader()
            reader.accept(buildJsonObject{
                put("type","response.output_text.delta");put("delta","西门开放")
            })
            reader.accept(buildJsonObject{
                put("type","response.output_text.annotation.added")
                put("annotation",buildJsonObject{
                    put("type","url_citation");put("url","https://example.org/old")
                    put("start_index",0);put("end_index",4)
                })
            })
            reader.accept(buildJsonObject{
                put("type","response.completed")
                put("response",buildJsonObject{
                    put("model",ASTRA);put("status","completed")
                    put("output",buildJsonArray{
                        add(buildJsonObject{
                            put("type","message")
                            put("content",buildJsonArray{
                                add(buildJsonObject{
                                    put("type","output_text");put("text",final)
                                    if(replacement)put("annotations",buildJsonArray{add(buildJsonObject{
                                        put("type","url_citation");put("url",links.single())
                                        put("start_index",0);put("end_index",4)
                                    })})
                                })
                            })
                        })
                    })
                })
            })
            return requireNotNull(reader.result)
        }
        val changed=finish("仅开放东门",false)
        assertTrue(changed.sources.isEmpty() && changed.citations.isEmpty())
        assertTrue(changed.boundFacts(listOf(query)).isEmpty())
        val replaced=finish("仅开放东门",true)
        assertEquals(links,replaced.sources)
        assertEquals(links,replaced.boundFacts(listOf(query)).values.single().links)
        assertEquals(listOf("https://example.org/old"),finish("西门开放",false).sources)
    }

    @Test fun timeLimitedCallsShareOneAttemptUntilExpiryAndNeverReplayUnknownBilling()=runBlocking {
        var now=original
        val time=object:Clock(){
            override fun getZone()=ZoneOffset.UTC
            override fun withZone(zone:ZoneId):Clock=this
            override fun instant():Instant=Instant.ofEpochMilli(now)
        }
        val task=TaskScope(clock=time)
        var calls=0
        suspend fun request(label:String)=task.once(label,60_000L){
            calls++
            yield()
            if(label=="interrupted")throw GatewayFailure("回复未完成",true,"stream")
            Answer("已取得资料",Meter())
        }
        coroutineScope{List(5){async{request("weather")}}.awaitAll()}
        assertEquals(1,calls)
        now+=59_999L
        request("weather")
        assertEquals(1,calls)
        now++
        request("weather")
        assertEquals(2,calls)
        repeat(2){
            val e=runCatching{request("interrupted")}.exceptionOrNull()
            assertTrue(e is GatewayFailure && e.submitted==true)
            now+=86_400_000L
        }
        assertEquals(3,calls)
    }

    @Test fun stationAdviceRetainsSoundRowsWhenAnotherRowIsSpuriousOrOnlyAnArrival(){
        val plan=ParsedDay(2,items=listOf(
            ParsedItem("古塔",startTime="09:00",durationMinutes=40),
            ParsedItem("碑亭",startTime="10:00",durationMinutes=40)))
        val rows=plan.addVisits("""{"visits":[[1,[[0,"**先看塔身**"],[34,"从塔旁的原路折返"]]],[2,[[0,"到达"]]],
            [96,[[0,"不属于本批的项目"],[16,"返回"]]]]}""",true)
        assertEquals(listOf("先看塔身","从塔旁的原路折返"),rows.items.first().guidance.map{it.action})
        assertTrue(rows.items.last().guidance.isEmpty())
        assertEquals("碑亭",StructuredItinerary(days=listOf(rows)).gaps().single().item.title)
        val repeated=plan.addVisits("""{"visits":[[1,[[0,"看塔"],[16,"看塔顶"]]],[1,[[0,"认路"],[10,"折返"]]],
            [2,[[0,"看石碑"],[32,"离开前留步"]]]]}""",true)
        assertTrue(repeated.items.first().guidance.isEmpty())
        assertEquals(2,repeated.items.last().guidance.size)
    }

    @Test fun retryingOneDayNeverSendsFreeNotesOrOtherDays()=runBlocking{
        fun day(i:Int,title:String)=ParsedDay(i,city="柳州",items=listOf(
            ParsedItem(title,startTime="09:00",durationMinutes=55,notes="这行是仅本机备注$i")))
        val itinerary=StructuredItinerary(days=listOf(day(1,"沿河步道"),day(2,"北岸碑林")),preferences="少走路")
        val task=PlanningTask("private",null,"",original)
        suspend fun collect(current:PlanningTask,only:Int?=null):List<String>{
            val sent=mutableListOf<String>()
            val turn=Exchange("详细一些",null,task=current,plan=itinerary)
            completeVisits(turn,only,{},{},{_,request->
                sent.add(request)
                """{"visits":[[1,[[0,"沿步道慢行"],[42,"找就近的出口折返"]]]]}"""
            })
            return sent
        }
        val only=collect(task,1).single()
        assertTrue(listOf("D2","北岸碑林","55分","少走路").all{it in only})
        assertFalse("沿河步道" in only || "仅本机备注" in only)
        listOf(task.copy(privateNotes=true),task.copy(protectedInput=true)).forEach{restricted->
            val sent=collect(restricted)
            assertEquals(2,sent.size)
            assertTrue(sent.none{"仅本机备注" in it})
        }
        val ordinary=collect(task)
        assertTrue(ordinary.size==2 && ordinary.all{"仅本机备注" in it})
        val saved=Conversation(turns=listOf(Exchange("",null,task=task.copy(privateNotes=true))))
        assertTrue(saved.row(null).decode().turns.single().task?.privateNotes==true)
    }

    @Test fun lowAgreementCompactsOnlyBlankRowsAndSendsNoTranscript(){
        val lines=(0..11).map{i->
            ScanLine("沿江片区散步，途中经过沿江步道和游客中心",.47f,20+i*80,60+i*80,22,890)
        }
        val conflicting=lines.mapIndexed{i,line->if(i<7)line else line.copy(text="识别有出入，未核对")}
        val result=reviewScan(1000,1000,lines,conflicting)
        assertEquals(7,result.agreed)
        assertTrue(result.text.isEmpty() && result.trusted.isEmpty())
        val markings=(lines.flatMap{it.top until it.bottom}+listOf(8,92,994)).toSet()
        val rows=visualBands(1000,1000,result){y,row->
            row.fill(if(y<120)0xff000000.toInt() else -1)
            if(y in markings)row[503]=0xff44aa11.toInt()
        }
        assertTrue(rows.sumOf{it.last-it.first+1}<1000)
        assertTrue(markings.all{y->rows.any{y in it}})
        val sparse=reviewScan(1000,1000,lines.take(2),conflicting.take(2))
        assertEquals(listOf(0 until 1000),visualBands(1000,1000,sparse){_,_->error("稀疏片段保持原图")})
    }

    @Test fun equalLowConfidenceReadingsNeverReplaceAnyImageInk(){
        val lines=(0..11).map{i->
            ScanLine("沿江片区散步，途中经过沿江步道和游客中心",.51f,20+i*80,65+i*80,25,892)
        }
        val another=lines.map{it.copy(top=it.top+3,bottom=it.bottom+3)}
        assertTrue(canCrossCheck(1000,1000,lines))
        val result=reviewScan(1000,1000,lines,another)
        assertEquals(lines.size,result.agreed)
        assertTrue(result.text.isNotBlank() && result.trusted.isEmpty())
        val rows=visualBands(1000,1000,result){y,values->
            values.fill(-1)
            for(line in lines)if(y in line.top until line.bottom)values[100]=0xff000000.toInt()
            if(y==956)values[406]=0xff000000.toInt()
        }
        assertTrue(rows.sumOf{it.last-it.first+1}<1000)
        for(line in lines){
            for(y in line.top until line.bottom)assertTrue(rows.any{y in it})
        }
        assertTrue(rows.any{956 in it})
        val wrong=another.mapIndexed{i,line->if(i==2)line.copy(text="完全不同的识别内容")else line}
        assertEquals(lines.size-1,corroborated(lines,wrong).size)
        assertTrue(corroborated(lines,another.map{it.copy(left=42,right=153)}).isEmpty())
        val sensitive=another.mapIndexed{i,line->if(i==4)line.copy(text="乘车人信息") else line}
        assertTrue(reviewScan(1000,1000,lines,sensitive).masks.any{360 in it})
    }

    @Test fun omittedRowsAndTrainTimesRemainVisibleEvenOnAConfidentPage(){
        val lines=(0..11).map{i->
            val text=if(i==2)"列车 13:43 发车" else "沿河畔散步，转过桥头后进入步行街区"
            ScanLine(text,.92f,20+i*80,65+i*80,25,892)
        }
        val decision=reviewScan(1000,1000,lines)
        assertFalse("13:43" in decision.text)
        assertTrue(decision.trusted.size<lines.size)
        val black=0xff000000.toInt()
        val rows=visualBands(1000,1000,decision){y,row->
            row.fill(-1)
            if(y==52 || y==195 || y==980)row[260]=black
            if(y==400)row[961]=0xffdd4422.toInt()
            if(y==794)row[430]=black
        }
        assertTrue(rows.none{52 in it})
        listOf(195,400,794,980).forEach{line->assertTrue(rows.any{line in it})}
    }
}
