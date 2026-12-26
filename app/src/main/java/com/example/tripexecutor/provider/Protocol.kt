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
    return Meter(i,out,number("prompt_tokens_details.cached_tokens","input_tokens_details.cached_tokens","cached_tokens"),
        number("completion_tokens_details.reasoning_tokens","output_tokens_details.reasoning_tokens","reasoning_tokens"),
        number("total_tokens") ?: if(i!=null && out!=null)i+out else null)
}

data class Invocation(val id:String,val name:String,val args:String) {
    fun chat()=buildJsonObject {
        put("type","function");put("id",id)
        put("function",buildJsonObject {put("name",name);put("arguments",args)})
    }
}
internal fun List<Invocation>.validated()=also { calls->
    require(size<=32 && distinctBy{it.id}.size==size)
    calls.forEach {
        require(it.id.matches(Regex("[A-Za-z0-9_.:-]{1,160}")) && it.name.matches(Regex("[A-Za-z0-9_]{1,64}")))
        require(it.args.length<=160000 && Json.parseToJsonElement(it.args) is JsonObject)
    }
}

class StreamReader(private val model:String) {
    val text=StringBuilder()
    var returned:String?=null
    var meter=Meter()
    val tokens get()=meter.total
    var stopped=false
    var done=false
    private var finish:String?=null
    private val parts=sortedMapOf<Int,Invocation>()
    val calls get()=parts.values.toList().validated()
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
                require(i in 0..31 && call.str("type") in setOf(null,"function"))
                val prev=parts[i] ?: Invocation("","","")
                val f=call["function"] as? JsonObject
                parts[i]=Invocation(prev.id+call.str("id").orEmpty(),prev.name+f?.str("name").orEmpty(),prev.args+f?.str("arguments").orEmpty())
            }
            require(text.length+parts.values.sumOf{it.args.length}<=250000)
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

internal fun responsesBody(input:JsonArray,effort:String,stream:Boolean,search:Boolean,functions:JsonArray=JsonArray(emptyList()))=buildJsonObject{
    require(effort in listOf("low","medium","high","xhigh","max"))
    put("model",ASTRA);put("reasoning",buildJsonObject{put("effort",effort)})
    put("max_output_tokens",2500);put("stream",stream)
    put("tools",buildJsonArray{
        if(search)add(buildJsonObject{put("type","web_search")})
        functions.forEach{add(it)}
    })
    put("input",input)
}
internal fun Invocation.output(result:String)=buildJsonObject{
    put("type","function_call_output");put("call_id",id);put("output",result)
}
internal data class Answer(val value:String,val meter:Meter,val calls:List<Invocation> = emptyList(),val sources:List<String> = emptyList())

internal class ResponsesReader {
    val text=StringBuilder()
    private val partial=sortedMapOf<Int,Invocation>()
    private val urls=linkedSetOf<String>()
    var result:Answer?=null
    private fun cite(o:JsonObject){
        if(o.str("type")=="url_citation")o.str("url")?.takeIf {it.startsWith("https://") && it.length<=1200}?.let{urls.add(it)}
    }
    fun accept(o:JsonObject){
        require(result==null)
        val index=o["output_index"]?.jsonPrimitive?.int ?: 0
        when(o.str("type")){
            "response.output_text.delta"->text.append(o.str("delta").orEmpty())
            "response.output_text.annotation.added"->cite(o.getValue("annotation").jsonObject)
            "response.output_item.added","response.output_item.done"->{
                val item=o.getValue("item").jsonObject
                if(item.str("type")=="function_call") partial[index]=call(item)
            }
            "response.function_call_arguments.delta"->{
                val old=partial.getValue(index)
                partial[index]=old.copy(args=old.args+o.str("delta").orEmpty())
            }
            "response.function_call_arguments.done"->partial[index]=partial.getValue(index).copy(args=o.str("arguments")!!)
            "response.failed","response.incomplete","error"->throw GatewayFailure("研究中断，未采用不完整资料")
            "response.completed"->finish(o.getValue("response").jsonObject)
            null,"response"->finish(o)
        }
    }
    private fun call(o:JsonObject)=Invocation(o.str("call_id")!!,o.str("name")!!,o.str("arguments").orEmpty())
    private fun finish(o:JsonObject){
        require(o.str("model")==ASTRA && o.str("status")=="completed" && o["error"].let{it==null || it==JsonNull})
        val finalText=StringBuilder()
        val finalCalls=mutableListOf<Invocation>()
        o["output"]?.jsonArray?.forEach {item->
            val row=item.jsonObject
            if(row.str("type")=="function_call") finalCalls.add(call(row))
            if(row.str("type")=="message")row["content"]?.jsonArray?.forEach{c->
                if(c.jsonObject.str("type")=="output_text")finalText.append(c.jsonObject.str("text").orEmpty())
                c.jsonObject["annotations"]?.jsonArray?.forEach{cite(it.jsonObject)}
            }
        }
        val value=finalText.ifEmpty{text}.toString()
        val calls=finalCalls.ifEmpty{partial.values.toList()}.validated()
        require(value.isNotBlank() || calls.isNotEmpty())
        result=Answer(value,usage(o["usage"] as? JsonObject),calls,urls.toList())
    }
}
