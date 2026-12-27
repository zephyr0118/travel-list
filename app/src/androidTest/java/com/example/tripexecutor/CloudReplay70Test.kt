package com.example.tripexecutor

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.example.tripexecutor.ui.*
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.io.IOException
import java.time.LocalDate
import java.util.UUID
import javax.crypto.KeyGenerator

/** Exercise the actual vault on Android with a deterministic, offline transport.
 * Every invocation after a dropped response reopens the job from disk. */
class CloudReplay70Test {
    @Test fun enrollmentSubmissionAmendmentAndResultAreRecoverable()=runBlocking {
        val ctx=ApplicationProvider.getApplicationContext<Context>()
        val dir=File(ctx.cacheDir,"replay-"+UUID.randomUUID())
        val master=KeyGenerator.getInstance("AES").apply{init(256)}.generateKey()
        fun vault()=CloudVault.at(dir,master)
        val seed=CloudJob(UUID.randomUUID().toString(),UUID.randomUUID().toString(),
            "离线演练成都一日",System.currentTimeMillis(),approved=true)
        val frozen=freezeSubmission(seed,LocalDate.of(2027,4,7),"",null,emptyList(),PreparedImages(),false)
        val remote="pln_"+"c".repeat(32)
        val task="/plans/"+remote
        val seen=mutableListOf<Pair<String,String?>>()
        val out=Json.parseToJsonElement("""{"tripName":"离线测试","days":[{"dayIndex":1,"city":"成都",
            "items":[{"title":"杜甫草堂","startTime":"09:00","durationMinutes":60}]}]}""").jsonObject
        fun status(state:String,revision:Int)=buildJsonObject{
            put("sessionId",seed.session);put("id",remote);put("version",revision);put("status",state)
            put("updated_at",100L+revision);put("hasResult",state=="completed")
            if(state=="completed"){
                put("resultDigest",out.planDigest())
                put("events",buildJsonArray{
                    listOf(19,3,3,8).forEach{n->add(buildJsonObject{
                        put("seq",n);put("type","search");put("ts",n);put("message","进度 "+n)
                    })}
                })
            }
        }
        try{
            val account=vault().ensureIdentity().client
            vault().stage(frozen)
            val transport=CloudTransport{request,identity->
                check(identity.client==account)
                if(request.path!="/enroll")check(identity.token!=null)
                seen.add(request.path to request.idem)
                fun missOnce(){
                    if(seen.count{it.first==request.path}==1)throw IOException("offline")
                }
                when(request.path){
                    "/enroll"->{
                        missOnce()
                        buildJsonObject{
                            put("accountId","usr_"+"1".repeat(32))
                            put("accessToken","b".repeat(64));put("retentionDays",7)
                        }
                    }
                    "/plans"->{
                        check(request.idem==seed.key && request.session==seed.session)
                        check(frozen.body.contentEquals(request.body))
                        missOnce();status("running",1)
                    }
                    task+"/supplement"->{missOnce();status("running",2)}
                    task+"/events?after=0",task+"/events?after=19"->status("completed",2)
                    task+"/result"->{
                        missOnce()
                        buildJsonObject{
                            put("plan",out);put("version",2);put("digest",out.planDigest());put("complete",true)
                        }
                    }
                    else->error("unexpected request")
                }
            }
            suspend fun tick():CloudJob {
                val store=vault()
                val saved=store.list().single()
                CloudSync(store,transport).sync(saved,publish={row->
                    check(row!=null && vault().list().single()==row)
                })
                return vault().list().single()
            }
            assertFalse(tick().accepted)
            assertFalse(tick().accepted)
            val accepted=tick()
            assertTrue(accepted.accepted)
            assertEquals(2,accepted.attempt)
            assertFalse(File(dir,seed.key+"-request").exists())
            val amend=accepted.withAction("supplement","晚些出发")
            vault().save(amend)
            assertEquals(amend.command,tick().command)
            assertEquals(listOf("晚些出发"),tick().supplements)
            assertEquals(listOf(amend.command?.key,amend.command?.key),
                seen.filter{it.first==task+"/supplement"}.map{it.second})
            val partial=tick()
            assertEquals(19L,partial.cursor)
            assertEquals(listOf(3L,8L,19L),partial.events.map{it.seq})
            assertTrue(partial.needsResult)
            val done=tick()
            assertTrue(done.unread)
            assertFalse(done.needsSync)
            assertEquals(2,done.resultVersion)
            val local=CloudSync(vault(),CloudTransport{_,_->error("offline reader must not send")})
            assertEquals("离线测试",local.read(done).draft?.tripName)
            assertEquals(2,seen.count{it.first=="/enroll"})
            assertEquals(2,seen.count{it.first=="/plans"})
            assertTrue(dir.listFiles().orEmpty().none{it.readBytes().decodeToString().contains(seed.question)})
            val file=File(dir,done.resultKey+"-result")
            check(file.isFile && file.delete())
            val before=seen.size
            val reopened=CloudSync(vault(),transport)
            assertTrue(runCatching{reopened.read(done)}.isFailure)
            assertEquals(before,seen.size)
            val wrong=CloudSync(vault(),CloudTransport{request,_->
                check(request.method=="GET" && request.path==task+"/result")
                val other=JsonObject(out+("tripName" to JsonPrimitive("其他结果")))
                buildJsonObject{put("plan",other);put("version",2);put("digest",other.planDigest())}
            })
            assertTrue(runCatching{wrong.read(done,repair=true)}.isFailure)
            assertFalse(file.exists())
            assertEquals("离线测试",reopened.read(done,repair=true).draft?.tripName)
            assertTrue(file.isFile)
            assertEquals(listOf(task+"/result"),seen.drop(before).map{it.first})
            assertEquals("离线测试",local.read(done).draft?.tripName)
            // A hard emulator shutdown may leave zero-byte directory
            // entries. Recover the same client, then fetch a missing marker
            // using the read endpoints only, even if no local jobs remain.
            val envelope=File(dir,"identity")
            val spare=File(dir,"identity-recovery")
            assertTrue(envelope.isFile && spare.isFile)
            envelope.writeBytes(ByteArray(0))
            val rescued=vault()
            assertEquals(account,rescued.identity?.client)
            assertTrue(envelope.length()>0)
            val marker=File(dir,done.key+"-job")
            marker.writeBytes(ByteArray(0))
            var rejected=0
            assertTrue(rescued.list{rejected++}.isEmpty())
            assertEquals(1,rejected)
            val snapshot=JsonObject(status("completed",2)+mapOf("search" to JsonPrimitive(true),
                "routes" to JsonPrimitive(true),"model" to JsonPrimitive("auto"),"intent" to JsonPrimitive("plan")))
            val calls=mutableListOf<String>()
            val discovery=CloudSync(rescued,CloudTransport{request,identity->
                check(identity.client==account && identity.token!=null)
                check(request.method=="GET")
                calls.add(request.path)
                when(request.path){
                    "/plans"->buildJsonObject{put("plans",JsonArray(listOf(snapshot)))}
                    task+"/events?after=0"->snapshot
                    task+"/result"->buildJsonObject{
                        put("plan",out);put("version",2);put("digest",out.planDigest());put("complete",true)
                    }
                    else->error("Only reading the original plan is allowed")
                }
            })
            discovery.discover{rescued.save(requireNotNull(restoreCloudJob(it,100)))}
            val found=vault().list().single()
            assertTrue(found.needsSync && found.unread && found.routes)
            assertFalse(found.approved)
            discovery.sync(found,publish={})
            val resumed=vault().list().single()
            assertFalse(resumed.needsSync)
            assertEquals("离线测试",discovery.read(resumed).draft?.tripName)
            assertEquals(listOf("/plans",task+"/events?after=0",task+"/result"),calls)
            // Restore the original row to exercise the normal revoke path
            // for both the discovered and local copies.
            rescued.save(done)
            val prior=seed.copy(key=UUID.randomUUID().toString(),legacy=true,remote="tsk_"+"e".repeat(32))
            vault().save(prior)
            val orphan=File(dir,UUID.randomUUID().toString()+"-request")
            file.copyTo(orphan)
            // Simulate a process death immediately after the revocation marker.
            vault().options(CloudOptions(revoked=true))
            val locked=vault()
            locked.completeRevocation()
            assertTrue(runCatching{locked.save(done)}.isFailure)
            assertTrue(runCatching{locked.ensureIdentity()}.isFailure)
            assertTrue(runCatching{vault().ensureIdentity()}.isFailure)
            vault().completeRevocation()
            assertFalse(orphan.exists())
            assertNull(vault().identity)
            assertFalse(file.exists())
            assertEquals(listOf(prior),vault().list())
            vault().options(CloudOptions())
            assertNotEquals(account,vault().ensureIdentity().client)
        }finally{
            dir.listFiles().orEmpty().filter{it.isFile}.forEach{it.delete()}
            dir.delete()
        }
    }
}

