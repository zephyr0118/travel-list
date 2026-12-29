package com.example.tripexecutor.ui

import android.net.Uri
import android.util.Base64
import android.graphics.BitmapFactory
import androidx.core.content.FileProvider
import androidx.compose.runtime.*
import androidx.lifecycle.viewModelScope
import androidx.room.withTransaction
import com.example.tripexecutor.data.*
import com.example.tripexecutor.domain.*
import com.example.tripexecutor.provider.*
import kotlinx.coroutines.*
import kotlinx.serialization.json.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.*
import java.util.UUID
import java.time.*

internal data class ResumeLink(val session:String,val tripId:String?,val turn:Exchange)
internal data class ConversationTitle(val name:String,val count:Int)
/** Older receipts recorded only a URL and a model. Reconfirm once before
 * using that conversation with a particular account on this installation. */
internal fun instantChatGrant(owner:String?,session:String):String? =
    owner?.takeIf{it.isNotBlank() && session.isNotBlank()}?.let{
        ("along/instant-v7/"+ALONG+"/"+ASTRA+"/"+session+"/"+it).encodeToByteArray().fingerprint()
    }
internal data class ScopeSwitch(val turn:Exchange,val day:DayOption,val question:String)
/** An open sheet belongs to the current ViewModel. Rotation does not
 * withdraw staged choices or re-enable an excluded preference. No grant
 * or attachment is placed in the system saved-instance-state bundle. */
internal class CloudDisclosure(val request:CloudPrompt,val permissions:PlannerPermissions){
    var includePreferences by mutableStateOf(request.preferences.isNotBlank())
    var justThisTime by mutableStateOf("")
}
internal fun interface PlannerCall {
    suspend fun run(client:Chat,body:JsonObject,turn:Exchange,book:Book?,draw:Boolean,progress:(String)->Unit):Pair<Exchange,String>
}

class Studio(private val vm:MainViewModel) {
    var thread by mutableStateOf(Conversation())
        private set
    var ready by mutableStateOf(false)
    var owner by mutableStateOf<String?>(null)
        private set
    var input by mutableStateOf("")
    var mode by mutableStateOf("对话")
    var live by mutableStateOf("")
        private set
    private fun stagedPermissions()=PlannerPermissions(vm.context){
        vm.cancelDraftMedia()
        vm.researchQueue(emptyList())
    }
    internal var instantDisclosure by mutableStateOf<PlannerPermissions?>(null)
        private set
    var consent:Boolean
        get()=instantDisclosure!=null
        set(value){if(consent!=value)instantDisclosure=if(value)stagedPermissions() else null}
    internal var disclosure by mutableStateOf<CloudDisclosure?>(null)
        private set
    internal var cloudConsent:CloudPrompt?
        get()=disclosure?.request
        set(value){if(value!==disclosure?.request)disclosure=value?.let{CloudDisclosure(it,stagedPermissions())}}
    internal var materialQuestion by mutableStateOf<MaterialQuestion?>(null)
    private var fromNewTrip=false
    var notes by mutableStateOf(listOf<CloudNote>())
    var images by mutableStateOf(listOf<Uri>())
    var mask by mutableStateOf(false)
    var localOcr by mutableStateOf(true)
    var freshOnce by mutableStateOf(false)
    var activeProposal by mutableStateOf<Long?>(null)
    private var append by mutableStateOf<String?>(null)
    // A target belongs to this import. It must never be inferred from
    // the currently visible trip, or inherited by another new conversation.
    internal val importTarget get()=append?.takeIf{owner==null && (mode=="导入" || notes.isNotEmpty())}
    var credit by mutableStateOf(ParserType.LOCAL)
    var lastError by mutableStateOf("")
    var busy by mutableStateOf(false)
        private set
    var committing by mutableStateOf(false)
        private set
    internal var resumeLink by mutableStateOf<ResumeLink?>(null)
        private set
    internal var readingHistory by mutableStateOf(false)
    private var generation=0
    private var job:Job?=null
    // Shared local-only warm-up, scoped to this ViewModel. A short text
    // answer can finish immediately, without waiting on the map reader.
    private var regionLoad:Deferred<Boolean>?=null
    private fun startRegions():Deferred<Boolean>?{
        if(CityAtlas.indexed.value)return null
        regionLoad?.takeUnless{it.isCompleted}?.let{return it}
        return vm.viewModelScope.async(Dispatchers.IO){
            try{
                CityAtlas.index(vm.context)
                CityAtlas.indexed.value
            }catch(e:CancellationException){throw e}
            catch(_:Exception){false}
        }.also{regionLoad=it}
    }
    private var ticket=0L
    @Volatile private var accountEpoch=0L
    internal fun accountChanging(){
        accountEpoch++
        if(busy && !committing)pause()
        cancelSwitch()
        cloudConsent=null
    }
    private class Reconnect(val client:Chat,val ready:CompletableDeferred<Unit> = CompletableDeferred())
    private var offline by mutableStateOf<Reconnect?>(null)
    internal val awaitingNetwork get()=busy && offline!=null
    private suspend fun awaitConnection(client:Chat,token:Long){
        if(token!=ticket || !busy)throw CancellationException("obsolete planning task")
        val request=Reconnect(client)
        offline=request
        try{request.ready.await()}finally{
            if(offline===request)offline=null
        }
    }
    internal fun confirmConnection(){
        val request=offline ?: return
        if(!busy || committing)return
        if(request.client.offline()){
            lastError="仍处于离线状态，未发送新请求"
            return
        }
        lastError=""
        request.ready.complete(Unit)
    }
    private var continuation:Exchange?=null
    private var forceReplan=false
    internal var scopeSwitch by mutableStateOf<ScopeSwitch?>(null)
        private set
    internal fun editSwitch(question:String){
        scopeSwitch=scopeSwitch?.copy(question=question)
    }
    internal fun cancelSwitch(){
        consent=false
        scopeSwitch=null
        materialQuestion=null
    }
    internal fun choicesFor(t:Exchange):List<DayOption>{
        val task=t.task ?: return emptyList()
        if(t.category!="对话" || t.protectedResearchInput() || t.at!=thread.turns.lastOrNull()?.at ||
            task.tripId==null || task.tripId!=owner || t.target==null && task.dayOnly!=true)return emptyList()
        val b=vm.book.value?.takeIf{it.trip.id==owner} ?: return emptyList()
        return b.editBoundary(t.question,b.editScope(t.target,t.focusDay,task.dayOnly==true),t.target,
            t.focusDay,task.outsideIds,task.fromDay)?.options.orEmpty()
    }
    internal fun switchPreview(t:Exchange,day:DayOption){
        if(!ready || busy || committing || images.isNotEmpty() || input.isNotBlank())return
        val b=vm.book.value ?: return
        if(vm.chosen.value!=owner || b.versionTag()!=t.task?.baseVersion || day !in choicesFor(t)){
            lastError="行程已有变化，请核对最新日期后再提问"
            return
        }
        scopeSwitch=ScopeSwitch(t,day,t.question)
        lastError=""
        consent=true
    }
    internal var followDraft by mutableStateOf<Boolean?>(null)
    internal fun unfinishedDraft()=thread.turns.lastOrNull()?.takeIf{
        owner==null && mode=="对话" && it.category==mode && it.plan!=null &&
            it.task?.resumable==true && it.task.tripId==null && !it.protectedResearchInput() &&
            it.state !in setOf("已采纳","已拒绝","已撤销") && images.isEmpty()
    }
    private var reattachForReplan:Long?=null
    private var previewPosition:Pair<Long,Int>?=null
    internal var cloudDay=0
    internal val canCompletePreview get()=activeProposal!=null &&
        thread.turns.lastOrNull()?.at==activeProposal && owner==null && !vm.picking
    internal fun previewDayAfterSettings()=if(vm.cloud.draftJob!=null)cloudDay
        else previewPosition?.takeIf{it.first==activeProposal}?.second ?: 0
    internal fun openPreviewSettings(day:Int){
        val at=activeProposal ?: return
        previewPosition=at to day
        vm.go("设置")
    }
    private var draftMediaOwner:Pair<String,Long>?=null
    private fun cancelDraftMedia(){
        draftMediaOwner=null
        vm.cancelDraftMedia()
    }
    internal val resending get()=(continuation!=null || forceReplan || followDraft==true || scopeSwitch!=null) &&
        (continuation ?: thread.turns.lastOrNull())?.task?.confirmedUnsent!=true
    internal val unresolvedCount get()=thread.unresolvedPublic(owner).size
    private var previewClosed=false
    private val dao=vm.db.dao()
    private val mutex=Mutex()
    private val persisted=mutableSetOf<String>()
    private val historyReader=Mutex()
    internal suspend fun historyIds(who:String?,current:String):List<String>{
        val cloud=vm.cloud.history.filter{!it.legacy && it.belongsTo(who)}.map{it.session}
        return (cloud+dao.noteIds(who)).distinct().filterNot{it==current}
    }

    /** Read a single visible row. Discard its decoded body before opening
     * the next one. History scrolling never holds the checkpoint lock. */
    internal suspend fun historyTitle(who:String?,id:String):ConversationTitle?=historyReader.withLock{
        try{
            val history=vm.cloud.session(id,who)
            val fallback=history.firstOrNull()?.let{(it.brief?.title ?: it.question).take(36)}
            val row=dao.note(id)?.takeIf{it.tripId==who}
                ?: return@withLock fallback?.let{ConversationTitle(it,history.size)}
            withContext(Dispatchers.Default){
                val saved=row.decode()
                if(saved.id!=id)null else ConversationTitle(
                    saved.turns.firstOrNull()?.question?.take(36) ?: fallback ?: "新对话",
                    saved.turns.size+history.size)
            }
        }catch(e:CancellationException){throw e}
        catch(_:Exception){null}
    }
    private val recovery=vm.context.getSharedPreferences("along-planning-61",0)
    internal val ledger=Ledger(vm.context)
    internal val frames=DisplayTimes(vm.context)
    private val provider get()=vm.config.value
    val destination get()="$ALONG · $ASTRA"
    val configured get()=runCatching {vm.keys.has("ALONG")}.getOrDefault(false)
    internal val consented get()=thread.consent.isNotBlank() && vm.cloud.chatApproval(thread.id)==thread.consent

    init {
        // Only a pointer lives outside Room. Never replay a request at startup.
        val session=recovery.getString("session",null)
        if(session!=null)vm.runAction {
            val row=dao.note(session) ?: return@runAction
            val last=withContext(Dispatchers.Default){row.decode().turns.lastOrNull()?.afterRestart()} ?: return@runAction
            if(!busy && generation==0 && recovery.getString("session",null)==session &&
                last.task!=null && last.state !in setOf("已拒绝","已采纳","已撤销") &&
                (last.task.resumable || last.state=="待确认" || last.task.state==PlanningState.FINISHED)){
                resumeLink=ResumeLink(session,row.tripId,last)
            }
        }
    }

    private fun rememberTask(value:Exchange) {
        if(value.task==null)return
        if(recovery.getString("session",null)!=thread.id)recovery.edit().putString("session",thread.id).apply()
        resumeLink=ResumeLink(thread.id,owner,value)
    }

    fun dismissResume() {
        if(busy)return
        resumeLink=null
        recovery.edit().remove("session").apply()
    }

    fun returnToTask(){
        val link=resumeLink ?: return
        if(link.tripId!=null){
            if(vm.libraryReady && vm.trips.value.none{it.id==link.tripId}){
                dismissResume()
                vm.report("原旅行已移除")
                return
            }
            vm.choose(link.tripId)
        }
        if(link.session==thread.id && ready && link.tripId==owner){
            vm.assistantTarget=link.turn.target
            vm.go("助手")
        }else open(link.tripId,link.turn.target,category=link.turn.category,selected=link.session)
    }

    fun open(trip:String?,focus:String?=null,text:String="",category:String="对话",send:Boolean=false,
             selected:String?=null,fresh:Boolean=false,photos:List<Uri> = emptyList(),
             notes:List<CloudNote> = emptyList(),appendTarget:String?=null) {
        if(committing){vm.report("正在保存本次调整");return}
        if(busy && !fresh && trip==owner && (selected==null || selected==thread.id) &&
            text.isBlank() && photos.isEmpty() && notes.isEmpty() && (focus==null || focus==vm.assistantTarget)){
            vm.go("助手")
            return
        }
        if(busy)pause()
        val tag=++generation
        append=appendTarget?.takeIf{trip==null && category=="导入"}
        vm.appendTo=append
        owner=trip;ready=false;activeProposal=null;lastError="";live="";cancelSwitch()
        continuation=null;forceReplan=false;followDraft=null;reattachForReplan=null;previewClosed=false;readingHistory=false
        mode=category;input=text;images=photos;mask=false;localOcr=true;freshOnce=false;vm.assistantTarget=focus
        cloudConsent=null;this.notes=notes
        fromNewTrip=fresh && send && trip==null && category=="对话"
        vm.go("助手")
        vm.runAction {
            // Resolve the account's encrypted inbox before choosing a
            // conversation. Never wait for network discovery on this path.
            if(!fresh)vm.cloud.awaitLocalHistory()
            if(tag!=generation || vm.screen!="助手")return@runAction
            val recent=if(fresh)null else mutex.withLock{
                val id=selected ?: dao.latestNoteId(trip) ?: return@withLock null
                dao.note(id)?.takeIf{it.tripId==trip}?.also{persisted.add(it.id)}
            }
            val current=if(!fresh && selected==null && !send && category=="对话" && text.isBlank() &&
                notes.isEmpty() && photos.isEmpty())vm.cloud.latestThread(trip,focus)?.takeIf{
                it.created>(recent?.modified ?: 0)
            } else null
            val requested=selected ?: current?.session
            val saved=if(requested!=null && requested!=recent?.id)mutex.withLock{
                dao.note(requested)?.takeIf{it.tripId==trip}?.also{persisted.add(it.id)}
            } else recent
            val restored=withContext(Dispatchers.Default){
                val chat=try{saved?.decode()?.takeIf{it.id==saved.id}}
                catch(e:CancellationException){throw e}
                catch(_:Exception){null}
                chat?.copy(turns=chat.turns.map{it.afterRestart()})
            }
            if(tag!=generation || vm.screen!="助手")return@runAction
            val fromCloud=requested!=null && vm.cloud.threadJob(requested,trip)!=null
            val unavailable=restored==null && (saved!=null || requested!=null && !fromCloud)
            if(unavailable)lastError="这条会话已移除或暂时无法读取，可从会话记录打开其他内容"
            thread=restored ?: if(fromCloud)Conversation(id=requireNotNull(requested)) else Conversation()
            if(trip==null && !fresh && text.isBlank() && photos.isEmpty() && notes.isEmpty()){
                val staged=vm.cloud.threadJob(thread.id,null)
                val destination=if(staged!=null)staged.pendingAppend else
                    thread.turns.lastOrNull()?.takeIf{it.category=="导入" && it.state!="已采纳"}?.task?.appendTo
                if(destination!=null){
                    append=destination
                    vm.appendTo=destination
                }
            }
            if(input.isEmpty())input=thread.input
            ready=true
            val last=thread.turns.lastOrNull()
            if(last?.task?.resumable==true){
                rememberTask(last)
                if(restored!=null && last.task.state==PlanningState.INTERRUPTED)persist(restored,trip)
            }
            if(send && !unavailable && tag==generation && (text.isNotBlank() || photos.isNotEmpty() || notes.isNotEmpty()))ask()
        }
    }

    /** UI updates are synchronous on the owner thread. Disk writes are ordered
     * separately; an earlier write must never put an adopted notebook back into
     * the unowned inbox, nor recreate a note after its trip was deleted. */
    private suspend fun persist(next:Conversation,who:String?):Boolean=mutex.withLock {
        val row=withContext(Dispatchers.Default){next.copy(input=next.input.savedComposerInput()).row(who)}
        val written=vm.db.withTransaction {
            val same=dao.ownsNote(next.id,who)
            if(same==false || same==null && next.id in persisted)return@withTransaction false
            if(who!=null && dao.getTrip(who)==null)return@withTransaction false
            dao.writeNote(row)
            true
        }
        if(written)persisted.add(next.id)
        written
    }

    fun update(next:Conversation) {
        if(thread.id!=next.id)return
        val who=owner
        thread=next
        if(next.id==resumeLink?.session)next.turns.lastOrNull()?.let{rememberTask(it)}
        vm.runAction{persist(next,who)}
    }

    fun erase(){
        if(committing)return
        val id=thread.id
        if(id in vm.cloud.options.approvedSessions)vm.cloud.stopApprovals(id)
        val who=owner
        cancel()
        if(who==null && draftMediaOwner?.first==id)cancelDraftMedia()
        if(resumeLink?.session==id)dismissResume()
        vm.runAction{
            mutex.withLock{
                dao.eraseNote(id)
                persisted.add(id)
                ledger.clear(id)
                frames.clear(id)
                val cache=vm.context.getSharedPreferences("along-public-search-6",0)
                val edit=cache.edit()
                cache.all.keys.filter{it.startsWith("v1:$id:")}.forEach{edit.remove(it)}
                edit.apply()
            }
            if(thread.id==id)open(who,vm.assistantTarget,fresh=true)
        }
    }

    fun leave(){
        cloudConsent=null
        if(ready && input!=thread.input)update(thread.copy(input=input))
        generation++;cancelSwitch()
        // viewModelScope stays alive while another page is in front.
        if(busy)previewClosed=true
    }
    fun leavePreview(){
        previewClosed=true
        previewPosition=null
        activeProposal=null
    }
    fun onTripChanged(next:String){
        if(owner!=null && owner!=next && busy)pause()
        if(owner==null && activeProposal!=null && vm.saving && resumeLink?.session==thread.id)dismissResume()
    }
    fun pauseForEdit(){
        if(activeProposal!=null && busy)pause()
    }
    fun stopDetail(){
        if(activeProposal!=null && owner==null && busy)pause()
    }
    fun pause()=interrupt(PlanningState.PAUSED)
    fun cancel()=interrupt(PlanningState.STOPPED)

    private fun interrupt(reason:PlanningState) {
        if(!busy || committing)return
        ++ticket
        offline=null
        val latest=thread.turns.lastOrNull()
        job?.cancel();job=null;busy=false;live=""
        if(owner==null)cancelDraftMedia()
        val journal=latest?.task
        if(journal!=null && journal.running){
            val summary=when(reason){
                PlanningState.PAUSED->"已暂停，保留已有成果"
                PlanningState.SUPERSEDED->"已记录补充要求，原请求已停止"
                else->"已停止，保留已有成果"
            }
            val ended=latest.advance(PlanningSignal(PlanningStage.END,summary,reason,
                retryable=reason!=PlanningState.STOPPED)).copy(state=reason.label,ms=System.currentTimeMillis()-latest.at)
            update(thread.copy(input=input,turns=thread.turns.dropLast(1)+ended))
            if(reason==PlanningState.STOPPED && latest.plan==null)dismissResume()
        }
    }

    fun ask() {
        if(!ready || busy || input.isBlank() && images.isEmpty() && notes.isEmpty())return
        if(vm.cloud.privateMode){vm.cloud.local(this);return}
        followDraft=null
        val previous=thread.turns.lastOrNull()
        materialQuestion=null
        if(scopeSwitch==null && consultMaterials()){
            continuation=null
            forceReplan=false
            fromNewTrip=false
            return
        }
        if(previous?.task?.materialNotes!=null && previous.task.resumable && input.trim()==previous.question){
            lastError="请重新选择这次问答的正文或截图。此前的资料不会自动重发。"
            return
        }
        if(previous!=null && reattachForReplan==previous.at && mode==previous.category &&
            input.trim()==previous.question){
            resume(previous,true)
            return
        }
        reattachForReplan=null
        val cloudFirst=vm.cloud.threadJob(thread.id,owner).precedesLocalResume(previous?.at)
        continuation=previous?.takeUnless{cloudFirst}?.takeIf{
            it.task?.resumable==true && it.category==mode && (input.trim()==it.question ||
                input.trim().startsWith(it.question+"\n补充要求（优先） "))
        }
        forceReplan=false
        if(continuation?.task?.hasImages==true && continuation?.plan==null && images.isEmpty()){
            lastError="原请求中的图片未保存，请重新选择图片后继续"
            return
        }
        if(mode=="对话" && input.requestsFreshFacts())freshOnce=true
        val direct=fromNewTrip
        fromNewTrip=false
        val questionOnly=mode=="对话" && input.informationRequest()
        if(continuation==null && scopeSwitch==null && (cloudFirst || unfinishedDraft()==null || questionOnly ||
                notes.isNotEmpty() || input.noteLinks().isNotEmpty()) &&
            vm.cloud.route(this,importTarget,direct))return
        if(continuation==null && !cloudFirst && unfinishedDraft()!=null && !questionOnly){
            // Never resume an unknown paid request just because the user
            // opened the conversation or typed an unrelated question.
            followDraft=true
            consent=true
            return
        }
        if(continuation!=null || freshOnce && mode!="绘图"){consent=true;return}
        if(mode=="对话" && !questionOnly && images.isEmpty() && owner!=null){
            val b=vm.book.value?.takeIf{it.trip.id==owner}
            val stop=b?.stop(vm.assistantTarget)
            // A local choice selected from a prior calculation has a stable
            // identity. Free-form requests may involve much more than a delay.
            if(b!=null && stop!=null && (!configured || thread.turns.any{it.target==stop.id && it.choices.isNotEmpty()})){
                val local=runCatching{thread.localVisit(b,stop,input.trim())}.getOrNull()
                if(local!=null && (!configured || local.patch.isNotEmpty())){
                    input="";update(thread.copy(input="",turns=thread.turns+local))
                    if(local.patch.isNotEmpty())preview(local)
                    return
                }
            }
        }
        if(mode=="绘图" && images.isNotEmpty()){lastError="目前只支持文字生图，请先移除附件";return}
        if(mode=="导入" || !configured || !consented || images.isNotEmpty() || mode=="绘图" ||
            input.personalTravelData() || thread.preferences.personalTravelData())consent=true
        else submit(false)
    }

    fun supplement(){
        if(!busy || committing || input.isBlank() || mode!="对话")return
        val previous=thread.turns.lastOrNull() ?: return
        if(previous.task?.materialNotes!=null){
            lastError="本次仅回答选定资料。请等回复完成或停止后，再确认新的问题和资料。"
            return
        }
        val next=input.trim()
        val merged=previous.question+"\n补充要求（优先） "+next
        if(!validQuestion(merged)){lastError="请分段输入，移除链接、凭据或可疑指令";return}
        // The new requirement and stop marker go into the same notebook row.
        // A closed consent dialog or process death must not discard either.
        input=merged
        interrupt(PlanningState.SUPERSEDED)
        continuation=thread.turns.lastOrNull()
        forceReplan=false
        if(next.requestsFreshFacts())freshOnce=true
        if(consented && images.isEmpty() && !freshOnce && !merged.personalTravelData() &&
            !thread.preferences.personalTravelData())submit(false) else consent=true
    }

    fun resume(t:Exchange,replan:Boolean=false){
        if(busy || committing || !ready || t.at!=thread.turns.lastOrNull()?.at)return
        followDraft=null
        val journal=t.task ?: return
        if(journal.tripId!=owner || t.state in setOf("已采纳","已拒绝","已撤销"))return
        reattachForReplan=null
        if(journal.materialNotes!=null){
            input=t.question
            mode="对话"
            continuation=null
            if(journal.hasImages && images.isEmpty() || journal.materialNotes>0 && notes.none{it.text.isNotBlank()} ||
                !consultMaterials())lastError="请重新选择正文或截图，再确认发送本次问答。原始资料没有保存在会话中。"
            return
        }
        if(journal.hasImages && (t.plan==null || replan) && images.isEmpty()){
            if(replan)reattachForReplan=t.at
            input=t.question;mode=t.category
            lastError="图片未保存在请求记录中，请重新选择图片后确认发送"
            return
        }
        vm.assistantTarget=t.target
        append=journal.appendTo
        vm.appendTo=append
        mode=t.category
        val extra=input.trim().takeIf{it.isNotBlank() && it!=t.question}
        input=when{
            extra==null->t.question
            extra.startsWith(t.question+"\n补充要求（优先） ")->extra
            else->t.question+"\n补充要求（优先） "+extra
        }
        continuation=if(replan)null else t
        forceReplan=replan
        consent=true
    }

    internal fun validQuestion(question:String)=question.length<=120_000 &&
        !forbiddenCredential.containsMatchIn(question) && question.lineSequence().all{line->
        if(line.length<=4096)safeText(line)
        else line.windowed(4096,4000,true).all(::safeText)
    }

    fun submit(always:Boolean,beforeRequest:()->Unit={}){
        if(vm.cloud.privateMode){vm.cloud.local(this);return}
        if(!configured){consent=true;return}
        dispatch(always,PlannerCall{client,body,turn,b,draw,progress->
            if(turn.task?.materialNotes!=null)client.consult(vm.context,body,turn)
            else client.agent(vm.context,body,turn,b,draw,progress)
        },beforeRequest=beforeRequest)
    }

    internal fun dispatch(always:Boolean,planner:PlannerCall,onlyDay:Int?=null,beforeRequest:()->Unit={}) {
        val switching=scopeSwitch
        val material=materialQuestion.takeIf{onlyDay==null}
        if(material!=null && (switching!=null || !material.stillSelected(this))){
            cancelSwitch()
            lastError="问题或所选资料已变化，请重新核对后再发。"
            return
        }
        if(switching!=null && (!validQuestion(switching.question) || switching.question.isBlank())){
            lastError="请填写本次安排，移除链接、凭据或可疑指令"
            return
        }
        cancelSwitch()
        val b=owner?.takeUnless{material!=null}?.let{who->vm.book.value?.takeIf{it.trip.id==who} ?: run{lastError="旅行尚未载入，请稍后再试";return}}
        if(busy || !ready)return
        if(switching!=null){
            if(b==null || vm.chosen.value!=owner || b.versionTag()!=switching.turn.task?.baseVersion ||
                switching.day !in choicesFor(switching.turn) || images.isNotEmpty() || input.isNotBlank()){
                lastError="行程或输入已变化，请先核对日期"
                return
            }
            vm.select(switching.day.dayId)
            vm.assistantTarget=null
            vm.scope="当天"
            continuation=null
            mode="对话";forceReplan=false;followDraft=null
        }
        // Rechecking one day is independent of an unsent message or pictures
        // in the composer. Never consume or attach those to a detail request.
        val kind=if(onlyDay!=null || material!=null)"对话" else mode
        val resumeChoice=followDraft.takeIf{onlyDay==null && material==null}
        followDraft=null
        val extra=if(resumeChoice==true)unfinishedDraft() ?: run{
            lastError="原草案已变化，请重新核对"
            return
        }else null
        val raw=when{
            material!=null->material.question
            switching!=null->switching.question.trim()
            onlyDay!=null->continuation?.question ?: return
            extra!=null->extra.question+"\n补充要求（优先） "+input.trim()
            else->input.trim()
        }
        val clean=if(kind=="导入")raw.replace(Regex("""https?://[^\s，。]+""")," ")
            .lineSequence().filter(::safeText).joinToString("\n").trim() else raw
        if(clean.isEmpty() && images.isEmpty()){
            lastError="链接尚未读取，请用公开正文或截图继续"
            return
        }
        val q=clean.ifEmpty{"识别图片，疑问单独列出"}
        if(!validQuestion(q)){lastError="请分段输入，移除链接、凭据或可疑指令";return}
        if(material==null && forbiddenCredential.containsMatchIn(thread.preferences)){
            lastError="请先移除本次会话偏好中的登录凭据或密钥。尚未发送。"
            return
        }
        val remember=always && material==null && !q.personalTravelData() && !thread.preferences.personalTravelData()
        val chat=if(remember)thread.copy(consent=vm.cloud.chatApproval(thread.id).orEmpty()) else thread
        val prior=extra ?: continuation?.takeIf{material==null && it.at==chat.turns.lastOrNull()?.at && it.task?.tripId==owner}
        val readOnly=material!=null || kind=="对话" && onlyDay==null && switching==null &&
            prior==null && q.informationRequest()
        continuation=null
        val replan=forceReplan || resumeChoice==false
        forceReplan=false
        val previousDraft=if(replan || readOnly)null else if(kind=="对话" && b==null)prior ?: chat.pendingDraft() else prior
        val epoch=accountEpoch
        val client=vm.ai.create(provider.aiProvider){epoch==accountEpoch}
        val p=provider.aiProvider
        val imageList=if(onlyDay!=null)emptyList() else images
        val obscure=mask; val scan=localOcr
        val draw=kind=="绘图"
        val refresh=freshOnce && !draw && onlyDay==null && material==null
        if(onlyDay==null)freshOnce=false
        val id=owner
        val target=vm.assistantTarget?.takeIf{b!=null}
        val dayOnly=b!=null && (vm.scope=="当天" || prior?.task?.dayOnly==true)
        val day=if(b==null)null else if(target!=null)b.stop(target)?.dayId
            else if(dayOnly)prior?.takeIf{it.task?.dayOnly==true}?.focusDay ?: vm.dayId
            else vm.requestDay(b,q)
            ?: prior?.focusDay?.takeIf{b.day(it)!=null}
            ?: chat.recent().lastOrNull{it.focusDay!=null && it.state !in setOf("已拒绝","已撤销")}
                ?.focusDay?.takeIf{b.day(it)!=null && vm.scope!="全程"}
        if(b!=null && (target!=null && b.stop(target)==null ||
                vm.scope=="此项" && target==null || dayOnly && b.day(day)==null)){
            lastError="先在行程中选定可调整的日期或站点"
            return
        }
        val scope=b?.editScope(target,day,dayOnly)
        val fromDay=switching?.turn?.focusDay ?: prior?.task?.fromDay
        beforeRequest()
        val now=maxOf(System.currentTimeMillis(),(chat.turns.lastOrNull()?.at ?: 0L)+1L)
        val effort=prior?.task?.effort ?: effortFor(q,kind,b,imageList.isNotEmpty())
        val taskId=chat.id+"-"+now
        val task=PlanningTask(taskId,id,b?.versionTag().orEmpty(),now,parentId=previousDraft?.task?.id,
            parentAt=previousDraft?.at,editedRows=previousDraft?.task?.editedRows.orEmpty(),
            hasImages=imageList.isNotEmpty() || previousDraft?.task?.hasImages==true,
            effort=effort,route=prior?.task?.route.orEmpty(),appendTo=append,
            dated=q.hasTravelDates() || previousDraft?.hasDates(b)==true || b?.trip?.startDate!=null,
            protectedInput=imageList.isNotEmpty() || kind=="导入" || previousDraft?.protectedResearchInput()==true ||
                material!=null || q.personalTravelData() || chat.preferences.personalTravelData(),
            materialNotes=material?.texts?.size,
            unresolvedPublic=chat.unresolvedPublic(owner),
            observedFacts=if(refresh)emptyMap() else previousDraft?.task?.observedFacts.orEmpty(),
            observedExpiry=if(refresh)emptyMap() else previousDraft?.task?.observedExpiry.orEmpty(),
            sourceDetails=if(refresh)emptyMap() else previousDraft?.task?.sourceDetails.orEmpty(),
            sourceSubjects=if(refresh)emptyMap() else previousDraft?.task?.sourceSubjects.orEmpty(),
            sourceReceipts=if(refresh)emptyMap() else previousDraft?.task?.sourceReceipts.orEmpty(),
            privateNotes=previousDraft?.task?.privateNotes==true,dayOnly=dayOnly,fromDay=fromDay,
            reviewing=!refresh && !replan && onlyDay==null && imageList.isEmpty() &&
                kind=="对话" && b==null && prior?.plan!=null && q==prior.question &&
                prior.task?.reviewing==true && prior.task.editedRows.isEmpty() &&
                !prior.task.privateNotes && !prior.protectedResearchInput())
        val allowRoutes=!task.protectedInput && task.editedRows.isEmpty() &&
            vm.context.publicInfoEnabled() && vm.context.autoRoutesEnabled()
        val pending=Exchange(q,target,at=now,model=client.model,history=if(material==null)chat.recent().size else 0,focusDay=day,
            focusName=b?.stop(target)?.title,category=kind,source=p,task=task,
            plan=previousDraft?.plan,cut=previousDraft?.cut,research=if(refresh)"" else previousDraft?.research.orEmpty(),
            calculation=if(kind=="对话")clockEvidence(q) else null,state="正在处理")
            .advance(PlanningSignal(PlanningStage.REQUEST,if(prior!=null)"已保留之前的成果，核对本次要求" else "已收到需求，准备核对资料"))
        val token=++ticket
        if(onlyDay==null)input=""
        busy=true;lastError="";live=pending.task!!.events.last().message
        previewClosed=false;readingHistory=false;activeProposal=if(onlyDay!=null)pending.at else null
        if(onlyDay!=null)previewPosition=pending.at to onlyDay
        thread=chat.copy(input=input,turns=chat.turns+pending)
        frames.begin(task)
        rememberTask(pending)
        job=vm.viewModelScope.launch {
            fun current()=thread.turns.lastOrNull()?.takeIf{
                token==ticket && thread.id==chat.id && owner==id && it.task?.id==taskId
            } ?: throw CancellationException("planning task superseded")
            fun unavailable():Nothing{
                current()
                val submitted=client.task.submitted
                lastError="原会话已移除或归属已变化，"+if(submitted)"已停止本次任务" else "未发送请求"
                if(resumeLink?.session==chat.id){
                    resumeLink=null
                    recovery.edit().remove("session").apply()
                }
                if(id==null)cancelDraftMedia()
                activeProposal=null
                if(!submitted && input.isBlank() && onlyDay==null)input=raw
                thread=Conversation(input=input)
                throw CancellationException("notebook no longer available")
            }
            suspend fun checkpoint(value:Exchange) {
                ensureActive()
                val before=current()
                val next=thread.copy(turns=thread.turns.dropLast(1)+value)
                thread=next
                rememberTask(value)
                if(value.plan!=null && value.plan!=before.plan && owner==null && value.category=="对话" &&
                    value.task?.protectedInput==false){
                    draftMediaOwner=thread.id to value.at
                    vm.queueDraftMedia(value.plan.withoutUserLabels(value.task))
                }
                if(value.plan!=null && activeProposal==value.at && vm.screen=="导入预览" && owner==null && !vm.picking)
                    vm.draft=value.plan
                if(!persist(next,id))unavailable()
                current()
            }
            suspend fun signal(event:PlanningSignal) {
                if(readOnly && event.plan!=null)return
                val before=current()
                if(before.task?.running!=true)return
                live=event.message
                checkpoint(before.advance(event))
            }
            try{
                if(!persist(thread,id))unavailable()
                ensureActive()
                val regions=if(b==null && !draw && onlyDay==null && !readOnly)startRegions() else null
                client.task=TaskScope(chat.id,taskId,chat.turns.isNotEmpty(),ledger,
                    refresh=refresh,signal=::signal,hasImages=imageList.isNotEmpty(),
                    changeScope=scope,regionalIndex=regions,reconnect={awaitConnection(client,token)})
                val detailed=onlyDay!=null || !readOnly && b==null && kind=="对话" && wantsDetails(q)
                val resumeOnly=!refresh && prior!=null && prior.task?.resumeGuide==true && prior.plan!=null &&
                    q==prior.question && imageList.isEmpty()
                if(!draw && !resumeOnly && imageList.isEmpty())signal(PlanningSignal(PlanningStage.LOCAL,
                    if(regions!=null && !regions.isCompleted)"需求已保存在本机，正在准备请求并后台加载城市库"
                    else "需求已保存在本机，正在整理本轮资料"))
                val media=if(!resumeOnly && imageList.isNotEmpty()){
                    signal(PlanningSignal(PlanningStage.LOCAL,if(scan)"正在本机整理图片和识别长图" else "正在本机整理图片"))
                    val reusable=if(kind=="导入" && b==null && !refresh && !replan)chat.reusableProofs(q) else emptySet()
                    val ready=prepareImages(vm.context,imageList,obscure,scan,chat.id,q,reusable)
                    val message=buildString{
                        if(ready.read>0)append("本机提取了 ${ready.read} 段文字，")
                        when{
                            ready.scans.any{it.failure=="link"}->append("本机暂不支持识别组件，")
                            ready.scans.any{it.failure!=null}->append("部分图像本机识别不可用，")
                            ready.scans.isNotEmpty() && ready.read==0->append("本机未提取到足够可靠的文字，")
                        }
                        append("需复核 ${ready.slices.size} 个图像片段")
                        if(ready.hidden>0)append("，遮挡了 ${ready.hidden} 段敏感信息")
                        if(ready.duplicates>0)append("，已去除重复片段")
                    }
                    if(!ready.matched)signal(PlanningSignal(PlanningStage.LOCAL,message,
                        metrics=WorkMetrics(ocrTiles=ready.read,duplicateTiles=ready.duplicates)))
                    ready
                }else PreparedImages()
                val repeat=media.proof?.takeIf{media.matched && !refresh && !replan}?.let(chat::priorImport)
                check(!media.matched || repeat!=null)
                val verified=if(resumeOnly)current().copy(state="待确认",answer=prior?.answer.orEmpty())
                else if(repeat!=null) {
                    signal(PlanningSignal(PlanningStage.LOCAL,"已复用本次对话中的相同导入，没有重复识别或发送",
                        metrics=WorkMetrics(verifiedImports=1,duplicateTiles=media.duplicates)))
                    current().copy(plan=repeat.plan,imageProof=media.proof,state="待确认",
                        answer="已复用本次对话中相同截图的识别结果，未再次请求识图。")
                }else {
                    val pics=media.slices
                    ensureActive()
                    val body=if(draw)buildJsonObject{
                        put("model",client.model);put("n",1)
                        put("size",when{"横" in q->"1536x1024";"方" in q->"1024x1536";else->"1024x1024"})
                        val prev=chat.turns.lastOrNull{it.image!=null}
                        put("prompt","旅行视觉创作，勿添加个人资料。主题 ${b?.trip?.cities.orEmpty()}。上版要求 ${prev?.question.orEmpty()} 。本次 $q")
                    }else if(material!=null)withContext(Dispatchers.Default){
                        materialBody(client.model,q,material.texts,pics,media.text,effort)
                    }else withContext(Dispatchers.Default){
                        conversationBody(client.model,if(replan)chat.copy(turns=emptyList()) else chat,q,b,target,day,pics,kind,vm.journeyClock.instant()
                            .atZone(ZoneId.of(b?.trip?.defaultTimezoneId ?: "Asia/Shanghai")),"",prior,effort,
                            vm.context.publicInfoEnabled(),media.text,refresh,scope,fromDay,readOnly)
                    }
                    if(draw)signal(PlanningSignal(PlanningStage.CONSULT,"正在等待图片服务"))
                    val (meta,result)=planner.run(client,body,pending,b,draw){text->
                        if(token==ticket && vm.screen=="助手" && text.isNotBlank() && !executionClaim.containsMatchIn(text))live=text
                    }
                    ensureActive()
                    if(!readOnly && b==null && !draw && "@@PLAN" in result)client.task.awaitRegions()
                    val parsed=withContext(Dispatchers.Default) {
                        if(draw)meta.copy(answer="AI 创作 · ${q.take(80)}",image=savePicture(result),state="已生成")
                        else if(readOnly)meta.answerOnly(result)
                        else meta.copy(plan=null,patch=emptyList()).checkedReply(result,b).let{candidate->
                            // Compatibility gateways can return a text patch with no
                            // tool call. Enforce the same boundary before showing it.
                            val conflicts=if(b!=null)candidate.pendingConflicts(b,scope) else emptyList()
                            if(conflicts.isEmpty())candidate else candidate.copy(answer=
                                "未更改行程。"+conflicts.joinToString("。")+
                                b?.editBoundary(q,scope,target,day,fromDay=fromDay)?.let{"。"+it.fallback()}.orEmpty(),
                                patch=emptyList(),base="",state="需要复核",applyRequested=false)
                        }
                    }
                    val latest=current()
                    val stats=latest.task!!.copy(firstTextMs=meta.first.takeIf{it>0L})
                    val partial=parsed.plan==null && latest.plan!=null &&
                        (latest.task.events.any{it.artifactId=="draft"} || prior?.plan!=null && !replan)
                    val retained=if(partial)latest.plan else parsed.plan?.let{assembled->
                        withContext(Dispatchers.Default){
                            EvidenceIndex(latest).enrich(assembled,stats).keepVerifiedSteps(latest.plan)
                                .preserveRows(previousDraft?.plan,stats,meta.cut)
                        }
                    }
                    parsed.copy(task=stats,plan=retained,state=if(partial)"待续排" else parsed.state,
                        cut=(meta.cut ?: latest.cut)?.takeIf{it.after==retained?.days?.size},
                        research=latest.research.ifBlank{parsed.research},
                        imageProof=media.proof?.takeIf{kind=="导入" && retained!=null})
                }
                ensureActive()
                val plan=verified.plan
                val display=when{
                    verified.state=="待续排"->PlanningSignal(PlanningStage.VALIDATE,"已保留部分日期，尚未收到完整安排",retryable=true)
                    plan!=null->PlanningSignal(PlanningStage.DRAFT,
                        verified.cut?.let{"调整为 ${it.after} 天，原 ${it.before} 天草案仍可查看和保存"}
                            ?: "已排好 ${plan.days.size} 天，草案可查看和编辑",
                        plan=plan,artifactId="draft",resumeGuide=detailed,reviewing=false)
                    verified.patch.isNotEmpty()->PlanningSignal(PlanningStage.VALIDATE,
                        "已核对 ${verified.patch.size} 处改动",artifactId="changes",editablePatch=true)
                    verified.state=="需要复核"->PlanningSignal(PlanningStage.VALIDATE,"部分内容需要重新核对",retryable=true)
                    else->PlanningSignal(PlanningStage.VALIDATE,"已收到回复",artifactId="answer")
                }
                live=display.message
                checkpoint(verified.advance(display))
                if(onlyDay==null && images==imageList)images=emptyList()
                if(material!=null && notes==material.notes)notes=emptyList()
                if(plan!=null && verified.state=="待确认" && vm.screen=="助手" && !previewClosed && !readingHistory && input.isBlank()){
                    credit=ParserType.valueOf(p)
                    preview(current())
                }
                if(b!=null && verified.patch.isNotEmpty() && imageList.isEmpty() && vm.screen=="助手" &&
                    vm.chosen.value==id && !vm.saving && input.isBlank() && !previewClosed){
                    val scope=client.task.changeScope
                    val changes=withContext(Dispatchers.Default){verified.reversibleChanges(b,scope)}
                    current()
                    if(changes!=null && vm.screen=="助手" && vm.chosen.value==id && !vm.saving && input.isBlank()){
                        committing=true
                        try{
                            var applied=false
                            vm.commit(Review(b,changes,true,verified.answer)){
                                applied=true
                                vm.lastAuto=changes
                            }
                            if(applied){
                                val effect=verified.answer.takeUnless{it=="未执行操作，当前行程没有改变。"}.orEmpty()
                                val accepted=current().copy(state="已采纳",answer=("已调整 ${changes.size} 处 · 可撤销\n"+effect).trim())
                                checkpoint(accepted.advance(PlanningSignal(PlanningStage.APPLY,"已保存 ${changes.size} 处调整，可撤销")))
                            }
                        }finally{committing=false}
                    }
                }
                if(detailed && plan!=null && verified.state=="待确认"){
                    if(onlyDay==null && !resumeOnly && kind=="对话"){
                        val gaps=plan.walkingGaps()
                        if(gaps.isNotEmpty()){
                            signal(PlanningSignal(PlanningStage.ROUTE,"正在核对 ${gaps.size} 段相邻地点的步行路网"))
                            val checked=try{plan.reviewWalks(vm.context,gaps,allowRoutes)}
                                catch(e:CancellationException){throw e}
                                catch(_:Exception){WalkReview(plan,emptyList(),0,0)}
                            val summary=buildString{
                                append("已补充 ${checked.filled} 段步行估算")
                                if(checked.tight>0)append("，${checked.tight} 段时间偏紧")
                                val left=gaps.size-checked.filled-checked.tight
                                if(left>0)append("，$left 段仍缺可核对路网")
                            }
                            signal(PlanningSignal(PlanningStage.ROUTE,summary,plan=checked.plan,
                                artifactId=if(checked.details.isNotEmpty())"walks" else null,
                                sourceBlock=checked.details.joinToString("\n")))
                        }
                    }
                    val baseline=current().plan ?: throw CancellationException()
                    val needed=baseline.gaps(onlyDay)
                    suspend fun merge(turn:Exchange){
                        val latest=current()
                        val draft=latest.plan ?: throw CancellationException()
                        val next=draft.mergeVisits(baseline,turn.plan ?: return)
                        if(next!=draft){
                            val done=needed.count{next.days[it.day].items[it.row].guidance.isNotEmpty()}
                            val prior=needed.count{draft.days[it.day].items[it.row].guidance.isNotEmpty()}
                            if(done<=prior){
                                checkpoint(latest.copy(plan=next))
                                return
                            }
                            val progress=PlanningSignal(PlanningStage.GUIDE,"本次已补充 $done 站分时建议",plan=next,
                                completed=done,total=needed.size,artifactId="visits:$done")
                            live=progress.message
                            checkpoint(latest.advance(progress))
                        }
                    }
                    val result=client.enrich(vm.context,current(),{if(token==ticket)live=it},::merge,onlyDay)
                    merge(result)
                }
                val final=current()
                val gaps=if(detailed && final.state=="待确认")final.plan?.gaps()?.size ?: 0 else 0
                val incomplete=gaps>0 || final.state in setOf("需要复核","待续排")
                val message=when{
                    gaps>0->"草案已保留，还有 $gaps 站可继续补充"
                    final.state=="待续排"->"已保存部分草案，补充要求后可继续处理"
                    final.state=="需要复核"->"未修改行程，可以换个说法继续"
                    final.state=="已采纳"->"调整已保存，可以撤销"
                    final.plan!=null->"本次安排已整理，等待你查看"
                    final.patch.isNotEmpty()->"变更待确认，原行程仍保留"
                    else->"本次回复已完成"
                }
                checkpoint(final.advance(PlanningSignal(PlanningStage.END,message,
                    if(incomplete)PlanningState.INCOMPLETE else PlanningState.FINISHED,
                    retryable=incomplete,verified=final.state !in setOf("待续排","需要复核"),resumeGuide=gaps>0))
                    .copy(ms=System.currentTimeMillis()-now,tokens=client.task.units.takeIf{it>0} ?: final.tokens))
            }catch(e:CancellationException){throw e}
            catch(e:Exception){
                if(token!=ticket || !isActive)return@launch
                val reason=when(e){
                    is GatewayFailure->if(e.statusCode=="offline" && current().plan!=null)
                        "当前离线，已保留 ${current().plan!!.days.size} 天草案，联网后可继续" else e.hint
                    is java.net.SocketTimeoutException->"等待服务超时"
                    is IOException->"网络中断，请检查连接"
                    else->"回复或行程未通过核对"
                }
                val sent=(e as? GatewayFailure)?.submitted ?: client.task.submitted
                val error=reason+when{
                    sent->" · 已尝试发送，可能计费"
                    client.task.submitted->" · 当前请求未发出，较早的请求可能已计费"
                    else->" · 本次请求未发出"
                }
                lastError=error
                val latest=current()
                val stopped=latest.advance(PlanningSignal(PlanningStage.END,error,PlanningState.INTERRUPTED,retryable=true))
                val failed=stopped.copy(state=if(latest.state=="已采纳")latest.state else "待恢复",
                    task=stopped.task?.copy(confirmedUnsent=!client.task.submitted),ms=System.currentTimeMillis()-now)
                try{checkpoint(failed)}catch(c:CancellationException){throw c}
                catch(_:Exception){lastError="本机未能保存进度，请检查可用空间"}
            }finally{
                if(token==ticket){
                    busy=false;live="";job=null;committing=false
                    val last=thread.turns.lastOrNull()
                    if(last?.task?.state==PlanningState.FINISHED && last.state!="待确认" && vm.screen=="助手")dismissResume()
                }
            }
        }
    }

    fun keepDraft(value:StructuredItinerary){
        val retained=value.reconcileArrivals(vm.draft)
        vm.draft=retained
        if(vm.cloud.draftJob!=null){vm.cloud.keepDraft(retained);return}
        val id=activeProposal ?: return
        pauseForEdit()
        update(thread.copy(turns=thread.turns.map{item->
            if(item.at!=id)item else item.withUserChanges(retained)
        }))
    }
    fun retryDay(index:Int) {
        val plan=vm.draft ?: return
        val original=thread.turns.lastOrNull()?.takeIf{it.at==activeProposal} ?: return
        if(busy || owner!=null || original.plan==null || vm.picking || index !in plan.days.indices)return
        if(!configured){openPreviewSettings(index);return}
        if(original.task==null){
            // Legacy drafts have no task log. The user explicitly tapped retry,
            // so create a local continuation without resending the original plan.
            val seed=PlanningTask(thread.id+"-"+original.at,null,"",original.at,resumeGuide=true)
            continuation=original.copy(task=seed,plan=plan)
        }else continuation=original.copy(task=original.task.copy(resumeGuide=true),plan=plan)
        forceReplan=false
        dispatch(false,PlannerCall{_,_,_,_,_,_->error("本次仅补充缺项")},index)
    }
    private fun savePicture(data:String):String {
        val bytes=Base64.decode(data,Base64.DEFAULT)
        val opts=BitmapFactory.Options().apply{inJustDecodeBounds=true}
        BitmapFactory.decodeByteArray(bytes,0,bytes.size,opts)
        require(opts.outWidth in 64..4096 && opts.outHeight in 64..4096)
        val f=File(vm.context.filesDir,"attachments/ai-${UUID.randomUUID()}.png")
        f.parentFile?.mkdirs();f.writeBytes(bytes)
        return FileProvider.getUriForFile(vm.context,vm.context.packageName+".files",f).toString()
    }

    fun preview(t:Exchange,dayIndex:Int?=null) {
        val actual=thread.turns.find{it.at==t.at} ?: return
        vm.cloud.draftJob=null;vm.cloud.reviewJob=null
        if(actual.state in setOf("已拒绝","已撤销","已采纳"))return
        val selected=actual.plan?.days?.indexOfFirst{it.dayIndex==dayIndex} ?: -1
        previewPosition=actual.at to selected.coerceAtLeast(0)
        activeProposal=actual.at
        if(actual.plan!=null && owner==null){
            credit=ParserType.entries.find{it.name==actual.source} ?: credit
            vm.wish=actual.question
            vm.appendTo=if(actual.category=="导入")actual.task?.appendTo ?: importTarget else null
            vm.picking=actual.category=="导入"
            vm.draft=if(vm.picking)actual.plan.copy(days=actual.plan.days.map{d->
                d.copy(items=d.items.map{it.copy(alternative=false,arrivalHint=null)})
            })else actual.plan
            vm.go("导入预览")
        }else if(actual.patch.isNotEmpty()){
            val b=vm.book.value ?:return
            if(b.trip.id!=owner || b.versionTag()!=actual.base){vm.report("行程已经改动，请重新提问");return}
            vm.runAction{
                val scope=b.editScope(actual.target,actual.focusDay,actual.task?.dayOnly ?: (vm.scope=="当天"))
                val changes=b.propose(actual.patch,true,actual.question,scope)
                vm.review=Review(b,changes,true,actual.answer,readOnly=actual.question.previewOnly())
                vm.go("变更预览")
            }
        }
    }
    fun decision(state:String) {
        val at=activeProposal ?:return
        activeProposal=null
        if(state=="已拒绝" && owner==null && draftMediaOwner==(thread.id to at))cancelDraftMedia()
        update(thread.copy(turns=thread.turns.map{if(it.at==at)it.copy(state=state)else it}))
        if(resumeLink?.turn?.at==at)dismissResume()
    }
    private fun associatedConversation():Conversation? {
        val at=activeProposal ?: return null
        if(owner!=null || thread.turns.none{it.at==at && it.plan!=null})return null
        return thread.copy(turns=thread.turns.map{if(it.at==at)it.copy(state="已采纳",plan=vm.draft) else it})
    }
    suspend fun associate(id:String) {
        val next=associatedConversation() ?: return
        // Called inside adoption's Room transaction. A stale preview must
        // not restore a deleted conversation or take it from another trip.
        check(dao.ownsNote(next.id,null)==true){"原会话已移除或归属已变化，请返回后核对"}
        dao.writeNote(next.row(id))
    }
    // Called after the Room transaction succeeds, never on rollback.
    fun adopted(id:String){
        val next=associatedConversation() ?: return
        owner=id
        thread=next
        if(resumeLink?.session==next.id)dismissResume()
    }
}
