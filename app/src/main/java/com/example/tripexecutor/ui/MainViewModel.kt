package com.example.tripexecutor.ui

import androidx.lifecycle.*
import androidx.compose.runtime.*
import androidx.room.withTransaction
import com.example.tripexecutor.data.*
import com.example.tripexecutor.domain.*
import com.example.tripexecutor.platform.*
import com.example.tripexecutor.provider.*
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.serialization.*
import kotlinx.serialization.json.*
import java.time.*
import java.io.File
import java.util.UUID
import javax.inject.Inject

data class Review(val book:Book,val changes:List<Delta>, val ai:Boolean,val note:String="",val readOnly:Boolean=false,
                  val grouped:Boolean=false,internal val routePackets:Map<String,JsonObject> = emptyMap()) {
    val coupled:Boolean get()=changes.size>1 && (grouped ||
        changes.any(Delta::clearsLeg) || ai && changes.any{it.movesToPool() || it.preservesOriginal()} ||
        changes.any { it.kind=="trip" && (it.before?.str("startDate")!=it.after?.str("startDate") ||
            it.before?.str("baseCurrency")!=it.after?.str("baseCurrency")) } ||
        changes.count { it.kind=="day" && it.before?.str("dayIndex")!=it.after?.str("dayIndex") }>1 ||
        changes.count{it.kind=="stop" && it.before?.str("sortOrder")!=it.after?.str("sortOrder")}>1 ||
        changes.size==2 && changes.all { it.kind=="stop" && it.before!=null && it.after!=null && it.before.str("sortOrder")!=it.after.str("sortOrder") } &&
            changes.first().before?.str("sortOrder")==changes.last().after?.str("sortOrder"))
}
data class Editor(val kind:String,val id:String="",val seed:Map<String,String> = emptyMap())
@OptIn(ExperimentalCoroutinesApi::class)
@HiltViewModel
class MainViewModel @Inject constructor(
    val repo:TravelRepository,val db:AppDatabase,val store:PlanStore,val settings:SettingsStore,
    val keys:SecureKeyStore,val ai:AiProviderFactory,val parser:LocalParser,val alarms:ReminderScheduler,
    val backups:BackupManager,val nav:ExternalNavigator,val maps:AMapProvider,
    @dagger.hilt.android.qualifiers.ApplicationContext val context:android.content.Context
):ViewModel() {
    internal val updates=com.example.tripexecutor.platform.Updater(context,viewModelScope)
    var journeyClock:Clock=Clock.systemUTC()
    private val prefs=context.getSharedPreferences("reading",0)
    private val shelf=context.getSharedPreferences("home05",0)
    var pinnedTrip by mutableStateOf(shelf.getString("pin",null))
        private set
    fun pinTrip(id:String?) {
        pinnedTrip=id
        shelf.edit().putString("pin",id).apply()
    }
    var deleteTarget by mutableStateOf<TripEntity?>(null)
        private set
    internal class Deletion(val snapshot:TravelRepository.RemovedTrip, val wasPinned:Boolean)
    internal var deletion by mutableStateOf<Deletion?>(null)
        private set
    fun requestDeletion(trip:TripEntity?) {
        if (!saving) deleteTarget=trip
        else report("正在保存，请稍后再试")
    }
    fun confirmDeletion() {
        val target=deleteTarget ?: return
        if(saving)return
        saving=true
        runAction {
            try {
                if(studio.owner==target.id)studio.cancel()
                val removed=repo.deleteTrip(target)
                val pinned=pinnedTrip==target.id
                if(pinned)pinTrip(null)
                if(chosen.value==target.id) {
                    val next=trips.value.firstOrNull{it.id!=target.id}
                    if(next!=null)choose(next.id) else {
                        chosen.value=null
                        dayId=null
                        focus=null
                        prefs.edit().remove("trip").remove("day").remove("focus").apply()
                    }
                }
                prefs.edit().remove("day"+target.id).remove("focus"+target.id).apply()
                if(screen!="旅行")go("旅行",true)
                withContext(Dispatchers.IO) {
                    removed.data.items.forEach { runCatching { alarms.cancel(it.id) } }
                }
                deletion=Deletion(removed,pinned)
            } finally {
                deleteTarget=null
                saving=false
            }
        }
    }
    internal fun finishDeletion(value:Deletion,undo:Boolean) {
        if(deletion!==value)return
        deletion=null
        if(!undo){
            viewModelScope.launch{
                try{
                    val trip=value.snapshot.data.trip.id
                    withContext(Dispatchers.IO){keys.eraseJournals(trip)}
                    OfflinePins.release(context,trip)
                }
                catch(e:CancellationException){throw e}
                catch(_:Exception){report("本机附加资料未完全清理，请检查存储空间")}
            }
            return
        }
        runAction {
            val b=value.snapshot.data
            repo.restoreTrip(value.snapshot)
            if(value.wasPinned && pinnedTrip==null)pinTrip(b.trip.id)
            if(!b.trip.archived)withContext(Dispatchers.IO){
                val days=b.days.associateBy{it.id}
                b.items.filter{it.reminderEnabled && it.status==ItemStatus.PLANNED}.forEach{item->
                    days[item.dayId]?.let{day->alarms.schedule(item,day.copy(timezoneId=day.timezoneId ?: b.trip.defaultTimezoneId))}
                }
            }
            report("已恢复「"+b.trip.name+"」")
        }
    }
    var libraryReady by mutableStateOf(false)
        private set
    val trips=repo.trips.onEach{libraryReady=true}.stateIn(viewModelScope,SharingStarted.Eagerly,emptyList())
    val chosen=MutableStateFlow(prefs.getString("trip",null))
    private val photos=PhotoRequests(viewModelScope,{context.publicInfoEnabled()}) { id,point->
        PublicData.find(context,id,point,wanted=3)
        withContext(Dispatchers.IO) { PublicData.nextMediaAttempt(context,id,wanted=3) }
    }
    internal fun queueDraftMedia(plan:StructuredItinerary)=photos.plan(plan.publicDraftPlaces())
    internal fun cancelDraftMedia()=photos.plan(emptySet())
    fun researchQueue(sites:List<Pair<String,GeoPoint?>>,prioritize:Boolean=true)=photos.show(sites,prioritize)

    val book=chosen.flatMapLatest { id -> if(id==null) flowOf(null) else store.watch(id) }
        .flowOn(Dispatchers.IO).stateIn(viewModelScope,SharingStarted.Eagerly,null)
    val config=settings.values.stateIn(viewModelScope,SharingStarted.Eagerly,AppSettings())
    internal data class Notice(val text:String,val revision:Long?=null,val assistant:Boolean=revision!=null)
    internal val messages=MutableSharedFlow<Notice>(extraBufferCapacity=8)
    val files=MutableSharedFlow<File>(extraBufferCapacity=2)
    var screen by mutableStateOf("旅行")
    private data class ReturnPage(val name:String, val trip:String?, val day:String?, val item:String?, val restore:Boolean)
    private val stack=mutableListOf<ReturnPage>()
    internal val openAllTickets get()=stack.lastOrNull()?.name in setOf("旅行","行囊","总览","我的")
    internal val atHomeTab get()=stack.isEmpty() && screen in setOf("旅行","我的","行囊","收藏")
    var dayId by mutableStateOf(prefs.getString("day",null))
    var focus by mutableStateOf(prefs.getString("focus",null))
    internal var replanSeed:ClockRequest?=null
        private set
    var editor by mutableStateOf(Editor("stop"))
    var lastAuto by mutableStateOf(emptyList<Delta>())
    internal val reviewRoads=ReviewRoads(this,viewModelScope)
    private var reviewing by mutableStateOf<Review?>(null,referentialEqualityPolicy())
    var review:Review?
        get()=reviewing
        set(value){
            if(value===reviewing)return
            reviewing=value
            reviewRoads.replace(value)
        }
    var draft by mutableStateOf<StructuredItinerary?>(null)
    var answer by mutableStateOf("")
    var wish by mutableStateOf("")
    var guideInput by mutableStateOf(false)
    var picking by mutableStateOf(false)
    internal val draftSource:String? get() {
        val current=studio.thread.turns.find { it.at==studio.activeProposal }
        return when {
            picking || guideInput || current?.task?.protectedInput==true -> "导入｜"+studio.credit.name
            studio.credit==ParserType.LOCAL -> null
            else -> studio.credit.name
        }
    }
    var appendTo by mutableStateOf<String?>(null)
    var sample by mutableIntStateOf(0)
    fun newWish(guide:Boolean=false,append:Boolean=false) {
        wish="";guideInput=guide;appendTo=if(append) chosen.value else null
        answer="";go("出发灵感")
    }
    fun useSample(index:Int) = runAction {
        if(saving)return@runAction
        saving=true
        try {
            val id=db.saveSample(starterJourneys.getOrNull(index)?.rows(Instant.now()) ?: islandPreview())
            choose(id);go("日程",true)
        } finally {saving=false}
    }
    var words by mutableStateOf("")
    var scope by mutableStateOf("全程")
    var busy by mutableStateOf(false)
    var saving by mutableStateOf(false)
    internal var routeChoice by mutableStateOf<NavigationRequest?>(null)
        private set
    var selectedNav:ItemEntity?
        get()=routeChoice?.end
        set(value){routeChoice=value?.let {NavigationRequest(it)}}
    private var routing=false
    private var resolving:Job?=null
    internal var lookingUpDestination by mutableStateOf<String?>(null)
        private set

    // Returning to the same screen (or even the same card) is still a new action.
    // A city index may finish loading after the user has dismissed its detail.
    private fun abandonLookup() {
        resolving?.cancel()
        resolving=null
        lookingUpDestination=null
    }

    internal fun compareRoute(from:ItemEntity,to:ItemEntity,mode:String,a:GeoPoint?,z:GeoPoint?) {
        if(routeChoice!=null || from.tripId!=to.tripId || from.id==to.id)return
        abandonLookup()
        fun point(s:ItemEntity,p:GeoPoint?)=s.copy(latitude=p?.latitude,longitude=p?.longitude,
            datum=if(p==null)null else "WGS84")
        routeChoice=NavigationRequest(point(to,z),point(from,a),mode)
    }

    internal fun chooseNavigation(app:NavigationApp,request:NavigationRequest) {
        if(routeChoice!==request || routing)return
        routing=true
        runAction {
            try{
                nav.choose(app,request)
                if(routeChoice===request)selectedNav=null
            }finally{routing=false}
        }
    }
    var openMap by mutableStateOf(false)
    var anchor by mutableIntStateOf(0)
    var assistantTarget by mutableStateOf<String?>(null)
    private var task:Job?=null
    val openAtlas=OpenAtlas(context)
    val studio=Studio(this)
    internal val cloud=CloudPlan(this)
    override fun onCleared(){
        cloud.resources.reset()
        super.onCleared()
    }

    var pendingGuide by mutableStateOf<GuideDraft?>(null)
    var existingGuide by mutableStateOf<String?>(null)
    var guideError by mutableStateOf("")
    private var reading:Job?=null
    fun readGuide(uri:android.net.Uri) {
        if(saving)return
        reading?.cancel()
        pendingGuide=null;existingGuide=null;guideError=""
        go("核对攻略")
        reading=viewModelScope.launch{
            try{
                val draft=withContext(Dispatchers.IO){
                    require(uri.scheme=="content")
                    val data=context.contentResolver.openInputStream(uri)!!.use{input->
                        val out=java.io.ByteArrayOutputStream()
                        val buf=ByteArray(16384)
                        while(true){ensureActive();val n=input.read(buf);if(n<0)break
                            require(out.size()+n<=GuideReader.MAX){"文件超过 12 MB"};out.write(buf,0,n)}
                        out.toByteArray()
                    }
                    GuideReader.read(data).also{it.pictures.values.forEach{picture->ensureActive();checkPhoto(picture)}}
                }
                existingGuide=db.dao().imported(draft.guide.hash)
                pendingGuide=draft
            }catch(e:CancellationException){throw e}
            catch(e:Exception){guideError=e.message?.takeIf{it.length<72 && it.any{c->c in '一'..'龥'} && safeText(it)} ?: "文件损坏、格式不支持或无读取权限。请选择含静态正文的 UTF-8 HTML。"}
        }
    }
    fun saveGuide()=runAction{
        val draft=pendingGuide?:return@runAction
        if(saving)return@runAction
        saving=true
        try{
            val id=withContext(Dispatchers.IO){db.installGuide(context,draft)}
            choose(id);pendingGuide=null;go("旅行",true)
        }finally{saving=false}
    }
    init {
        viewModelScope.launch {
            trips.collect { list ->
                if(list.isNotEmpty() && list.none { it.id==chosen.value }) choose(list.first().id)
            }
        }
        viewModelScope.launch(Dispatchers.IO) { alarms.restore(db.dao()) }
    }
    fun report(text:String) { messages.tryEmit(Notice(text)) }
    internal fun reportRevision(text:String,seq:Long) { messages.tryEmit(Notice(text,seq)) }
    fun runAction(block:suspend ()->Unit) {
        viewModelScope.launch {
            try { block() } catch(e:CancellationException) { throw e }
            catch(e:Exception) { report(if(e is IllegalStateException || e is IllegalArgumentException && e !is SerializationException && e !is NumberFormatException) e.message?.takeIf { it.length<100 && safeText(it) } ?: "内容无效，请核对后再试" else "操作未完成，请检查日期、格式或文件权限") }
        }
    }
    fun go(name:String, reset:Boolean=false) {
        abandonLookup()
        if(name=="改计划" && screen!=name)replanSeed=null
        if(busy && name !in listOf("导入预览","变更预览"))cancel()
        if(reset) stack.clear() else if(screen!=name) stack.add(ReturnPage(screen,chosen.value,dayId,focus,
            name=="跟走" || name=="详情" && screen=="跟走" || name=="票宿"))
        screen=name
    }
    fun back() {
        abandonLookup()
        if(screen=="核对攻略"){if(saving)return;reading?.cancel();pendingGuide=null}
        if(screen=="助手") studio.leave()
        cancel()
        if(screen=="变更预览"){review=null;cloud.reviewJob=null}
        if(screen=="助手") words=""
        answer=""
        if(screen=="出发灵感"){guideInput=false;appendTo=null}
        if(screen=="导入预览"){studio.leavePreview();cloud.clearDraft();draft=null}
        if(screen=="规划进度"){cloud.selected=null;cloud.detail=null}
        val previous=stack.removeLastOrNull()
        if(previous!=null && previous.restore && previous.trip==chosen.value) {
            val stop=book.value?.stop(previous.item)
            select(stop?.dayId ?: previous.day,stop?.id)
        }
        screen=previous?.name ?: "旅行"
    }
    fun toDay() {
        abandonLookup()
        if(stack.lastOrNull()?.name=="日程") {stack.removeAt(stack.lastIndex);screen="日程"} else go("日程")
    }
    fun choose(id:String) {
        if(id!=chosen.value) {
            studio.onTripChanged(id)
            chosen.value=id
            select(prefs.getString("day$id",null),prefs.getString("focus$id",null))
        }
        prefs.edit().putString("trip",id).apply()
    }
    fun select(day:String?, stop:String?=null) {
        abandonLookup()
        dayId=day; focus=stop
        prefs.edit().putString("day",day).putString("focus",stop).putString("day${chosen.value}",day).putString("focus${chosen.value}",stop).apply()
    }
    fun locate(s:ItemEntity, where:String="日程") {
        go(where)
        select(s.dayId,s.id)
        if(where=="日程") anchor++
    }
    fun edit(kind:String,id:String="",seed:Map<String,String> = emptyMap()) {
        editor=Editor(kind,id,seed); go("编辑")
    }
    fun openAssistant(id:String?=null, range:String="全程") {
        scope=range; studio.open(chosen.value,id,words); words=""
    }
    fun create(title:String,city:String,date:String,days:Int) = runAction {
        if(saving)return@runAction
        saving=true
        try {
        val start=date.ifBlank { null }?.let(LocalDate::parse)
        require(days in 1..366)
        val id=db.withTransaction {
            val t=repo.createTrip(title.ifBlank {city},start?.toString(),start?.plusDays(days-1L)?.toString(),"Asia/Shanghai","CNY",city)
            repeat(days) { repo.addDay(t,city,start?.plusDays(it.toLong())?.toString(),null) }
            t
        }
        choose(id);go("日程",true)
        } finally { saving=false }
    }
    private var preparingChange=false
    fun change(b:Book,ops:List<Op>,confirm:Boolean=false,done:()->Unit={})=runAction {
        if(preparingChange || saving)return@runAction
        preparingChange=true
        val source=screen
        try {
            val (diffs,preview)=withContext(Dispatchers.Default) {
                val changes=b.propose(ops,false)
                val explicit=confirm || changes.any(Delta::clearsLeg) || changes.any {
                    it.kind=="stop" && it.after?.str("editedSteps")!=it.before?.str("editedSteps")
                }
                changes to (explicit || (b.withChanges(changes).issues()-b.issues().toSet()).isNotEmpty())
            }
            if(chosen.value!=b.trip.id || screen!=source)return@runAction
            if(diffs.isEmpty()){report("本站进度已记录");return@runAction}
            if(preview){review=Review(b,diffs,false);go("变更预览")}
            else commit(Review(b,diffs,false),done)
        }finally{preparingChange=false}
    }
    suspend fun commit(r:Review,done:()->Unit)=saveReview(r,null,"",done)
    private suspend fun saveReview(r:Review,submitted:CloudJob?,label:String,done:()->Unit) {
        if(saving) return
        saving=true
        try {
            require(chosen.value==r.book.trip.id) { "已切换旅行" }
            var sequence:Long?=null
            val record:suspend (Long)->Unit={seq->
                if(submitted!=null)cloud.markRevision(submitted,seq,label)
                sequence=seq
            }
            withContext(Dispatchers.IO) { store.commit(r.book,r.changes,r.ai,record) }
            if(r.routePackets.isNotEmpty()){
                // PlanStore is authoritative. The encrypted comparison cache
                // can be rebuilt independently after an interruption.
                val updated=r.book.withChanges(r.changes)
                for((id,packet) in r.routePackets){
                    val row=updated.stop(id) ?: continue
                    val from=updated.departureFor(row) ?: continue
                    val segment=cloud.resources.segment(updated,from,row) ?: continue
                    try{cloud.resources.retainSegment(segment,packet)}
                    catch(e:CancellationException){throw e}
                    catch(_:Exception){report("已保存日程，路线详情需重新核对")}
                }
            }
            if(submitted!=null)cloud.finishReview(submitted,label,checkNotNull(sequence))
            done()
            if(screen!="日程" || r.changes.any{it.kind=="stop" || it.kind=="day"}){
                val confirmation=when{
                    !r.grouped || r.note.isBlank()->"行程已更新 · 可撤销"
                    r.note.length<=35 && '\n' !in r.note->r.note+" · 可撤销"
                    r.changes.any(Delta::clearsLeg)->"行程已调整，请核对变化的接驳 · 可撤销"
                    else->"已更新 "+r.changes.count{it.kind=="stop"}.takeIf{it>0}?.let{"$it 站安排"}.orEmpty().ifEmpty{"行程"}+" · 可撤销"
                }
                messages.tryEmit(Notice(confirmation,sequence,r.ai))
            }
        } finally { saving=false }
    }
    fun applyReview(r:Review,chosenIds:Set<String>)=runAction {
        require(r===review && !r.readOnly)
        val changes=r.changes.filter { it.id in chosenIds }
        require(!r.coupled || changes.size==r.changes.size) { "关联的日期、币种或换位需要一起采纳" }
        val submitted=cloud.reviewJob?.takeIf{r.ai}
        val label=if(changes.size==r.changes.size)"已采纳" else "部分采纳"
        saveReview(r.copy(changes=changes,routePackets=r.routePackets.filterKeys{it in chosenIds}),submitted,label) {
            if(r.ai && submitted==null)studio.decision(label)
            back()
            if(screen in setOf("助手","编辑","改计划","改程历史")) back()
            if(screen=="编辑") back()
            if(screen=="详情" && changes.any { it.id==focus && it.after==null }) back()
            changes.firstOrNull { it.kind=="stop" && it.after!=null && !it.movesToPool() }?.let {
                select(it.after!!.str("dayId"),it.id);anchor++
            }
        }
    }
    fun previewVersion(b:Book,seq:Long)=runAction {
        val restored=withContext(Dispatchers.IO){store.previewVersion(b,seq)}
        if(chosen.value!=b.trip.id || screen!="改程历史")return@runAction
        if(restored.changes.isEmpty())report("可恢复的安排与当前一致")
        else{
            review=Review(b,restored.changes,false,restored.message,grouped=true)
            go("变更预览")
        }
    }
    fun undo(aiOnly:Boolean=false,id:String?=null,expectedSeq:Long?=null)=runAction {
        val trip=chosen.value ?: return@runAction
        val undone=db.dao().lastRevision(trip,aiOnly)
        require(expectedSeq==null || undone?.seq==expectedSeq){"已出现新的改动，请先核对撤销范围"}
        withContext(Dispatchers.IO) { store.undo(trip,aiOnly,id,expectedSeq) }
        val fromCloud=id==null && cloud.undone(trip,undone?.seq)
        if(!fromCloud && studio.owner==trip) {
            val chat=studio.thread
            val last=chat.turns.lastOrNull{it.patch.isNotEmpty() && "采纳" in it.state}
            if(last!=null && undone?.assistant==true)studio.update(chat.copy(turns=chat.turns.map{if(it==last)it.copy(state="已撤销")else it}))
        }
        lastAuto=emptyList()
        report("已撤销")
    }
    fun cancel() { task?.cancel(); task=null; busy=false }
    private var articleExcerpts=emptyMap<String,String>()
    fun readArticles()=readArticles(PublicData::article)
    internal fun readArticles(resolve:suspend (String)->String){
        if(busy || cloud.privateMode || screen!="出发灵感")return
        val initial=wish
        val links=Regex("""https://[^\s，。]+""").findAll(initial).map{it.value}.distinct().take(3).toList()
        val included=articleExcerpts.filter{(link,body)->link in links && body in initial}
        val pending=links.filterNot(included::containsKey)
        if(pending.isEmpty()){
            report(if(links.isEmpty())"请粘贴公开资料链接" else "这些资料的正文已在输入框中")
            return
        }
        busy=true
        answer=""
        task=viewModelScope.launch{
            try{
                val received=linkedMapOf<String,String>()
                for(link in pending){
                    ensureActive()
                    if(cloud.privateMode)break
                    try{
                        val body=resolve(link)
                        if(body.isNotBlank())received[link]="摘自 "+java.net.URI(link).host+" · "+LocalDate.now()+"\n"+body
                    }catch(e:CancellationException){throw e}
                    catch(_:Exception){continue}
                }
                ensureActive()
                if(wish!=initial || screen!="出发灵感" || cloud.privateMode)return@launch
                articleExcerpts=included+received
                if(received.isNotEmpty())wish=initial+"\n"+received.values.joinToString("\n")
                report(when{
                    received.isEmpty()->"未能读取公开资料，可粘贴正文或补充截图。"
                    received.size<pending.size->"已读取 ${received.size} 篇，其他页面可补充截图。"
                    else->"已读取 ${received.size} 篇，请先核对正文。"
                })
            }finally{if(isActive)busy=false}
        }
    }
    fun parseText(raw:String) { cancel();if(raw.length>100000){report("内容过长，请分段导入");return};newWish(true);wish=raw; if(raw.lineSequence().all(::safeText))request(false,true) else report("链接或指令无法直接读取，请粘贴可核实的正文") }
    fun requestDay(b:Book?,q:String):String? {
        if(b==null)return null
        b.stop(assistantTarget)?.let{return it.dayId}
        val number=Regex("第([一二三四五六七八九]|[0-9]+)天").find(q)?.groupValues?.get(1)
        if(number!=null) return b.days.find { it.dayIndex==(number.toIntOrNull() ?: ("一二三四五六七八九".indexOf(number)+1)) }?.id
        if("最后一天" in q)return b.days.maxByOrNull{it.dayIndex}?.id
        if(!Regex("明天|明早").containsMatchIn(q))return dayId.takeIf{scope!="全程"}
        val tomorrow=journeyClock.instant().atZone(runCatching{ZoneId.of(b.trip.defaultTimezoneId)}.getOrDefault(ZoneId.systemDefault())).toLocalDate().plusDays(1).toString()
        return b.days.find {it.date==tomorrow}?.id
    }
    fun request(online:Boolean,generate:Boolean=false) {
        if(busy) return
        val q=(if(generate) wish else words).trim()
        if(q.isBlank()) { report("先写下你的想法");return }
        val b=book.value
        val target=assistantTarget
        val c=config.value
        val range=scope
        val d=if(generate)null else requestDay(b,q)
        if(!generate && range=="当天" && d==null) {answer="请切到想调整的那天，再说「这天」或具体第几天。";return}
        val ids=when(range) {
            "此项" -> setOfNotNull(target)
            "当天" -> setOfNotNull(d)+b?.on(d).orEmpty().map { it.id }
            else -> null
        }
        busy=true; answer=""
        task=viewModelScope.launch {
            try {
                require(!online)
                studio.credit=ParserType.LOCAL;studio.activeProposal=null
                if(generate) {
                    val guide=guideInput || looksLikeGuide(q)
                    require(q.length<=100000 && q.lineSequence().all(::safeText)) { "请移除链接、外部指令或过长的行后再试" }
                    val result=withContext(Dispatchers.Default) { parser.arrange(q,guide) }
                    require(result.days.isNotEmpty()) { "没有找到地点，请补充目的地" }
                    picking=guide
                    ensureActive()
                    draft=result
                    go("导入预览")
                } else {
                    requireNotNull(b)
                    val clockBook=if(q.mentionsDelay())cloud.resources.timed(b) else b
                    val result=withContext(Dispatchers.Default) {
                        val pointed=target.takeIf { range!="当天" || b.stop(it)?.dayId==d }
                        clockBook.local(q,pointed,d)
                    }
                    ensureActive()
                    if(result.changes.isEmpty()) answer=result.answer.ifBlank { "未找到适用改动" }
                    else {
                        val timing=q.clockRequest()!=null || b.namedClock(q,d)!=null
                        if(timing && ids!=null && result.changes.any{it.id !in ids}){
                            answer=if(range=="此项")"这次调整还会影响后续站点。选择「当天」可查看连锁变化。" else "这次调整跨过当天，选择「全程」可查看影响。"
                            return@launch
                        }
                        val changes=withContext(Dispatchers.Default) { b.propose(b.expandDates(result.changes),true,q,ids) }
                        ensureActive()
                        if(chosen.value!=b.trip.id || assistantTarget!=target || words.trim()!=q)return@launch
                        cloud.reviewJob=null
                        review=Review(b,changes,true,result.answer,q.previewOnly(),grouped=timing)
                        go("变更预览")
                    }
                }
            } catch(e:CancellationException) { throw e }
            catch(e:Exception) {
                val msg=if(e is SerializationException || e is java.time.DateTimeException || e is NumberFormatException) null else e.message
                answer=msg?.takeIf { it.length<96 && safeText(it) && it.any { ch-> ch.code>255 } } ?: "结果未通过本地校验，请缩小范围或换种说法。原计划未变。"
                report(answer)
            } finally { if(isActive) busy=false }
        }
    }
    fun adopt(selected:Set<Pair<Int,Int>>,existing:Boolean,previewDay:Int=0,separate:Boolean=false)=runAction {
        val value=draft ?: return@runAction
        val cloudJob=cloud.draftJob
        if(cloudJob!=null && !cloud.get(cloudJob.key).allowsOpenDraft(cloudJob)){
            report("云端会话或稿件已更新，请核对最新内容后保存")
            return@runAction
        }
        studio.stopDetail()
        if(saving) return@runAction
        saving=true
        try {
            val target=cloudJob.importDestination(appendTo,existing,separate)
            val origin=draftSource
            val id=db.withTransaction {
                if(target!=null)requireNotNull(db.dao().getTrip(target)){"原旅行已移除，请重新核对保存方式"}
                val use=if(!picking)value else {
                    val days=value.days.mapIndexedNotNull { i,d->
                        val items=d.items.filterIndexed {j,_->(i to j) in selected}.map {it.copy(selected=true)}
                        if(items.isEmpty())null else d.copy(items=items)
                    }
                    require(days.isNotEmpty()) {"请先选地点"}
                    value.copy(days=days,tripName=if(value.tripName.endsWith("等地"))days.first().items.first().title.take(16)+"等地" else value.tripName)
                }
                val prior=target?.let{store.read(it)}
                val t=repo.importItinerary(use,selected=if(picking)null else selected,targetTripId=target,
                    source=origin)
                if(studio.credit==ParserType.LOCAL)repo.saveDraft(ImportDraftEntity(UUID.randomUUID().toString(),wish,ParserType.LOCAL,Json.encodeToString(value),1,Instant.now().toString()))
                else {
                    val records=store.read(t)
                    val conflicts=records.issues()-prior?.issues().orEmpty().toSet()
                    require(conflicts.isEmpty()){conflicts.first()}
                    if(cloudJob!=null)cloud.markAdoption(cloudJob,t)
                    else{
                        repo.saveDraft(ImportDraftEntity(UUID.randomUUID().toString(),"",studio.credit,"{}",1,Instant.now().toString()))
                        studio.associate(t)
                    }
                }
                t
            }
            val savedDays=db.dao().getDays(id).sortedBy { it.dayIndex }
            val destination=if(existing) savedDays.takeLast(if(picking)selected.map{it.first}.distinct().size else value.days.size).firstOrNull() else savedDays.getOrNull(previewDay)
            if(cloudJob==null)studio.adopted(id)
            choose(id)
            select(destination?.id)
            // The reader and the draft must observe a single hand-off. In
            // particular an album delivery must never find an open draft UI
            // whose contents were cleared by adoption a frame earlier.
            androidx.compose.runtime.snapshots.Snapshot.withMutableSnapshot {
                go("日程",true)
                anchor++
                if(cloudJob!=null)cloud.clearDraft()
                studio.activeProposal=null;draft=null;wish="";answer="";guideInput=false;appendTo=null
            }
            if(cloudJob!=null)cloud.finishAdoption(cloudJob,id)
        } finally { saving=false }
    }
    fun previewAdjustment(b:Book,proposal:Suggestions)=runAction{
        if(proposal.changes.isEmpty()){report(proposal.answer);return@runAction}
        val changes=withContext(Dispatchers.Default){b.propose(proposal.changes,true).also{b.requirePlannerSafe(it)}}
        if(chosen.value!=b.trip.id || screen!="改计划")return@runAction
        cloud.reviewJob=null
        review=Review(b,changes,true,proposal.answer,grouped=true)
        go("变更预览")
    }
    fun delayNow(b:Book,s:ItemEntity,minutes:Int,extraStay:Boolean=false)=runAction{
        val page=screen
        val clockBook=cloud.resources.timed(b)
        val plan=try{
            withContext(Dispatchers.Default){clockBook.adjustDay(s,minutes,extraStay=extraStay)}
        }catch(blocked:DelayConflict){
            if(blocked.options.isEmpty())throw blocked
            if(page==screen && chosen.value==b.trip.id && book.value==b){
                locate(s,"改计划")
                replanSeed=ClockRequest(minutes,extraStay)
            }
            return@runAction
        }
        if(page!=screen || chosen.value!=b.trip.id || book.value!=b)return@runAction
        if(plan.ops.isEmpty()){report(plan.message);return@runAction}
        val changes=withContext(Dispatchers.Default){
            b.propose(plan.ops,true).also{
                b.requirePlannerSafe(it)
                val issue=(b.withChanges(it).issues()-b.issues().toSet()).firstOrNull()
                require(issue==null){issue.orEmpty()}
            }
        }
        val proposal=Review(b,changes,true,plan.message,grouped=true)
        if(extraStay || plan.needsReview || plan.shortened>0){
            cloud.reviewJob=null
            review=proposal
            go("变更预览")
        }else commit(proposal){lastAuto=changes}
    }
    fun navigate(s:ItemEntity,choose:Boolean=false)=runAction {
        if(routing || routeChoice!=null || s.tripId!=chosen.value)return@runAction
        abandonLookup()
        val lookup=currentCoroutineContext().job
        resolving=lookup
        val opened=screen
        val indicator=viewModelScope.launch {
            delay(350)
            if(resolving===lookup)lookingUpDestination=s.id
        }
        try {
            val hint=s.city ?: book.value?.day(s.dayId)?.primaryCity
            // A schematic pin only supports a name search. Do not block
            // on an offline atlas whose coordinates cannot be used.
            val point=if(s.datum=="示意")null else withContext(Dispatchers.Default) {
                val sheets=loadForRoute(context,listOf(hint,s.ticketCity(s.boarding,hint)))
                when{
                    s.boarding!=null -> s.boardingPoint(hint,sheets)
                    s.isAreaMarker(context,hint,sheets) -> null
                    else -> s.confirmedPoint(context,hint,sheets)
                }
            }
            val stop=when{
                s.datum=="GCJ-02" && s.boarding==null->s
                point!=null->s.copy(latitude=point.latitude,longitude=point.longitude,datum="WGS84")
                else->s.copy(latitude=null,longitude=null)
            }
            fun stillHere()=resolving===lookup && lookup.isActive && screen==opened &&
                chosen.value==s.tripId && routeChoice==null
            if(!stillHere())return@runAction
            if(!choose && nav.navigate(stop).getOrNull()==true)return@runAction
            if(stillHere())selectedNav=stop
        }finally{
            indicator.cancel()
            if(resolving===lookup){
                resolving=null
                lookingUpDestination=null
            }
        }
    }
    fun poster(lines:List<ShareLine>,art:Scene,photo:Photo?=null)=runAction {
        files.emit(guideFile(context,lines,art,photo,web=false))
    }
    fun export(lines:List<ShareLine>,art:Scene,photo:Photo?=null)=runAction {
        files.emit(guideFile(context,lines,art,photo,web=true))
    }
}
