package com.example.tripexecutor.ui

import com.example.tripexecutor.data.*
import com.example.tripexecutor.domain.*
import com.example.tripexecutor.provider.*
import java.time.Instant
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.*

internal fun CloudPlan.open(job:CloudJob){
    selected=job.key
    detail=null
    vm.go("规划进度")
    if(job.brief==null && job.unread)read(job.key)
    if(job.active || job.needsResult || job.command!=null)refresh(job.key)
}

private suspend fun CloudPlan.readForDisplay(job:CloudJob):CloudResult{
    fun checked()=get(job.key)?.takeIf{it.sameReceipt(job)}
        ?: throw CloudFailure("成稿已更新，请重新打开这一版",true)
    val client=requireService()
    val current=checked()
    // A slow event poll must not delay opening an intact encrypted draft.
    // Only a damaged cache needs to wait for the per-job writer lock.
    return try{client.read(current)}
    catch(error:CloudFailure){
        if(!canSync || current.localOnly || current.legacy)throw error
        lock(job.key).withLock{client.read(checked(),repair=canSync)}
    }
}

internal fun CloudPlan.loadDetail(job:CloudJob){
    if(loadingDetail==job.resultKey)return
    loadingDetail=job.resultKey
    launchWork{
        try{
            val result=readForDisplay(job)
            if(selected==job.key && get(job.key)?.sameReceipt(job)==true){
                detail=result
                read(job.key)
                resources.accept(job,result)
            }
        }finally{if(loadingDetail==job.resultKey)loadingDetail=null}
    }
}

internal fun CloudPlan.openConversation(job:CloudJob){
    launchWork{
        val owner=job.adopted ?: job.trip
        if(owner!=null){
            if(vm.db.dao().getTrip(owner)==null)throw CloudFailure("这趟旅行已删除，仍可阅读原来的建议",true)
            vm.choose(owner)
        }
        vm.scope=when{job.target!=null->"此项";job.dayOnly->"当天";else->"全程"}
        if(job.focusDay!=null && owner!=null)vm.select(job.focusDay,job.target)
        vm.studio.open(owner,job.target,selected=job.session)
    }
}

internal fun CloudPlan.showSaved(job:CloudJob){
    val trip=job.adopted ?: return
    launchWork{
        if(vm.db.dao().getTrip(trip)==null)throw CloudFailure("本机这趟旅行已移除，仍可阅读已保存的建议。",true)
        read(job.key)
        vm.choose(trip)
        vm.go("日程",true)
    }
}

internal fun CloudPlan.preview(job:CloudJob,day:Int=0){
    if(vm.saving || job.resultVersion==null)return
    if(job.replacingDraft || get(job.key)?.let{!it.sameReceipt(job) || it.replacingDraft}!=false){
        vm.report("成稿正在更新，请核对新稿后再调整。")
        return
    }
    if(job.adoptedCurrent){showSaved(job);return}
    val source=vm.screen
    launchWork(onError={vm.report(it)}){
        val result=readForDisplay(job)
        if(vm.screen!=source || get(job.key)?.let{it.sameReceipt(job) && !it.replacingDraft}!=true)return@launchWork
        val value=result.draft ?: throw CloudFailure("日程尚需复核，请打开可读攻略查看说明",true)
        resources.accept(job,result)
        if(job.trip!=null){
            previewRevision(job,result)
            return@launchWork
        }
        if(job.intent=="preview" && job.baseVersion!=null && job.sensitive && !job.approved)
            throw CloudFailure("这是从云端找回的方案，仅可查看原文与日程。",true)
        draftJob=job
        reviewJob=null
        vm.studio.activeProposal=null
        vm.studio.credit=ParserType.ALONG
        vm.wish=job.question
        vm.picking=job.imported
        vm.guideInput=job.sensitive
        vm.appendTo=job.pendingAppend
        vm.draft=value
        vm.studio.cloudDay=day.coerceIn(0,value.days.lastIndex)
        vm.go("导入预览")
        read(job.key)
    }
}

internal fun CloudPlan.keepDraft(value:StructuredItinerary){
    val prior=draftJob ?: return
    launchWork(onError={vm.report("本机草案未能保存，请检查剩余空间")}) {
        lock(prior.key).withLock{
            val job=get(prior.key) ?: return@withLock
            if(job.resultKey!=prior.resultKey){
                val service=requireService()
                val saved=withContext(Dispatchers.IO){
                    service.vault.forkEdited(prior,value.editedPayload())
                }
                publish(saved.key,saved)
                if(draftJob?.resultKey==prior.resultKey)draftJob=saved
                vm.report("云端有更新。你的改动已单独存为本机编辑稿。")
                return@withLock
            }
            val client=requireService()
            val next=job.copy(editedVersion=job.resultVersion)
            withContext(Dispatchers.IO){client.vault.keepEdits(next,value.editedPayload())}
            publish(next.key,next)
            if(detail!=null && selected==job.key)detail=detail?.copy(draft=value)
        }
    }
}

/** The adoption marker lives inside the same Room transaction as the
 * user-visible itinerary. A killed process cannot import the same result
 * twice between committing the trip and updating its encrypted inbox. */
internal fun CloudJob.marker()=("travel-plan-v1/"+resultKey).encodeToByteArray().fingerprint()
/** A result can change while the day editor is visible. A matching
 * version or plan digest alone cannot authorize the previous draft. */
internal fun CloudJob?.allowsOpenDraft(opened:CloudJob)=this!=null && sameReceipt(opened) &&
    resultVersion!=null && !adoptedCurrent && !replacingDraft && command==null && trip==null

/** The visible trip may change while the server works. Bind writes to
 * the target that was reviewed, never to the current navigation state. */
internal fun CloudJob?.importDestination(reviewed:String?,existing:Boolean,separate:Boolean=false):String?{
    val target=if(this==null)reviewed else pendingAppend
    require(target==reviewed && (target==null || target.isNotBlank())){"追加目标已变化，请重新预览"}
    require(!existing || !separate){"请先确认要保存到哪趟旅行"}
    if(separate)return null
    require(existing==(target!=null)){"追加目标未确认，请重新预览"}
    return target
}

internal suspend fun CloudPlan.markAdoption(job:CloudJob,id:String){
    require(draftJob?.sameReceipt(job)==true && get(job.key).allowsOpenDraft(job)){
        "云端会话或稿件已更新，请核对最新内容后保存"
    }
    val data=buildJsonObject{put("tripId",id)}.toString()
    val dao=vm.db.dao()
    require(dao.getDraft(job.marker())==null){"此版本已经保存，可在规划记录中打开"}
    dao.upsertDraft(ImportDraftEntity(job.marker(),"",ParserType.ALONG,data,1,Instant.now().toString()))
}
internal suspend fun CloudPlan.markRevision(job:CloudJob,seq:Long,label:String){
    val trip=requireNotNull(job.trip)
    require(get(job.key)?.let{it.sameReceipt(job) && !it.replacingDraft && it.command==null && !it.adoptedCurrent}==true){
        "成稿刚刚更新，请重新核对改动"
    }
    val key=job.marker()
    val dao=vm.db.dao()
    require(dao.getDraft(key)==null){"这一版改动已经处理过，请查看行程"}
    val body=buildJsonObject{put("tripId",trip);put("revision",seq);put("decision",label)}
    dao.upsertDraft(ImportDraftEntity(key,"",ParserType.ALONG,body.toString(),1,Instant.now().toString()))
}

internal fun CloudJob.withAdoption(id:String,label:String,seq:Long?=null)=
    copy(adopted=id,adoptedVersion=resultVersion,adoptedStamp=resultStamp,decision=label,
        revisionId=seq?.toString(),autoChecked=resultKey)

internal suspend fun CloudPlan.restoredMarker(job:CloudJob):CloudJob? {
    if(job.resultVersion==null || job.legacy && job.remote==null)return null
    val saved=vm.db.dao().getDraft(job.marker()) ?: return null
    val record=runCatching{Json.parseToJsonElement(saved.structuredJson).jsonObject}.getOrNull() ?: return null
    val trip=record.cloudString("tripId") ?: return null
    if(job.trip==null)return job.withAdoption(trip,"已保存到旅行")
    if(job.trip!=trip)return null
    val seq=record.cloudLong("revision") ?: return null
    val label=record.cloudString("decision")?.takeIf{it in setOf("已调整，可撤销","已采纳","部分采纳")} ?: "已采纳"
    return job.withAdoption(trip,label,seq)
}

internal fun CloudPlan.finishAdoption(job:CloudJob,id:String){
    clearDraft()
    launchWork{
        lock(job.key).withLock{
            val current=get(job.key) ?: return@withLock
            val next=current.copy(adopted=id,adoptedVersion=job.resultVersion,adoptedStamp=job.resultStamp,decision="已保存到旅行",
                unread=current.resultKey!=job.resultKey)
            persist(next)
            if(next.resourceTrip==id)resources.resume(id)
        }
    }
}

private suspend fun CloudPlan.compare(job:CloudJob,result:CloudResult,book:Book):CloudRevision? {
    val client=requireService()
    val local=withContext(Dispatchers.IO){client.vault.base(job)} ?: return null
    return withContext(Dispatchers.Default){job.revision(book,local,result)}
}

private suspend fun CloudPlan.previewRevision(job:CloudJob,result:CloudResult) {
    val trip=requireNotNull(job.trip)
    if(vm.db.dao().getTrip(trip)==null)throw CloudFailure("原旅行已移除，仅保留成稿与建议。",true)
    val book=vm.store.read(trip)
    val changes=compare(job,result,book) ?: throw CloudFailure("本机缺少原始快照。请按建议手动调整。",true)
    if(changes.changes.isEmpty()){
        vm.report(changes.notes.firstOrNull() ?: "建议与本机日程一致，没有可合并的改动")
        return
    }
    if(get(job.key)?.let{it.sameReceipt(job) && !it.replacingDraft}!=true)return
    // The review header is derived from local deltas. Server prose may
    // contain redacted labels, proposed removals or rejected operations.
    val note=changes.notes.distinct().joinToString("\n")
    vm.choose(trip)
    vm.studio.activeProposal=null
    clearDraft()
    reviewJob=job
    vm.review=Review(book,changes.changes,true,note,changes.readOnly)
    vm.go("变更预览")
    read(job.key)
}

internal val CloudJob.autoReviewPending get()=trip!=null && approved && intent=="revise" &&
    confirmedFinal && !adoptedCurrent && autoChecked!=resultKey &&
    !localOnly && !sensitive && command==null && !requiresAction && brief?.guideOnly==false

internal suspend fun CloudPlan.applyWhenSafe(job:CloudJob,result:CloudResult){
    val trip=job.trip ?: return
    if(!job.autoReviewPending || result.draft==null || !canSync)return
    if(vm.saving){recoverReview(job.key);return}
    try{
        val book=vm.store.read(trip)
        val proposal=compare(job,result,book)
        if(!canSync || get(job.key)?.let{it.autoReviewPending && it.sameReceipt(job)}!=true)return
        if(vm.saving){recoverReview(job.key);return}
        if(proposal==null || !proposal.automatic || proposal.changes.isEmpty()){
            persist(job.copy(autoChecked=job.resultKey))
            return
        }
        // Book identity and all protected fields are verified again by
        // PlanStore in the write transaction, including adjacent legs.
        val label="已调整，可撤销"
        var seq:Long?=null
        withContext(Dispatchers.IO){
            vm.store.commit(book,proposal.changes,true){value->
                markRevision(job,value,label)
                seq=value
            }
        }
        val applied=job.withAdoption(trip,label,seq)
        persist(applied)
        resources.accept(applied,result)
        if(vm.chosen.value==trip){
            vm.lastAuto=proposal.changes
            vm.reportRevision("已调整 "+proposal.changes.size+" 站 · 可撤销",checkNotNull(seq))
        }
    }catch(e:CancellationException){throw e}
    catch(_:Exception){
        // A concurrently edited or removed base is not a transport failure.
        // Retain the proposal as a human-reviewed diff instead.
        warning="原行程变更或被移除。建议已保留，请在变更预览中核对。"
    }
}

internal fun CloudPlan.finishReview(job:CloudJob,label:String,revision:Long){
    reviewJob=null
    launchWork{
        lock(job.key).withLock{
            val current=get(job.key) ?: return@withLock
            val trip=job.trip ?: return@withLock
            val applied=current.copy(adopted=trip,adoptedVersion=job.resultVersion,adoptedStamp=job.resultStamp,
                decision=label,revisionId=revision.toString(),unread=current.resultKey!=job.resultKey)
            persist(applied)
            if(applied.resourceTrip==trip)resources.resume(trip)
        }
    }
}

internal fun CloudPlan.undone(trip:String,seq:Long?):Boolean{
    if(seq==null)return false
    val job=history.firstOrNull{it.trip==trip && it.revisionId==seq.toString()} ?: return false
    launchWork{lock(job.key).withLock{
        get(job.key)?.takeIf{it.revisionId==seq.toString()}?.let{
            persist(it.copy(decision="已撤销",revisionId=null))
        }
    }}
    return true
}
internal fun CloudPlan.undoChange(job:CloudJob){
    launchWork{
        val trip=job.trip ?: return@launchWork
        val head=vm.db.dao().revisionHead(trip,true)
        if(head==null || head.seq.toString()!=job.revisionId){vm.report("请先核对后续改动，避免撤销其他调整");return@launchWork}
        vm.choose(trip)
        vm.undo(true,expectedSeq=head.seq)
    }
}

