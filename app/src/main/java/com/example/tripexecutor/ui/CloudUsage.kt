package com.example.tripexecutor.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.*
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.*
import java.util.Locale

private fun JsonObject.counter(vararg keys:String)=keys.firstNotNullOfOrNull{key->
    cloudLong(key)?.takeIf{it in 0..Long.MAX_VALUE/4}
}

private fun JsonObject.detail(key:String,vararg containers:String):Long? =
    containers.firstNotNullOfOrNull{(get(it) as? JsonObject)?.counter(key)}

@Serializable internal data class CloudMeter(
    val input:Long?,val output:Long?,val total:Long?,val cached:Long?,
    val uncached:Long?,val reasoning:Long?,val unknown:Long?,val rounds:Long?,
    val searches:Long?,val charge:String?
){
    fun summary()=listOfNotNull(
        total?.let{if((unknown ?: 0)>0)"已知 "+it+" Token" else it.toString()+" Token"},
        rounds?.let{it.toString()+" 次调用"},
        unknown?.takeIf{it>0}?.let{it.toString()+" 次用量待确认"}
    ).joinToString(" · ").ifBlank{"用量未返回"}
}

/** Cached and reasoning counts are subsets of input and output. A null
 * charge or missing tally is never treated as a zero-cost response. */
internal fun JsonObject.cloudMeter():CloudMeter{
    val input=counter("input","input_tokens","prompt_tokens")
    val output=counter("output","output_tokens","completion_tokens")
    val cached=(counter("cached","cached_tokens") ?:
        detail("cached_tokens","input_tokens_details","prompt_tokens_details"))
        ?.takeIf{input==null || it<=input}
    val uncached=if(containsKey("uncachedInput"))counter("uncachedInput")?.takeIf{input==null || it<=input}
        else if(input!=null && cached!=null)input-cached else null
    val reasoning=(counter("reasoning","reasoning_tokens") ?:
        detail("reasoning_tokens","output_tokens_details","completion_tokens_details"))
        ?.takeIf{output==null || it<=output}
    val total=counter("total","total_tokens","totalTokens") ?:
        if(input!=null && output!=null)input+output else null
    val charge=(get("charge") as? JsonObject)?.takeIf{
        (!it.containsKey("estimated") || it["estimated"]==JsonPrimitive(false)) &&
            (counter("unknown") ?: 0L)==0L
    }
    val amount=charge?.cloudString("amount")?.takeIf{it.matches(Regex("[0-9]{1,12}(?:[.][0-9]{1,8})?"))}
    val currency=charge?.cloudString("currency")?.takeIf{it.matches(Regex("[A-Z]{3}"))}
    return CloudMeter(input,output,total,cached,uncached,reasoning,counter("unknown"),
        counter("rounds"),counter("searches"),if(amount!=null && currency!=null)amount+" "+currency else null)
}

private val toolNames=mapOf("place" to "定位","inside" to "园内走法","photos" to "图像",
    "facts" to "时效与公告","route" to "路网","validate" to "行程检查","notes" to "笔记",
    "arrival" to "出入口","weather" to "天气","rail" to "列车","flight" to "航班状态",
    "air_options" to "航班选择","air_fares" to "机票价格","notice" to "公告","read_note" to "笔记详情")
private val modelTag=Regex("""[A-Za-z0-9][a-zA-Z0-9_.-]{0,68}""")
private val effort=mapOf("low" to "低","medium" to "中","high" to "高","xhigh" to "很高","max" to "最高")
private val stages=mapOf("compose" to "攻略创作","repair" to "修订","extract" to "提取",
    "search" to "检索","plan" to "排程","draft" to "草拟","verify" to "核验")

private fun JsonObject.modelLabel()=cloudString("model")?.takeIf(modelTag::matches)
    ?.takeUnless{forbiddenCredential.containsMatchIn(it)}

private fun JsonObject.prettyCount(label:String,name:String):String?=counter(name)?.let{label+" "+it}
private fun JsonObject.prettyTime():String?=cloudDouble("elapsed")?.takeIf{it in 0.0..604800.0}?.let{
    if(it<60)String.format(Locale.ROOT,"%.1f 秒",it)
    else (it.toLong()/60).toString()+" 分 "+it.toLong()%60+" 秒"
}

@Composable internal fun CloudStatistics(job:CloudJob,result:CloudResult){
    val usage=result.usage
    val meter=result.brief.meter
    val calls=remember(usage){usage?.cloudList("calls").orEmpty().filterIsInstance<JsonObject>()}
    val actual=remember(calls){calls.filter{it.cloudBool("sent")!=false}.mapNotNull{it.modelLabel()}.distinct()}
    var details by rememberSaveable(job.resultKey){mutableStateOf(false)}
    Caption(listOfNotNull(
        if(job.legacy)"早期版本" else cloudModels[job.model],
        if(!job.legacy)"版本与摘要已核对" else null
    ).joinToString("  ·  "))
    if(usage==null || meter==null){
        Caption("未收到用量明细，实际费用以服务商账单为准。")
        return
    }
    Menu("任务用量",meter.summary()){details=!details}
    if(!details)return
    if(job.version>1)Caption("模型统计累计至这版成稿，包含先前修改的请求。")
    if(actual.isNotEmpty())Caption("本次模型 · "+actual.joinToString("、"))
    val counts=listOfNotNull(
        meter.input?.let{"输入 "+it},meter.output?.let{"输出 "+it},
        meter.cached?.let{"其中缓存输入 "+it},meter.reasoning?.let{"推理输出 "+it}
    )
    if(counts.isNotEmpty())Caption(counts.joinToString(" · "))
    if(meter.uncached!=null)Caption("未缓存输入 "+meter.uncached)
    else if(meter.input!=null)Caption("完整缓存用量未返回")
    val tools=usage["tools"] as? JsonObject
    val breakdown=listOfNotNull(meter.searches?.let{"联网检索 "+it})+
        toolNames.mapNotNull{(key,label)->tools?.prettyCount(label,key)}
    if(breakdown.isNotEmpty())Caption(breakdown.joinToString(" · "))
    Caption(meter.charge?.let{"服务返回费用 "+it} ?: "服务未提供结算金额，实际费用请以账单为准。")
    val queries=remember(usage){usage.aiDispatchReceipt()}
    if(queries.isNotEmpty()){
        var inspect by rememberSaveable(job.resultKey){mutableStateOf(false)}
        val summary=buildList {
            val callsMade=queries.sumOf{it.attempts}
            val reuse=queries.sumOf{it.reused+it.joined}
            val skipped=queries.sumOf{it.withheld}
            if(callsMade>0)add("发起 "+callsMade+" 次")
            if(reuse>0)add("复用 "+reuse+" 次")
            if(skipped>0)add("未发起 "+skipped+" 次")
        }.joinToString(" · ").ifBlank{"内部处理"}
        Menu("旅行资料查询",if(job.version>1)"本版 · "+summary else summary){inspect=!inspect}
        if(inspect){
            queries.forEach{row->
                Column(Modifier.fillMaxWidth().padding(vertical=7.dp)){
                    Text(row.label,color=coal,fontSize=14.sp,lineHeight=21.sp)
                    Caption(row.summary)
                }
            }
            Caption("按这版规划的云端记录估算。超时的请求可能计费，工具操作显示上限。服务商余额、其他渠道用量及实际扣费未知。")
            Gap(12)
        }
    }
    if(calls.isNotEmpty()){
        Gap(10)
        Head("各轮调用",16)
        var visible by rememberSaveable(job.resultKey){mutableIntStateOf(12)}
        calls.take(visible).forEachIndexed{i,call->
            val model=call.modelLabel() ?: "模型未标注"
            val strength=effort[call.cloudString("effort")]?.let{"推理"+it}
            val phase=stages[call.cloudString("stage")]
            val cost=call.cloudMeter()
            Column(Modifier.fillMaxWidth().padding(vertical=7.dp)){
                Text(listOfNotNull((i+1).toString()+"  "+model,strength,phase).joinToString(" · "),
                    color=Ink,fontSize=14.sp,lineHeight=21.sp)
                Caption(listOfNotNull(if(call.cloudBool("sent")==false)"未发起" else cost.summary(),
                    call.prettyTime(),call.prettyCount("输入","input"),call.prettyCount("缓存","cached"),
                    call.prettyCount("输出","output"),call.prettyCount("推理","reasoning")).joinToString(" · "))
            }
        }
        if(calls.size>visible)Action("再显示 "+minOf(12,calls.size-visible)+" 轮"){visible+=12}
        else if(visible>12)Action("收起调用记录"){visible=12}
    }
}
