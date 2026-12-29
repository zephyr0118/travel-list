package com.example.tripexecutor.ui

import com.example.tripexecutor.domain.Book
import com.example.tripexecutor.domain.safeText
import java.util.UUID
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.*

internal fun CloudJob.withAction(name:String,text:String="",interrupt:Boolean=false,limit:Int?=null):CloudJob {
    require(accepted && command==null && !localOnly)
    require(limit==null || name=="albumFill" && limit in 1..999)
    val valid=when(name) {
        "supplement"->canAdd && text.isNotBlank() && text.length<=4096 &&
            !text.personalTravelData() && !forbiddenCredential.containsMatchIn(text) && text.lineSequence().all(::safeText)
        "undo"->canUndo
        "pause"->status=="queued" || !legacy && (status=="running" || interrupt && status=="pause_requested")
        "cancel"->(active || status=="partial") && status!="stopping"
        "resume"->status=="paused" || !legacy && status=="partial"
        "albumPause"->acceptsAlbum && albumRunning
        "albumFill"->canFillSights
        "albumCached"->canFillSights && albumState=="done" && albumSerial>0
        "albumResume"->acceptsAlbum && albumState=="paused"
        "albumCancel"->acceptsAlbum && (albumRunning || albumState=="paused")
        "delete"->!legacy && !active
        else->false
    }
    require(valid)
    val body=buildJsonObject{
        if(name=="supplement")put("text",text.trim())
        if(name=="supplement" && status=="waiting" && clarification!=null)put("answerTo",version)
        if(name=="pause" && interrupt)put("interrupt",true)
        if(name in albumActions){
            put("version",version);put("digest",requireNotNull(brief).digest)
            put("action",name.removePrefix("album").lowercase())
            if(name=="albumFill")listOfNotNull(artLimit,limit).minOrNull()?.let{
                require(it in 1..999);put("artLimit",it)
            }
        }
    }.toString()
    val action=CloudAction(name,UUID.randomUUID().toString(),body)
    return copy(command=action,failure="",failures=0,retryAt=0,requiresAction=false)
        .trace("本机记录"+action.actionLabel())
}

internal fun CloudJob.acknowledgeAction(packet:JsonObject):CloudJob {
    val action=requireNotNull(command)
    val next=advanceCloud(packet)
    if(action.name in setOf("supplement","undo") && !legacy && next.version<=version)
        throw CloudFailure("版本尚未更新，继续核对这次操作",code=409)
    val extras=when(action.name){
        "supplement"->supplements+requireNotNull(Json.parseToJsonElement(action.body).jsonObject.cloudString("text"))
        "undo"->supplements.dropLast(1)
        else->supplements
    }
    return next.copy(command=null,supplements=extras,allowArt=allowArt || action.name=="albumFill",
        artLimit=if(action.name=="albumFill")Json.parseToJsonElement(action.body).jsonObject
            .cloudLong("artLimit")?.toInt() ?: artLimit else artLimit,
        heldSupplement=if(action.name=="supplement")"" else heldSupplement)
        .trace("已确认"+action.actionLabel())
}

/** No Android lifecycle dependency. A command or a creation can outlive a
 * process. The complete payload and its own nonce remain durable until a
 * matching server snapshot is committed. */
internal class CloudSync(
    val vault:CloudVault,private val transport:CloudTransport,
    private val legacyIdentity:()->CloudIdentity?={null}
) {
    private val enrollLock=Mutex()
    private suspend fun access(legacy:Boolean=false,register:Boolean=false):CloudIdentity{
        if(legacy)return withContext(Dispatchers.IO){legacyIdentity()} ?: throw cloudHttpError(401)
        return enrollLock.withLock{
            val identity=vault.identity ?: throw cloudHttpError(401)
            if(identity.token!=null)return@withLock identity
            if(!register)throw cloudHttpError(401)
            val reply=transport.request(CloudRequest("POST","/enroll","{}".encodeToByteArray()),identity)
            val confirmed=identity.registered(reply)
            withContext(Dispatchers.IO){vault.persistIdentity(confirmed)}
            confirmed
        }
    }

    suspend fun checkDeparture(task:DepartureGrant):JsonObject {
        val identity=access()
        val reply=transport.request(task.request(),identity)
        currentCoroutineContext().ensureActive()
        check(vault.identity===identity)
        return reply
    }

    /** A preflight GET may already contain the road we need. Do not send
     * another segment request. Use exactly the manual lookup's validation
     * and cache, with an extra guard against older or replayed readings. */
    suspend fun retainDepartures(job:CloudJob,grant:DepartureGrant,reply:JsonObject,
                                 readBook:suspend ()->Book?,allowed:()->Boolean){
        grant.retainCurrentRoads(job,reply,
            links={read(job,edits=false).bundle(job).segments.values},
            readBook=readBook,allowed=allowed,write={vault.keepNewerSegment(job,it)})
    }

    suspend fun searchPublicPlace(request:CloudRequest):JsonObject {
        require(request.path=="/places")
        val identity=access()
        val reply=transport.request(request,identity)
        currentCoroutineContext().ensureActive()
        check(vault.identity===identity)
        return reply
    }

    suspend fun discover(receive:suspend (JsonObject)->Unit) {
        if(vault.identity==null)return
        // Registration can itself have been interrupted after the server
        // recorded this client. Resolve the SAME installation, never mint
        // a replacement or resubmit a plan just to list its results.
        val identity=access(register=true)
        var before:Long?=null
        do {
            currentCoroutineContext().ensureActive()
            val path="/plans"+(before?.let{"?before="+it} ?: "")
            val packet=transport.request(CloudRequest("GET",path),identity)
            val page=packet.cloudList("plans")
            page.filterIsInstance<JsonObject>().forEach{receive(it)}
            val next=packet.cloudLong("next") ?: break
            if(next<=0 || before!=null && next>=before || page.isEmpty())break
            before=next
        }while(true)
    }

    suspend fun revoke(){
        val current=vault.identity ?: return
        // An interrupted registration may have a server-side owner already.
        val identity=if(current.token==null)access(register=true) else current
        val packet=transport.request(CloudRequest("POST","/revoke","{}".encodeToByteArray(),
            UUID.randomUUID().toString()),identity)
        if(packet.cloudBool("revoked")!=true)throw CloudFailure("撤销尚未确认，请稍后重试",true)
    }

    /** An explicit mode tap is one read. Do not enrol, repair, queue or
     * retry; those operations belong to the separate planning workflow. */
    suspend fun compareSegment(job:CloudJob,view:SegmentView,mode:String,refresh:Boolean):JsonObject {
        if(!job.permitsSegment())throw CloudFailure("原稿未授权查询交通，仍可查看已保存的行程。",true)
        val request=job.segmentRequest(view,mode,refresh)
        val identity=access()
        withContext(Dispatchers.IO){vault.requireSegment(job)}
        val reply=try{
            transport.request(request,identity)
        }catch(error:CloudFailure){
            val reason=when(error.code){
                404 -> "此稿已过期或当前服务不支持查询，请使用地图核对。"
                409 -> "原稿或授权已变化，请先核对当前行程。"
                422 -> "出入口或出发时区需要核对，请使用地图确认。"
                429 -> "本次查询繁忙或已到限额，请稍后再查。"
                else -> throw error
            }
            throw CloudFailure(reason,true,error.code,error.retryAfter)
        }catch(_:java.io.IOException){
            throw CloudFailure("暂未连上行程服务，已保留原路线。")
        }
        val route=reply["route"] as? JsonObject ?: throw CloudFailure("未收到可核对的路线。")
        if(route.cloudString("status")!="routed"){
            val note=when(route.cloudString("code")){
                "need_entry","unresolved" -> "请先核对双方出入口。"
                "budget","limited","exhausted","busy","circuit" -> "暂时无法补查这段交通，请稍后再试。"
                else -> if(mode=="公交")"未取得可核实的换乘方案，请向运营方核对班次。" else "暂未查到这段路线，请在地图中确认。"
            }
            val limited=route.cloudString("code") in setOf("budget","limited","exhausted","busy","circuit")
            throw CloudFailure(note,code=if(limited)429 else 0)
        }
        return reply
    }

    suspend fun read(job:CloudJob,edits:Boolean=true,repair:Boolean=false):CloudResult=withContext(Dispatchers.IO){
        val result=try{job.decodeResult(vault.readResult(job),stored=true)}
        catch(cancelled:CancellationException){throw cancelled}
        catch(_:Exception){
            if(!repair || !job.accepted || job.legacy || job.localOnly || job.command!=null ||
                job.version!=job.resultVersion || job.status!="completed" || job.brief==null)
                throw CloudFailure("本机成稿未能读取，已保留原文件。请联网后重新打开。",true)
            // Recovery can perform a single authenticated GET. Never enqueue,
            // enrol or repeat a billed model operation to repair the cache.
            val reply=transport.request(job.resultRequest(),access())
            val recovered=job.decodeResult(reply,stored=true)
            currentCoroutineContext().ensureActive()
            vault.repairResult(job,reply)
            recovered
        }
        if(edits)result.restoreEdited(vault.edited(job)) else result
    }

    // This optional GET runs after delivery and outside the result's transaction.
    // It can neither replace the plan nor enqueue a model call.
    suspend fun fetchAlbum(job:CloudJob):CloudJob {
        require(job.albumReady && job.command==null)
        val cached=if(job.albumPending>0 && job.albumSaved==job.albumSerial)
            withContext(Dispatchers.IO){vault.album(job)} else null
        val packet=cached ?: transport.request(CloudRequest("GET",job.remotePath()+"/album"),access())
        val serial=packet.validateAlbum(job,job.albumSerial)
        val next=job.copy(albumSaved=serial,albumSerial=serial,albumState=packet.cloudString("state")!!,albumFailures=0)
        var pending=0
        if(job.allowArt && !job.sensitive) {
            val proof=requireNotNull(job.brief).digest
            val requested=packet.cloudList("entries").filterIsInstance<JsonObject>()
                .filter{it.cloudString("kind")=="illustration" && it.cloudBool("separate")==true}
                .mapNotNull{it.cloudString("sha256")}.distinct()
            // Artwork is optional. A broken image must not withhold the rest
            // of the gallery. Retain verified bytes across retry and restart.
            var offline=false
            for(hash in requested){
                if(withContext(Dispatchers.IO){vault.imageBytes(job,hash)!=null})continue
                if(offline){pending++;continue}
                try {
                    val image=transport.request(CloudRequest("GET",job.remotePath()+"/album?image=$hash&digest=$proof"),access())
                    withContext(Dispatchers.IO){vault.keepImage(next,hash,image)}
                } catch(e:CancellationException){throw e}
                catch(e:CloudFailure){
                    if(e.code in setOf(401,403,409))throw e
                    pending++
                    offline=e.code==429 || e.code==503
                } catch(_:java.io.IOException){pending++;offline=true}
                catch(_:IllegalArgumentException){pending++}
            }
        }
        val saved=next.copy(albumPending=pending,albumFailures=if(pending>0)job.albumFailures+1 else 0)
        withContext(Dispatchers.IO){vault.keepAlbum(saved,packet)}
        return saved
    }

    /** Caller serializes by job key. A slow job cannot stall another job's
     * pause or cancellation. The callback runs only AFTER the disk commit. */
    suspend fun sync(
        initial:CloudJob,
        publish:(CloudJob?)->Unit,
        preserve:(CloudJob)->Unit={},
        materialized:suspend (CloudJob,CloudResult)->Unit={_,_->}
    ) {
        var state=initial
        suspend fun recorded(next:CloudJob,write:()->Unit={vault.save(next)}) {
            currentCoroutineContext().ensureActive()
            if(next!=state)withContext(Dispatchers.IO){write()}
            state=next
            publish(next)
        }
        suspend fun removed(){
            withContext(Dispatchers.IO){vault.discard(state)}
            publish(null)
        }
        if(state.localOnly)return
        try{
            if(!state.accepted && state.frozenTooOld){
                recorded(state.copy(status="unknown",localOnly=true,requiresAction=true,unread=true,
                    failure="已超过回执保留期，无法安全重发。请先核对云端记录。"))
                return
            }
            if(state.accepted)recorded(state.restarted())
            val identity=access(state.legacy,register=!state.accepted)
            when{
                !state.accepted->{
                    val body=withContext(Dispatchers.IO){vault.request(state)}
                    val attempt=if(state.attempted)state.attempt+1 else 1
                    recorded(state.copy(attempted=true,attempt=attempt).trace("按原提交编号发送"))
                    val packet=transport.request(state.sendRequest(body),identity)
                    val received=state.advanceCloud(packet).trace("收到云端回执")
                    recorded(received){vault.acknowledge(received)}
                }
                state.command!=null->{
                    val packet=transport.request(state.commandRequest(),identity)
                    if(state.command?.name=="delete"){removed();return}
                    recorded(state.acknowledgeAction(packet))
                }
                else->{
                    do{
                        val before=state.cursor
                        val packet=transport.request(state.pollRequest(),identity)
                        val advanced=state.advanceCloud(packet,eventPage=true)
                        recorded(advanced)
                        // A page may contain only filtered events. The server
                        // cursor alone determines which page comes next.
                        if(state.cursor<=before || packet.cloudList("events").size<100)break
                    }while(true)
                }
            }
            if(state.needsResult){
                val reply=transport.request(state.resultRequest(),identity)
                val packet=if(!state.legacy)reply else withContext(Dispatchers.Default){
                    val text=cloudText(reply)
                    if(text.isBlank())throw CloudFailure("旧任务尚未返回完整日程，请重新取回",true)
                    buildJsonObject{put("plan",Json.parseToJsonElement(text));put("version",state.version)}
                }
                val result=withContext(Dispatchers.Default){state.decodeResult(packet)}
                val stamp=if(state.legacy)"" else result.brief.digest.take(16)
                val same=state.resultVersion==state.version && state.resultStamp==stamp
                if(!same && state.editedVersion!=null && state.editedVersion==state.resultVersion &&
                    !state.userCopy && !state.adoptedCurrent){
                    val local=withContext(Dispatchers.IO){vault.forkEdited(state)}
                    preserve(local)
                }
                val next=state.copy(resultVersion=state.version,resultStatus=state.status,brief=result.brief,
                    resultStamp=stamp,unread=true,editedVersion=state.editedVersion.takeIf{same},
                    failures=0,failure="",retryAt=0,requiresAction=false)
                val saved=next.trace("已核验并保存第 "+next.version+" 版")
                recorded(saved){vault.stageResult(saved,packet)}
                val view=if(next.editedVersion!=null)withContext(Dispatchers.IO){
                    result.restoreEdited(vault.edited(next))
                }else result
                materialized(saved,view)
            }
        }catch(e:CancellationException){throw e}
        catch(e:Exception){
            if(e is CloudFailure && e.code==403 && !state.legacy)throw e
            if(e is CloudFailure && e.code==404 && state.command?.name=="delete"){
                removed()
                return
            }
            if(state.command?.name=="albumCached" && e is CloudFailure && e.code in setOf(400,404,409)){
                recorded(state.copy(command=null,albumFailures=0,failure="实景缓存暂无可补内容，请核对最新行程。")
                    .trace("缓存实景未更新，保留原配图"))
            }else if(state.command?.name in albumActions && e is CloudFailure && e.code in setOf(404,409)){
                recorded(state.copy(command=null,albumFailures=0,failure=if(state.command?.name=="albumFill")
                    "没有可补绘的景点，或云端原稿已更新、过期。" else "").trace("配图状态已变化，正在核对"))
            }else if(state.acceptsAlbum && state.command==null && state.needsSync &&
                (e !is CloudFailure || e.code !in setOf(401,403))){
                recorded(state.copy(albumFailures=state.albumFailures+1,retryAt=System.currentTimeMillis()+30_000L))
            }else recorded(state.disconnected(e))
        }
    }
}
