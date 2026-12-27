package com.example.tripexecutor.provider

import com.example.tripexecutor.data.StructuredItinerary
import com.example.tripexecutor.domain.safeText
import kotlinx.serialization.Serializable

/** The durable representation is inside the same Room Notebook as the turn.
 * Its event and the validated draft therefore become visible in one commit.
 * Arguments, SSE fragments, images and model reasoning never enter the journal. */
@Serializable enum class PlanningState { RUNNING, PAUSED, INTERRUPTED, STOPPED, SUPERSEDED, INCOMPLETE, FINISHED }
@Serializable enum class PlanningStage { REQUEST, LOCAL, CONSULT, SEARCH, ROUTE, DRAFT, VALIDATE, GUIDE, APPLY, END }

@Serializable data class PlanningEvent(
    val seq:Long, val at:Long, val stage:PlanningStage, val message:String,
    val state:PlanningState=PlanningState.RUNNING,
    val completed:Int?=null, val total:Int?=null,
    val artifactId:String?=null, val evidence:List<String> = emptyList(),
    val retryable:Boolean=false,val reportId:String?=null
)

@Serializable data class PlanningTask(
    val id:String, val tripId:String?, val baseVersion:String, val startedAt:Long,
    val events:List<PlanningEvent> = emptyList(),
    val route:List<String> = emptyList(),
    val firstFeedbackMs:Long?=null, val firstResultMs:Long?=null, val firstEditableMs:Long?=null,
    val verifiedMs:Long?=null, val firstTextMs:Long?=null,
    val parentId:String?=null, val hasImages:Boolean=false,
    val resumeGuide:Boolean=false, val appendTo:String?=null,
    val effort:String="medium", val dated:Boolean=false, val protectedInput:Boolean=false,
    val confirmedUnsent:Boolean=false,
    // Only display labels and random work IDs, never pending tool parameters.
    val activeWork:Map<String,String> = emptyMap(),val metrics:WorkMetrics=WorkMetrics(),
    // Fingerprint of the displayed citation block -> original observation time.
    // Reading a cached fact never resets its validity window.
    val observedFacts:Map<String,Long> = emptyMap(),val privateNotes:Boolean=false,
    val parentAt:Long?=null,val editedRows:Set<String> = emptySet(),
    // Retain the permission the user gave at dispatch. The mutable day
    // selector at review time cannot grant a wider scope retroactively.
    val dayOnly:Boolean?=null,val fromDay:String?=null,val outsideIds:Set<String> = emptySet(),
    // Fingerprints of complete, privacy-checked public questions only.
    // Preserve the guard across process death, supplements and explicit
    // replanning, even after the corresponding work indicator disappears.
    val unresolvedPublic:Set<String> = emptySet(),
    val observedExpiry:Map<String,Long> = emptyMap(),
    val sourceDetails:Map<String,List<SourceCaption>> = emptyMap(),
    val sourceSubjects:Map<String,CitationSubject> = emptyMap(),
    val sourceReceipts:Map<String,String> = emptyMap(),
    // An interrupted editor has a complete, previously checked draft.
    // Only an explicit continuation may re-open this stage.
    val reviewing:Boolean=false,
    // Null for ordinary requests, zero for a screenshot-only question.
    // A resumed one-off answer requires a fresh material selection.
    val materialNotes:Int?=null
) {
    val state get()=events.lastOrNull()?.state ?: PlanningState.RUNNING
    val running get()=state==PlanningState.RUNNING
    val resumable get()=state in setOf(PlanningState.PAUSED,PlanningState.INTERRUPTED,PlanningState.INCOMPLETE,PlanningState.SUPERSEDED)
    val lastSeq get()=events.lastOrNull()?.seq ?: 0L

    /** Only a successor of the current task version may add an event. This
     * prevents stale network completions from reviving cancelled operations. */
    internal fun advance(signal:PlanningSignal, now:Long=System.currentTimeMillis(),
                         expectedId:String=id, expectedSeq:Long=lastSeq):PlanningTask {
        if(!running || expectedId!=id || expectedSeq!=lastSeq)return this
        require(signal.message.isNotBlank() && safeText(signal.message))
        require(signal.workLabel==null || signal.workId!=null && signal.workLabel.isNotBlank() && safeText(signal.workLabel))
        require(signal.total==null || signal.completed!=null && signal.completed in 0..signal.total)
        require(signal.completed==null || signal.completed>=0)
        val time=maxOf(now,events.lastOrNull()?.at ?: startedAt)
        val elapsed=time-startedAt
        val recorded=signal.factTime
        val notes=if(recorded!=null && signal.sourceBlock!=null)
            signal.sourceBlock.researchNotes() else emptyList()
        val keys=notes.map{it.fingerprint()}
        val details=signal.refNotes.filter{it.valid(signal.evidence.size)}.distinctBy{it.link}
        val reportId=keys.singleOrNull()?.takeIf{details.isNotEmpty() && notes.single().links==signal.evidence}
        val subject=signal.subject?.takeIf{!protectedInput && !hasImages && tripId==null &&
            signal.stage==PlanningStage.SEARCH && it.matchesReceipt(signal.artifactId,recorded,signal.expiresAt)}
        val event=PlanningEvent(lastSeq+1,time,signal.stage,signal.message,signal.state,
            signal.completed,signal.total,signal.artifactId,signal.evidence,signal.retryable,reportId)
        val stamps=if(recorded==null || keys.isEmpty())observedFacts else observedFacts+keys.associateWith{recorded}
        val expiry=signal.expiresAt
        require(signal.openPublic.all{it.matches(publicKey)})
        val open=if(signal.openPublic.isEmpty())unresolvedPublic else unresolvedPublic+signal.openPublic
        return copy(
            events=events+event,
            outsideIds=if(signal.outsideIds.isEmpty())outsideIds else outsideIds+signal.outsideIds,
            observedFacts=stamps,
            sourceDetails=if(reportId==null)sourceDetails else sourceDetails+(reportId to details),
            sourceSubjects=if(reportId==null || subject==null)sourceSubjects
                else sourceSubjects+(reportId to subject),
            sourceReceipts=if(reportId==null || subject==null || signal.artifactId==null)sourceReceipts
                else sourceReceipts+(reportId to signal.artifactId),
            observedExpiry=when{
                keys.isEmpty()->observedExpiry
                expiry==null->observedExpiry-keys
                else->observedExpiry+keys.associateWith{expiry}
            },
            unresolvedPublic=signal.closedPublic?.let{open-it} ?: open,
            metrics=signal.metrics?.let{metrics+it} ?: metrics,
            activeWork=when{
                signal.state!=PlanningState.RUNNING->emptyMap()
                signal.workId==null->activeWork
                signal.workLabel==null->activeWork-signal.workId
                else->activeWork+(signal.workId to signal.workLabel)
            },
            route=signal.route ?: route,
            firstFeedbackMs=firstFeedbackMs ?: elapsed,
            firstResultMs=firstResultMs ?: elapsed.takeIf{signal.artifactId!=null},
            firstEditableMs=firstEditableMs ?: elapsed.takeIf{signal.plan!=null || signal.editablePatch},
            verifiedMs=if(signal.verified)elapsed else verifiedMs,
            resumeGuide=signal.resumeGuide ?: resumeGuide,
            reviewing=signal.reviewing ?: reviewing
        )
    }
}

internal data class PlanningSignal(
    val stage:PlanningStage, val message:String,
    val state:PlanningState=PlanningState.RUNNING, val completed:Int?=null, val total:Int?=null,
    val artifactId:String?=null, val evidence:List<String> = emptyList(),
    val plan:StructuredItinerary?=null, val route:List<String>?=null, val sourceBlock:String?=null,
    val editablePatch:Boolean=false, val retryable:Boolean=false, val verified:Boolean=false,
    val resumeGuide:Boolean?=null, val workId:String?=null, val workLabel:String?=null,
    val metrics:WorkMetrics?=null,val factTime:Long?=null,val outsideIds:Set<String> = emptySet(),
    val openPublic:Set<String> = emptySet(),val closedPublic:String?=null,val expiresAt:Long?=null,
    val refNotes:List<SourceCaption> = emptyList(),val subject:CitationSubject?=null,
    val reviewing:Boolean?=null
)

private val publicKey=Regex("facts-2-[0-9a-f]{64}")
internal fun Conversation.unresolvedPublic(owner:String?):Set<String> =
    turns.lastOrNull{it.task!=null && it.task.tripId==owner}?.task?.unresolvedPublic.orEmpty()
        .filterTo(linkedSetOf()){it.matches(publicKey)}

internal fun Exchange.afterRestart(now:Long=System.currentTimeMillis()):Exchange {
    val journal=task ?: return this
    if(!journal.running)return this
    // The process died. A persisted request doesn't tell us if the provider
    // charged for it. Never replay merely by opening the application.
    val hint=if(plan!=null)"已保留可查看的草案，未完成的请求结果未知" else "请求结果未知，未自动重新发送"
    return copy(state="待恢复",task=journal.advance(
        PlanningSignal(PlanningStage.END,hint,PlanningState.INTERRUPTED,retryable=true),now))
}

internal fun Exchange.advance(signal:PlanningSignal,now:Long=System.currentTimeMillis()):Exchange {
    val old=task ?: return this
    val next=old.advance(signal,now)
    if(next===old)return this
    val block=signal.sourceBlock
    return copy(task=next,plan=signal.plan ?: plan,
        research=if(block.isNullOrBlank() || block in research)research
                 else listOf(research,block).filter{it.isNotBlank()}.joinToString("\n"))
}

internal val PlanningState.label:String get()=when(this) {
    PlanningState.RUNNING->"进行中"
    PlanningState.PAUSED->"已暂停"
    PlanningState.INTERRUPTED->"待恢复"
    PlanningState.STOPPED->"已停止"
    PlanningState.SUPERSEDED->"已收到补充"
    PlanningState.INCOMPLETE->"部分未完成"
    PlanningState.FINISHED->"已完成"
}
