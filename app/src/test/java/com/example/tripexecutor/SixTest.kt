package com.example.tripexecutor

import com.example.tripexecutor.provider.*
import com.example.tripexecutor.domain.*
import com.example.tripexecutor.data.*
import com.example.tripexecutor.platform.*
import java.security.*
import java.time.*
import java.util.Base64
import kotlinx.coroutines.*
import kotlinx.serialization.*
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

class SixTest {
    private val trip=TripEntity("t","临时",TripStatus.DRAFT,createdAt="a",updatedAt="a")
    private val day=DayEntity("d","t",1,sortOrder=1)
    private val a=ItemEntity("a","t","d",PoolState.SCHEDULED,ItemType.SIGHTSEEING,"大同城墙",sortOrder=1,startLocalTime="09:00",durationMinutes=30,createdAt="",updatedAt="")
    private val b=a.copy(id="b",sortOrder=2,startLocalTime="10:00",approach=15,title="第二站")
    private val book=Book(trip,listOf(day),listOf(a,b))
    @Test fun providerChoosesOutputLength() {
        val body=conversationBody(ASTRA,Conversation(),"安排三天",null,null,null)
        assertFalse(body.containsKey("max_completion_tokens"))
        assertFalse(body.containsKey("max_tokens"))
        val search=responsesBody(JsonArray(emptyList()),"high",true,true)
        assertFalse(search.containsKey("max_output_tokens"))
        // Stop precisely at dispatch. No network, credentials or billable requests.
        val stop=IllegalStateException("test transport")
        val client=Chat(apiUrl(ALONG),ASTRA){"synthetic"}
        client.task=TaskScope(onSend={throw stop})
        client.task.units=90000
        runBlocking {
            repeat(55){
                assertSame(stop,runCatching{client.send(body,"test")}.exceptionOrNull())
            }
        }
    }
    @Test fun stableBytes(){
        val c=Conversation(turns=listOf(Exchange("最初",null,answer="旧回答",state="待确认")))
        fun prefix(conv:Conversation,q:String,id:String):List<Byte> {
            val wire=conversationBody(ASTRA,conv,q,book,id,"d",now=ZonedDateTime.now().plusDays(if(id=="a")0 else 3))
            assertFalse(wire.toString().contains("prompt_cache_retention"))
            return wire.toString().substringBeforeLast("""{"role":"user","content":""").toByteArray().toList()
        }
        assertEquals(prefix(c,"前一站","a"),prefix(c.copy(turns=listOf(c.turns.first().copy(state="已撤销"))),"后一站","b"))
        assertEquals(c.id,c.row(null).decode().id)
        assertNotEquals(c.id,Conversation().id)
        assertEquals(apiUrl(ALONG),apiUrl(ALONG+"/responses"))
    }
    @Test fun fragmentAssembly(){
        val reader=StreamReader(ASTRA)
        fun frame(i:Int,id:String,name:String,args:String)=reader.accept(buildJsonObject{
            put("model",ASTRA)
            put("choices",buildJsonArray{add(buildJsonObject{
                put("index",0);put("delta",buildJsonObject{
                    put("tool_calls",buildJsonArray{add(buildJsonObject{
                        put("index",i);put("id",id);put("function",buildJsonObject{put("name",name);put("arguments",args)})
                    })})
                })
            })})
        }.toString())
        frame(1,"c","ins","{");frame(0,"a","research","{}")
        frame(1,"2","pect","\"place\":\"湖心亭\"}")
        reader.accept("""{"choices":[{"finish_reason":"tool_calls","delta":{}}]}""")
        reader.accept("""{"choices":[],"usage":{"prompt_tokens":100,"completion_tokens":8,"prompt_tokens_details":{"cached_tokens":50},"completion_tokens_details":{"reasoning_tokens":3}}}""")
        reader.accept("[DONE]")
        assertEquals("",reader.complete())
        assertEquals(Meter(100,8,50,3,108),reader.meter)
        val history=toolHistory(JsonArray(emptyList()),Answer("",reader.meter,reader.calls),listOf("1","2"))
        assertEquals("c2",history.last().jsonObject.str("tool_call_id"))
        assertEquals("inspect",reader.calls.last().name)
        assertThrows(Exception::class.java){reader.accept("[DONE]")}
        assertThrows(Exception::class.java){StreamReader(ASTRA).accept("""{"choices":[{"finish_reason":"length"}]}""")}
    }
    @Test fun responseCitations(){
        val reader=ResponsesReader()
        fun frame(s:String)=reader.accept(Json.parseToJsonElement(s).jsonObject)
        frame("""{"type":"response.output_text.delta","delta":"摘要"}""")
        frame("""{"type":"response.output_text.annotation.added","annotation":{"type":"url_citation","url":"https://example.org"}}""")
        frame("""{"type":"response.output_item.added","output_index":1,"item":{"type":"function_call","call_id":"q","name":"inspect","arguments":""}}""")
        frame("""{"type":"response.function_call_arguments.delta","output_index":1,"delta":"{}"}""")
        frame("""{"type":"response.completed","response":{"model":"$ASTRA","output":[],"status":"completed","usage":{"input_tokens":45,"input_tokens_details":{"cached_tokens":22},"output_tokens_details":{"reasoning_tokens":4}}}}""")
        val r=reader.result!!
        assertEquals("摘要",r.value);assertEquals(listOf("https://example.org"),r.sources)
        assertEquals("q",r.calls.single().output("ok").str("call_id"))
        assertEquals(Meter(45,null,22,4,null),r.meter)
        assertThrows(Exception::class.java){ResponsesReader().accept(Json.parseToJsonElement("""{"type":"response.incomplete"}""").jsonObject)}
    }
    @Test fun concurrentReadsAndLedger()=runBlocking{
        val t=TaskScope()
        var n=0
        coroutineScope{List(4){async{t.once("x"){n++;delay(10);Answer("x",Meter())}}}.awaitAll()}
        assertEquals(1,n)
        val r=Receipt("s","t","对话","chat","medium",30,warm=true,meter=Meter(100,3,70,1,103))
        val s=listOf(r,r.copy(cache="HIT"),r.copy(cache="COALESCED"),r.copy(meter=Meter())).summary()
        assertTrue("70/100" in s && "未返回 1" in s && "103 tokens" in s)
        val inputs=mutableListOf<String>()
        "event: message\ndata: {\ndata: }\n\ndata: [DONE]\n\n".reader().buffered().events{inputs.add(it);false}
        assertEquals(listOf("{\n}","[DONE]"),inputs)
    }
    @Test fun execution(){
        val next=book.withChanges(book.delayChanges(a,30))
        assertEquals("09:30",next.stop("a")?.startLocalTime)
        assertEquals("10:15",next.stop("b")?.startLocalTime)
        for(locked in listOf(b.copy(purchased=true),b.copy(actualCostMinor=1),b.copy(priority=Priority.MUST_GO),b.copy(approach=null))){
            assertThrows(Exception::class.java){book.copy(items=listOf(a,locked)).delayChanges(a,30)}
        }
        assertTrue("如果晚45分钟".previewOnly())
        assertFalse("已经晚了45分钟，直接改".previewOnly())
        assertTrue(Exchange("改一下",null).interpret("已修改行程",book).answer.startsWith("未执行"))
        assertEquals(0,(1..540).count{a.copy(type=ItemType.BUFFER).needsPin()})
        assertNull(a.copy(title="父母家").lookupKey("大同"))
        assertTrue(publicName("陶溪川"));assertFalse(publicName("住宅地址"))
    }
    @Test fun signedManifest(){
        val pair=KeyPairGenerator.getInstance("RSA").apply{initialize(2048)}.generateKeyPair()
        val base=Base64.getEncoder()
        val policy=UpdatePolicy("app","stable",base.encodeToString(pair.public.encoded),DISTRIBUTION)
        val v=UpdateManifest(1,"app","stable",11,"6.0.0",26,listOf("universal"),"2026-12-01T00:00:00Z","功能更新",1024,"a".repeat(64),
            "$DISTRIBUTION/v6.0.0/Along-6.0.0.apk","$REPOSITORY/download/v6.0.0/Along-6.0.0.apk","b".repeat(40))
        fun encode(item:UpdateManifest,damage:Boolean=false):ByteArray{
            val data=Json.encodeToString(item).encodeToByteArray()
            val sig=Signature.getInstance("SHA256withRSA").run{initSign(pair.private);update(data);sign()}
            if(damage)sig[0]=sig[0].inc()
            return Json.encodeToString(Envelope(base.encodeToString(data),base.encodeToString(sig))).encodeToByteArray()
        }
        fun verify(item:UpdateManifest,damage:Boolean=false)=policy.verify(encode(item,damage),35,listOf("x86_64"))
        assertEquals(v,verify(v))
        assertThrows(Exception::class.java){verify(v,true)}
        for(bad in listOf(v.copy(channel="test"),v.copy(applicationId="other"),v.copy(minSdk=36),v.copy(abi=listOf("mips")),v.copy(url="https://example.com/v6.0.0/Along-6.0.0.apk"))){
            assertThrows(Exception::class.java){verify(bad)}
        }
        for(url in listOf("http://github.com","https://github.com.evil/","https://github.com@localhost","$DISTRIBUTION/../private","$DISTRIBUTION/%2e%2e/private")){
            assertThrows(Exception::class.java){policy.checkUrl(url,true)}
        }
        val trusted=setOf("cert")
        validatePackage(v,10,"app",11,"6.0.0",trusted,trusted)
        assertThrows(Exception::class.java){validatePackage(v,11,"app",11,"6.0.0",trusted,trusted)}
        assertThrows(Exception::class.java){validatePackage(v,10,"wrong",11,"6.0.0",trusted,trusted)}
        assertThrows(Exception::class.java){validatePackage(v,10,"app",11,"6.0.0",trusted,setOf("other"))}
    }
}
