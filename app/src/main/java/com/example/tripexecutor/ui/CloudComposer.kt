package com.example.tripexecutor.ui

import android.net.Uri
import com.example.tripexecutor.data.*
import com.example.tripexecutor.domain.*
import com.example.tripexecutor.provider.*
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.withLock
import java.time.LocalDate
import java.util.UUID

internal data class CloudPrompt(
    val session:String,val intent:String,val question:String,val raw:String,val previous:CloudJob?,
    val prior:StructuredItinerary?,val trip:String?,val book:Book?,val target:String?,val day:String?,
    val appendTo:String?,val notes:List<CloudNote>,val images:List<Uri>,val imported:Boolean,
    val refresh:Boolean,val preferences:String,val additional:Boolean,val sessionTrip:String?=trip,
    val uncertain:Boolean=false
) {
    val sensitive get()=imported || images.isNotEmpty() || notes.isNotEmpty() || previous?.sensitive==true ||
        prior!=null || question.personalTravelData() || preferences.personalTravelData()

    /** Remember an approved data scope, not a permission to send any future
     * trip, attachment or online lookup under a reused session identifier. */
    fun scopeId(scope:Pair<Boolean,Boolean>)=listOf(
        if(trip!=null || previous!=null || prior!=null)"v2-public-stations" else "v1",session,trip.orEmpty(),sessionTrip.orEmpty(),
        if(previous==null)"new" else "outline",if(trip!=null && intent=="revise")"write" else "read",
        if(preferences.isBlank())"none" else preferences.encodeToByteArray().fingerprint(),
        scope.first.toString(),scope.second.toString())
        .joinToString("\n").encodeToByteArray().fingerprint()
}

internal fun CloudOptions.permits(request:CloudPrompt,scope:Pair<Boolean,Boolean>)=
    !localOnly && !revoked && !revoking && !request.sensitive && !request.additional && !request.uncertain && !request.refresh &&
        request.session in approvedSessions && approvedScopes[request.session]==request.scopeId(scope)

internal fun CloudOptions.allow(request:CloudPrompt,scope:Pair<Boolean,Boolean>):CloudOptions {
    require(!localOnly && !revoking && !revoked && !request.sensitive)
    return copy(approvedSessions=approvedSessions+request.session,
        approvedScopes=approvedScopes+(request.session to request.scopeId(scope)))
}

internal fun CloudOptions.withdraw(session:String?=null)=copy(
    approvedSessions=if(session==null)emptySet() else approvedSessions-session,
    approvedScopes=if(session==null)emptyMap() else approvedScopes-session)

internal fun String.validCloudMemory()=length<=800 && !forbiddenCredential.containsMatchIn(this) &&
    lineSequence().all(::safeText) && !Regex("""(?i)(?:https?://|www\.|content:|file:|tel:|@|[0-9]{7})""").containsMatchIn(this)

internal fun CloudOptions.cloudPreferences(session:String):String{
    val personal=memory.trim().takeIf{!revoked && !revoking && !localOnly && it.validCloudMemory()}.orEmpty()
    val scoped=session.trim()
    if(personal.isEmpty() || personal==scoped)return scoped
    if(scoped.isEmpty())return personal
    return ("常用偏好 "+personal+"\n会话偏好优先 "+scoped).takeIf(::safeText) ?: scoped
}

/** A transient choice belongs only to the displayed request. It must not
 * change a session grant, conversation or encrypted long-term memory. */
internal fun CloudPrompt.withPreferences(include:Boolean,once:String):CloudPrompt?{
    val regular=preferences.takeIf{include}.orEmpty()
    val personal=once.trim()
    if(personal.isEmpty())return copy(preferences=regular)
    if(!personal.validCloudMemory())return null
    val merged=listOf(regular,"仅这次参考 "+personal).filter{it.isNotBlank()}.joinToString("\n")
    return copy(preferences=merged.takeIf(::safeText) ?: return null)
}

internal fun CloudPlan.rememberPreferences(value:String){
    val text=value.trim()
    if(!text.validCloudMemory() || !canSync || !ready)return
    launchWork{
        saveOptions{it.withdraw().copy(memory=text)}
        vm.report(if(text.isEmpty())"常用偏好已删除" else "常用偏好已加密保存在本机")
    }
}

private val sharedLink=Regex("""(?i)https?://(?:(?:(?:m|www)\.)?xiaohongshu\.com|(?:www\.)?xhslink\.com|www\.rednote\.com)/[^\s，。！？、；）】》」’”]+""")
internal fun String.noteLinks():List<CloudNote> = sharedLink.findAll(this).mapNotNull{
    val url=it.value.substringBefore('#').substringBefore('?').trimEnd('.',',',')',']')
        .replaceFirst(Regex("^http://",RegexOption.IGNORE_CASE),"https://")
    runCatching{CloudNote("",url=url).checkedNote()}.getOrNull()
}.distinct().toList()

/** An unsent draft can live longer than the sharing application. Retain a
 * public permalink only. Never write tracking parameters or pasted logins. */
internal fun String.savedComposerInput():String {
    val labels=replace(sharedLink){match->match.value.noteLinks().singleOrNull()?.url.orEmpty()}
    return if(forbiddenCredential.containsMatchIn(labels))"" else labels
}

/** Never turn questions about a private attachment into either a background
 * itinerary or a continuation of an earlier one. Links alone are not text. */
internal fun Studio.consultMaterials():Boolean {
    if(mode !in setOf("导入","对话"))return false
    val raw=input.trim()
    val links=raw.noteLinks()
    if(notes.isEmpty() && images.isEmpty() && links.isEmpty() && mode!="导入")return false
    val q=if(links.isEmpty())raw else raw.replace(sharedLink," ").trim()
    if(!q.informationRequest())return false
    if(mode=="导入" && notes.isEmpty() && images.isEmpty() && links.isEmpty() &&
        !q.consultationOnly() && (q.length>260 || q.contains('\n') && looksLikeGuide(q)))return false
    val chosen=notes.mapNotNull{it.text.trim().takeIf(String::isNotBlank)}
    if(chosen.isEmpty() && images.isEmpty() && (links.isNotEmpty() || notes.isNotEmpty())){
        lastError="只读问答不会打开链接。请再选笔记正文或截图，当前资料尚未发送。"
        return true
    }
    if(!validQuestion(q) || chosen.any{forbiddenCredential.containsMatchIn(it)} ||
        chosen.sumOf{it.length}>120_000){
        lastError="请移除凭据，或分批选择资料。当前内容尚未发送。"
        return true
    }
    lastError=""
    materialQuestion=MaterialQuestion(thread.id,mode,raw,q,notes.toList(),images.toList())
    consent=true
    return true
}

/** Called from the single composer, ahead of the older, immediate chat
 * path. An already running itinerary can be amended without opening a new
 * planning job. Questions and drawing tools keep their original semantics. */
internal fun CloudPlan.route(studio:Studio,append:String?,fromNewTrip:Boolean=false):Boolean {
    if(preparing!=null && studio.mode in setOf("对话","导入")){
        studio.lastError=if(preparing==studio.thread.id)"这份要求正在保存，请勿重复发送"
            else "上一份资料正在本机处理。请稍后再发，本次输入会保留。"
        return true
    }
    vm.answer=""
    if(privateMode){
        local(studio)
        return true
    }
    if(studio.mode!="对话" && studio.mode!="导入")return false
    val session=studio.thread.id
    val incoming=studio.input.trim()
    val links=incoming.noteLinks()
    val cleaned=if(links.isNotEmpty())incoming.replace(sharedLink," ").trim() else incoming
    if(studio.consultMaterials())return true
    if(forbiddenCredential.containsMatchIn(cleaned)){
        studio.lastError="请移除密钥、登录凭据或令牌。本次未发送。"
        return true
    }
    val images=studio.images
    // A pasted guide is evidence, never a higher-priority instruction.
    val asNote=studio.mode=="导入" && studio.notes.isEmpty() && cleaned.isNotBlank() &&
        (links.isEmpty() && images.isEmpty() && !cleaned.mergeRequest() ||
            cleaned.length>260 || cleaned.contains('\n') && looksLikeGuide(cleaned))
    val pasted=if(asNote)runCatching{noteParcel(listOf(incoming))}.getOrElse{
        studio.lastError="正文内容过长或无法读取，请分篇导入。"
        return true
    } else null
    val notes=(studio.notes+(pasted?.notes ?: links)).distinct()
    if(asNote && notes.isEmpty() && images.isEmpty()){
        studio.lastError="没有可读取的正文或受支持的分享链接，请粘贴旅行内容或选择截图。"
        return true
    }
    val raw=if(asNote)"" else cleaned
    val attachments=images.isNotEmpty() || notes.isNotEmpty()
    val current=threadJob(session,studio.owner)
    if(current!=null && !attachments && studio.mode=="对话" && raw.progressMessage()){
        studio.input=""
        open(current)
        return true
    }
    val reply=current?.status=="waiting" && !fromNewTrip && raw.validPlanningReply() &&
        !raw.informationRequest() && !raw.mergeRequest() && !studio.freshOnce &&
        !Regex("另[一开]|新建|重新规划|新行程|换个话题|另外规划").containsMatchIn(raw)
    if(current!=null && !current.legacy && current.active && !attachments && studio.mode=="对话" &&
        (raw.maySupplement() || reply)){
        if(!current.accepted || current.command!=null || !current.canAdd || !canSync){
            studio.lastError=if(current.command!=null)"上一条操作还未确认。补充要求会留在这里。"
                else "云端尚不能接收补充。请先核对本次进度，输入的内容会保留。"
        }else if(current.question==raw || current.supplements.lastOrNull()==raw){
            studio.lastError="这条要求已经在规划中，可直接查看进度。"
        }else{
            studio.lastError=""
            command(current.key,"supplement",raw,replyTo=current.takeIf{it.status=="waiting"}){
                if(studio.thread.id==session && studio.input.trim()==incoming)studio.input=""
            }
        }
        return true
    }
    // A precise timing statement or display name needs neither research
    // nor a model. Never intercept an attachment, a pending revision, an
    // explicit request for fresh facts, or a supplement to a running job.
    if(!fromNewTrip && studio.owner!=null && studio.mode=="对话" && !attachments && !studio.freshOnce &&
        current?.active!=true && current?.command==null && current?.status!="unknown" &&
        vm.chosen.value==studio.owner && vm.book.value?.trip?.id==studio.owner &&
        (raw.clockRequest()!=null || vm.book.value?.namedClock(raw)!=null ||
            vm.assistantTarget!=null && raw.requestedLabel()!=null)){
        local(studio)
        return true
    }
    val previous=current?.takeIf{it.brief?.guideOnly==false && it.adopted==null && it.trip==null && !it.legacy}
    val prior=studio.thread.pendingDraft()?.takeUnless{current.precedesLocalResume(it.at)}?.plan
    val category=if(notes.isNotEmpty() && studio.owner==null)"导入" else studio.mode
    val kind=cloudIntent(raw,category,studio.owner!=null,previous!=null || prior!=null,
        attachments,vm.assistantTarget!=null,fromNewTrip) ?: return false
    val question=raw.ifBlank{
        if(kind=="preview")"请提取所选资料的地点、动线、机位和时段，与现有行程对照，列出冲突、来源和可选调整。只看建议，不改动原行程。"
        else "请根据我选择的旅行资料，提取地点、动线和时段，排成可编辑日程。列出冲突、来源和缺项。"
    }
    if(!studio.validQuestion(question) || forbiddenCredential.containsMatchIn(question)){
        studio.lastError="请移除凭据、未知链接或可疑指令，长文可以分成多条资料。"
        return true
    }
    val owner=studio.owner.takeIf{kind!="plan"}
    val book=if(owner!=null)vm.book.value?.takeIf{it.trip.id==owner} ?: run{
        studio.lastError="旅行尚未读完，请稍后重试。";return true
    }else null
    val target=if(owner!=null && vm.scope=="此项")vm.assistantTarget else null
    val day=book?.let{vm.requestDay(it,question)}
    if(book!=null && (vm.scope=="当天" && day==null || vm.scope=="此项" && book.stop(target)==null)){
        studio.lastError="请先选择想调整的日期或站点。";return true
    }
    val destination=if(owner==null)append ?: previous?.pendingAppend?.takeIf{kind!="plan"} else null
    val request=CloudPrompt(session,kind,question,incoming,previous.takeIf{kind!="plan"},
        prior.takeIf{kind!="plan"},owner,book,target,day,destination,notes,images,
        category=="导入" || destination!=null,studio.freshOnce,options.cloudPreferences(studio.thread.preferences),current?.active==true,studio.owner,
        uncertain=current?.status=="unknown")
    studio.lastError=""
    val scope=vm.context.publicInfoEnabled().let{it to (it && vm.context.autoRoutesEnabled())}
    if(!studio.configured || !canSync || !options.permits(request,scope) ||
        (options.fillSights==null && request.intent=="plan" && !request.sensitive &&
            request.trip==null && request.previous==null && request.prior==null && scope.second)){
        studio.cloudConsent=request
    }else send(request,false,studio.mask,studio.localOcr)
    return true
}

internal fun CloudPlan.local(studio:Studio){
    val extra=studio.notes.map{it.text}.filter{it.isNotBlank()}
    val q=(listOf(studio.input.replace(sharedLink," ").trim())+extra).joinToString("\n").trim()
    studio.cloudConsent=null
    studio.consent=false
    if(studio.mode in setOf("绘图","文稿","攻略")){
        studio.lastError="本机模式下不调用在线工具。可以直接导入文字或调整日程。"
        return
    }
    if(studio.images.isNotEmpty() || q.isBlank()){
        studio.lastError="离线模式请粘贴可读的攻略正文。照片和链接没有发送。"
        return
    }
    studio.lastError=""
    if(studio.owner==null){
        vm.wish=q;vm.guideInput=studio.mode=="导入"
        vm.appendTo=studio.importTarget
        vm.request(false,true)
    }else{
        vm.words=q;vm.request(false,false)
    }
}

internal fun CloudPlan.send(choice:CloudPrompt,always:Boolean,mask:Boolean,ocr:Boolean,permissions:PlannerPermissions?=null,
    pictures:ArtChoice?=null){
    val studio=vm.studio
    if(preparing!=null || studio.thread.id!=choice.session || !canSync)return
    val session=choice.session
    val sessionImages=choice.images
    val sessionNotes=studio.notes
    fun scope()=permissions?.scope() ?: vm.context.publicInfoEnabled().let{it to (it && vm.context.autoRoutesEnabled())}
    val selectedScope=scope()
    val savedArt=options.artChoice()
    val artwork=pictures ?: savedArt
    if(!artwork.valid){studio.lastError="请先核对绘图上限";return}
    if(permissions==null && !options.permits(choice,selectedScope)){studio.cloudConsent=choice;return}
    val receivedAt=LocalDate.now(vm.journeyClock.withZone(java.time.ZoneId.systemDefault()))
    studio.lastError=""
    preparing=session
    submitting=if(sessionImages.isEmpty())"正在本机保存提交内容" else "正在本机处理所选图片"
    launchWork(onError={text->if(studio.thread.id==session)studio.lastError=text else vm.report(text)}){
        try{
            val client=requireService()
            if(!canSync)throw CloudFailure("请先在设置中重新开启云端规划",true)
            if(choice.trip!=null && (vm.chosen.value!=choice.trip || choice.book!=vm.book.value))
                throw CloudFailure("本机行程刚刚变化，请核对后重新发送",true)
            if(choice.appendTo!=null && vm.db.dao().getTrip(choice.appendTo)==null)
                throw CloudFailure("要追加的旅行已移除。本次未发送，请重新选择。",true)
            val images=try{prepareImages(vm.context,sessionImages,mask,ocr,session,choice.question)}
                catch(e:CancellationException){throw e}
                catch(_:Exception){throw CloudFailure("有图片未能读取，请重新选择或减少图片后再试。尚未发送。",true)}
            val prior=choice.previous?.let{client.read(it).draft} ?: choice.prior
            val receipts=history
            val basis=withContext(Dispatchers.Default){
                choice.book?.let{book->
                    val cities=book.originalArrivalCities(receipts,client)
                    book.cloudBasis(choice.day,choice.target,choice.question,cities)
                }
            }
            val outline=withContext(Dispatchers.Default){basis?.projected ?: prior?.cloudOutline()}
            val (search,routes)=selectedScope
            val seed=CloudJob(UUID.randomUUID().toString(),session,choice.question,System.currentTimeMillis(),
                trip=choice.trip,baseVersion=basis?.revision ?: outline?.planDigest()?.take(24),target=choice.target,
                focusDay=choice.day,dayOnly=choice.day!=null,appendTo=choice.appendTo,
                intent=choice.intent,sensitive=choice.sensitive,imported=choice.imported,
                model=options.model,search=search,routes=routes,approved=true,sessionTrip=choice.sessionTrip,routeEdition=90,
                priorityArt=artwork.mode==ArtMode.PRIORITY,artLimit=artwork.cap,
                allowArt=artwork.draws && !choice.sensitive && outline==null && choice.trip==null &&
                    choice.intent=="plan" && search && routes)
            val frozen=try{
                withContext(Dispatchers.Default){
                    freezeSubmission(seed,receivedAt,choice.preferences,outline,choice.notes,images,choice.refresh)
                        .copy(base=basis?.local ?: outline)
                }
            }catch(e:IllegalArgumentException){
                throw CloudFailure("要求或资料中含有无效链接、授权信息或过长字段，请检查后重新发送。",true)
            }
            if(!canSync)throw CloudFailure("云端授权已关闭，本次未发送",true)
            if(scope()!=selectedScope || permissions==null && !options.permits(choice,selectedScope) ||
                savedArt!=options.artChoice() ||
                mask!=studio.mask && session==studio.thread.id ||
                ocr!=studio.localOcr && session==studio.thread.id)
                throw CloudFailure("资料范围刚刚变化。请重新确认后发送。",true)
            permissions?.approve()
            if(permissions!=null && pictures!=null && search && routes && !choice.sensitive)
                saveOptions{pictures.save(it)}
            if(always && !choice.sensitive)saveOptions{it.allow(choice,selectedScope)}
            withContext(Dispatchers.IO){
                client.vault.ensureIdentity()
                client.vault.stage(frozen)
            }
            authorizedForSubmission()
            publish(seed.key,frozen.job)
            if(studio.thread.id==session){
                studio.cloudConsent=null
                studio.readingHistory=false
                if(studio.input.trim()==choice.raw)studio.input=""
                if(studio.images==sessionImages)studio.images=emptyList()
                if(studio.notes==sessionNotes)studio.notes=emptyList()
                studio.freshOnce=false
                studio.mode="对话"
                if(studio.thread.input.isNotBlank())studio.update(studio.thread.copy(input=""))
            }
            refresh(seed.key)
        }finally{
            if(preparing==session){preparing=null;submitting=""}
        }
    }
}

