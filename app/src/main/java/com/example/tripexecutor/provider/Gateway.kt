package com.example.tripexecutor.provider

import android.content.Context
import com.example.tripexecutor.domain.str
import java.io.BufferedReader
import java.net.URI
import java.time.LocalDate
import java.util.UUID
import javax.net.ssl.HttpsURLConnection
import kotlinx.coroutines.*
import kotlinx.serialization.*
import kotlinx.serialization.json.*

internal fun message(role:String,text:String)=buildJsonObject{put("role",role);put("content",text)}
internal fun uuid()=UUID.randomUUID().toString()
@Serializable internal data class Receipt(
    val session:String,val taskId:String,val stage:String,val endpoint:String,val effort:String,val bytes:Int,
    val requestId:String=uuid(),val date:String=LocalDate.now().toString(),val model:String=ASTRA,
    val ms:Long=0,val first:Long?=null,val status:String="pending",val retry:Int=0,val tools:Int=0,
    val cache:String="",val meter:Meter=Meter(),val warm:Boolean=false,val refresh:Boolean=false
)
internal fun List<Receipt>.summary():String {
    val fresh=filterNot{it.cache in listOf("HIT","COALESCED")}
    val known=fresh.mapNotNull{it.meter.total}
    val samples=fresh.filter{it.warm && !it.refresh && it.meter.cached!=null && (it.meter.input ?: 0)>0}
    return "$size 次 · 已知用量 ${known.sum()} tokens · 未返回 ${fresh.size-known.size} 次 · 整包复用 ${size-fresh.size} 次"+
        if(samples.isEmpty())"" else " · 暖轮缓存 ${samples.sumOf{it.meter.cached!!}}/${samples.sumOf{it.meter.input!!}}"
}
internal class Ledger(ctx:Context){
    private val prefs=ctx.getSharedPreferences("astra-usage-6",0)
    fun record(r:Receipt){prefs.edit().putString(r.requestId,Json.encodeToString(r)).apply()}
    fun rows()=prefs.all.values.mapNotNull{runCatching{Json.decodeFromString<Receipt>(it as String)}.getOrNull()}
    fun clear(session:String?=null){
        val edit=prefs.edit()
        rows().filter{session==null || it.session==session}.forEach{edit.remove(it.requestId)}
        edit.apply()
    }
}
internal class TaskScope(val session:String=uuid(),val id:String=uuid(),val warm:Boolean=false,
    val ledger:Ledger?=null,val charge:()->Unit={},val refresh:Boolean=false){
    var requests=0
    var units=0
    val soft get()=requests>=7 || units>=42000
    private val reads=mutableMapOf<String,CompletableDeferred<Answer>>()
    suspend fun once(key:String,read:suspend()->Answer):Answer{
        val deferred=CompletableDeferred<Answer>()
        val previous=synchronized(reads){reads.putIfAbsent(key,deferred)}
        if(previous!=null)return previous.await()
        try{return read().also{deferred.complete(it)}}catch(e:Throwable){deferred.completeExceptionally(e);throw e}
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
internal suspend fun Chat.send(body:JsonObject,stage:String,path:String="chat/completions",chunk:(String)->Unit={}):Answer {
    require(path in setOf("chat/completions","images/generations","responses"))
    val bytes=body.toString().encodeToByteArray()
    require(bytes.size<=21000000 && body.str("model")==ASTRA)
    val effort=body.str("reasoning_effort") ?: (body["reasoning"] as? JsonObject)?.str("effort") ?: ""
    val streaming=body.str("stream")=="true"
    for(retry in 0..1) {
        val secret=key() ?: throw GatewayFailure("请先在设置中保存密钥")
        if(task.requests>=10 || task.units>=60000)throw GatewayFailure("本轮已达预算，已有内容已保留")
        val rec=Receipt(task.session,task.id,stage,path,effort,bytes.size,retry=retry,warm=task.warm,refresh=task.refresh)
        task.charge()
        task.requests++
        task.ledger?.record(rec)
        val start=System.nanoTime()
        fun elapsed()=(System.nanoTime()-start)/1000000
        var first:Long?=null
        var state="interrupted"
        var cache=""
        var result:Answer?=null
        val chat=StreamReader(model)
        val responses=ResponsesReader()
        try {
            val answer=withContext(Dispatchers.IO) {
                val conn=URI(url.removeSuffix("/chat/completions")+"/"+path).toURL().openConnection() as HttpsURLConnection
                val guard=launch(Dispatchers.IO){try{awaitCancellation()}finally{conn.disconnect()}}
                try{
                    conn.instanceFollowRedirects=false
                    conn.connectTimeout=15000
                    conn.readTimeout=if(path.startsWith("images"))165000 else 90000
                    conn.requestMethod="POST";conn.doOutput=true;conn.setFixedLengthStreamingMode(bytes.size)
                    conn.setRequestProperty("Authorization","Bearer $secret")
                    conn.setRequestProperty("session-id",task.session)
                    conn.setRequestProperty("Content-Type","application/json")
                    if(task.refresh)conn.setRequestProperty("Cache-Control","no-cache")
                    ensureActive()
                    conn.outputStream.use{it.write(bytes)}
                    val code=conn.responseCode
                    state="http-$code"
                    cache=conn.getHeaderField("X-Along-Cache")?.uppercase()?.takeIf{it in listOf("HIT","COALESCED","MISS","BYPASS")}.orEmpty()
                    if(code==429 && retry==0){
                        val seconds=conn.getHeaderField("Retry-After")?.toLongOrNull()
                        if(seconds!=null && seconds in 1..20)throw Throttled(seconds)
                    }
                    checkCode(code)
                    state="invalid"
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
                            var last=-120L
                            input.events {data->
                                if(path=="responses"){
                                    responses.accept(Json.parseToJsonElement(data).jsonObject)
                                }else chat.accept(data)
                                val text=if(path=="responses")responses.text else chat.text
                                if(text.isNotEmpty() && elapsed()-last>=120){
                                    val visible=readable(text.toString())
                                    if(visible.isNotBlank()){
                                        if(first==null)first=elapsed()
                                        withContext(Dispatchers.Main){chunk(visible)}
                                    }
                                    last=elapsed()
                                }
                                chat.done || responses.result!=null
                            }
                            if(path=="responses")requireNotNull(responses.result) else {
                                require(chat.returned==model && chat.done)
                                Answer(chat.complete(),chat.meter,chat.calls)
                            }
                        }
                    }
                } finally { guard.cancel();conn.disconnect() }
            }
            result=answer
            task.units+=answer.meter.total ?: 0
            state="ok"
            return answer
        }catch(e:Throttled){
            delay(e.seconds*1000)
        }catch(e:CancellationException){state="cancelled";throw e}
        catch(e:java.io.IOException){state="network";throw e}
        finally{
            val meter=result?.meter ?: chat.meter
            task.ledger?.record(rec.copy(ms=elapsed(),first=first,status=state,cache=cache,meter=meter,tools=result?.calls?.size ?: 0))
            LastResponse.stats=ModelStats(if(state=="ok")200 else 0,elapsed(),meter.total,state=="ok")
        }
    }
    throw GatewayFailure("请求受限，请稍后再试")
}
