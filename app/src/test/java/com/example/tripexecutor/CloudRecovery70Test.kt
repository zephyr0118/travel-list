package com.example.tripexecutor.ui

import com.example.tripexecutor.data.fingerprint
import java.io.File
import java.io.IOException
import java.time.LocalDate
import java.util.UUID
import javax.crypto.spec.SecretKeySpec
import kotlinx.coroutines.*
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class CloudRecovery70Test {
    @get:Rule val folder=TemporaryFolder()
    private val key=SecretKeySpec(ByteArray(32){it.toByte()},"AES")
    private val root get()=folder.root
    private fun disk()=CloudVault.at(root,key)
    private val enrolment=buildJsonObject{
        put("accountId","usr_"+"2".repeat(32));put("accessToken","4".repeat(64));put("retentionDays",7)
    }
    private fun frozen(seed:CloudJob=testJob()):CloudSubmission=freezeSubmission(seed,
        LocalDate.of(2026,12,27),"远离人群",null,
        listOf(CloudNote("杜甫草堂",title="我的资料")),PreparedImages(proof="image123"),false)
    private fun register(vault:CloudVault){
        vault.persistIdentity(vault.ensureIdentity().registered(enrolment))
    }

    @Test fun importedTargetSurvivesRestartAndCannotRedirectOrBecomeAnotherTrip()=runBlocking {
        val original=UUID.randomUUID().toString()
        val other=UUID.randomUUID().toString()
        val seed=testJob().copy(appendTo=original,imported=true,sensitive=true)
        val first=disk()
        register(first)
        val submission=frozen(seed)
        first.stage(submission)
        assertFalse(submission.body.decodeToString().contains(original))
        val staged=disk().list().single()
        assertEquals(original,staged.pendingAppend)
        assertTrue(staged.belongsTo(null))
        assertTrue(staged.belongsTo(original))
        assertFalse(staged.belongsTo(other))
        val api=CloudTransport{req,_->
            if(req.path.endsWith("/result"))testResult() else staged.testReceipt("completed",1,true)
        }
        CloudSync(disk(),api).sync(staged,publish={})
        val inbox=disk()
        val recovered=inbox.list().single()
        assertEquals(original,recovered.pendingAppend)
        assertEquals(original,recovered.importDestination(original,true))
        assertThrows(IllegalArgumentException::class.java){recovered.importDestination(other,true)}
        assertThrows(IllegalArgumentException::class.java){recovered.importDestination(null,true)}
        assertThrows(IllegalArgumentException::class.java){recovered.importDestination(null,false)}
        assertThrows(IllegalArgumentException::class.java){recovered.importDestination(original,false)}
        assertNull(recovered.importDestination(original,false,separate=true))
        assertNull(recovered.withAdoption(original,"已保存到旅行").pendingAppend)
        assertNull(recovered.copy(imported=false).pendingAppend)
        val local=inbox.forkEdited(recovered,requireNotNull(CloudSync(inbox,api).read(recovered).draft).editedPayload())
        assertEquals(original,local.pendingAppend)
        assertEquals(original,disk().list().single{it.userCopy}.importDestination(original,true))
    }

    @Test fun byHandChangesToPartialDraftSurviveNewerCloudDelivery()=runBlocking {
        val vault=disk();register(vault)
        val raw=testResult()
        val unconfirmed=testJob().copy(remote=testPlanId,status="running",version=1,hasResult=true)
        val draft=unconfirmed.decodeResult(raw)
        val current=unconfirmed.copy(brief=draft.brief,resultVersion=1,resultStatus="running",
            editedVersion=1,resultStamp=draft.brief.digest.take(16))
        vault.stageResult(current,raw)
        val saved=requireNotNull(draft.draft).copy(tripName="我手动改过的草堂")
        vault.keepEdits(current,cloudCodec.encodeToString(com.example.tripexecutor.data.StructuredItinerary.serializer(),saved))
        val api=CloudTransport{req,_->
            if(req.path.endsWith("/result"))testResult(revision=2)
            else current.testReceipt("completed",2,true)
        }
        CloudSync(vault,api).sync(current,publish={})
        val restarted=disk()
        val all=restarted.list()
        assertEquals(2,all.size)
        val fork=all.single{it.userCopy}
        assertTrue(fork.localOnly)
        assertFalse(fork.needsSync)
        assertFalse(fork.canAdd)
        assertNull(fork.remote)
        val sync=CloudSync(restarted,api)
        assertEquals("我手动改过的草堂",sync.read(fork).draft?.tripName)
        assertEquals("草堂的一天",sync.read(all.single{!it.userCopy}).draft?.tripName)
        assertEquals(fork.key,restarted.forkEdited(current).key)
        assertEquals(2,disk().list().size)
    }

    @Test fun supplementalVersionsUndoInReverseOrderWithoutNewCreates()=runBlocking {
        val initial=testJob()
        val vault=disk();register(vault)
        var current=initial.advanceCloud(initial.testReceipt("running"))
        val keys=mutableSetOf<String>()
        val calls=mutableListOf<String>()
        val transport=CloudTransport{req,_->
            assertTrue(keys.add(requireNotNull(req.idem)))
            calls.add(req.path.substringAfterLast('/'))
            initial.testReceipt(if(req.path.endsWith("/undo"))"paused" else "queued",current.version+1)
        }
        suspend fun command(name:String,text:String){
            val staged=current.withAction(name,text)
            vault.save(staged)
            val reopened=disk()
            CloudSync(reopened,transport).sync(reopened.list().single(),{current=requireNotNull(it)})
        }
        command("supplement","第一天晚出门")
        command("supplement","第二天少走路")
        command("undo","")
        assertEquals(listOf("第一天晚出门"),current.supplements)
        command("undo","")
        assertTrue(current.supplements.isEmpty())
        assertEquals(5,current.version)
        assertEquals(listOf("supplement","supplement","undo","undo"),calls)
        assertFalse(current.canUndo)
        assertTrue(runCatching{current.withAction("undo")}.isFailure)
    }

    @Test fun emptyLocalInboxUsesOnlyTheSameInstallationAndNeverPostsAnotherPlan()=runBlocking{
        val user=disk()
        register(user)
        val identity=checkNotNull(user.identity)
        val primary=File(root,"identity")
        val second=File(root,"identity-recovery")
        assertFalse(primary.readBytes().contentEquals(second.readBytes()))
        // Model the two independent crash cases: an empty first envelope
        // and a missing local job marker. No network secrets are involved.
        primary.writeBytes(ByteArray(0))
        val restored=disk()
        assertEquals(identity.client,restored.identity?.client)
        assertEquals(identity.token,restored.identity?.token)
        assertTrue(primary.length()>0)
        assertTrue(restored.list().isEmpty())
        val seed=testJob()
        val snapshot=JsonObject(seed.testReceipt("completed",1,true)+mapOf(
            "search" to JsonPrimitive(true),"routes" to JsonPrimitive(true),
            "model" to JsonPrimitive("gpt-6.2-sol"),"intent" to JsonPrimitive("plan")))
        val reads=mutableListOf<String>()
        val service=CloudSync(restored,CloudTransport{request,who->
            assertEquals("GET",request.method)
            assertEquals(identity.token,who.token)
            reads.add(request.path)
            when{
                request.path=="/plans"->buildJsonObject{put("plans",JsonArray(listOf(snapshot)))}
                request.path.endsWith("/result")->testResult()
                request.path.endsWith("/events?after=0")->snapshot
                else->error("unexpected operation")
            }
        })
        service.discover{restored.save(checkNotNull(restoreCloudJob(it,100)))}
        val found=disk().list().single()
        assertTrue(found.unread && found.needsResult && found.accepted && found.search && found.routes)
        assertFalse(found.approved || found.autoReviewPending)
        assertEquals("plan",found.intent)
        assertEquals("gpt-6.2-sol",found.model)
        service.sync(found,publish={})
        val received=disk().list().single()
        assertTrue(received.unread)
        assertFalse(received.needsSync)
        assertEquals("草堂的一天",service.read(received).draft?.tripName)
        assertEquals(3,reads.size)
        // Losing just the companion file upgrades a 6.x/early 7.0 vault
        // without changing the credentials or the encrypted result.
        assertTrue(second.delete())
        assertEquals(identity.client,disk().identity?.client)
        assertTrue(second.length()>0)
        val legacyMeta=checkNotNull(restoreCloudJob(seed.testReceipt("completed",1,true),100))
        assertFalse(legacyMeta.search || legacyMeta.routes || legacyMeta.approved)
        assertEquals("preview",legacyMeta.intent)
    }

    @Test fun enrolledIdentityWithoutItsConfirmationCanDiscoverButNeverSubmit()=runBlocking{
        val storage=disk()
        val owner=storage.ensureIdentity()
        val calls=mutableListOf<String>()
        val machine=CloudSync(storage,CloudTransport{request,identity->
            assertEquals(owner.client,identity.client)
            calls.add(request.path)
            when(request.path){
                "/enroll"->enrolment
                "/plans"->{assertEquals("GET",request.method);buildJsonObject{put("plans",JsonArray(emptyList()))}}
                else->error("no create or control permitted")
            }
        })
        machine.discover{error("empty history")}
        assertEquals(listOf("/enroll","/plans"),calls)
        assertEquals("4".repeat(64),disk().identity?.token)
    }

    @Test fun encryptedVaultRecoversExactlyOneJobAndRejectsTamper(){
        val vault=disk()
        val request=frozen()
        val identity=vault.ensureIdentity()
        register(vault)
        vault.stage(request)
        assertTrue(runCatching{vault.stage(request)}.isFailure)
        val reopened=disk()
        assertEquals(identity.client,reopened.identity?.client)
        assertEquals("4".repeat(64),reopened.identity?.token)
        val pending=reopened.list().single()
        assertFalse(pending.accepted)
        assertArrayEquals(request.body,reopened.request(pending))
        root.listFiles().orEmpty().filter{it.isFile}.forEach{file->
            val value=file.readBytes().decodeToString()
            listOf("杜甫","我的资料","远离人群",pending.question,identity.client,"4".repeat(64)).forEach{
                assertFalse("Sensitive input in "+file.name,value.contains(it))
            }
        }
        val invalid=File(root,pending.key+"-request")
        val bytes=invalid.readBytes()
        bytes[bytes.lastIndex]=(bytes.last()+1).toByte()
        invalid.writeBytes(bytes)
        assertTrue(runCatching{disk().request(pending)}.isFailure)
        assertEquals(pending,disk().list().single())
        assertTrue(runCatching{CloudVault.at(root,SecretKeySpec(ByteArray(32){5},"AES"))}.isFailure)
    }

    @Test fun ciphertextCannotMoveBetweenAccountDirectoriesOrJobIds(){
        val ownerA=File(root,CloudVault.owner("first"))
        val ownerB=File(root,CloudVault.owner("second"))
        val vault=CloudVault.at(ownerA,key)
        vault.stage(frozen())
        ownerA.copyRecursively(ownerB)
        assertTrue(runCatching{CloudVault.at(ownerB,key)}.isFailure)
        val id=vault.list().single().key
        File(ownerA,id+"-job").copyTo(File(ownerA,UUID.randomUUID().toString()+"-job"))
        var invalid=0
        val records=vault.list{invalid++}
        assertEquals(1,invalid)
        assertEquals(1,records.size)
    }

    @Test fun droppedEnrollmentAndReceiptRetryOnlyTheFrozenRequest()=runBlocking{
        val submission=frozen()
        val seed=submission.job
        val first=disk()
        first.ensureIdentity()
        first.stage(submission)
        var enrollmentAttempts=0;var executions=0
        val nonces=mutableSetOf<String>()
        val clients=mutableSetOf<String>()
        val transport=CloudTransport{req,identity->
            clients.add(identity.client)
            when(req.path){
                "/enroll"->{
                    assertNull(identity.token)
                    if(++enrollmentAttempts==1)throw IOException("dropped registration")
                    enrolment
                }
                "/plans"->{
                    assertEquals("4".repeat(64),identity.token)
                    assertArrayEquals(submission.body,req.body)
                    assertEquals(seed.session,req.session)
                    assertEquals(seed.key,req.idem)
                    if(nonces.add(requireNotNull(req.idem))){
                        executions++
                        throw IOException("lost while returning 202")
                    }
                    seed.testReceipt("queued")
                }
                else->error("Unexpected path")
            }
        }
        repeat(2){
            val reopened=disk()
            CloudSync(reopened,transport).sync(reopened.list().single(),publish={})
            val persisted=disk().list().single()
            assertNull(persisted.acceptedLabel)
            assertTrue(persisted.needsSync)
            assertTrue(persisted.failure.contains("尚不能关机"))
        }
        val resumed=disk()
        CloudSync(resumed,transport).sync(resumed.list().single(),publish={})
        val accepted=disk().list().single()
        assertEquals("云端已接收，可以关机",accepted.acceptedLabel)
        assertEquals(1,executions)
        assertEquals(1,clients.size)
        assertFalse(File(root,seed.key+"-request").exists())
        assertEquals(testPlanId,accepted.remote)
    }

    @Test fun disconnectedControlKeepsItsNonceUntilExplicitReceipt()=runBlocking{
        val vault=disk();register(vault)
        val seed=testJob()
        val pending=seed.advanceCloud(seed.testReceipt("running")).withAction("supplement","第二天慢一点")
        vault.save(pending)
        val actions=mutableSetOf<String>()
        val api=CloudTransport{req,_->
            assertEquals("/plans/"+testPlanId+"/supplement",req.path)
            assertEquals("第二天慢一点",Json.parseToJsonElement(requireNotNull(req.body).decodeToString()).jsonObject.cloudString("text"))
            if(actions.add(requireNotNull(req.idem)))throw IOException("command received, reply lost")
            seed.testReceipt("queued",revision=2)
        }
        CloudSync(vault,api).sync(pending,publish={})
        val retry=disk().list().single()
        assertEquals(pending.command,retry.command)
        assertTrue(retry.supplements.isEmpty())
        CloudSync(disk(),api).sync(retry,publish={})
        val latest=disk().list().single()
        assertEquals(1,actions.size)
        assertNull(latest.command)
        assertEquals(listOf("第二天慢一点"),latest.supplements)
        assertEquals(2,latest.version)
        val undo=latest.withAction("undo")
        assertNotEquals(pending.command?.key,undo.command?.key)
        assertTrue(undo.acknowledgeAction(seed.testReceipt("paused",3)).supplements.isEmpty())
    }

    @Test fun foregroundRestartFetchesAllEventsAndOneVerifiedResult()=runBlocking{
        val seed=testJob()
        val vault=disk();register(vault)
        vault.save(seed.advanceCloud(seed.testReceipt("running")))
        val result=testResult()
        val requested=mutableListOf<String>()
        val api=CloudTransport{req,_->
            requested.add(req.path)
            when{
                req.path.endsWith("/result")->result
                req.path.contains("/events?after=")->{
                    val cursor=req.path.substringAfter("after=").toLong()
                    val end=minOf(cursor+100,212L)
                    JsonObject(seed.testReceipt("completed",result=true)+mapOf(
                        "resultDigest" to requireNotNull(result["digest"]),
                        "events" to buildJsonArray{
                            for(i in cursor+1..end)add(buildJsonObject{
                                put("seq",i);put("type","route");put("message","核对地点 "+i)
                            })
                        },
                        "next" to JsonPrimitive(end)
                    ))
                }
                else->error("Should not resubmit")
            }
        }
        val restarted=CloudSync(disk(),api)
        var delivered=0
        restarted.sync(disk().list().single(),publish={}){_,_->delivered++}
        val saved=disk().list().single()
        assertEquals(212L,saved.cursor)
        assertEquals(120,saved.events.size)
        assertEquals((93L..212L).toList(),saved.events.map{it.seq})
        assertEquals(1,delivered)
        assertEquals(4,requested.size)
        assertEquals(1,requested.count{it.endsWith("/result")})
        assertFalse(saved.needsSync)
        assertTrue(saved.unread)
        assertNotNull(saved.brief)
        val offline=CloudSync(disk(),CloudTransport{_,_->error("No connection expected")})
        val cached=offline.read(saved)
        assertEquals("草堂的一天",cached.draft?.tripName)
        assertEquals("北门",cached.draft?.days?.single()?.items?.first()?.guidance?.first()?.action)
    }

    @Test fun unreadOlderResultSurvivesInvalidOrUnavailableRevision()=runBlocking{
        val seed=testJob()
        val result=testResult()
        val running=seed.advanceCloud(seed.testReceipt("running",result=true))
        val saved=running.copy(brief=running.decodeResult(result).brief,resultVersion=1,
            resultStatus="running",resultStamp=result.cloudString("digest").orEmpty().take(16))
        val file=disk();register(file);file.stageResult(saved,result)
        val malformed=CloudTransport{req,_->
            if(req.path.contains("/events?"))seed.testReceipt("completed",2,true)
            else JsonObject(testResult(revision=2)+("digest" to JsonPrimitive("tampered")))
        }
        CloudSync(file,malformed).sync(saved,publish={})
        val failed=disk().list().single()
        assertTrue(failed.requiresAction)
        assertEquals(1,failed.resultVersion)
        assertEquals(2,failed.version)
        assertNotNull(CloudSync(disk(),malformed).read(failed).draft)
    }

    @Test fun historyPaginationUsesStableIntegerCursorAndDoesNotExposeSecrets()=runBlocking{
        val vault=disk();register(vault)
        val paths=mutableListOf<String>()
        val seed=testJob()
        val transport=CloudTransport{req,identity->
            paths.add(req.path)
            assertNotNull(identity.account)
            assertFalse(identity.toString().contains(identity.client))
            when(req.path){
                "/plans"->buildJsonObject{put("plans",JsonArray(listOf(seed.testReceipt("running"))));put("next",9007199254740993L)}
                "/plans?before=9007199254740993"->buildJsonObject{put("plans",JsonArray(listOf(seed.testReceipt("paused"))))}
                else->error("Unexpected cursor")
            }
        }
        val seen=mutableListOf<String>()
        CloudSync(vault,transport).discover{seen.add(requireNotNull(it.cloudString("status")))}
        assertEquals(listOf("running","paused"),seen)
        assertEquals(2,paths.size)
    }

    @Test fun expiredPendingSubmissionDoesNotCreateANewPaidRequest()=runBlocking{
        val seed=testJob().copy(created=System.currentTimeMillis()-CLOUD_TTL_MILLIS)
        val request=frozen(seed)
        val vault=disk();register(vault);vault.stage(request)
        val api=CloudTransport{_,_->error("No replay allowed")}
        CloudSync(vault,api).sync(request.job,publish={})
        val expired=disk().list().single()
        assertEquals("unknown",expired.status)
        assertFalse(expired.needsSync)
        assertFalse(expired.accepted)
    }

    @Test fun pauseRequestedAndPaidUnknownNeverPretendToBeFrozen()=runBlocking{
        val seed=testJob()
        val vault=disk();register(vault)
        var current=seed.advanceCloud(seed.testReceipt("running"))
        val pause=current.withAction("pause")
        vault.save(pause)
        val transport=CloudTransport{req,_->
            if(req.path.endsWith("pause"))seed.testReceipt("pause_requested")
            else seed.testReceipt("unknown")
        }
        CloudSync(vault,transport).sync(pause,{current=requireNotNull(it)})
        assertEquals("pause_requested",current.status)
        assertTrue(current.inFlight)
        assertTrue(current.needsSync)
        val interrupt=current.withAction("pause",interrupt=true)
        assertTrue(requireNotNull(interrupt.command).body.contains("true"))
        CloudSync(vault,transport).sync(current,{current=requireNotNull(it)})
        assertEquals("unknown",current.status)
        assertFalse(current.needsSync)
        assertTrue(runCatching{current.withAction("resume")}.isFailure)
    }

    @Test fun revocationRequiresServerConfirmationAndFreshIdentityOnReenable()=runBlocking{
        val vault=disk();register(vault)
        val previous=requireNotNull(vault.identity)
        val denied=CloudSync(vault,CloudTransport{_,_->buildJsonObject{put("revoked",false)}})
        assertTrue(runCatching{denied.revoke()}.isFailure)
        assertEquals(previous.client,vault.identity?.client)
        val granted=CloudSync(vault,CloudTransport{req,id->
            assertEquals("/revoke",req.path)
            assertEquals(previous.token,id.token)
            buildJsonObject{put("revoked",true)}
        })
        granted.revoke()
        vault.persistIdentity(null)
        assertNull(disk().identity)
        assertNotEquals(previous.client,disk().ensureIdentity().client)
    }
}

