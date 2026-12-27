package com.example.tripexecutor

import android.content.Context
import android.content.ContextWrapper
import android.os.Build
import androidx.test.platform.app.InstrumentationRegistry
import com.example.tripexecutor.domain.str
import com.example.tripexecutor.provider.*
import kotlinx.coroutines.*
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Assume
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.net.URL
import java.security.cert.Certificate
import java.time.*
import java.util.concurrent.CopyOnWriteArrayList
import javax.net.ssl.HttpsURLConnection

/** Synthetic HTTPS exchange backed only by byte arrays. Never calls
 * URL.openConnection, DNS, external services or a secret provider. */
internal data class MemoryRequest(
    val endpoint:String,val session:String?,val refresh:Boolean,val bytes:Int,val body:JsonObject
)
internal data class MemoryResponse(
    val stream:String="",val cache:String="MISS",val status:Int=200,val mime:String="text/event-stream"
)
internal class MemoryGateway(private val reply:(MemoryRequest)->MemoryResponse):GatewayReplay {
    val calls=CopyOnWriteArrayList<MemoryRequest>()
    override fun open(target:URL):HttpsURLConnection=object:HttpsURLConnection(target){
        private val body=ByteArrayOutputStream()
        private val response by lazy{
            check(requestMethod=="POST" && !instanceFollowRedirects)
            check(getRequestProperty("Authorization")==null)
            val data=Json.parseToJsonElement(body.toByteArray().decodeToString()).jsonObject
            check(data.str("model")==ASTRA)
            val request=MemoryRequest(target.path.substringAfterLast("/v1/"),
                getRequestProperty("session-id"),getRequestProperty("Cache-Control")=="no-cache",body.size(),data)
            calls.add(request)
            reply(request)
        }
        override fun connect()=Unit
        override fun disconnect()=Unit
        override fun usingProxy()=false
        override fun getCipherSuite()="in-memory"
        override fun getLocalCertificates():Array<Certificate>?=null
        override fun getServerCertificates():Array<Certificate> = emptyArray()
        override fun getOutputStream()=body
        override fun getResponseCode()=response.status
        override fun getHeaderField(name:String?)=if(name=="X-Along-Cache")response.cache else null
        override fun getContentType()=response.mime
        override fun getInputStream()=ByteArrayInputStream(response.stream.encodeToByteArray())
    }
}

private val artificialUsage=Json.parseToJsonElement("""{"input_tokens":120,"output_tokens":20,"total_tokens":140,"input_tokens_details":{"cached_tokens":50},"output_tokens_details":{"reasoning_tokens":4}}""")

internal fun chatStream(vararg calls:Invocation,content:String="",cache:String="MISS"):MemoryResponse{
    val delta=buildJsonObject{
        if(calls.isNotEmpty())put("tool_calls",JsonArray(calls.map{it.chat()}))
        if(content.isNotEmpty())put("content",content)
    }
    val event=buildJsonObject{
        put("model",ASTRA)
        put("usage",artificialUsage)
        put("choices",buildJsonArray{add(buildJsonObject{
            put("index",0);put("delta",delta)
            put("finish_reason",if(calls.isEmpty())"stop" else "tool_calls")
        })})
    }
    return MemoryResponse("data: $event\n\ndata: [DONE]\n\n",cache)
}
internal fun brokenChat()=MemoryResponse(
    "data: "+"""{"model":"$ASTRA","choices":[{"delta":{"tool_calls":[{"index":0,"id":"unfinished","type":"function","function":{"name":"publish_partial","arguments":"{"}}]}}]}"""+"\n\n"
)

private fun factStream(text:String,cache:String="MISS"):MemoryResponse {
    val claim=buildJsonObject{
        put("type","output_text");put("text",text)
        put("annotations",buildJsonArray{add(buildJsonObject{
            put("type","url_citation");put("url","https://example.org/offline")
            put("start_index",0);put("end_index",text.length)
        })})
    }
    val complete=buildJsonObject{
        put("type","response.completed")
        put("response",buildJsonObject{
            put("model",ASTRA);put("status","completed");put("usage",artificialUsage)
            put("output",buildJsonArray{add(buildJsonObject{
                put("type","message");put("content",buildJsonArray{add(claim)})
            })})
        })
    }
    val begin="""{"type":"response.web_search_call.in_progress"}"""
    val partial=buildJsonObject{put("type","response.output_text.delta");put("delta",text)}
    return MemoryResponse("data: $begin\n\ndata: $partial\n\ndata: $complete\n\n",cache)
}

private class SyntheticTime(var now:Instant=Instant.parse("2030-05-02T01:00:00Z"),private val zoneId:ZoneId=ZoneOffset.UTC):Clock(){
    override fun getZone()=zoneId
    override fun withZone(zone:ZoneId)=SyntheticTime(now,zone)
    override fun instant()=now
}

private class ResearchContext(base:Context):ContextWrapper(base),AutoCloseable{
    private val namespace="astra-offline-"+uuid()+"-"
    private val names=mutableSetOf<String>()
    @Synchronized override fun getSharedPreferences(name:String?,mode:Int):android.content.SharedPreferences{
        val isolated=namespace+name
        names.add(isolated)
        return baseContext.getSharedPreferences(isolated,Context.MODE_PRIVATE)
    }
    fun consent(enabled:Boolean){
        check(getSharedPreferences("layers04",0).edit().putBoolean("research",enabled).commit())
    }
    override fun close(){names.forEach{baseContext.deleteSharedPreferences(it)}}
}

class AstraTransportTest {
    private val inst=InstrumentationRegistry.getInstrumentation()
    private fun isolated():ResearchContext{
        Assume.assumeTrue(InstrumentationRegistry.getArguments().getString("astra61Local")=="yes")
        check(Build.MODEL.contains("sdk",true) && inst.targetContext.packageName.endsWith(".debug"))
        return ResearchContext(inst.targetContext)
    }
    private val turn=Exchange("查看合成参考，不向公开检索发送这一句",null,
        task=PlanningTask("fixture",null,"",1000L,dated=true))
    private fun query(place:String="河畔展馆",town:String="甲城",topic:String="展览",date:String="2030-05-03")=
        Invocation(uuid(),"research",buildJsonObject{
            put("place",place);put("city",town);put("topic",topic);put("date",date)
        }.toString())

    @Test fun annotatedFactAttachesToTheRightDraftStopAndSurvivesTheNotebook()=runBlocking{
        isolated().use{ctx->
            ctx.consent(true)
            val wire=MemoryGateway{request->
                check(request.endpoint=="responses")
                factStream("预约｜从场馆服务号预约。")
            }
            val time=SyntheticTime()
            var live=turn
            val scope=TaskScope(clock=time,signal={live=live.advance(it,time.millis())})
            val tools=TravelTools(Chat(wire,scope),ctx,turn,null)
            val partial="""{"plan":{"days":[{"dayIndex":1,"city":"甲城","date":"2030-05-03","items":[
                {"title":"河畔展馆","startTime":"10:00","durationMinutes":45},
                {"title":"河畔展馆分馆","startTime":"11:30","durationMinutes":45}]}]}}"""
            var round=0
            PlanningEngine(turn,null,scope,send={packet,_,_->
                check("https://example.org/offline" !in packet.toString())
                val call=when(round++){
                    0->query()
                    1->Invocation(uuid(),"publish_partial",partial)
                    2->Invocation(uuid(),"propose","""{"summary":"保留两站"}""")
                    else->error("Unexpected extra round")
                }
                Answer("",Meter(),listOf(call))
            },lookup=tools::read,researchBatch=tools::researchBatch)
                .run(conversationBody(ASTRA,Conversation(),turn.question,null,null,null))
            assertEquals(1,wire.calls.size)
            val recovered=Conversation(turns=listOf(live)).row(null).decode().turns.single()
            val items=recovered.plan!!.days.single().items
            val main=items.first()
            assertTrue(main.bookingNote.orEmpty().contains("从场馆服务号预约"))
            assertEquals("https://example.org/offline",main.evidence.single().url)
            assertTrue(main.evidence.single().tentative)
            assertTrue(items.last().evidence.isEmpty())
            assertNull(items.last().bookingNote)
            assertEquals(1,recovered.task!!.sourceSubjects.size)
            val fresh=TravelTools(Chat(wire,TaskScope(clock=time)),ctx,turn,null).read(query())
            assertEquals(1,wire.calls.size)
            assertEquals(1,fresh.metrics!!.publicFacts)
            assertEquals("河畔展馆",fresh.subject!!.place)
        }
    }

    @Test fun countryEvidenceDefinesLocalTimeAndOriginalMoneyWithoutAnOnlineRequest()=runBlocking {
        isolated().use{ctx->
            ctx.consent(false)
            CityAtlas.index(ctx)
            val regions=mapOf(
                "东京" to ("Asia/Tokyo" to "JPY"),"Tokyo" to ("Asia/Tokyo" to "JPY"),
                "曼谷" to ("Asia/Bangkok" to "THB"),"巴黎" to ("Europe/Paris" to "EUR"),
                "伦敦" to ("Europe/London" to "GBP"),"纽约" to ("America/New_York" to "USD")
            )
            for((name,expected) in regions){
                val text="""离线模拟
                    @@PLAN
                    {"days":[{"dayIndex":1,"city":"$name","items":[
                     {"title":"合成展馆","startTime":"10:00","durationMinutes":45,"costAmount":"1200"}
                    ]}]}"""
                val data=turn.interpret(text,null).plan!!
                assertEquals(name,expected.first,data.timezone)
                assertEquals(name,expected.second,data.currency)
                val stop=data.days.single().items.single()
                assertEquals(name,expected.second,stop.currency)
                assertEquals(name,120000L,stop.cost)
                val saved=Conversation(turns=listOf(turn.copy(plan=data))).row(null).decode()
                assertEquals(data,saved.turns.single().plan)
            }
            assertEquals("JPY",regionFor("Asia/Tokyo").currency)
            val day=Clock.fixed(Instant.parse("2030-03-01T16:00:00Z"),ZoneOffset.UTC)
            val q=PublicQuestion("沿岸展馆","东京","展览",LocalDate.parse("2030-03-03"))
            assertEquals("2030-03-02",q.localDate(day).toString())
            assertEquals("2030-03-01",q.copy(city="纽约").localDate(day).toString())
            assertEquals(2*3_600_000L,q.expiry(day.millis(),day)-day.millis())
            assertEquals(12*3_600_000L,q.copy(city="纽约").expiry(day.millis(),day)-day.millis())
        }
    }

    @Test fun resumingAnInterruptedSearchSkipsOnlyThatPublicQuestionUntilExplicitRefresh()=runBlocking{
        isolated().use{ctx->
            ctx.consent(true)
            val ledger=Ledger(ctx)
            val wire=MemoryGateway{req->
                check(req.endpoint=="responses")
                when{
                    req.refresh->factStream("馆内地图自东门取阅。")
                    "山前展馆" in req.body.toString()->factStream("山前展馆从北门进入。")
                    else->MemoryResponse("""data: {"type":"response.output_text.delta","delta":"待确认"}"""+"\n\n")
                }
            }
            var saved=turn
            suspend fun runQuery(q:Invocation,refresh:Boolean=false){
                val scope=TaskScope(ledger=ledger,refresh=refresh,signal={saved=saved.advance(it)})
                val client=Chat(wire,scope)
                val tools=TravelTools(client,ctx,saved,null)
                var rounds=0
                PlanningEngine(saved,null,scope,send={_,_,_->
                    if(++rounds==1)Answer("",Meter(),listOf(q)) else Answer("参照入馆信息。",Meter())
                },lookup=tools::read,researchBatch=tools::researchBatch).run(
                    conversationBody(ASTRA,Conversation(),saved.question,null,null,null))
            }
            runQuery(query())
            assertEquals(1,wire.calls.size)
            val previous=Conversation(turns=listOf(saved)).row(null).decode().turns.single().afterRestart()
            val waiting=previous.task!!.unresolvedPublic
            assertEquals(1,waiting.size)
            saved=turn.copy(task=turn.task!!.copy(id="restored",unresolvedPublic=waiting))
            runQuery(query())
            assertEquals(1,wire.calls.size)
            assertTrue(saved.task!!.events.any{"上次结果未知" in it.message})
            runQuery(query(place="山前展馆"))
            assertEquals(2,wire.calls.size)
            assertEquals(waiting,saved.task!!.unresolvedPublic)
            runQuery(query(),refresh=true)
            assertEquals(3,wire.calls.size)
            assertTrue(wire.calls.last().refresh)
            assertTrue(saved.task!!.unresolvedPublic.isEmpty())
            assertEquals(1,ledger.rows().cost().missingTotal)
            assertEquals(280L,ledger.rows().cost().knownTotal)
        }
    }

    @Test fun placeNameAloneCannotReuseAnotherCityOrAFormerlyUntaggedFact()=runBlocking{
        isolated().use{ctx->
            ctx.consent(true)
            val cache=FactCache(ctx)
            val lost=PublicQuestion("钟楼",null,"历史文化",null)
            val fact=PublicFact(System.currentTimeMillis(),LocalDate.now().toString(),"不明出处的旧标注",
                listOf("https://example.org/legacy"))
            cache.put(lost,fact)
            assertNull(cache.get(lost))
            val wire=MemoryGateway{req->
                if("西安" in req.body.toString())factStream("从地下通道到钟楼。")
                else factStream("从西街步行至钟楼。")
            }
            fun tools()=TravelTools(Chat(wire,TaskScope()),ctx,turn,null)
            val refused=tools().read(Invocation(uuid(),"research","""{"place":"钟楼","topic":"历史文化"}"""))
            assertFalse(refused.useful)
            assertTrue(wire.calls.isEmpty())
            suspend fun town(name:String)=tools().read(query("钟楼",name,"历史文化")).result
            assertTrue("地下通道" in town("西安"))
            assertTrue("西街" in town("泉州"))
            assertTrue("地下通道" in town("西安市"))
            assertEquals(2,wire.calls.size)
            assertNotEquals(lost.copy(city="承德市").forTravel(false).cacheKey,
                lost.copy(city="承德县").forTravel(false).cacheKey)
        }
    }

    @Test fun actualRequestBytesCacheBoundariesConsentAndRefresh()=runBlocking {
        isolated().use{ctx->
            val wire=MemoryGateway{request->
                check(request.endpoint=="responses")
                check("合成参考" !in request.body.toString())
                check(request.body.getValue("tools").jsonArray.single().jsonObject.str("type")=="web_search")
                factStream(if(request.refresh)"新的开放时间以馆方通知为准。" else "合成展馆从东门进入。")
            }
            val time=SyntheticTime()
            val ledger=Ledger(ctx)
            val states=CopyOnWriteArrayList<PlanningSignal>()
            fun tool(refresh:Boolean=false)=TravelTools(Chat(wire,TaskScope(clock=time,ledger=ledger,refresh=refresh,
                signal={states.add(it)})),ctx,turn,null,forecast={_,_,_->error("no weather expected")})
            val disabled=tool()
            ctx.consent(true)
            assertFalse(disabled.read(query()).useful)
            val allowed=tool()
            ctx.consent(false)
            assertFalse(allowed.read(query()).useful)
            assertTrue(wire.calls.isEmpty())
            ctx.consent(true)
            val first=tool().read(query())
            assertTrue(first.useful && first.links.size==1)
            assertTrue(states.any{"部分检索内容" in it.message})
            val warm=tool().read(query())
            assertEquals(1,warm.metrics!!.publicFacts)
            assertEquals(first.result,warm.result)
            assertEquals(1,wire.calls.size)
            // The same spelling in a different city is not a cache hit.
            tool().read(query(town="乙城"))
            assertEquals(2,wire.calls.size)
            tool().read(query(topic="交通入口"))
            assertEquals(3,wire.calls.size)
            tool().read(query(date="2030-05-04"))
            assertEquals(4,wire.calls.size)
            time.now=time.now.plusSeconds(7201)
            tool().read(query())
            assertEquals(5,wire.calls.size)
            val refreshed=tool(true).read(query())
            assertTrue("新的开放时间" in refreshed.result)
            assertEquals(6,wire.calls.size)
            assertTrue(wire.calls.last().refresh)
            assertEquals(6,wire.calls.map{it.session}.distinct().size)
            assertTrue(wire.calls.all{it.bytes>0 && !it.session.isNullOrEmpty()})
            assertEquals(1,ledger.rows().cost().refreshed)
            assertEquals(wire.calls.sumOf{it.bytes.toLong()},ledger.rows().cost().bytes)
            assertEquals(840L,ledger.rows().cost().knownTotal)
            assertEquals(420L,ledger.rows().cost().uncached)
            assertEquals(24L,ledger.rows().cost().reasoning)
            // No raw question, private place, or receipt ever enters public facts.
            assertFalse(ctx.getSharedPreferences("along-public-facts-61",0).all.toString().contains("合成参考"))
            assertFalse(tool().read(query(place="我家")).useful)
            assertEquals(6,wire.calls.size)
            FactCache(ctx).clear()
            val uncached=tool().read(query())
            assertTrue(uncached.useful)
            assertEquals(7,wire.calls.size)
        }
    }

    @Test fun changingWeatherUsesOneFreshWeeklyResponseAndDoesNotSpendSearchTokens()=runBlocking {
        isolated().use{ctx->
            ctx.consent(true)
            val time=SyntheticTime()
            val wire=MemoryGateway{error("public weather was available")}
            val ledger=Ledger(ctx)
            var latest=0L
            var fetches=0
            val lookup:suspend(String,LocalDate,Boolean)->ForecastResult?={town,date,force->
                val now=time.millis()
                val hit=!force && now-latest in 0 until 3_600_000L
                if(!hit){fetches++;latest=now}
                val label=if(fetches==1)"晴" else "有雨"
                val zone=requireNotNull(CityAtlas.forecastZone(town))
                ForecastResult("$town $date $label（$zone）",hit,latest,date,town,zoneId=zone)
            }
            fun tools(refresh:Boolean=false)=TravelTools(
                Chat(wire,TaskScope(clock=time,ledger=ledger,refresh=refresh)),ctx,turn,null,lookup)
            val today=query("柳州","柳州","天气","2030-05-02")
            val tomorrow=query("柳州","柳州","天气","2030-05-03")
            val first=tools().read(today)
            assertTrue("晴" in first.result)
            assertTrue("Asia/Shanghai" in first.result)
            assertEquals(1,first.metrics!!.weather)
            assertEquals(1,tools().read(today).metrics!!.weatherReuse)
            assertEquals(1,fetches)
            val force=tools(true)
            val updated=force.read(today)
            assertTrue("有雨" in updated.result)
            assertEquals(1,force.read(tomorrow).metrics!!.weatherReuse)
            assertEquals(2,fetches)
            time.now=time.now.plusSeconds(3601)
            assertEquals(1,tools().read(today).metrics!!.weather)
            assertEquals(3,fetches)
            ctx.consent(false)
            assertFalse(force.read(today).useful)
            assertEquals(3,fetches)
            assertTrue(wire.calls.isEmpty())
            assertEquals(0L,ledger.rows().cost().knownTotal)
        }
    }

    @Test fun revokedPermissionPreventsCompatibilityResendAndBodyWrite()=runBlocking {
        isolated().use{ctx->
            ctx.consent(true)
            val wire=MemoryGateway{
                ctx.consent(false)
                MemoryResponse(status=422)
            }
            val ledger=Ledger(ctx)
            val client=Chat(wire,TaskScope(ledger=ledger))
            val research=TravelTools(client,ctx,turn,null)
            assertFalse(research.read(query()).useful)
            assertEquals(1,wire.calls.size)
            assertEquals(1,ledger.rows().size)
            val scope=TaskScope(ledger=ledger,onSend={ctx.consent(false)})
            ctx.consent(true)
            val second=TravelTools(Chat(wire,scope),ctx,turn,null)
            assertFalse(second.read(query()).useful)
            assertFalse(scope.submitted)
            assertEquals(1,wire.calls.size)
            val refused=ledger.rows().single{it.taskId==scope.id}
            assertEquals(false,refused.submitted)
            assertEquals("consent",refused.status)
            assertEquals(0,refused.bytes)
        }
    }

    @Test fun aMissingNetworkIsUnsentAndNeverTouchesTheSecretOrReplayTransport()=runBlocking {
        isolated().use{ctx->
            val ledger=Ledger(ctx)
            val scope=TaskScope(ledger=ledger,onSend={error("offline request must not start")})
            val client=Chat(apiUrl(ALONG),ASTRA){error("no key provider allowed")}
            client.task=scope
            client.network={false}
            val body=conversationBody(ASTRA,Conversation(),"接着前几天继续",null,null,null)
            val failure=runCatching{client.send(body,"对话")}.exceptionOrNull() as GatewayFailure
            assertEquals("offline",failure.statusCode)
            assertEquals(false,failure.submitted)
            assertFalse(scope.submitted)
            val row=ledger.rows().single()
            assertEquals(0,row.bytes)
            assertEquals("offline",row.status)
            assertEquals(1,ledger.rows().cost().unsent)
            assertEquals(0,ledger.rows().cost().missingTotal)
            client.network={null}
            assertFalse(client.offline())
            client.network={throw SecurityException()}
            assertFalse(client.offline())
            val wire=MemoryGateway{chatStream(content="本机测试可用")}
            val replay=Chat(wire,TaskScope(ledger=ledger))
            replay.network={false}
            assertEquals("本机测试可用",replay.send(body,"对话").value)
            assertEquals(1,wire.calls.size)
            assertEquals(140L,ledger.rows().cost().knownTotal)
            assertEquals(0,ledger.rows().cost().missingTotal)
        }
    }

    @Test fun meteredDetailRepairIsItemScopedAndHasItsOwnLedgerEntry()=runBlocking{
        isolated().use{ctx->
            val ledger=Ledger(ctx)
            var count=0
            val wire=MemoryGateway{request->
                val content=when(++count){
                    1->"""{"visits":[[1,[[0,"看石桥"],[33,"沿岸返回"]]],[2,[[0,"看木门"],[80,"离开"]]]]}"""
                    2->{
                        assertTrue("步骤时间越界" in request.body.toString())
                        assertFalse("第一站的完整介绍" in request.body.toString())
                        """{"visits":[[1,[[0,"先看木门上的铜环"],[35,"沿来路折返"]]]]}"""
                    }
                    else->error("duplicate repair")
                }
                val answer=buildJsonObject{
                    put("model",ASTRA)
                    put("usage",artificialUsage)
                    put("choices",buildJsonArray{add(buildJsonObject{
                        put("index",0);put("message",message("assistant",content))
                        put("finish_reason","stop")
                    })})
                }
                MemoryResponse(stream=answer.toString(),mime="application/json")
            }
            val client=Chat(wire,TaskScope(ledger=ledger))
            val first=com.example.tripexecutor.data.ParsedItem("河畔石桥",startTime="08:00",durationMinutes=50,
                notes="第一站的完整介绍",sourceText="原有署名")
            val second=first.copy(title="山前木门",startTime="09:10",notes="细看门环")
            val day=com.example.tripexecutor.data.ParsedDay(1,date="2030-02-05",items=listOf(first,second))
            val draft=com.example.tripexecutor.data.StructuredItinerary(days=listOf(day))
            val answer=client.enrich(ctx,turn.copy(plan=draft),{},{})
            assertEquals(2,count)
            val saved=answer.plan!!.days.single()
            assertEquals(day,saved.copy(items=saved.items.map{it.copy(guidance=emptyList())}))
            assertEquals("09:45",saved.items[1].guidance.last().time)
            assertEquals(280L,ledger.rows().cost().knownTotal)
            assertEquals(setOf("补充","分时纠错"),ledger.rows().map{it.stage}.toSet())
            assertTrue(ledger.rows().breakdown().any{"分时纠错" in it})
        }
    }

    @Test fun nativeCallsOnlyReportSavingsOnThePacketActuallyShortened()=runBlocking{
        isolated().use{ctx->
            val ledger=Ledger(ctx)
            val scope=TaskScope(ledger=ledger)
            var step=0
            val wire=MemoryGateway{request->
                val messages=request.body.getValue("messages").jsonArray.toString()
                when(++step){
                    1->chatStream(query())
                    2->{
                        assertTrue("原始入口说明" in messages)
                        chatStream(query(place="山前展馆"))
                    }
                    3->{
                        assertFalse("原始入口说明" in messages)
                        assertTrue("核对过东门" in messages && "山前展馆" in messages)
                        chatStream(content="可由东门进入。")
                    }
                    else->error("unexpected planner retry")
                }
            }
            val client=Chat(wire,scope)
            val planner=PlanningEngine(turn,null,scope,send={body,stage,chunk->
                client.send(body,stage,chunk=chunk)
            },lookup={call->
                if("河畔展馆" in call.args)
                    Observation("原始入口说明".repeat(180),"入口",memo="核对过东门")
                else Observation("山前展馆北门","入口")
            })
            planner.run(conversationBody(ASTRA,Conversation(),turn.question,null,null,null))
            val rows=ledger.rows()
            val cost=rows.cost()
            assertEquals(3,cost.requests)
            assertTrue(cost.compactedBytes>1500)
            assertEquals(wire.calls.last().bytes,rows.single{it.compactedBytes>0}.bytes)
            assertEquals(wire.calls.sumOf{it.bytes.toLong()},cost.bytes)
            assertEquals(420L,cost.knownTotal)
            assertTrue(rows.breakdown().single().contains("归并旧工具记录减少 ${cost.compactedBytes} 字节"))
            assertEquals(0,scope.compactedBytes)
        }
    }

    @Test fun visualRequestsAndWireReuseHaveIndependentReceipts()=runBlocking {
        isolated().use{ctx->
            val ledger=Ledger(ctx)
            val task=TaskScope(ledger=ledger,hasImages=true)
            val states=listOf("MISS","HIT","COALESCED")
            var next=0
            val wire=MemoryGateway{request->
                assertEquals("chat/completions",request.endpoint)
                assertEquals(task.session,request.session)
                assertEquals(2,request.body.visualParts())
                chatStream(content="保留沿途安排",cache=states[next++])
            }
            val client=Chat(wire,task)
            val body=conversationBody(ASTRA,Conversation(),"读取两张合成测试图",null,null,null,
                pictures=listOf("dGVzdDA=","dGVzdDE="),mode="导入")
            repeat(3){assertEquals("保留沿途安排",client.send(body,"识图").value)}
            val cost=ledger.rows().cost()
            assertEquals(3,cost.requests)
            assertEquals(1,cost.hits)
            assertEquals(1,cost.coalesced)
            assertEquals(6,cost.visualParts)
            assertEquals(140L,cost.knownTotal)
            assertEquals(140,task.units)
            assertEquals(70L,cost.uncached)
            val previous=ledger.rows().first()
            ledger.clear(task.session)
            ledger.record(previous)
            assertTrue(ledger.rows().isEmpty())
        }
    }

    @Test fun compatibilityOnlyAfterRejectionAndNoResendOfAnInterruptedSearch()=runBlocking {
        isolated().use{ctx->
            ctx.consent(true)
            val ledger=Ledger(ctx)
            var count=0
            val wire=MemoryGateway{request->
                val tool=request.body.getValue("tools").jsonArray.single().jsonObject
                when(count++){
                    0->{
                        assertEquals("low",tool.str("search_context_size"))
                        MemoryResponse(status=422)
                    }
                    1->{
                        assertFalse("search_context_size" in tool)
                        factStream("默认入口")
                    }
                    2->{
                        assertFalse("search_context_size" in tool)
                        MemoryResponse("""data: {"type":"response.output_text.delta","delta":"未闭合的资料"}"""+"\n\n")
                    }
                    else->error("unexpected billed retry")
                }
            }
            val scope=TaskScope(ledger=ledger)
            val tools=TravelTools(Chat(wire,scope),ctx,turn,null)
            assertTrue(tools.read(query()).useful)
            val failed=tools.read(query(place="西岸展馆"))
            assertFalse(failed.useful)
            assertTrue("未重复发送" in failed.message)
            assertFalse(tools.read(query(place="西岸展馆")).useful)
            assertEquals(3,wire.calls.size)
            val cost=ledger.rows().cost()
            assertEquals(1,cost.retries)
            assertEquals(1,cost.interrupted)
            assertEquals(140L,cost.knownTotal)
            assertEquals(2,cost.missingTotal)
            assertTrue(cost.partial)
            assertEquals(140,scope.units)
        }
    }
}
