package com.example.tripexecutor.ui

import com.example.tripexecutor.data.*
import com.example.tripexecutor.domain.*
import com.example.tripexecutor.provider.*
import java.time.LocalDate
import java.time.LocalTime
import java.util.UUID
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.*

internal const val TRAVEL_API="https://140.83.39.23/along-travel/v1"
internal const val UPLOAD_LIMIT=24*1024*1024
internal const val CLOUD_TTL_MILLIS=7*24*60*60*1000L
internal val cloudCodec=Json { ignoreUnknownKeys=true }
internal val cloudModels=linkedMapOf("auto" to "自动选择",ASTRA to "深度规划 · Astra",
    "gpt-6.2-sol" to "日常规划 · Sol 6.2","gpt-6.1-sol" to "轻量提取 · Sol 6.1")

/** The share receiver extracts links before passing the user's instruction
 * to Studio. Notes never grant permissions and never become instructions. */
@Serializable data class CloudNote(val text:String,val url:String?=null,val title:String?=null)

@Serializable internal data class CloudEvent(val seq:Long,val ts:Long,val type:String,val message:String,val version:Int=0)
@Serializable internal data class CloudTrace(val at:Long,val worker:String,val attempt:Int,val seq:Long,
    val event:String,val code:Int=0)
private val processEpoch=UUID.randomUUID().toString().take(8)
@Serializable internal data class CloudAction(val name:String,val key:String,val body:String)
@Serializable internal data class CloudBrief(val title:String,val cities:List<String>,val count:Int,
    val points:Int,val sources:Int,val pictures:Int,val heading:String,val days:Int,val digest:String,
    val currency:String="",val guideOnly:Boolean=false,val meter:CloudMeter?=null)

@Serializable internal data class CloudJob(
    val key:String,val session:String,val question:String,val created:Long,
    val trip:String?=null,val baseVersion:String?=null,val target:String?=null,
    val focusDay:String?=null,val dayOnly:Boolean=false,val appendTo:String?=null,
    val intent:String="plan",val sensitive:Boolean=false,val imported:Boolean=false,
    val model:String="auto",val search:Boolean=false,val routes:Boolean=false,
    val bodyDigest:String="",val attachmentDigest:String?=null,
    val legacy:Boolean=false,val remote:String?=null,val status:String="sending",
    val stage:String="",val progress:String="",val version:Int=0,val updated:Long=0,
    val cursor:Long=0,val events:List<CloudEvent> = emptyList(),val inFlight:Boolean=false,
    val hasResult:Boolean=false,val resultVersion:Int?=null,val resultStatus:String="",
    val brief:CloudBrief?=null,val unread:Boolean=false,val error:String="",
    val command:CloudAction?=null,val attempted:Boolean=false,val failures:Int=0,
    val retryAt:Long=0,val failure:String="",val requiresAction:Boolean=false,
    val adopted:String?=null,val adoptedVersion:Int?=null,val decision:String="",
    val supplements:List<String> = emptyList(),val attempt:Int=0,
    val editedVersion:Int?=null,val approved:Boolean=false,
    val localOnly:Boolean=false,val partialStamp:String="",val resultStamp:String="",
    val revisionId:String?=null,val adoptedStamp:String="",val seenThrough:Long=0L,
    val userCopy:Boolean=false,val autoChecked:String?=null,val heldSupplement:String="",
    val traces:List<CloudTrace> = emptyList(),val sessionTrip:String?=trip,
    val allowArt:Boolean=false,val albumState:String="",val albumSerial:Long=0,
    val albumSaved:Long=0,val albumFailures:Int=0,
    val clarification:PlanningQuestions?=null,val albumPending:Int=0,
    val routeEdition:Int=0,val priorityArt:Boolean=false,val artLimit:Int?=null
) {
    val accepted get()=remote!=null
    val pendingAppend get()=appendTo?.takeIf{imported && trip==null && adopted==null}
    fun belongsTo(owner:String?)=if(owner==null)sessionTrip==null && trip==null && adopted==null
        else trip==owner || sessionTrip==owner || adopted==owner || pendingAppend==owner
    val active get()=!localOnly && status in remoteActive
    val canAdd get()=!legacy && !localOnly && accepted &&
        (status in setOf("queued","running","paused","waiting","partial") ||
            status=="completed" && !adoptedCurrent && trip==null && !needsResult && !requiresAction)
    val canUndo get()=!legacy && !localOnly && accepted && supplements.isNotEmpty() &&
        status in setOf("queued","running","paused","waiting","partial","completed")
    val adoptedCurrent get()=adopted!=null && resultVersion!=null && adoptedVersion==resultVersion &&
        (adoptedStamp.isBlank() || adoptedStamp==resultStamp)
    // Undo preserves the processed marker to prevent a replay. Only a
    // presently applied receipt may supply private media and on-site walks.
    val resourceTrip get()=adopted?.takeIf{adoptedCurrent && decision!="已撤销"}
    val needsResult get()=hasResult && (resultVersion!=version || resultStatus!=status && status in remoteFinal ||
        partialStamp.isNotBlank() && partialStamp!=resultStamp)
    // The last incremental draft and the final result can have the same
    // revision number (and even the same map digest but a different guide).
    val confirmedFinal get()=status=="completed" && resultStatus=="completed" &&
        resultVersion==version && !needsResult && brief!=null
    val replacingDraft get()=!localOnly && !adoptedCurrent &&
        (status=="completed" && needsResult ||
            resultVersion!=null && (needsResult || active && version!=resultVersion))
    fun sameReceipt(other:CloudJob)=resultKey==other.resultKey && resultStatus==other.resultStatus
    val acceptsAlbum get()=confirmedFinal && pictureScope && routes && !localOnly && !userCopy &&
        editedVersion==null && decision!="已撤销"
    val albumRunning get()=albumState=="queued" || albumState=="working"
    val canFillSights get()=acceptsAlbum && accepted && !sensitive && !albumRunning && albumState!="paused" &&
        albumSaved==albumSerial && albumPending==0
    val albumReady get()=acceptsAlbum && (albumPending>0 ||
        albumSerial>albumSaved && (!albumRunning || albumSerial-albumSaved>=6))
    val needsSync get()=!localOnly && !requiresAction && (active || needsResult || command!=null ||
        acceptsAlbum && albumFailures<3 && (albumRunning || albumReady))
    val resultKey get()="$key-v"+(resultVersion ?: 0)+if(resultStamp.isBlank())"" else "-"+resultStamp
    val label get()=when {
        command!=null -> when(command.name) {
            "cancel"->"正在请求停止"
            "pause"->"正在请求暂停"
            "resume"->"正在请求继续"
            "supplement"->"正在提交补充"
            "undo"->"正在撤回补充"
            "delete"->"正在删除"
            "albumPause","albumResume","albumCancel","albumFill","albumCached"->"正在确认配图操作"
            else->"正在确认操作"
        }
        status=="sending" -> "尚未确认接收，请保持联网"
        status=="queued"->"等待云端开始"
        status=="running"->"云端规划中"
        status=="pause_requested"->"暂停中"
        status=="paused"->"已暂停"
        status=="stopping"->"正在停止"
        status=="cancelled"->"已停止"
        status=="partial"->"已完成部分行程"
        status=="waiting"->"等待你补充"
        status=="failed"->"规划未完成"
        status=="unknown"->"计费结果未知，未重新发送"
        status=="expired"->"云端保留期已过"
        status=="completed" && needsResult -> "成稿已完成，正在取回"
        brief?.guideOnly==true -> "攻略已保存，日程待复核"
        adoptedCurrent -> decision.ifBlank{"已保存到旅行"}
        userCopy -> "本机编辑稿"
        status=="completed"->"行程已完成"
        else->"等待同步"
    }
    val acceptedLabel get()=if(status in setOf("queued","running") && accepted && !legacy && command==null)
        "云端已接收，可以关机" else null
    val frozenTooOld get()=System.currentTimeMillis()-created>=
        if(legacy)6*86_400_000L else CLOUD_TTL_MILLIS-60*60*1000L
}

/** Local diagnostics use a process epoch, not a hardware identifier. No
 * original request text, note text, URLs, model deltas or tokens are logged. */
internal fun CloudJob.trace(label:String,code:Int=0,now:Long=System.currentTimeMillis()):CloudJob{
    val entry=CloudTrace(now,processEpoch,attempt,cursor,label,code)
    return copy(traces=(traces+entry).takeLast(48))
}

internal fun CloudJob.restarted()=if(accepted && traces.lastOrNull()?.worker!=processEpoch)
    trace("本机进程开始同步") else this

internal fun CloudAction.actionLabel()=when(name){
    "pause"->if(body.contains("interrupt"))"立即中断" else "暂停"
    "cancel"->"停止"
    "resume"->"继续"
    "undo"->"撤回补充"
    "supplement"->"补充要求"
    "delete"->"删除规划"
    "albumPause"->"暂停补图"
    "albumFill"->"为缺图景点补图"
    "albumCached"->"只补缓存实景"
    "albumResume"->"继续补图"
    "albumCancel"->"停止补图"
    else->"操作"
}

internal val remoteActive=setOf("sending","queued","running","pause_requested","paused","stopping","waiting")
internal val remoteFinal=setOf("completed","failed","partial","cancelled","unknown")
internal val remotePlanId=Regex("pln_[0-9a-f]{32}")
internal val legacyPlanId=Regex("tsk_[0-9a-f]{32}")
internal val clientId=Regex("[a-zA-Z0-9_-]{1,96}")
private val noteHosts=setOf("xhslink.com","www.xhslink.com","xiaohongshu.com",
    "www.xiaohongshu.com","m.xiaohongshu.com","www.rednote.com")
internal val forbiddenCredential=Regex("""(?i)(?:sk-|along_|ghp_)[a-z0-9_-]{16}|(?:authorization|cookie|x-client-token|xsec_token|api[_-]?key)\s*[:=]""")

internal fun JsonObject.cloudString(key:String)=(get(key) as? JsonPrimitive)?.contentOrNull
internal fun JsonObject.cloudBool(key:String)=(get(key) as? JsonPrimitive)?.booleanOrNull
internal fun JsonObject.cloudLong(key:String)=(get(key) as? JsonPrimitive)?.longOrNull
internal fun JsonObject.cloudList(key:String)=(get(key) as? JsonArray).orEmpty()

/** Machine payloads, control sequences and fragments of tools are never UI. */
internal fun String.cloudMessage(limit:Int=300):String {
    val value=trim().take(limit)
    if(value.startsWith("{") || value.startsWith("[{") || value.contains("@@PLAN") ||
        value.contains("@@PATCH") || value.contains("function_call") || value.contains("tool_calls") ||
        value.contains("data:image/") || value.contains("Bearer ",true)) return ""
    return value.lineSequence().filter{safeText(it)}.joinToString("\n").trim()
}

/** Snapshot fields can advance without a matching event page. The event
 * cursor advances only through a response to the actual events endpoint. */
internal fun CloudJob.advanceCloud(packet:JsonObject, eventPage:Boolean=false,
                                  now:Long=System.currentTimeMillis()):CloudJob {
    val id=requireNotNull(packet.cloudString("id"))
    require((if(legacy)legacyPlanId else remotePlanId).matches(id) && (remote==null || id==remote))
    val nextStatus=packet.cloudString("status")
    require(nextStatus!=null && nextStatus!="sending" && (nextStatus in remoteActive || nextStatus in remoteFinal))
    if(!legacy){
        packet.cloudString("sessionId")?.takeIf{it.isNotBlank()}?.let{require(it==session)}
        packet.cloudString("tripId")?.takeIf{it.isNotBlank()}?.let{require(it==trip)}
        packet.cloudString("baseVersion")?.takeIf{it.isNotBlank()}?.let{require(it==baseVersion)}
    }
    val stamp=packet.cloudDouble("updated_at")?.toLong() ?: updated
    val revision=packet.cloudLong("version")?.let{require(it in 0..Int.MAX_VALUE.toLong());it.toInt()} ?: version
    if(status=="cancelled" && nextStatus!="cancelled")return this
    val rows=if(eventPage)packet.cloudList("events").filterIsInstance<JsonObject>() else emptyList()
    // A page can be replayed or internally out of order. Never let its
    // cursor skip over an event we have not actually received, including
    // events omitted from display for privacy.
    val next=maxOf(cursor,rows.maxOfOrNull{it.cloudLong("seq") ?: 0} ?: 0)
    val backward=when(status){
        "running"->nextStatus=="queued"
        "pause_requested","paused"->nextStatus in setOf("queued","running")
        else->false
    }
    val stale=revision<version || revision==version && (stamp<updated ||
        stamp==updated && eventPage && next==cursor && command==null && backward ||
        status=="stopping" && nextStatus !in setOf("stopping","cancelled","unknown","failed") ||
        status in remoteFinal && nextStatus in remoteActive && command==null && eventPage)
    val incoming=rows.mapNotNull{row->
        val seq=row.cloudLong("seq")?.takeIf{it>cursor} ?: return@mapNotNull null
        val type=row.cloudString("type").orEmpty()
        if("reasoning" in type || type=="text_delta")return@mapNotNull null
        val label=(if(type=="waiting")"待补充行程要求" else row.cloudString("message")?.cloudMessage()).orEmpty().ifBlank {
            if(legacy && "web_search" in type)"正在核对公开资料" else ""
        }
        if(label.isBlank())return@mapNotNull null
        val eventVersion=row.cloudLong("version")?.takeIf{it in 1..Int.MAX_VALUE.toLong()}?.toInt() ?: revision
        CloudEvent(seq,row.cloudLong("ts") ?: now/1000,type.take(60),label,eventVersion)
    }.distinctBy{it.seq}.sortedBy{it.seq}
    val withEvents=copy(remote=id,cursor=next,events=(events+incoming).distinctBy{it.seq}.sortedBy{it.seq}.takeLast(120))
    if(stale)return withEvents
    val unreadEvent=(nextStatus!=status || revision!=version) && (nextStatus in remoteFinal || nextStatus=="waiting")
    val result=nextStatus=="completed" || (packet.cloudBool("hasResult") ?: (nextStatus=="partial" || hasResult))
    val keep=revision==version && nextStatus=="completed"
    val serial=packet.cloudLong("albumSerial")?.takeIf{it in 1..1_000_000 &&
        (!keep || it>=albumSerial) && !legacy && nextStatus=="completed"}
    val album=packet.cloudString("albumState")?.takeIf{serial!=null && it in albumStates}
    return withEvents.copy(status=nextStatus,updated=stamp,version=revision,
        albumState=album ?: if(keep)albumState else "",
        albumSerial=serial?.takeIf{album!=null} ?: if(keep)albumSerial else 0,
        albumSaved=if(keep)albumSaved else 0,albumFailures=if(keep)albumFailures else 0,
        albumPending=if(keep)albumPending else 0,
        stage=packet.cloudString("stage").orEmpty().take(80),
        progress=packet.cloudString("progress")?.cloudMessage(if(nextStatus=="waiting")480 else 300).orEmpty(),
        clarification=if(nextStatus=="waiting")packet.readQuestions() else null,
        error=packet.cloudString("error")?.takeUnless{it=="clarify"}?.cloudMessage().orEmpty(),
        inFlight=packet.cloudBool("inflight") ?: false,hasResult=result,
        partialStamp=packet.cloudString("resultDigest")?.takeIf{it.matches(Regex("[a-f0-9]{64}"))}?.take(16).orEmpty(),
        unread=unread || unreadEvent,failures=0,retryAt=0L,failure="",requiresAction=false)
}

internal fun List<CloudJob>.resumeThread(trip:String?,focus:String?)=firstOrNull{
    !it.legacy && !it.userCopy && it.target==focus && it.belongsTo(trip) && (it.active || it.unread)
}

internal fun CloudJob?.precedesLocalResume(last:Long?):Boolean =
    this!=null && !legacy && !userCopy && (active || created>=(last ?: 0L))

internal fun restoreCloudJob(snapshot:JsonObject,now:Long):CloudJob? {
    val id=snapshot.cloudString("id")?.takeIf(remotePlanId::matches) ?: return null
    val session=snapshot.cloudString("sessionId")?.takeIf(clientId::matches) ?: return null
    val created=snapshot.cloudDouble("created_at")?.times(1000)?.toLong()?.takeIf{it>0} ?: now
    // Recover the submission's own read permissions. In the absence of
    // metadata stay offline for media and never infer approval to write.
    val search=snapshot.cloudBool("search")==true
    val intent=snapshot.cloudString("intent")?.takeIf{it in setOf("plan","revise","preview")} ?: "preview"
    val preferred=snapshot.cloudString("model")?.takeIf{it in cloudModels} ?: "auto"
    return CloudJob(UUID.randomUUID().toString(),session,"已接收的云端规划",created,
        trip=snapshot.cloudString("tripId")?.takeIf{it.isNotBlank()},
        baseVersion=snapshot.cloudString("baseVersion")?.takeIf{it.isNotBlank()},
        intent=intent,remote=id,sensitive=true,model=preferred,search=search,
        routes=search && snapshot.cloudBool("routes")==true).advanceCloud(snapshot)
}

internal fun CloudNote.checkedNote():CloudNote {
    require(text.length<=120_000 && (text.isNotBlank() || !url.isNullOrBlank()))
    require(title==null || title.length<=240 && safeText(title))
    if(url!=null){
        val host=publicSourceHost(url)
        val parsed=java.net.URI(url)
        require(host in noteHosts && parsed.rawQuery==null && parsed.rawFragment==null &&
            parsed.rawPath.matches(Regex("/[a-zA-Z0-9_/-]{3,320}")))
    }
    require(!forbiddenCredential.containsMatchIn(text+title.orEmpty()))
    return this
}

internal data class CloudSubmission(
    val job:CloudJob,val body:ByteArray,val base:JsonObject?
)

internal fun freezeSubmission(seed:CloudJob,date:LocalDate,preferences:String,base:JsonObject?,
                              notes:List<CloudNote>,media:PreparedImages,refresh:Boolean):CloudSubmission {
    require(seed.model in cloudModels && clientId.matches(seed.session) && seed.key.length in 8..128)
    require(seed.question.isNotBlank() && seed.question.length<=120_000 &&
        !forbiddenCredential.containsMatchIn(seed.question+preferences) && seed.question.lineSequence().all{
        if(it.length<=4096)safeText(it) else it.windowed(4096,4000,true).all(::safeText)
    })
    require(seed.intent in setOf("plan","revise","preview"))
    val notesOnly=notes.map{it.checkedNote()}.distinct().toMutableList()
    if(media.text.isNotBlank())notesOnly.add(CloudNote(media.text,title="截图文字").checkedNote())
    if(notesOnly.size>32 || notesOnly.sumOf{it.text.length}>360_000)
        throw CloudFailure("每次最多 32 则资料、36 万字，请分批导入",true)
    if(media.slices.size>48 || media.visualPixels>75_000_000L)
        throw CloudFailure("截图展开后超出本次处理范围，请分批导入",true)
    val payload=buildJsonObject{
        val reference=preferences.trim().takeIf{it.isNotEmpty() && safeText(it)}
        if(seed.legacy && reference!=null)put("question",seed.question+"\n本会话偏好（本次要求优先） "+reference)
        else{
            put("question",seed.question)
            if(reference!=null)put("preferences",reference)
        }
        put("date",date.toString());put("sessionId",seed.session)
        seed.trip?.let{put("tripId",it)}
        seed.baseVersion?.let{put("baseVersion",it)}
        put("search",seed.search);put("routes",seed.routes && seed.search)
        if(seed.routes && seed.search && !seed.legacy){
            val authorized=seed.allowArt && !seed.sensitive && base==null && seed.trip==null &&
                seed.baseVersion==null && seed.intent=="plan" && notesOnly.isEmpty() && media.slices.isEmpty()
            put("media",when{!authorized->"real";seed.priorityArt->"priority";else->"complete"})
            if(authorized)seed.artLimit?.let{require(it in 1..999);put("artLimit",it)}
        }
        put("refresh",refresh);put("model",seed.model);put("intent",seed.intent)
        base?.let{put("base",it)}
        if(notesOnly.isNotEmpty())put("notes",cloudCodec.encodeToJsonElement(notesOnly))
        if(media.slices.isNotEmpty())put("images",buildJsonArray{
            media.slices.distinct().forEach{add("data:image/jpeg;base64,"+it)}
        })
    }.toString().encodeToByteArray()
    if(payload.size>UPLOAD_LIMIT-128*1024)throw CloudFailure("资料超过上传限制，请减少所选图片或分批导入",permanent=true)
    return CloudSubmission(seed.copy(bodyDigest=payload.fingerprint(),attachmentDigest=media.proof),payload,base)
}

internal class CloudFailure(val explanation:String,val permanent:Boolean=false,
                            val code:Int=0,val retryAfter:Long=0):Exception(explanation)

