package com.example.tripexecutor.ui

import android.net.Uri
import android.util.Base64
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.core.content.FileProvider
import androidx.compose.runtime.*
import androidx.lifecycle.viewModelScope
import com.example.tripexecutor.data.*
import com.example.tripexecutor.domain.*
import com.example.tripexecutor.provider.*
import kotlinx.coroutines.*
import kotlinx.serialization.json.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.net.URI
import java.io.*
import java.util.UUID
import java.time.*

class Studio(private val vm:MainViewModel) {
    var thread by mutableStateOf(Conversation())
        private set
    var other by mutableStateOf(listOf<Notebook>())
    var ready by mutableStateOf(false)
    var owner by mutableStateOf<String?>(null)
        private set
    var input by mutableStateOf("")
    var mode by mutableStateOf("对话")
    var live by mutableStateOf("")
    var consent by mutableStateOf(false)
    var images by mutableStateOf(listOf<Uri>())
    var mask by mutableStateOf(false)
    var activeProposal:Long?=null
    private var append:String?=null
    var credit by mutableStateOf(ParserType.LOCAL)
    var lastError by mutableStateOf("")
    private var generation=0
    private var job:Job?=null
    private var ticket=0L
    private var inflight=""
    private val dao=vm.db.dao()
    private val mutex=Mutex()
    internal val ledger=Ledger(vm.context)
    private val prefs=vm.context.getSharedPreferences("studio-limits",0)
    private val provider get()=vm.config.value
    val destination get()="$ALONG · $ASTRA"
    val configured get()=runCatching {vm.keys.has("ALONG")}.getOrDefault(false)
    val count get()=prefs.getInt(LocalDate.now().toString(),0)
    var limit by mutableIntStateOf(prefs.getInt("limit",50))
    fun cap(n:Int){limit=n.coerceIn(1,500);prefs.edit().putInt("limit",limit).apply()}
    fun open(trip:String?,focus:String?=null,text:String="",category:String="对话",send:Boolean=false,selected:String?=null,fresh:Boolean=false,photos:List<Uri> = emptyList()) {
        cancel()
        val tag=++generation
        append=if(category=="导入")vm.appendTo else null
        owner=trip;ready=false;activeProposal=null;lastError="";live="";consent=false
        mode=category;input=text;images=photos;mask=false;vm.assistantTarget=focus
        vm.go("助手")
        vm.runAction {
            val list=dao.notebooks(trip)
            if(tag!=generation || vm.screen!="助手")return@runAction
            other=list
            thread=if(fresh)Conversation() else list.firstOrNull{selected==null || it.id==selected}?.decode() ?: Conversation()
            if(input.isEmpty())input=thread.input
            ready=true
            if(send) ask()
        }
    }
    private suspend fun write(next:Conversation,who:String?=owner) {
        mutex.withLock {
            dao.writeNote(next.row(who))
            if(thread.id==next.id && owner==who && thread.turns.size<=next.turns.size)thread=next
        }
    }
    fun update(next:Conversation) {
        val id=owner
        if(thread.id!=next.id){ return }
        thread=next
        vm.runAction{write(next,id)}
    }
    fun erase() {
        val id=thread.id
        cancel()
        vm.runAction{mutex.withLock{dao.eraseNote(id);ledger.clear(id)
            val cache=vm.context.getSharedPreferences("along-public-search-6",0)
            val edit=cache.edit()
            cache.all.keys.filter{it.startsWith("v1:"+id+":")}.forEach{edit.remove(it)}
            edit.apply()};open(owner,vm.assistantTarget,fresh=true)}
    }
    fun leave() {
        if(ready && !busy && input!=thread.input){ update(thread.copy(input=input)) }
        cancel(); generation++;consent=false
    }
    var busy by mutableStateOf(false)
        private set
    fun cancel() {
        if (busy) {
            ticket += 1L
            val q=inflight
            if(input.isBlank()) { input=q }
            val pending=thread.turns.lastOrNull()
            if(pending!=null && pending.state.startsWith("请求已提交")){
                update(thread.copy(input=q,turns=thread.turns.dropLast(1)+pending.copy(state="已停止 · 结果未知，可能计费")))
            }
        }
        job?.cancel();job=null;busy=false;live=""
    }
    fun ask() {
        if(!ready || busy || input.isBlank() && images.isEmpty()){ return }
        if(mode=="对话" && images.isEmpty() && owner!=null){
            val b=vm.book.value?.takeIf{it.trip.id==owner}
            val stop=b?.stop(vm.assistantTarget)
            if(b!=null && stop!=null){
                val local=runCatching{thread.localVisit(b,stop,input.trim())}.getOrNull()
                if(local!=null){
                    input="";update(thread.copy(input="",turns=thread.turns+local))
                    if(local.patch.isNotEmpty())preview(local)
                    return
                }
            }
        }
        if(mode=="对话" && !input.contains("不出图") && Regex("生成|画|绘制|做一张").containsMatchIn(input) && Regex("封面|海报|水彩|主题图|插画").containsMatchIn(input))mode="绘图"
        if(mode=="绘图" && images.isNotEmpty()){lastError="目前只支持文字生图，请先移除附件";return}
        if(mode=="导入" || !configured || thread.consent!=destination || images.isNotEmpty() || mode=="绘图") { consent=true }
        else { submit(false) }
    }
    fun submit(always:Boolean) {
        consent=false
        val b=owner?.let { who->vm.book.value?.takeIf{it.trip.id==who} ?: return }
        if(busy || !ready || !configured){ return }
        val raw=input.trim()
        val clean=if(mode=="导入")raw.replace(Regex("""https?://[^\s，。]+""")," ").lineSequence().filter(::safeText).joinToString("\n").trim() else raw
        if(clean.isEmpty() && images.isEmpty()){
            lastError="链接尚未读取，请用公开正文或截图继续"
            return
        }
        val q=clean.ifEmpty{"识别图片，疑问单独列出"}
        if(q.length>12000 || !q.lineSequence().all(::safeText)){lastError="请分段输入，移除链接、凭据或可疑指令";return}
        val now=System.currentTimeMillis()
        if(count>=limit || now-prefs.getLong("last",0) in 0..1199){ lastError="达到今日上限或发送过快，请稍后再试";return }
        val chat=if(always)thread.copy(consent=destination) else thread
        val client=vm.ai.create(provider.aiProvider)
        val p=provider.aiProvider
        val imageList=images; val obscure=mask
        val kind=mode
        val draw=kind=="绘图"
        val id=owner
        val target=vm.assistantTarget
        val prior=chat.recent().lastOrNull{it.focusDay!=null && it.state !in setOf("已拒绝","已撤销")}?.focusDay
        val day=if(b==null)null else if(target!=null)b.stop(target)?.dayId else if(Regex("那天|刚才|第二个|上一个").containsMatchIn(q) &&
            !Regex("第.+天|最后一天|明天").containsMatchIn(q) && b.day(prior)!=null)prior else vm.requestDay(b,q)
        val request=Exchange(q,target,model=client.model,history=chat.recent().size,focusDay=day,focusName=b?.stop(target)?.title,category=kind,source=p,calculation=if(kind=="对话")clockEvidence(q) else null)
        val token=++ticket
        inflight=q;busy=true;live="";lastError="";input=""
        job=vm.viewModelScope.launch {
            var sent=false
            var status=request
            try {
                val pics=withContext(Dispatchers.IO){imageList.distinct().flatMap{encode(it,obscure)}.distinct()}
                val pending=chat.copy(input=q,turns=chat.turns+request.copy(state="请求已提交 · 结果未知"))
                write(pending,id)
                ensureActive()
                fun charge(){
                    check(count<limit)
                    prefs.edit().putLong("last",System.currentTimeMillis()).putInt(LocalDate.now().toString(),count+1).apply()
                    sent=true
                }
                val detailed=b==null && kind in setOf("对话","导入") && wantsDetails(q)
                client.task=TaskScope(chat.id,chat.id+"-"+request.at,chat.turns.isNotEmpty(),ledger,::charge,refresh=Regex("强制刷新|重新查最新").containsMatchIn(q))
                val evidence=if(detailed)planningIndex(vm.context,q) else ""
                if(evidence.isNotBlank())live="已匹配本地地名 · 正在规划"
                ensureActive()
                val body=if(draw)buildJsonObject {
                    put("model",client.model);put("n",1)
                    put("size",when{ "横" in q->"1536x1024";"方" in q->"1024x1024";else->"1024x1536"})
                    val prev=chat.turns.lastOrNull{it.image!=null}
                    put("prompt","旅行视觉创作，勿添加个人资料。主题 ${b?.trip?.cities.orEmpty()}。上版要求 ${prev?.question.orEmpty()} 。本次 $q")
                } else withContext(Dispatchers.Default){conversationBody(client.model,chat,q,b,target,day,pics,kind,vm.journeyClock.instant().atZone(ZoneId.of(b?.trip?.defaultTimezoneId ?: "Asia/Shanghai")),evidence)}
                ensureActive()
                val (meta,result)=withTimeout(if(draw)210000L else if(b==null || kind=="文稿")285000L else 210000L){client.agent(vm.context,body,request,b,draw){live=it}}
                status=meta
                ensureActive()
                val initial=withContext(Dispatchers.Default){
                    if(draw)meta.copy(answer="AI 创作 · ${q.take(80)}",image=savePicture(result),state="已生成")
                    else meta.checkedReply(result,b)
                }
                ensureActive()
                suspend fun checkpoint(turn:Exchange){
                    ensureActive()
                    write(chat.copy(input="",turns=chat.turns+turn),id)
                }
                val verified=if(b!=null && "撤销" in q && chat.turns.lastOrNull{it.patch.isNotEmpty()}?.state!="已撤销" &&
                    initial.patch.isEmpty() && Regex("已(经)?(撤销|恢复)|恢复原|撤销成功").containsMatchIn(initial.answer)){
                    val rows=b.on(day).joinToString("\n"){s->listOfNotNull(s.startLocalTime,s.finishLabel(),s.title,s.durationMinutes?.let{"$it 分钟"}).joinToString("  ")}
                    initial.copy(answer="没有找到本次撤销的记录，以下是当前保存的日程。\n"+rows)
                }else initial
                if(token!=ticket || generationOwnerChanged(id,chat.id))return@launch
                images=emptyList()
                if(verified.plan!=null && vm.screen=="助手"){
                    credit=ParserType.valueOf(p)
                    preview(verified)
                }
                checkpoint(verified)
                status=verified
                if(b!=null && verified.patch.isNotEmpty() && imageList.isEmpty() && kind=="对话" && !q.previewOnly() &&
                    Regex("直接.{0,3}(改|调整|重排)|现在就改|已晚|晚了[0-9]+分|已经迟到").containsMatchIn(q)){
                    val changes=runCatching{b.propose(verified.patch,true,q)}.getOrNull()
                    if(changes!=null && changes.all{delta->
                        val old=b.stop(delta.id)
                        old!=null && old.dayId==day && !old.protected() && old.actualCostMinor==null &&
                            (target==null || target==delta.id) && delta.after!=null &&
                            verified.patch.single{it.id==delta.id}.set.keys.all{it in setOf("startLocalTime","durationMinutes","editedSteps")}
                    } && (b.withChanges(changes).issues()-b.issues().toSet()).isEmpty()){
                        vm.commit(Review(b,changes,true,verified.answer)){
                            vm.lastAuto=changes
                        }
                        if(vm.lastAuto===changes)checkpoint(verified.copy(state="已采纳",answer="已调整 "+changes.size+" 处 · 可撤销\n"+verified.answer))
                    }
                }
                if(detailed && verified.plan!=null && !vm.picking){
                    val base=verified.plan
                    suspend fun merge(turn:Exchange){
                        ensureActive()
                        if(token!=ticket || activeProposal!=turn.at || generationOwnerChanged(id,chat.id))throw CancellationException()
                        val current=vm.draft ?: throw CancellationException()
                        val next=current.mergeVisits(base,turn.plan ?: return)
                        vm.draft=next
                        checkpoint(turn.copy(plan=next))
                    }
                    val answer=client.enrich(vm.context,verified,{count<limit},{live=it},::merge)
                    merge(answer)
                }
            } catch(e:Exception) {
                val reason=when(e){
                    is TimeoutCancellationException->"等待超时"
                    is CancellationException->"已停止"
                    is GatewayFailure->e.hint
                    is IOException->"网络中断，检查连接"
                    else->"回复未通过格式或行程校验"
                }
                val error=reason+if(sent)" · 已发出，可能计费" else " · 未发出"
                if(isActive){lastError=error;input=q}
                if(status.plan==null && token==ticket && sent && thread.id==chat.id && thread.turns.lastOrNull()?.at==request.at)withContext(NonCancellable){runCatching{
                    write(chat.copy(input=q,turns=chat.turns+status.copy(state=error,ms=System.currentTimeMillis()-now)),id)
                }}
            } finally { if(isActive){busy=false;live=""} }
        }
    }
    private fun generationOwnerChanged(id:String?,threadId:String)=owner!=id || thread.id!=threadId
    fun keepDraft(value:StructuredItinerary){
        vm.draft=value
        val proposal=activeProposal ?: return
        update(thread.copy(turns=thread.turns.map{if(it.at==proposal)it.copy(plan=value) else it}))
    }
    fun retryDay(index:Int){
        val base=vm.draft ?: return
        val original=thread.turns.find{it.at==activeProposal} ?: return
        if(busy || owner!=null || !configured || original.plan==null || vm.picking)return
        if(count>=limit){vm.report("今日请求已到上限");return}
        val id=thread.id
        val tag=++ticket
        val client=vm.ai.create(provider.aiProvider)
        busy=true
        job=vm.viewModelScope.launch {
            try{
                val plan=base.copy(warnings=base.warnings.filterNot{it.startsWith("D${index+1} ") && "可重试" in it})
                suspend fun save(t:Exchange){
                    ensureActive()
                    if(ticket!=tag || id!=thread.id || activeProposal!=t.at)return
                    val draft=vm.draft ?: return
                    val allowed=draft.mergeVisits(base,t.plan ?: return)
                    vm.draft=allowed
                    write(thread.copy(turns=thread.turns.map{if(it.at==t.at)t.copy(plan=allowed) else it}))
                }
                client.task=TaskScope(id,warm=true,ledger=ledger,charge={
                    prefs.edit().putLong("last",System.currentTimeMillis()).putInt(LocalDate.now().toString(),count+1).apply()
                })
                val result=client.enrich(vm.context,original.copy(plan=plan),{count<limit},{live=it},::save,index)
                save(result)
            }catch(e:CancellationException){throw e}
            catch(_:Exception){vm.report("尚未补齐，可稍后再试")}
            finally{if(tag==ticket){busy=false;live=""}}
        }
    }
    fun stopDetail(){
        if(activeProposal!=null && owner==null && busy){
            ticket++;job?.cancel();job=null;busy=false;live=""
        }
    }
    private fun encode(uri:Uri,mask:Boolean):List<String> {
        val bmp=Album.personal(vm.context,uri,3600)
        try{
            val slices=mutableListOf<String>()
            var top=0
            while(top<bmp.height){
                val height=minOf(1500,bmp.height-top)
                val tile=Bitmap.createBitmap(bmp.width,height,Bitmap.Config.ARGB_8888)
                val canvas=android.graphics.Canvas(tile)
                canvas.drawBitmap(bmp,0f,-top.toFloat(),null)
                if(mask){
                    val paint=android.graphics.Paint().apply{color=android.graphics.Color.BLACK}
                    canvas.drawRect(0f,bmp.height*.4f-top,bmp.width.toFloat(),bmp.height*.6f-top,paint)
                }
                val output=ByteArrayOutputStream()
                tile.compress(Bitmap.CompressFormat.JPEG,82,output)
                tile.recycle()
                slices.add(Base64.encodeToString(output.toByteArray(),Base64.NO_WRAP))
                top+=height
            }
            return slices
        }finally{bmp.recycle()}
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
    fun preview(t:Exchange) {
        activeProposal=t.at
        if(t.plan!=null && owner==null){
            credit=ParserType.entries.find{it.name==t.source} ?: credit
            vm.wish=t.question;vm.appendTo=append;vm.picking=t.category=="导入"
            vm.draft=if(vm.picking)t.plan.copy(days=t.plan.days.map{d->d.copy(items=d.items.map{it.copy(alternative=false)})})else t.plan
            vm.go("导入预览")
        } else if(t.patch.isNotEmpty()) {
            val b=vm.book.value ?:return
            if(b.trip.id!=owner || b.versionTag()!=t.base){vm.report("行程已经改动，请重新提问");return}
            vm.runAction{
                val scope=when{
                    t.target!=null->setOf(t.target)
                    t.focusDay!=null && vm.scope=="当天"->b.on(t.focusDay).map{it.id}.toSet()+t.focusDay
                    else->null
                }
                val changes=b.propose(t.patch,true,t.question,scope)
                vm.review=Review(b,changes,true,t.answer)
                vm.go("变更预览")
            }
        }
    }
    fun decision(state:String) {
        val at=activeProposal ?:return
        activeProposal=null
        update(thread.copy(turns=thread.turns.map{if(it.at==at)it.copy(state=state)else it}))
    }
    suspend fun associate(id:String) {
        if(activeProposal==null || owner!=null || thread.turns.none{it.at==activeProposal && it.plan!=null})return
        val next=thread.copy(turns=thread.turns.map{if(it.at==activeProposal)it.copy(state="已采纳",plan=vm.draft) else it})
        dao.writeNote(next.row(id))
    }
}
