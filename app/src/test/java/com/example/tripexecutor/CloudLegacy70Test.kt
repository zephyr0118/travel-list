package com.example.tripexecutor.ui

import java.util.UUID
import javax.crypto.spec.SecretKeySpec
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class CloudLegacy70Test {
    @get:Rule val root=TemporaryFolder()
    private val clock=System.currentTimeMillis()
    private val key=SecretKeySpec(ByteArray(32){(it+15).toByte()},"AES")
    private fun vault()=CloudVault.at(root.root,key)
    private fun id(i:Int)="tsk_"+i.toString(16).padStart(32,'0')
    private fun archived(index:Int)=JsonObject(testPlan()+("tripName" to JsonPrimitive("早期行程 "+index))).toString()

    @Test fun existingCacheAndActiveJobRemainSeparatedFromNewTravelAuthorization()=runBlocking{
        val legacyKey=UUID.randomUUID().toString()
        val history=(1..12).map(::id)
        val old=buildMap<String,Any>{
            put("history",history.joinToString(","))
            history.forEachIndexed{i,id->put("result_"+id,archived(i))}
            put("state","running")
            put("id",id(13));put("idem",legacyKey);put("cursor",24L);put("submitted",clock-1_000)
            put("unread",true);put("v2-owner","original")
        }
        val disk=vault()
        assertFalse(disk.copyLegacy(old,"other",clock))
        assertTrue(disk.list().isEmpty())
        assertTrue(disk.copyLegacy(old,"original",clock))
        assertTrue(vault().copyLegacy(old,"original",clock))
        assertEquals(13,vault().list().size)
        val resumed=vault().list().single{it.active}
        assertEquals(24L,resumed.cursor)
        assertEquals(legacyKey,resumed.session)
        val identity=CloudIdentity("3".repeat(64))
        val calls=mutableListOf<String>()
        val network=CloudTransport{request,credentials->
            assertSame(identity,credentials)
            assertTrue(request.legacy)
            assertNull(credentials.token)
            assertEquals("GET",request.method)
            calls.add(request.path)
            when{
                request.path.endsWith("/events?after=24")->buildJsonObject{
                    put("id",id(13));put("status","completed");put("next",25)
                }
                request.path.endsWith("/result")->buildJsonObject{
                    put("output",buildJsonArray{
                        add(buildJsonObject{put("type","web_search_call")})
                        add(buildJsonObject{
                            put("type","message")
                            put("content",buildJsonArray{
                                add(buildJsonObject{put("type","output_text");put("text",archived(13))})
                            })
                        })
                    })
                }
                else->error("不应访问其他路径")
            }
        }
        CloudSync(vault(),network){identity}.sync(resumed,{})
        val opened=vault()
        val reader=CloudSync(opened,CloudTransport{_,_->error("不得为已保存旧稿再次请求")})
        assertEquals(2,calls.size)
        assertEquals(13,opened.list().size)
        assertTrue(opened.list().all{it.legacy && it.brief!=null})
        assertNull(opened.identity)
        val current=opened.list().single{it.key==legacyKey}
        assertEquals("早期行程 13",reader.read(current).draft?.tripName)
        val cached=opened.list().single{it.remote==id(1)}
        assertTrue(cached.unread)
        assertEquals("早期行程 0",reader.read(cached).draft?.tripName)
    }

    @Test fun unknownPaidOutcomeIsRetainedWithoutANewCreate(){
        val failed=mapOf("state" to "unknown","id" to id(1),"idem" to UUID.randomUUID().toString())
        assertTrue(vault().copyLegacy(failed,"owner",clock))
        val recovered=vault().list().single()
        assertTrue(recovered.localOnly && recovered.unread)
        assertEquals("unknown",recovered.status)
        assertFalse(recovered.needsSync)
        assertNull(recovered.acceptedLabel)
    }

    @Test fun aDamagedRecordNeverErasesItsNeighborsOrClearsTheOriginal(){
        val data=mapOf("history" to id(1)+","+id(2),"result_"+id(1) to archived(1),"result_"+id(2) to "broken")
        val disk=vault()
        assertFalse(disk.copyLegacy(data,"owner",clock))
        assertEquals(id(1),vault().list().single().remote)
        assertTrue(disk.copyLegacy(data+("result_"+id(2) to archived(2)),"owner",clock))
        assertEquals(2,vault().list().size)
    }

    @Test fun unconfirmedLegacyRequestUsesOnlyOriginalKeyBodyAndScope()=runBlocking{
        val nonce=UUID.randomUUID().toString()
        val raw=cloudRequest("泉州两天","2026-12-27",false,"gpt-6.1-sol")
        val data=mapOf("state" to "sending","idem" to nonce,"body" to raw,"submitted" to clock-20)
        val disk=vault()
        assertTrue(disk.copyLegacy(data,"owner",clock))
        val current=disk.list().single()
        val missing=CloudSync(disk,CloudTransport{_,_->error("缺少旧版授权不能发送")})
        missing.sync(current,{})
        val withheld=disk.list().single()
        assertTrue(withheld.requiresAction)
        assertFalse(withheld.accepted)
        val scope=CloudIdentity("5".repeat(64))
        var called=0
        val restored=CloudSync(disk,CloudTransport{req,identity->
            called++
            assertSame(scope,identity)
            assertEquals("/tasks",req.path)
            assertEquals(nonce,req.idem);assertEquals(nonce,req.session)
            assertEquals(raw,req.body!!.decodeToString())
            buildJsonObject{put("id",id(17));put("status","queued")}
        }){scope}
        restored.sync(withheld,{})
        assertEquals(1,called)
        assertTrue(vault().list().single().accepted)
        assertNull(vault().list().single().acceptedLabel)
    }

    @Test fun missingTimesAndExpiredPendingRequestsCannotReplay(){
        val old=mapOf("state" to "sending","body" to "{}")
        listOf(null,0L,clock+15_000L,clock-7*86_400_000L).forEach{stamp->
            val data=old+mapOf("idem" to UUID.randomUUID().toString(),"submitted" to stamp)
            assertTrue(vault().copyLegacy(data,"owner",clock))
        }
        assertEquals(4,vault().list().size)
        assertTrue(vault().list().all{it.status=="unknown" && it.localOnly && !it.needsSync})
    }

    @Test fun legacyTextOnlyComesFromFinishedAssistantMessages(){
        val result=Json.parseToJsonElement("""
            {"status":"completed","output":[{"type":"web_search_call","output":"not a draft"},
              {"type":"message","role":"assistant","content":[{"type":"output_text","text":"半段"},
              {"type":"reasoning","text":"隐藏"},{"type":"output_text","text":"尾段"}]},
              {"type":"message","role":"system","content":[{"type":"output_text","text":"规则"}]}]}
        """).jsonObject
        assertEquals("半段尾段",cloudText(result))
        assertEquals("",cloudText(JsonObject(result+("status" to JsonPrimitive("incomplete")))))
        val fallback=buildJsonObject{put("output",buildJsonArray{});put("output_text","已恢复文字")}
        assertEquals("已恢复文字",cloudText(fallback))
        assertEquals("",cloudText(buildJsonObject{put("output",buildJsonArray{add("broken")})}))
    }
}
