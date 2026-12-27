package com.example.tripexecutor.provider

/** Cache hits and coalesced requests return the original meter. They are not
 * additional input, output, search or reasoning charged to this task. */
internal data class TaskCost(
    val requests:Int,val hits:Int,val coalesced:Int,val retries:Int,val interrupted:Int,
    val failed:Int,val knownTotal:Long,val missingTotal:Int,
    val input:Long?,val cached:Long?,val uncached:Long?,val output:Long?,val reasoning:Long?,
    val bytes:Long,val partial:Boolean,val unsent:Int,
    val visualParts:Int=0,val refreshed:Int=0,val compactedBytes:Long=0
)

private val interruptedStates=setOf("cancelled","pending","interrupted","timeout-response","stream",
    "incomplete-response","no-response","write")
internal fun List<Receipt>.cost():TaskCost {
    val billed=filterNot{it.submitted==false || it.cache=="HIT" || it.cache=="COALESCED"}
    fun sum(field:(Meter)->Int?):Long? {
        val values=billed.mapNotNull{field(it.meter)}
        if(billed.isEmpty())return 0L
        if(values.size!=billed.size)return null
        return values.sumOf{it.toLong()}
    }
    val incomplete=billed.count{it.status!="ok"}
    return TaskCost(
        size,count{it.cache=="HIT"},count{it.cache=="COALESCED"},count{it.retry>0},
        billed.count{it.status in interruptedStates},
        incomplete,billed.sumOf{it.meter.total?.toLong() ?: 0L},billed.count{it.meter.total==null},
        sum{it.input},sum{it.cached},sum{m->if(m.cached==null || m.input==null || m.cached>m.input)null else m.input-m.cached},
        sum{it.output},sum{it.reasoning},sumOf{it.bytes.toLong()},
        (incomplete!=0 || any{it.submitted==false}) && any{it.status=="ok"},count{it.submitted==false},
        filter{it.submitted==true}.sumOf{it.visualParts},count{it.submitted==true && it.refresh},
        filter{it.submitted==true}.sumOf{it.compactedBytes.toLong()}
    )
}

internal fun List<Receipt>.breakdown():List<String> {
    fun Long?.show()=this?.toString() ?: "未知"
    return groupBy{r->when{
        r.endpoint=="responses"->"联网研究"
        r.endpoint=="images/generations"->"创作"
        r.stage=="补充"->"分时建议"
        r.stage=="分时纠错"->"分时纠错"
        r.stage==EDITOR_STAGE->EDITOR_STAGE
        r.stage=="识图"->"识图"
        else->"对话"
    }}.map{(label,rows)->
        val c=rows.cost()
        // Keep partial sums separate from complete totals. A single socket
        // failure must not hide the measured cost of the other searches.
        val measured=rows.filter{it.meter.total!=null && it.submitted!=false &&
            it.cache!="HIT" && it.cache!="COALESCED"}
        val m=if(c.missingTotal>0 && measured.isNotEmpty())measured.cost() else c
        val known=if(c.missingTotal>0)"${c.missingTotal} 次用量未知，以下为已知部分。" else ""
        val cancelled=rows.count{it.status=="cancelled" && it.submitted!=false &&
            it.cache!="HIT" && it.cache!="COALESCED"}
        "$label · ${c.requests} 次，${known}输入 ${m.input.show()}（未缓存 ${m.uncached.show()}，缓存 ${m.cached.show()}），输出 ${m.output.show()}（含推理 ${m.reasoning.show()}）\n"+
            "请求 ${c.bytes} 字节，未发出 ${c.unsent}，重试 ${c.retries}，中止 $cancelled，中断或结果未知 ${c.interrupted-cancelled}，命中 ${c.hits}，合并 ${c.coalesced}"+
            (if(c.visualParts>0)"，随请求附图 ${c.visualParts} 段" else "")+
            (if(c.compactedBytes>0)"，归并旧工具记录减少 ${c.compactedBytes} 字节" else "")+
            (if(c.refreshed>0)"，强制刷新 ${c.refreshed} 次" else "")+
            if(c.partial)"，部分成功" else ""
    }
}
