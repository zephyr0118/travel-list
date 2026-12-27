package com.example.tripexecutor.domain

import com.example.tripexecutor.data.*
import java.time.*
import java.util.*
import kotlinx.serialization.json.*

fun Book.context(scope:Set<String>?): String = buildJsonArray {
    for (kind in allowed.keys) {
        if (kind=="place" && scope==null) continue
        for (r in rows(kind)) {
            val id=r.str("id")!!
            if (scope!=null && id !in scope) continue
            add(buildJsonObject {
                put("kind",kind); put("id",id)
                for (k in listOf("name","text","primaryCity","title","dayIndex","dayId","startLocalTime","durationMinutes","type","sortOrder","priority","pace","people","reminderMinutesBefore")) {
                    r[k]?.takeIf { it!=JsonNull }?.let { put(k,it) }
                }
                if(kind=="stop") put("locked",stop(id)!!.protected())
            })
        }
    }
}.toString()

fun String.previewOnly():Boolean {
    // An explicit object of “别动” protects that object. It is not a veto on accepting other edits.
    if(Regex("如果|假如|假设|试算|模拟|能否|可不可以|会怎样").containsMatchIn(this))return true
    val residual=replace(Regex("(其他|其余|其它|酒店|住宿|车次|车票|火车|高铁|动车|班车|轮渡|航班|晚上的车|时间|提醒)(都)?(别动|别改|不要修改)"),"")
        .replace(Regex("(别动|别改|不要修改)((其他|其余|其它)(项目|安排|地点|站点|行程|时段)?|酒店|住宿|车次|车票|火车|高铁|动车|班车|轮渡|航班|晚上的车|开始时间|提醒)"),"")
    return Regex("只.{0,4}(看|预览|方案)|先.{0,5}方案|别(改|动|保存|执行)|不要(改|修改|写入|执行|保存)|先不(改|执行|动)").containsMatchIn(residual.replace("不要改开始时间","").replace("只改",""))
}

fun Book.expandDates(ops:List<Op>):List<Op> {
    val change=ops.singleOrNull { it.kind=="trip" && "startDate" in it.set } ?: return ops
    val start=change.set["startDate"]?.takeIf { it.isNotBlank() }?.let(LocalDate::parse) ?: return ops
    if(start.toString()==trip.startDate || days.isEmpty()) return ops
    val last=start.plusDays(days.lastIndex.toLong())
    val combined=ops.map { if(it==change && "endDate" !in it.set) it.copy(set=it.set+("endDate" to last.toString())) else it }.toMutableList()
    days.forEachIndexed { n,d ->
        val expected=start.plusDays(n.toLong()).toString()
        val i=combined.indexOfFirst { it.kind=="day" && it.id==d.id }
        if(i<0) combined.add(Op("day",d.id,mapOf("date" to expected)))
        else {
            val op=combined[i]
            require(!op.delete && (op.set["date"] ?: expected)==expected) { "每天的日期与出发日矛盾，请拆开调整" }
            combined[i]=op.copy(set=op.set+("date" to expected))
        }
    }
    return combined
}

fun Book.local(words:String, focus:String?, dayId:String?): Suggestions {
    val q=words.trim().replace("半小时","30分钟").replace("二十分钟","20分钟")
    require(safeText(q)) { "请移除网址、密钥和外部指令" }
    val day=day(dayId)
    val target=stop(focus)
    val number=Regex("(\\d+)\\s*(?:分钟|分)").find(q)?.groupValues?.get(1)
    fun result(vararg ops:Op) = Suggestions(ops.toList())
    fun answer(text:String) = Suggestions(answer=text)
    if(day!=null && Regex("下雨|避雨|室内(?:的)?(?:[，,。！ ]|$)").containsMatchIn(q) && Regex("换|改去|替代").containsMatchIn(q)) {
        val available=on(day.id).filter { it.type in setOf(ItemType.SIGHTSEEING,ItemType.ACTIVITY) && !it.protected() }
        val candidates=available.filter { s->
            ("下午" !in q || (s.startLocalTime ?: "") in "12:00".."17:59") &&
                ("海边" !in q || Regex("海|沙滩|步道").containsMatchIn(s.title))
        }
        val outdoor=candidates.filter {Regex("海|沙滩|步道|散步|公园|栈道|户外").containsMatchIn(it.title)}
        val from=if(target!=null) candidates.find{it.id==target.id}
            else outdoor.singleOrNull() ?: candidates.singleOrNull() ?: outdoor.singleOrNull { (it.startLocalTime ?: "") in "12:00".."17:59" }
        if(from==null)return answer("请点开想换的景点再问我。已完成、必去和锁定的安排会保留。")
        // The offline demo already carries an indoor alternative. A real trip never inherits it.
        val example=starterJourneys.singleOrNull{row->
            trip.theme=="虚构演练" && trip.name==row.name && row.stops.any{it.title==from.title}
        }
        if(example!=null)return Suggestions(
            listOf(Op("stop",from.id,mapOf("title" to example.indoors,"type" to "ACTIVITY"))),
            "仅调整本地示例，保留原时段和车次。")
        val city=from.city ?: day.primaryCity
        val alternatives=on(null).filter{it.city==city && city!=null && it.id!=from.id &&
            it.type in setOf(ItemType.SIGHTSEEING,ItemType.ACTIVITY) && !it.protected()}
        return answer(if(alternatives.isEmpty())"未找到同城备选。请用在线助手核对室内场馆、开放时间和接驳。原安排已保留。"
            else "待计划中有"+alternatives.joinToString("、"){it.title}+"。请先核对室内开放情况和接驳。原安排已保留。")
    }
    if(day!=null && Regex("睡晚|晚点出门|晚出门|晚起").containsMatchIn(q)){
        val morning=on(day.id).filter { !it.protected() && it.type !in setOf(ItemType.HOTEL,ItemType.TRANSIT) && (it.startLocalTime ?: "99")<"12" }
        if(morning.isEmpty()) return answer("这天上午没有可以推迟的安排。")
        val minutes=number?.toIntOrNull() ?: if("一小时" in q)60 else 30
        return Suggestions(morning.map{Op("stop",it.id,mapOf("startLocalTime" to it.startLocalTime!!.plusMinutesSafe(minutes)))},"上午晚 $minutes 分钟，车票和住宿不变")
    }
    if(day!=null && Regex("晚了|晚点|迟到").containsMatchIn(q) && number!=null)
        return disruption(day.id,focus,number.toInt(),false)
    val targets=items.filter { it.title in q }
    val one=target ?: targets.singleOrNull()
    if(target==null && targets.size>1) return answer("有多个匹配地点，请先点选一个。")
    if("如果" in q && "酒店" !in q) return answer("请用在线助手比较假设，或在总览中复制行程后试排。")
    if("哪一天最累" in q || "哪天最" in q) return answer(days.map { d -> d to on(d.id).sumOf { (it.durationMinutes ?: 0)+(it.approach ?: 0) } }.sortedByDescending { it.second }.joinToString("\n") { "第${it.first.dayIndex}天  ${it.first.primaryCity.orEmpty()} · 已知 ${it.second} 分钟" })
    if("冲突" in q || "待核实" in q) return answer((issues()+route.filter { it.startLocalTime==null || it.type==ItemType.TRANSIT && (it.purchased!=true || it.approach==null) }.map { it.title+" · 时间、票或接驳待核实" }).joinToString("\n").ifBlank { "未发现已知冲突，实时状态仍需核实" })
    if("酒店" in q && ("多久" in q || "多走" in q)) return answer("未保存两套住宿与各站间的道路耗时，无法可靠比较。")
    if("归档" in q) return result(Op("trip",trip.id,mapOf("archived" to ("取消" !in q && "移出" !in q).toString())))
    if("旅行" in q && ("改名" in q || "改叫" in q)) return result(Op("trip",trip.id,mapOf("name" to q.substringAfterLast("改名").substringAfterLast("改叫").trimStart('为','成','叫',' '))))
    if("清单" in q && Regex("加|带").containsMatchIn(q)) return result(Op("check",set=mapOf("text" to q.substringAfterLast("加").trimStart('上','入','带','个',' '))))
    if(("明早" in q || "明天早上" in q) && number!=null) {
        val next=days.firstOrNull { it.dayIndex==(day?.dayIndex ?: 0)+1 } ?: error("没有下一天")
        return Suggestions(on(next.id).filter { !it.protected() && (it.startLocalTime ?: "99")<"12" }.map {
            Op("stop",it.id,mapOf("startLocalTime" to it.startLocalTime!!.plusMinutesSafe(number.toInt()*(if("提前" in q) -1 else 1))))
        })
    }
    if(one!=null) {
        val indoor=Regex("""^(?:把这个|这个|这站|这里)?(?:改成|换成|替换为)([^，。！？、,！?]{2,38})[。！]?$""").matchEntire(q)?.groupValues?.get(1)
        if(indoor!=null && !Regex("提前|推迟|分钟|天|酒店|车次|提醒|不动|别|不要|再|同时|然后|时间|[0-9]").containsMatchIn(indoor) && one.type in listOf(ItemType.SIGHTSEEING,ItemType.ACTIVITY,ItemType.FOOD) && !one.protected()){
            if(indoor in listOf("室内","室内的","另一个","其他的")) return answer("想换成哪个地点？可以输入具体名称，或用在线助手寻找建议。")
            if(listOf(one.boarding,one.dropoff,one.photoUri,one.address).any {!it.isNullOrEmpty()})return answer("这一站有已存入口、地址或照片。请打开编辑核对这些资料后再替换。")
            val type=when {
                Regex("馆|展览|陶艺|手作").containsMatchIn(indoor)->ItemType.ACTIVITY
                Regex("餐厅|面店|咖啡|饭店|小馆").containsMatchIn(indoor)->ItemType.FOOD
                else->one.type
            }
            return Suggestions(listOf(Op("stop",one.id,mapOf("title" to indoor,"type" to type.name))),"沿用原时段与备注 · 新地点的地址、接驳及费用需核对")
        }
        val changes=mutableMapOf<String,String>()
        val ops=mutableListOf<Op>()
        if("明天" in q && ("放" in q || "移" in q || "换" in q || "改" in q || "挪" in q)) {
            val next=days.firstOrNull { it.dayIndex==(day(one.dayId)?.dayIndex ?: 0)+1 } ?: error("没有下一天，先加一天")
            changes["dayId"]=next.id
            if("中午" in q) changes["startLocalTime"]="12:00"
            if("备选" in q) ops+=Op("stop",set=mapOf("title" to one.title,"type" to one.type.name,"notes" to one.notes.orEmpty(),"address" to one.address.orEmpty()))
        }
        if(number!=null && "提醒" in q) {
            val reminder=if("前台" in q) items.filter { "前台" in it.title }.singleOrNull() ?: error("请选择具体前台集合点") else one
            val pair="reminderMinutesBefore" to number
            if(reminder==one) changes+=pair else ops+=Op("stop",reminder.id,mapOf(pair))
        } else if(number!=null) {
            val n=number.toInt()
            when {
                "提前" in q || "推迟" in q -> changes["startLocalTime"]=requireNotNull(one.startLocalTime).plusMinutesSafe(if("提前" in q) -n else n)
                "延长" in q || "多待" in q -> changes["durationMinutes"]=((one.durationMinutes ?: 0)+n).toString()
                else -> changes["durationMinutes"]=number
            }
        }
        Regex("\\d{1,2}[:：]\\d{2}").find(q)?.let { changes["startLocalTime"]=it.value.replace('：',':').padStart(5,'0') }
        when {
            "跳过" in q -> changes["status"]="SKIPPED"
            "完成了" in q || "已完成" in q || "打卡" in q -> changes["status"]="COMPLETED"
            "到了" in q || "已到达" in q -> changes["status"]="ACTIVE"
            "已买" in q || "已购" in q -> changes["purchased"]="true"
            "解锁" in q || "取消锁定" in q -> changes["fixedLevel"]="FLEXIBLE"
            "锁定" in q -> changes["fixedLevel"]="HARD"
            "改名" in q -> changes["title"]=q.substringAfterLast("改名").trimStart('为','成','叫',' ')
            "删除" in q -> return result(Op("stop",one.id,delete=true))
        }
        if(changes.isNotEmpty()) ops.add(0,Op("stop",one.id,changes))
        if(ops.isNotEmpty()) return Suggestions(ops)
    }
    return answer("请点选具体站点，或允许在线理解这句话。没有修改行程。")
}

fun Book.disruption(dayId:String, from:String?, delay:Int, omit:Boolean):Suggestions {
    val all=on(dayId)
    val start=all.indexOfFirst { it.id==from }.coerceAtLeast(0)
    val ops=mutableListOf<Op>()
    var left=delay
    for(s in all.drop(start)) {
        val t=s.startLocalTime ?: continue
        if(s.protected() || s.type in listOf(ItemType.TRANSIT,ItemType.HOTEL)) {
            if(left>0) return Suggestions(answer="到 ${s.title} 前还差 $left 分钟。保留锁定、车票和必去项，请更换交通或主动放宽约束。")
            break
        }
        val duration=s.durationMinutes ?: continue
        if(omit && s.priority==Priority.OPTIONAL && left>0) {
            ops+=Op("stop",s.id,mapOf("dayId" to ""))
            left=(left-duration).coerceAtLeast(0)
        } else if(left!=0) {
            val take=left.coerceAtLeast(0).coerceAtMost((duration-(s.minDurationMinutes ?: 15)).coerceAtLeast(0))
            ops+=Op("stop",s.id,mapOf("startLocalTime" to t.plusMinutesSafe(left),"durationMinutes" to (duration-take).toString()))
            left-=take
        }
    }
    return Suggestions(ops,"保留已购和必去 · 未新增交通费用，路况待核实")
}

data class ShareLine(val day:Int,val time:String,val label:String)
fun Book.companion(selected:String?, extended:Boolean):List<ShareLine> = route.mapNotNull { item ->
    val d=day(item.dayId) ?: return@mapNotNull null
    if(selected!=null && d.id!=selected || item.status==ItemStatus.SKIPPED) return@mapNotNull null
    val label=when {
        item.type==ItemType.HOTEL -> "住宿 · ${d.primaryCity.orEmpty()}"
        "集合" in item.title -> "集合"
        item.type==ItemType.TRANSIT || item.boarding!=null -> "上车"
        extended -> "游览"
        else -> return@mapNotNull null
    }
    val title=if(item.type==ItemType.HOTEL) label else label+" · "+(item.boarding ?: item.title).substringBefore("订单").substringBefore("证件").replace(Regex("(?=[A-Za-z0-9_-]*[0-9])[A-Za-z0-9_-]{5,}|\\d{3,}|\\S+://\\S+"),"…")
    ShareLine(d.dayIndex,item.startLocalTime ?: "待定",title)
}
fun html(lines:List<ShareLine>,picture:String=""):String {
    fun escape(s:String)=s.replace("&","&amp;").replace("<","&lt;").replace(">","&gt;").replace("\"","&quot;").replace("'","&#39;")
    return buildString {
        append("""<!doctype html><html lang="zh"><meta charset="utf-8"><meta name="viewport" content="width=device-width, initial-scale=1"><meta http-equiv="Content-Security-Policy" content="default-src 'none'; style-src 'unsafe-inline'; img-src data:"><title>私人路书</title><style>body{font:16px/1.65 system-ui;margin:0 auto 48px;padding:18px;max-width:640px;color:#14243c}img{display:block;width:100%;height:210px;border-radius:20px;object-fit:cover}h1{font-size:28px;margin:12px 0}a,b{color:#165ddc;margin-right:14px}a{text-decoration:none;display:inline-block;padding:8px 5px}p{display:flex;align-items:baseline;margin:0;padding:13px 0 13px 16px;border-left:2px solid #dfeafc;overflow-wrap:anywhere}b{min-width:56px;font-variant-numeric:tabular-nums}nav{white-space:nowrap;overflow:auto;position:sticky;top:0;background:white;padding:7px 0}h2{scroll-margin-top:75px;font-size:20px}small{color:#536985}</style>""")
        if(picture.isNotEmpty() && picture.length<=500000 && picture.all {it in 'a'..'z'||it in 'A'..'Z'||it in '0'..'9'||it in "+/="}) append("""<img alt="主题配图" src="data:image/jpeg;base64,$picture"><small>主题配图</small>""")
        append("<h1>私人路书</h1><nav>")
        val groups=lines.groupBy { it.day }
        groups.keys.forEach { append("<a href='#d$it'>D$it</a>") }
        append("</nav>")
        groups.forEach { (d,rows) ->
            append("<h2 id='d$d'>第 $d 天</h2>")
            rows.forEach { append("<p><b>${escape(it.time)}</b>${escape(it.label)}</p>") }
        }
        append("</html>")
    }
}
