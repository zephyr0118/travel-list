package com.example.tripexecutor.ui

import androidx.compose.runtime.*
import androidx.lifecycle.viewModelScope
import com.example.tripexecutor.data.*
import com.example.tripexecutor.domain.Book
import com.example.tripexecutor.platform.DepartureChecks
import com.example.tripexecutor.provider.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.serialization.json.*

/** The foreground observer only synchronizes. It never owns the planning
 * process. Navigation, suspension and process death send no pause or cancel. */
internal class CloudPlan(val vm:MainViewModel) {
    var history by mutableStateOf(emptyList<CloudJob>())
        private set
    var options by mutableStateOf(CloudOptions())
        private set
    var warning by mutableStateOf("")
    var connected by mutableStateOf(true)
        private set
    val completions=MutableSharedFlow<String>(extraBufferCapacity=4)
    var ready by mutableStateOf(false)
        private set
    var authorized by mutableStateOf(false)
        private set
    fun authorizedForSubmission(){authorized=true}
    var preparing by mutableStateOf<String?>(null)
    var submitting by mutableStateOf("")
    var selected by mutableStateOf<String?>(null)
    var noticeTap by mutableStateOf<String?>(null)
    var detail by mutableStateOf<CloudResult?>(null)
    var loadingDetail by mutableStateOf<String?>(null)
    var draftJob by mutableStateOf<CloudJob?>(null)
    private val supplements=mutableMapOf<String,MutableState<String>>()
    fun pendingSupplement(job:CloudJob)=supplements.getOrPut(job.key){mutableStateOf("")}
    private val answers=mutableMapOf<String,QuestionAnswers>()
    fun answers(job:CloudJob,form:PlanningQuestions):QuestionAnswers =
        answers[job.key]?.takeIf{it.form==form} ?: QuestionAnswers(form).also{answers[job.key]=it}
    private val readers=linkedMapOf<String,CloudReadingState>()
    fun reading(key:String):CloudReadingState {
        val value=readers.remove(key) ?: CloudReadingState()
        if(readers.size>=16)readers.remove(readers.keys.first())
        readers[key]=value
        return value
    }
    var reviewJob:CloudJob?=null
    val active get()=history.any{it.active}
    val unread get()=history.any{it.unread}
    val foreground get()=history.firstOrNull{it.unread && it.brief!=null} ?:
        history.firstOrNull{it.active || it.unread || it.command!=null}
    val selectedJob get()=get(selected)
    val resources=CloudResources(vm)
    var departures by mutableStateOf(emptyList<DepartureGrant>())
        private set
    var reviewBusy by mutableStateOf(false)
        private set
    private var owner:String?=null
    fun chatApproval(session:String)=if(ready && !privateMode)instantChatGrant(owner,session) else null
    private var service:CloudSync?=null
    private var generation=0
    private val initializing=Mutex()
    private val preferenceWrite=Mutex()
    private val locks=mutableMapOf<String,Mutex>()
    private val inProgress=mutableMapOf<String,Job>()
    private val controls=mutableStateMapOf<String,String>()
    private val syncSlots=Semaphore(3)
    private var controller=SupervisorJob(vm.viewModelScope.coroutineContext[Job])
    private var nextDiscovery=0L
    private var discovery=false
    private var withdrawing=false
    private var nextWithdrawal=0L
    private val nextPoll=mutableMapOf<String,Long>()
    private val localPref=vm.context.getSharedPreferences("travel-local-v1",0)
    var offerHabits by mutableStateOf(localPref.getBoolean("offerHabits",true))
        private set
    fun showHabitControl(visible:Boolean){
        offerHabits=visible
        localPref.edit().putBoolean("offerHabits",visible).apply()
    }
    var privateMode by mutableStateOf(localPref.getBoolean("offline",false))
        private set
    val canSync get()=!privateMode && !options.revoked && !options.revoking && !withdrawing
    val authorizedForSegment get()=authorized && service?.vault?.hasSegmentAuthorization==true
    val canSearchPlaces get()=ready && canSync && authorizedForSegment
    suspend fun searchPlaces(name:String,city:String,kind:String):List<PlaceResult> {
        val current=checkNotNull(service)
        val ticket=generation
        check(canSearchPlaces)
        val data=current.searchPublicPlace(placeSearchRequest(name,city,kind))
        check(ticket==generation && service===current && canSearchPlaces)
        return data.editorChoices(city)
    }
    fun get(key:String?)=history.firstOrNull{it.key==key}
    fun working(key:String)=key in controls
    fun session(id:String,trip:String?)=history.filter{it.session==id && it.belongsTo(trip)}
    fun threadJob(id:String,trip:String?)=history.firstOrNull{it.session==id && it.belongsTo(trip)}
    fun latestThread(trip:String?,focus:String?=null)=history.resumeThread(trip,focus)
    suspend fun awaitLocalHistory(){
        if(!ready)launchWork{load()}.join()
    }
    fun specified(id:String?)=id!=null && history.any{it.session==id}
    fun lock(key:String)=locks.getOrPut(key){Mutex()}

    fun launchWork(onError:(String)->Unit={warning=it},block:suspend ()->Unit):Job {
        val tag=generation
        return vm.viewModelScope.launch(controller) {
            try{block()}
            catch(e:CancellationException){throw e}
            catch(e:Exception){
                ensureActive()
                if(tag!=generation)return@launch
                if(e is CloudFailure && e.code==403)markRevoked()
                else onError((e as? CloudFailure)?.explanation ?: "本机未能完成这一步，请检查存储和授权后重试")
            }
        }
    }

    fun clearDraft(){
        val job=draftJob ?: return
        if(vm.wish==job.question)vm.wish=""
        vm.guideInput=false;vm.picking=false;vm.appendTo=null
        vm.studio.cloudDay=0
        vm.draft=null;draftJob=null
    }

    private fun hideCloudViews(keepLegacy:Boolean){
        history=if(keepLegacy)history.filter{it.legacy} else emptyList()
        selected=null;detail=null;loadingDetail=null;resources.reset();readers.clear()
        supplements.clear()
        answers.clear()
        if(!keepLegacy || draftJob?.legacy!=true)clearDraft()
        if(reviewJob!=null){vm.review=null;reviewJob=null}
        preparing=null;submitting=""
        vm.studio.cloudConsent=null
    }

    private fun clearMemory(){
        owner=null;service=null
        departures=emptyList();reviewBusy=false
        hideCloudViews(keepLegacy=false)
        options=CloudOptions();ready=false;authorized=false
        warning=""
        nextPoll.clear();nextDiscovery=0;nextWithdrawal=0
    }

    private fun resetWork(){
        noticeTap=null
        generation++
        controller.cancel()
        controller=SupervisorJob(vm.viewModelScope.coroutineContext[Job])
        loadingDetail=null
        inProgress.clear();controls.clear();discovery=false;withdrawing=false
    }

    fun credentialsChanged(){
        CloudAlerts.stop(vm.context)
        DepartureMonitor.dismissAll(vm.context)
        resetWork()
        clearMemory()
        launchWork{load()}
    }

    suspend fun load():CloudSync?=initializing.withLock{
        if(ready)return@withLock service
        val key=withContext(Dispatchers.IO){vm.keys.get("ALONG")?.takeIf{it.isNotBlank()}}
        if(key==null){ready=true;return@withLock null}
        val user=CloudVault.owner(key)
        var invalid=false
        val (vault,settings,jobs)=withContext(Dispatchers.IO){
            val files=CloudVault.create(vm.context,user)
            val preferences=files.options()
            if(preferences.revoked)files.completeRevocation()
            if(!preferences.revoked)runCatching{CloudVault.migrate(vm.context,user,files)}.onFailure{invalid=true}
            val records=files.list{invalid=true}.map{job->
                if(job.resultVersion==null || job.adoptedCurrent)job
                else restoredMarker(job)?.also(files::save) ?: job
            }
            if(!invalid)files.tidy(records)
            Triple(files,preferences,records)
        }
        currentCoroutineContext().ensureActive()
        owner=user;options=settings
        authorized=vault.identity!=null
        service=CloudSync(vault,CloudHttps(user){vm.keys.get("ALONG")}){
            vm.keys.get("CLOUD_SCOPE")?.takeIf{it.matches(Regex("[0-9a-f]{64}"))}?.let{CloudIdentity(it)}
        }
        history=if(settings.revoked || settings.revoking || withdrawing)jobs.filter{it.legacy} else jobs
        if(invalid)warning="部分本地记录未通过校验，已保留原文件。将从云端核对其他任务。"
        ready=true
        if(canSync)history.filter{it.autoReviewPending}.forEach{recoverReview(it.key)}
        service
    }

    /** Result and Room have separate durable stores. If the process died
     * between them, re-evaluate the untouched base. A committed Room marker
     * above inhibits replay, including after the user has undone a change. */
    internal fun recoverReview(key:String){
        launchWork(onError={warning="成稿已保留，自动调整未确认。请打开变更预览核对。"}){
            yield()
            snapshotFlow{vm.saving}.first{!it}
            lock(key).withLock{
                val current=get(key)?.takeIf{it.autoReviewPending && canSync} ?: return@withLock
                val result=requireService().read(current)
                applyWhenSafe(current,result)
            }
        }
    }

    suspend fun requireService():CloudSync=load() ?: throw CloudFailure("请先在设置中连接个人 AI 服务",true)
    fun publish(key:String,job:CloudJob?){
        val existed=get(key)
        if(job==existed)return
        if(job?.status!="waiting" || existed?.version!=job.version)answers.remove(key)
        CloudAlerts.update(vm.context,options.alertEpoch,existed,job)
        history=when{
            job==null->history.filterNot{it.key==key}
            existed!=null->history.map{if(it.key==key)job else it}
            else->(history+job).sortedByDescending{it.created}
        }
        val receiptChanged=job==null || existed?.sameReceipt(job)!=true
        if(selected==key && receiptChanged)detail=null
        if(existed!=null && job!=null && (receiptChanged || existed.resourceTrip!=job.resourceTrip))
            resources.drop(key)
        if(job==null){nextPoll.remove(key);supplements.remove(key);resources.drop(key);existed?.let{readers.remove(it.resultKey)}}
        if(job?.confirmedFinal==true && job.unread && receiptChanged && !job.localOnly &&
            selected!=key && vm.screen !in setOf("助手","规划记录","旅行"))
            completions.tryEmit(key)
    }
    suspend fun persist(job:CloudJob){
        val vault=requireService().vault
        withContext(Dispatchers.IO){vault.save(job)}
        publish(job.key,job)
    }

    suspend fun saveOptions(update:(CloudOptions)->CloudOptions)=preferenceWrite.withLock{
        val service=requireService()
        val settings=update(options)
        withContext(Dispatchers.IO){service.vault.options(settings)}
        options=settings
    }
    fun chooseModel(model:String){if(model in cloudModels)launchWork{saveOptions{it.copy(model=model)}}}
    fun stopApprovals(session:String?=null){
        launchWork{
            saveOptions{it.withdraw(session)}
            vm.report("已改为发送前确认")
        }
    }
    fun privateMode(enabled:Boolean){
        if(privateMode==enabled)return
        if(enabled){
            privateMode=true
            vm.studio.accountChanging()
            vm.cancelDraftMedia();vm.researchQueue(emptyList())
            if(departures.isNotEmpty())vm.report("本机已停用行前复核。恢复云端同步后会确认停止，已接收的任务可能继续。")
        }
        // Do not re-enable network access until its privacy preference is
        // durable. This infrequent switch also must survive abrupt power-off.
        val saved=localPref.edit().putBoolean("offline",enabled).apply{
            if(enabled)putLong("reviewEpoch",localPref.getLong("reviewEpoch",0)+1)
        }.commit()
        privateMode=enabled || !saved
        if(!saved){
            localPref.edit().putBoolean("offline",true).apply()
            vm.report("本机模式未能写入存储。本次保持离线，请检查空间，重启后核对设置。")
        }
        credentialsChanged()
    }

    private suspend fun markRevoked(){
        val client=service ?: return
        departures=emptyList();DepartureMonitor.dismissAll(vm.context)
        CloudAlerts.stop(vm.context)
        val settings=CloudOptions(revoked=true)
        options=settings
        authorized=false
        hideCloudViews(keepLegacy=true)
        warning="云端授权已撤销，已停止同步。保存到旅行的日程仍可使用。"
        resetWork()
        val tag=generation
        withdrawing=true
        try{
            withContext(Dispatchers.IO+NonCancellable){
                preferenceWrite.withLock{
                    client.vault.options(settings)
                    client.vault.completeRevocation()
                }
            }
        }catch(cancelled:CancellationException){
            throw cancelled
        }catch(_:Exception){
            if(tag==generation){
                options=CloudOptions(revoking=true)
                warning="云端已撤销。本机清理尚未完成，请检查可用空间后重试。"
                nextWithdrawal=System.currentTimeMillis()+60_000
            }
        }finally{
            if(tag==generation)withdrawing=false
        }
    }

    fun revoke(){
        val client=service ?: return
        if(withdrawing || privateMode || options.revoked || !ready)return
        departures=emptyList();DepartureMonitor.dismissAll(vm.context)
        CloudAlerts.stop(vm.context)
        // Cancel local subscriptions and data transfers immediately. This
        // is an explicit account action, never called by a lifecycle event.
        resetWork()
        withdrawing=true
        hideCloudViews(keepLegacy=true)
        // The in-memory gate is closed before the first suspension, even
        // if storage or networking fails while recording the withdrawal.
        val pending=options.withdraw().copy(revoking=true)
        options=pending
        nextWithdrawal=System.currentTimeMillis()+60_000
        val tag=generation
        launchWork(onError={warning="撤销尚未确认。已停止读取，联网后会继续尝试。"}){
            try{
                // Pin the old vault before suspending. Removing or replacing
                // the personal key must not erase a pending withdrawal.
                withContext(Dispatchers.IO+NonCancellable){
                    preferenceWrite.withLock{client.vault.options(pending)}
                }
                currentCoroutineContext().ensureActive()
                if(generation!=tag || service!==client)return@launchWork
                client.revoke()
                markRevoked()
            }finally{if(tag==generation)withdrawing=false}
        }
    }

    fun enable(){
        if(!options.revoked || privateMode || withdrawing)return
        launchWork{
            val client=requireService()
            withContext(Dispatchers.IO){client.vault.completeRevocation()}
            saveOptions{CloudOptions()}
            warning="";nextDiscovery=0
        }
    }

    fun review(book:Book,action:String,job:CloudJob?=null,alerts:Boolean=false){
        if(reviewBusy || !canSync && action!="stop")return
        reviewBusy=true
        val tag=generation
        launchWork(onError=vm::report){
            try{
                val client=requireService()
                val before=departures.singleOrNull{it.trip==book.trip.id}
                val selected=when(action){
                    "start"->{
                        val current=job?.takeIf{get(it.key)==it && vm.context.reviewAllowed()} ?: return@launchWork
                        val consent=vm.context.reviewConsent()
                        current.grant(book,client.read(current),alerts,System.currentTimeMillis()).copy(consent=consent)
                    }
                    "sync"->before ?: return@launchWork
                    else->before?.command(action) ?: return@launchWork
                }
                if(action=="sync")DepartureMonitor.refresh(vm.context,client,vm.db.dao(),selected.grant)
                else DepartureMonitor.submit(vm.context,client,selected,vm.db.dao())
                val fresh=DepartureMonitor.read(client.vault)
                if(tag==generation)updateDepartures(client,fresh)
            }finally{if(tag==generation)reviewBusy=false}
        }
    }

    private suspend fun updateDepartures(client:CloudSync,list:List<DepartureGrant>){
        val previous=departures
        departures=list
        for(grant in list){
            if(service!==client)return
            if(grant.facts.none{it.kind=="route"} || previous.any{it.grant==grant.grant && it.synced==grant.synced})continue
            val job=get(grant.key)?.takeIf{grant.matches(it)} ?: continue
            resources.reloadSegments(job,client)
        }
    }

    private suspend fun monitorReviews(){
        combine(vm.book,DepartureChecks.changes,DepartureMonitor.changed,
            snapshotFlow{listOf(ready,connected,privateMode,authorized,options.revoking,options.revoked,
                history.map{it.key to it.resourceTrip})}){_,_,_,_->Unit}.conflate().collect{
            val client=service ?: return@collect
            if(!ready || !authorized || options.revoking || options.revoked)return@collect
            try{
                val before=DepartureMonitor.read(client.vault)
                if(before.isNotEmpty())DepartureMonitor.refresh(vm.context,client,vm.db.dao())
                val list=if(before.isEmpty())before else DepartureMonitor.read(client.vault)
                if(service===client)updateDepartures(client,list)
            }catch(c:CancellationException){throw c}
            catch(_:Exception){if(service===client)warning="行前复核尚未同步，请稍后在清单查看。"}
        }
    }

    suspend fun observe()=coroutineScope{
        CloudAlerts.visible=true
        CloudAlerts.dismiss(vm.context)
        val reviews=launch{monitorReviews()}
        val storedRoutes=launch{observeStoredRoutes()}
        var entering=true
        val monitor=launch{
            vm.context.cloudConnectivity().collect{online->
                val restored=!connected && online
                connected=online
                if(entering && online && !restored && ready && canSync)resources.retryInterrupted()
                entering=false
                if(restored && ready && canSync){
                    nextDiscovery=0
                    resources.retryInterrupted()
                    val now=System.currentTimeMillis()
                    history.filter{it.afterReconnect(now)}.forEach{refresh(it.key,false)}
                    if(history.any{it.needsSync})vm.report("网络已恢复，正在核对规划进度")
                }
            }
        }
        try{observeForeground()}finally{
            reviews.cancel()
            storedRoutes.cancel()
            monitor.cancel()
            CloudAlerts.visible=false
            if(canSync && options.alertEpoch.isNotEmpty())
                history.forEach{CloudAlerts.update(vm.context,options.alertEpoch,null,it)}
        }
    }

    private suspend fun observeForeground(){
        nextDiscovery=0L
        nextPoll.clear()
        if(!ready)launchWork{load()}
        while(currentCoroutineContext().isActive){
            val now=System.currentTimeMillis()
            if(connected && !privateMode && ready && service!=null){
                if(options.revoking && now>=nextWithdrawal)revoke()
                if(canSync){
                    val known=history
                    for(job in known)if(job.needsSync && now>=job.retryAt &&
                        now>=(nextPoll[job.key] ?: 0L))refresh(job.key,false)
                    if(!discovery && now>=nextDiscovery && service?.vault?.identity!=null)discover()
                }
            }
            delay(if(history.any{it.active})900L else 2_500L)
        }
    }

    fun synchronize(){
        if(!canSync)return
        if(!ready)launchWork{load()}
        nextDiscovery=0;nextPoll.clear()
        history.filter{!it.localOnly && (it.active || it.needsResult || it.command!=null || it.albumRunning || it.albumReady)}.forEach{refresh(it.key)}
    }

    private fun discover(){
        if(!canSync || discovery)return
        val tag=generation
        discovery=true
        nextDiscovery=System.currentTimeMillis()+120_000L
        launchWork(onError={message->warning=message;nextDiscovery=System.currentTimeMillis()+35_000}){
            try{
                val client=requireService()
                client.discover { packet->
                    if(!canSync)return@discover
                    val remote=packet.cloudString("id") ?: return@discover
                    val prior=history.firstOrNull{it.remote==remote}
                    if(prior!=null){
                        if(!prior.localOnly && !prior.requiresAction && prior.command==null &&
                            (prior.status!=packet.cloudString("status") || prior.version.toLong()!=packet.cloudLong("version") ||
                                prior.updated<(packet.cloudDouble("updated_at")?.toLong() ?: 0) ||
                                prior.acceptsAlbum && prior.albumSerial<(packet.cloudLong("albumSerial") ?: 0)))
                            refresh(prior.key)
                    }else{
                        // A lost creation reply must first use its original
                        // idempotency key, never become a second local task.
                        val session=packet.cloudString("sessionId")
                        if(history.none{it.session==session && !it.accepted && !it.localOnly}){
                            val job=runCatching{restoreCloudJob(packet,System.currentTimeMillis())}.getOrNull()
                            if(job!=null)persist(job)
                        }
                    }
                }
                if(warning.contains("连接") || warning.contains("云端暂未"))warning=""
            }finally{if(tag==generation)discovery=false}
        }
    }

    fun refresh(key:String,manual:Boolean=true){
        if(!canSync || key in inProgress || key in controls)return
        val current=get(key) ?: return
        if(current.localOnly)return
        nextPoll[key]=System.currentTimeMillis()+4_000
        val task=launchWork{
            syncSlots.withPermit{
                lock(key).withLock{
                    val job=get(key) ?: return@withLock
                    if(!canSync || !manual && !job.needsSync)return@withLock
                    syncNow(job)
                }
            }
        }
        if(!task.isCompleted){
            inProgress[key]=task
            task.invokeOnCompletion{vm.viewModelScope.launch{if(inProgress[key]===task)inProgress.remove(key)}}
        }
    }

    private suspend fun syncNow(job:CloudJob){
        val client=requireService()
        val key=job.key
        if(!canSync)return
        client.sync(job,{next->if(canSync)publish(key,next)},preserve={copy->
            if(canSync){
                publish(copy.key,copy)
                if(draftJob?.key==key)draftJob=copy
            }
        }){next,result->
            if(canSync){
                if(selected==key)detail=result
                resources.accept(next,result)
                if(next.intent=="revise" && next.trip!=null && !next.adoptedCurrent)
                    applyWhenSafe(next,result)
            }
        }
        val ready=get(key) ?: return
        if(ready.albumReady && canSync && ready.command==null && ready.retryAt<=System.currentTimeMillis()){
            val saved=try{client.fetchAlbum(ready)}
            catch(e:CancellationException){throw e}
            catch(_:Exception){
                if(canSync && get(key)==ready)persist(ready.copy(albumFailures=ready.albumFailures+1))
                null
            }
            if(saved!=null && canSync && get(key)==ready){
                publish(key,saved)
                val result=if(selected==key)detail else null
                if(result!=null)resources.accept(saved,result)
                else launchWork{
                    val view=client.read(saved)
                    if(get(key)?.let{it.sameReceipt(saved) && it.resourceTrip==saved.resourceTrip &&
                        it.albumSaved==saved.albumSaved && it.albumPending==saved.albumPending}==true)resources.accept(saved,view)
                }
            }
        }
        val after=get(key) ?: return
        nextPoll[key]=System.currentTimeMillis()+when{
            after.command!=null -> 2_500L
            after.acceptsAlbum -> if(after.albumFailures>0)35_000L else 12_000L
            after.status in setOf("paused","waiting") -> 35_000L
            after.status in setOf("stopping","pause_requested") -> 2_000L
            else->4_500L
        }
    }

    fun command(key:String,name:String,text:String="",interrupt:Boolean=false,replyTo:CloudJob?=null,
        artLimit:Int?=null,accepted:()->Unit={}){
        if(!canSync || key in controls)return
        if(name=="supplement" && (text.personalTravelData() || forbiddenCredential.containsMatchIn(text))){
            vm.report("请移除补充中的联系方式、订单号或登录凭据。本次未发送。")
            return
        }
        val observed=get(key) ?: return
        if(observed.command!=null)return
        val tag=generation
        controls[key]=name
        // The observer only issues GETs for an accepted active job without
        // a pending command. Cancel just this local wait so a stalled event
        // request cannot delay persisting a pause, amendment or stop.
        if(observed.accepted && (observed.active || observed.albumRunning))inProgress[key]?.cancel()
        launchWork(onError={warning=it;vm.report(it)}){
            try{
                lock(key).withLock{
                    val current=get(key) ?: return@withLock
                    if(!canSync || current.command!=null)return@withLock
                    if(name in setOf("albumFill","albumCached") && (replyTo==null || !current.sameReceipt(replyTo) ||
                            current.version!=replyTo.version || current.albumSerial!=replyTo.albumSerial)){
                        vm.report("配图已更新，请重新核对");return@withLock
                    }
                    if(name=="supplement" && replyTo!=null && (current.version!=replyTo.version || current.status!="waiting" ||
                        current.progress!=replyTo.progress || current.clarification!=replyTo.clarification)){
                        vm.report("问题已更新，请核对后再提交")
                        return@withLock
                    }
                    val action=runCatching{current.withAction(name,text,interrupt,artLimit)}.getOrNull()
                    if(action==null){vm.report("任务状态已改变，请核对最新进度与补充内容");return@withLock}
                    persist(action)
                    accepted()
                    syncNow(action)
                }
            }finally{if(tag==generation)controls.remove(key)}
        }
    }

    fun forget(key:String){
        launchWork{lock(key).withLock{
            val job=get(key) ?: return@withLock
            if(job.active && job.accepted && !job.localOnly)throw CloudFailure("请先停止云端规划，再删除记录",true)
            val client=requireService()
            withContext(Dispatchers.IO){client.vault.discard(job)}
            publish(key,null)
        }}
    }

    fun read(key:String){
        launchWork{lock(key).withLock{
            val job=get(key) ?: return@withLock
            if(job.unread)persist(job.copy(unread=false,seenThrough=job.updated))
        }}
    }
}

