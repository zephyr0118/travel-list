package com.example.tripexecutor.provider

import com.example.tripexecutor.domain.str
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.*

@Serializable data class Meter(val input:Int?=null,val output:Int?=null,val cached:Int?=null,val reasoning:Int?=null,val total:Int?=null)
internal fun usage(o:JsonObject?):Meter {
    fun number(vararg keys:String)=keys.firstNotNullOfOrNull { key->
        val names=key.split('.')
        val row=if(names.size==1)o else o?.get(names.first()) as? JsonObject
        (row?.get(names.last()) as? JsonPrimitive)?.intOrNull?.takeIf{it>=0}
    }
    val i=number("prompt_tokens","input_tokens")
    val out=number("completion_tokens","output_tokens")
    val cached=number("prompt_tokens_details.cached_tokens","input_tokens_details.cached_tokens","cached_tokens")
    val reasoning=number("completion_tokens_details.reasoning_tokens","output_tokens_details.reasoning_tokens","reasoning_tokens")
    return Meter(i,out,cached?.takeIf{i==null || it<=i},reasoning?.takeIf{out==null || it<=out},
        number("total_tokens") ?: if(i!=null && out!=null && i<=Int.MAX_VALUE-out)i+out else null)
}

data class Invocation(val id:String,val name:String,val args:String) {
    fun chat()=buildJsonObject {
        put("type","function");put("id",id)
        put("function",buildJsonObject {put("name",name);put("arguments",args)})
    }
}
private const val RESPONSE_CHARS=1_500_000
private val callId=Regex("[A-Za-z0-9_.:-]{1,160}")
private val method=Regex("[A-Za-z0-9_]{1,64}")
internal fun List<Invocation>.validated()=also { calls->
    require(calls.sumOf{it.id.length.toLong()+it.name.length+it.args.length}<=RESPONSE_CHARS)
    require(distinctBy{it.id}.size==size)
    calls.forEach {
        require(it.id.matches(callId) && it.name.matches(method))
        require(Json.parseToJsonElement(it.args) is JsonObject)
    }
}

private class Fragments {
    val id=StringBuilder()
    val name=StringBuilder()
    val args=StringBuilder()
    fun complete()=Invocation(id.toString(),name.toString(),args.toString())
}

class StreamReader(private val model:String) {
    val text=StringBuilder()
    var returned:String?=null
    var meter=Meter()
    val tokens get()=meter.total
    var stopped=false
    var done=false
    private var finish:String?=null
    private val parts=sortedMapOf<Int,Fragments>()
    private var received=0
    // A single bit is sufficient to provide honest progress. Never expose or
    // deserialize arguments until finish_reason and the end marker arrive.
    val receivingCall get()=parts.isNotEmpty()
    val activity get()=text.length+received+if(stopped)1 else 0
    val calls:List<Invocation> get(){
        require(stopped)
        return parts.values.map{it.complete()}.validated()
    }
    fun accept(line:String) {
        if(line.isBlank() || line.startsWith(":") || line.startsWith("event:"))return
        val data=line.removePrefix("data:").trim()
        require(!done)
        if(data=="[DONE]"){done=true;return}
        val root=Json.parseToJsonElement(data).jsonObject
        require("error" !in root)
        root.str("model")?.let {
            if(it!=model)throw GatewayFailure("返回模型与请求不符，未采纳")
            returned=it
        }
        (root["usage"] as? JsonObject)?.let{meter=usage(it)}
        for(raw in root["choices"]?.jsonArray.orEmpty()){
            val choice=raw.jsonObject
            if((choice["index"]?.jsonPrimitive?.int ?: 0)!=0) continue
            require(!stopped)
            val delta=(choice["delta"] ?: choice["message"]) as? JsonObject
            delta?.str("content")?.let{text.append(it)}
            (delta?.get("tool_calls") as? JsonArray)?.forEachIndexed { pos,item->
                val call=item.jsonObject
                val i=call["index"]?.jsonPrimitive?.int ?: pos
                require(i>=0 && call.str("type") in setOf(null,"function"))
                val prev=parts.getOrPut(i){Fragments()}
                val f=call["function"] as? JsonObject
                val id=call.str("id").orEmpty()
                val name=f?.str("name").orEmpty()
                val args=f?.str("arguments").orEmpty()
                received+=id.length+name.length+args.length
                require(received<=RESPONSE_CHARS && prev.id.length+id.length<=160 && prev.name.length+name.length<=64)
                prev.id.append(id);prev.name.append(name);prev.args.append(args)
            }
            require(text.length+received<=RESPONSE_CHARS)
            choice.str("finish_reason")?.let {
                if(it!="stop" && it!="tool_calls")throw GatewayFailure("回答被截断，未写入。请按天细化")
                finish=it;stopped=true
            }
        }
    }
    fun complete():String {
        require(stopped && if(finish=="tool_calls")calls.isNotEmpty() else parts.isEmpty() && text.isNotBlank())
        return text.toString()
    }
}

internal fun responsesBody(input:JsonArray,effort:String,stream:Boolean,search:Boolean,functions:JsonArray=JsonArray(emptyList()),searchContext:String?=null)=buildJsonObject{
    require(effort in listOf("low","medium","high","xhigh","max"))
    put("model",ASTRA);put("reasoning",buildJsonObject{put("effort",effort)})
    put("stream",stream)
    put("tools",buildJsonArray{
        if(search)add(buildJsonObject{
            put("type","web_search")
            if(searchContext!=null){require(searchContext in setOf("low","medium","high"));put("search_context_size",searchContext)}
        })
        functions.forEach{add(it)}
    })
    put("input",input)
}
internal fun Invocation.output(result:String)=buildJsonObject{
    put("type","function_call_output");put("call_id",id);put("output",result)
}
internal data class CitationRange(val url:String,val start:Int,val end:Int,val title:String?=null)
internal data class Answer(val value:String,val meter:Meter,val calls:List<Invocation> = emptyList(),
    val sources:List<String> = emptyList(),val citations:List<CitationRange> = emptyList(),
    val invalidOffsets:Set<String> = emptySet())

internal class ResponsesReader {
    val text=StringBuilder()
    private val partial=sortedMapOf<Int,Invocation>()
    private val fragments=mutableMapOf<Int,StringBuilder>()
    private val urls=linkedSetOf<String>()
    private val ranges=linkedSetOf<CitationRange>()
    private val invalidOffsets=linkedSetOf<String>()
    private data class Part(val start:Int,var end:Int,var contiguous:Boolean=true)
    private val parts=mutableMapOf<Pair<Int,Int>,Part>()
    private val staged=mutableListOf<Pair<Pair<Int,Int>,JsonObject>>()
    var result:Answer?=null
    var activity=0
        private set
    var searching=false
        private set
    private fun cite(o:JsonObject,offset:Int,part:String){
        if(o.str("type")!="url_citation")return
        val url=o.str("url")?.takeIf{citationHost(it)!=null} ?: return
        urls.add(url)
        if("start_index" !in o && "end_index" !in o)return
        val start=(o["start_index"] as? JsonPrimitive)?.intOrNull
        val end=(o["end_index"] as? JsonPrimitive)?.intOrNull
        if(start==null || end==null || start !in 0 until end || end>part.length){
            invalidOffsets.add(url)
            return
        }
        // Providers may count Unicode scalars or UTF-16 code units. Admit
        // only the union of both plausible ranges within a single section.
        val scalars=part.codePointCount(0,part.length)
        val high=if(scalars==part.length || end>scalars)end else part.offsetByCodePoints(0,end)
        ranges.add(CitationRange(url,start+offset,high+offset,o.str("title")?.safePageTitle()))
    }
    fun accept(o:JsonObject){
        require(result==null)
        val priorSearch=searching
        val priorLength=text.length
        val priorEvidence=ranges.size+urls.size
        val index=o["output_index"]?.jsonPrimitive?.int ?: 0
        require(index>=0)
        val key=index to (o["content_index"]?.jsonPrimitive?.intOrNull ?: 0)
        when(o.str("type")){
            "response.web_search_call.in_progress","response.web_search_call.searching"->searching=true
            "response.web_search_call.completed"->searching=false
            "response.output_text.delta"->{
                val part=parts.getOrPut(key){Part(text.length,text.length)}
                if(part.end!=text.length)part.contiguous=false
                text.append(o.str("delta").orEmpty())
                part.end=text.length
                require(text.length<=RESPONSE_CHARS)
            }
            "response.output_text.annotation.added"->{
                val annotation=o.getValue("annotation").jsonObject
                staged.add(key to annotation)
                if(annotation.str("type")=="url_citation")
                    annotation.str("url")?.takeIf{citationHost(it)!=null}?.let(urls::add)
            }
            "response.output_item.added","response.output_item.done"->{
                val item=o.getValue("item").jsonObject
                if(item.str("type")=="web_search_call")searching=o.str("type")=="response.output_item.added"
                if(item.str("type")=="function_call"){
                    partial[index]=call(item)
                    fragments.remove(index)
                }
            }
            "response.function_call_arguments.delta"->{
                val old=partial.getValue(index)
                val chunk=fragments.getOrPut(index){StringBuilder(old.args)}
                chunk.append(o.str("delta").orEmpty())
                require(chunk.length<=RESPONSE_CHARS)
            }
            "response.function_call_arguments.done"->{
                partial[index]=partial.getValue(index).copy(args=o.str("arguments")!!)
                fragments.remove(index)
            }
            "response.failed","response.incomplete","error"->throw GatewayFailure("研究中断，未采用不完整资料",true,"incomplete-response")
            "response.completed"->finish(o.getValue("response").jsonObject)
            null,"response"->finish(o)
        }
        if(text.length!=priorLength || priorEvidence!=ranges.size+urls.size || searching!=priorSearch || result!=null ||
            o.str("type") in setOf("response.function_call_arguments.delta","response.output_item.done"))activity++
    }
    private fun call(o:JsonObject)=Invocation(o.str("call_id")!!,o.str("name")!!,o.str("arguments").orEmpty())
    private fun finish(o:JsonObject){
        require(o.str("model")==ASTRA && o.str("status")=="completed" && o["error"].let{it==null || it==JsonNull})
        val finalText=StringBuilder()
        val bodies=mutableMapOf<Pair<Int,Int>,String>()
        for((key,annotation) in staged){
            val part=parts[key]?.takeIf{it.contiguous}
            if(part==null){
                annotation.str("url")?.let(invalidOffsets::add)
                continue
            }
            val body=bodies.getOrPut(key){text.substring(part.start,part.end)}
            cite(annotation,part.start,body)
        }
        val streamedUrls=urls.toList()
        val streamed=ranges.toList()
        val invalid=invalidOffsets.toSet()
        invalidOffsets.clear()
        urls.clear()
        ranges.clear()
        val finalCalls=mutableListOf<Invocation>()
        o["output"]?.jsonArray?.forEach {item->
            val row=item.jsonObject
            if(row.str("type")=="function_call") finalCalls.add(call(row))
            if(row.str("type")=="message")row["content"]?.jsonArray?.forEach{c->
                if(c.jsonObject.str("type")=="output_text"){
                    val offset=finalText.length
                    val body=c.jsonObject.str("text").orEmpty()
                    finalText.append(body)
                    require(finalText.length<=RESPONSE_CHARS)
                    c.jsonObject["annotations"]?.jsonArray?.forEach{cite(it.jsonObject,offset,body)}
                }
            }
        }
        val value=finalText.ifEmpty{text}.toString()
        val calls=finalCalls.ifEmpty{partial.map{(i,call)->
            fragments[i]?.let{call.copy(args=it.toString())} ?: call
        }}.validated()
        require(value.isNotBlank() || calls.isNotEmpty())
        // A replacement answer can retract a provisional citation. Never
        // merge provisional sources into a different completed answer.
        val same=urls.isEmpty() && value==text.toString()
        val sources=if(same)streamedUrls else urls.toList()
        val marked=if(same)streamed else ranges.toList()
        result=Answer(value,usage(o["usage"] as? JsonObject),calls,sources,marked.filter{it.end<=value.length},
            if(same)invalid else invalidOffsets.toSet())
    }
}
