package com.example.tripexecutor.provider

import android.content.Context
import com.example.tripexecutor.domain.str
import java.io.BufferedReader
import java.net.URI
import java.time.LocalDate
import java.time.Clock
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.UUID
import javax.net.ssl.HttpsURLConnection
import kotlinx.coroutines.*
import kotlinx.serialization.*
import kotlinx.serialization.json.*

/** In-memory, keyless test transport. Production Chat instances carry no
 * replay implementation and use their fixed, authenticated HTTPS endpoint. */
internal fun interface GatewayReplay{
    fun open(target:java.net.URL):HttpsURLConnection
}

internal fun JsonObject.visualParts():Int=(this["messages"] as? JsonArray).orEmpty().sumOf{message->
    val content=(message as? JsonObject)?.get("content") as? JsonArray
    content.orEmpty().count{(it as? JsonObject)?.str("type")=="image_url"}
}

internal fun message(role:String,text:String)=buildJsonObject{put("role",role);put("content",text)}
internal fun uuid()=UUID.randomUUID().toString()
@Serializable internal data class Receipt(
    val session:String,val taskId:String,val stage:String,val endpoint:String,val effort:String,val bytes:Int,
    val requestId:String=uuid(),val date:String=LocalDate.now().toString(),val model:String=ASTRA,
    val ms:Long=0,val first:Long?=null,val status:String="pending",val retry:Int=0,val tools:Int=0,
    val cache:String="",val meter:Meter=Meter(),val warm:Boolean=false,val refresh:Boolean=false,
    val submitted:Boolean?=null,val visualParts:Int=0,val compactedBytes:Int=0
)
internal fun List<Receipt>.summary():String {
    val fresh=filterNot{it.submitted==false || it.cache in listOf("HIT","COALESCED")}
    val reuse=count{it.cache in listOf("HIT","COALESCED")}
    val known=fresh.mapNotNull{it.meter.total?.toLong()}
    val samples=fresh.filter{it.warm && !it.refresh && it.meter.cached!=null && (it.meter.input ?: 0)>0}
    return "$size 次 · 已知用量 ${known.sum()} tokens · 未返回 ${fresh.size-known.size} 次 · 整包复用 $reuse 次"+
        (if(any{it.submitted==false})" · 未发出 ${count{it.submitted==false}} 次" else "")+
        if(samples.isEmpty())"" else " · 暖轮缓存 ${samples.sumOf{it.meter.cached!!}}/${samples.sumOf{it.meter.input!!}}"
}
internal class Ledger(ctx:Context){
    private val prefs=ctx.getSharedPreferences("astra-usage-6",0)
    fun record(r:Receipt)=synchronized(prefs){
        // A late finally block must not recreate a cleared conversation.
        if(r.status=="pending" || prefs.contains(r.requestId))
            prefs.edit().putString(r.requestId,Json.encodeToString(r)).apply()
    }
    fun blockedOffline(r:Receipt)=synchronized(prefs){
        val unsent=r.copy(status="offline",submitted=false,bytes=0,visualParts=0)
        prefs.edit().putString(r.requestId,Json.encodeToString(unsent)).apply()
    }
    fun rows()=prefs.all.values.mapNotNull{runCatching{Json.decodeFromString<Receipt>(it as String)}.getOrNull()}
    fun clear(session:String?=null)=synchronized(prefs){
        val edit=prefs.edit()
        rows().filter{session==null || it.session==session}.forEach{edit.remove(it.requestId)}
        edit.apply()
    }
}
internal class TaskScope(val session:String=uuid(),val id:String=uuid(),val warm:Boolean=false,
    val ledger:Ledger?=null,val onSend:()->Unit={},val refresh:Boolean=false,
    val signal:suspend(PlanningSignal)->Unit={}, val hasImages:Boolean=false,
    val changeScope:Set<String>?=null,val clock:Clock=Clock.systemDefaultZone(),
    private val regionalIndex:Deferred<Boolean>?=null,
    val reconnect:(suspend()->Unit)?=null){
    @Volatile internal var submitted=false
    private var regionalChecked=false
    /** Needed only when decoding a plan. In particular neither the first
     * network request nor a provisional route waits for a cold city index. */
    suspend fun awaitRegions(){
        val available=regionalIndex ?: return
        if(regionalChecked)return
        val waiting=!available.isCompleted
        if(waiting)signal(PlanningSignal(PlanningStage.VALIDATE,
            "已收到分日安排，正在加载本机城市库，核对当地时区和币种",
            workId="local-regions",workLabel="正在读取本机时区和币种"))
        if(!available.await())signal(PlanningSignal(PlanningStage.VALIDATE,
            "本机城市库暂不可用，未明确的时区和币种需复核",retryable=true,workId="local-regions"))
        else if(waiting)signal(PlanningSignal(PlanningStage.VALIDATE,
            "已载入地区资料，正在核对当地时刻",workId="local-regions"))
        regionalChecked=true
    }
    // Only the immediately following planner packet owns this byte delta.
    // Parallel research and compatibility retries do not consume it.
    @Volatile internal var compactedBytes=0
    private val total=java.util.concurrent.atomic.AtomicInteger()
    var units:Int
        get()=total.get()
        set(value){total.set(value)}
    fun account(answer:Answer,cache:String){
        if(cache!="HIT" && cache!="COALESCED")answer.meter.total?.let{total.addAndGet(it)}
    }
    private data class Read(
        val pending:CompletableDeferred<Answer> = CompletableDeferred(),
        var until:Long=Long.MAX_VALUE
    )
    private val reads=mutableMapOf<String,Read>()
    suspend fun once(key:String,ttl:Long=Long.MAX_VALUE,expiresAt:((Long)->Long)?=null,read:suspend()->Answer):Answer{
        val candidate=Read()
        val previous=synchronized(reads){
            val old=reads[key]
            if(old!=null && old.pending.isCompleted && old.until<=clock.millis())reads.remove(key)
            reads.putIfAbsent(key,candidate)
        }
        if(previous!=null)return previous.pending.await()
        try{
            val result=read()
            val recorded=clock.millis()
            val expiry=expiresAt?.invoke(recorded) ?: if(ttl==Long.MAX_VALUE)Long.MAX_VALUE else recorded+ttl
            synchronized(reads){candidate.until=expiry}
            candidate.pending.complete(result)
            return result
        }catch(e:Throwable){
            // A lost response may have been billed and is never replayed
            // automatically, even after another fact has expired.
            candidate.pending.completeExceptionally(e)
            throw e
        }
    }

    private val weatherLocks=mutableMapOf<String,Mutex>()
    private val refreshedCities=java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
    suspend fun weather(city:String,date:LocalDate,
                        query:suspend(String,LocalDate,Boolean)->ForecastResult?):ForecastResult?{
        val lock=synchronized(weatherLocks){weatherLocks.getOrPut(city){Mutex()}}
        return lock.withLock{
            val force=refresh && city !in refreshedCities
            val value=query(city,date,force)
            if(force && value!=null)refreshedCities.add(city)
            value
        }
    }
}

internal suspend fun BufferedReader.events(onData:suspend(String)->Boolean){
    val chunk=StringBuilder()
    var size=0
    while(true){
        currentCoroutineContext().ensureActive()
        val line=readLine() ?: break
        size+=line.length+1
        require(size<=8000000)
        if(line.startsWith("data:")){
            if(chunk.isNotEmpty())chunk.append('\n')
            chunk.append(line.removePrefix("data:").trimStart())
        }else if(line.isEmpty() && chunk.isNotEmpty()){
            if(onData(chunk.toString()))return
            chunk.clear()
        }
    }
    if(chunk.isNotEmpty())onData(chunk.toString())
}
private class Throttled(val seconds:Long):Exception()
/** Lack of a default network is definitive. An absent connectivity service,
 * denied permission or missing validation flag is not. Never interrupt an
 * existing stream on account of a handover between networks. */
internal fun Chat.offline()=replay==null && runCatching{network?.invoke()}.getOrNull()==false

internal suspend fun Chat.send(body:JsonObject,stage:String,path:String="chat/completions",
                               compatibility:Boolean=false,allowed:()->Boolean={true},chunk:(String)->Unit={}):Answer {
    require(path in setOf("chat/completions","images/generations","responses"))
    fun verifyConsent(){
        if(!allowed())throw GatewayFailure("已关闭联网研究，未发送请求",false,"consent")
    }
    verifyConsent()
    val bytes=withContext(Dispatchers.Default){body.toString().encodeToByteArray()}
    if(bytes.size>21_000_000)throw GatewayFailure("本次内容过大，请减少图片或分批发送",false,"size")
    require(body.str("model")==ASTRA)
    val effort=body.str("reasoning_effort") ?: (body["reasoning"] as? JsonObject)?.str("effort") ?: ""
    val streaming=body.str("stream")=="true"
    val channel=replay
    val pictures=body.visualParts()
    var compacted=if(path=="chat/completions" && (stage=="对话" || stage=="识图" || stage==EDITOR_STAGE))
        task.compactedBytes else 0
    for(retry in 0..1) {
        currentCoroutineContext().ensureActive()
        verifyConsent()
        val attempt=retry+(if(compatibility || stage=="兼容")1 else 0)
        val rec=Receipt(task.session,task.id,stage,path,effort,bytes.size,retry=attempt,warm=task.warm,refresh=task.refresh,visualParts=pictures)
        if(offline()){
            task.ledger?.blockedOffline(rec)
            LastResponse.stats=ModelStats(0,0,null,false)
            throw GatewayFailure("当前离线，请联网后继续",false,"offline")
        }
        val secret=if(channel==null)key() ?: throw GatewayFailure("请先在设置中保存密钥",false) else null
        if(streaming && path=="chat/completions" && !task.submitted && retry==0)
            task.signal(PlanningSignal(PlanningStage.CONSULT,"请求已准备，正在连接规划服务"))
        currentCoroutineContext().ensureActive()
        verifyConsent()
        task.onSend()
        task.ledger?.record(rec)
        val start=System.nanoTime()
        fun elapsed()=(System.nanoTime()-start)/1000000
        var first:Long?=null
        var state="interrupted"
        var phase=Transfer.CONNECTING
        var cache=""
        var result:Answer?=null
        val chat=StreamReader(model)
        val responses=ResponsesReader()
        try {
            val answer=withContext(Dispatchers.IO) {
                val target=URI(url.removeSuffix("/chat/completions")+"/"+path).toURL()
                val conn=if(channel==null)target.openConnection() as HttpsURLConnection else channel.open(target)
                val lastActivity=java.util.concurrent.atomic.AtomicLong(System.nanoTime())
                val guard=launch(Dispatchers.IO){
                    try{
                        if(!streaming)awaitCancellation()
                        while(isActive){
                            delay(10_000)
                            // A socket can receive heartbeat comments indefinitely
                            // without a single useful protocol event.
                            if((System.nanoTime()-lastActivity.get())/1_000_000L>=180_000L){
                                throw GatewayFailure("服务长时间没有返回新内容，已保留进度",true,"timeout-response")
                            }
                        }
                    }finally{conn.disconnect()}
                }
                try{
                    conn.instanceFollowRedirects=false
                    conn.connectTimeout=15000
                    conn.readTimeout=if(streaming)180000 else 165000
                    conn.requestMethod="POST";conn.doOutput=true;conn.setFixedLengthStreamingMode(bytes.size)
                    if(secret!=null)conn.setRequestProperty("Authorization","Bearer $secret")
                    conn.setRequestProperty("session-id",task.session)
                    conn.setRequestProperty("Content-Type","application/json")
                    if(task.refresh)conn.setRequestProperty("Cache-Control","no-cache")
                    ensureActive()
                    verifyConsent()
                    conn.outputStream.use{output->
                        ensureActive()
                        verifyConsent()
                        phase=Transfer.WRITING
                        task.submitted=true
                        output.write(bytes)
                    }
                    phase=Transfer.WAITING
                    if(path=="chat/completions" && streaming){
                        withContext(Dispatchers.Main.immediate){
                            task.signal(if(stage==EDITOR_STAGE)
                                PlanningSignal(PlanningStage.VALIDATE,"整程复核请求已发送，草案可先查看")
                            else PlanningSignal(PlanningStage.CONSULT,"请求已发送，正在等待规划回复"))
                        }
                    }
                    val code=conn.responseCode
                    state="http-$code"
                    cache=conn.getHeaderField("X-Along-Cache")?.uppercase()?.takeIf{it in listOf("HIT","COALESCED","MISS","BYPASS")}.orEmpty()
                    if(code==429 && retry==0){
                        val seconds=conn.getHeaderField("Retry-After")?.toLongOrNull()
                        if(seconds!=null && seconds in 1..20)throw Throttled(seconds)
                    }
                    checkCode(code)
                    state="invalid"
                    phase=Transfer.RECEIVING
                    val expected=if(streaming)"text/event-stream" else "application/json"
                    require(conn.contentType?.substringBefore(';')?.trim()==expected)
                    conn.inputStream.bufferedReader(Charsets.UTF_8).use{input->
                        if(!streaming){
                            val raw=buildString{
                                val buf=CharArray(8192)
                                while(true){
                                    ensureActive()
                                    val n=input.read(buf);if(n<0)break
                                    require(length+n<=if(path.startsWith("images"))24000000 else 1500000)
                                    append(buf,0,n)
                                }
                            }
                            val root=Json.parseToJsonElement(raw).jsonObject
                            require(root.str("model")==model)
                            when(path){
                                "responses"->{responses.accept(root);requireNotNull(responses.result)}
                                "images/generations"->Answer(requireNotNull(root["data"]?.jsonArray?.firstOrNull()?.jsonObject?.str("b64_json")),usage(root["usage"] as? JsonObject))
                                else->{chat.accept(raw);Answer(chat.complete(),chat.meter,chat.calls)}
                            }
                        }else{
                            var last=-250L
                            var toolAnnounced=false
                            var webAnnounced=false
                            var resultAnnounced=false
                            input.events {data->
                                val before=chat.activity+responses.activity
                                if(path=="responses"){
                                    responses.accept(Json.parseToJsonElement(data).jsonObject)
                                    if(responses.searching && !webAnnounced){
                                        webAnnounced=true
                                        withContext(Dispatchers.Main.immediate){ task.signal(PlanningSignal(
                                            PlanningStage.SEARCH,"检索已开始，正在等待带来源的资料")) }
                                    }
                                    if(!resultAnnounced && responses.text.isNotBlank()){
                                        resultAnnounced=true
                                        withContext(Dispatchers.Main.immediate){task.signal(PlanningSignal(
                                            PlanningStage.SEARCH,"已接收部分检索内容，等待完整回复与出处"))}
                                    }
                                }else chat.accept(data)
                                if(before!=chat.activity+responses.activity)lastActivity.set(System.nanoTime())
                                if(chat.receivingCall && !toolAnnounced){
                                    toolAnnounced=true
                                    withContext(Dispatchers.Main.immediate){
                                        task.signal(if(stage==EDITOR_STAGE)
                                            PlanningSignal(PlanningStage.VALIDATE,"正在接收复核建议，核对后更新草案")
                                        else PlanningSignal(PlanningStage.CONSULT,"正在接收规划步骤，完整后再核对"))
                                    }
                                }
                                val text=if(path=="responses")responses.text else chat.text
                                if(text.isNotEmpty() && elapsed()-last>=250){
                                    val visible=readable(text.toString())
                                    if(visible.isNotBlank()){
                                        if(first==null)first=elapsed()
                                        if(path=="chat/completions" && !chat.receivingCall){
                                            withContext(Dispatchers.Main.immediate){chunk(visible)}
                                        }
                                    }
                                    last=elapsed()
                                }
                                chat.done || responses.result!=null
                            }
                            if(path=="responses")responses.result ?: throw java.io.EOFException() else {
                                if(!chat.done)throw java.io.EOFException()
                                require(chat.returned==model)
                                Answer(chat.complete(),chat.meter,chat.calls)
                            }
                        }
                    }
                } finally { guard.cancel();conn.disconnect() }
            }
            result=answer
            task.account(answer,cache)
            state="ok"
            return answer
        }catch(e:Throttled){
            task.signal(PlanningSignal(PlanningStage.CONSULT,
                "服务限流，按返回的等待时间稍后重试",retryable=true))
            delay(e.seconds*1000)
        }catch(e:CancellationException){state="cancelled";throw e}
        catch(e:GatewayFailure){
            e.statusCode?.let{state=it}
            throw e
        }
        catch(e:java.io.IOException){
            if(!currentCoroutineContext().isActive){state="cancelled";throw CancellationException("request cancelled")}
            val issue=networkIssue(e,phase)
            state=issue.code
            if(retry==0 && phase==Transfer.CONNECTING && issue.canRetry){
                task.signal(PlanningSignal(PlanningStage.CONSULT,"连接未建立，请求尚未发送，正在重连",retryable=true))
                delay(1200)
            }else throw GatewayFailure(issue.label,phase!=Transfer.CONNECTING,issue.code)
        }
        finally{
            val meter=result?.meter ?: responses.result?.meter ?: chat.meter
            val began=phase!=Transfer.CONNECTING
            task.ledger?.record(rec.copy(ms=elapsed(),first=first,status=state,cache=cache,meter=meter,
                compactedBytes=if(began)compacted else 0,
                bytes=if(began)bytes.size else 0,submitted=began,tools=result?.calls?.size ?: 0))
            if(began)compacted=0
            LastResponse.stats=ModelStats(if(state=="ok")200 else 0,elapsed(),meter.total,state=="ok")
        }
    }
    throw GatewayFailure("请求受限，请稍后再试")
}
