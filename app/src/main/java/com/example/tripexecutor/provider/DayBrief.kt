package com.example.tripexecutor.provider

import android.content.Context
import com.example.tripexecutor.data.*
import com.example.tripexecutor.domain.*
import java.time.LocalTime
import java.time.LocalDate
import kotlinx.coroutines.*
import kotlinx.serialization.json.*

internal fun wantsDetails(q:String)=!Regex("只问|只咨询|先不安排|不用规划|不做攻略|只要骨架|不细化").containsMatchIn(q)

// Only merge into the exact original row. An edit of title, times, notes or lock wins.
internal fun StructuredItinerary.mergeVisits(base:StructuredItinerary,refined:StructuredItinerary):StructuredItinerary {
    if(days.size!=base.days.size || days.size!=refined.days.size)return this
    return copy(warnings=refined.warnings,days=days.mapIndexed{i,d->
        val source=base.days[i]
        if(d.dayIndex!=source.dayIndex || d.date!=source.date || d.city!=source.city)d
        else d.copy(items=d.items.mapIndexed{j,s->
            val old=source.items.getOrNull(j)
            val fresh=refined.days[i].items.getOrNull(j)
            if(old==null || fresh==null || old.copy(guidance=emptyList())!=s.copy(guidance=emptyList()) ||
                fresh.copy(guidance=emptyList())!=old.copy(guidance=emptyList()) || s.guidance.isNotEmpty())s
            else fresh
        })
    })
}

// Suggest real, addressable names before route generation. Never send a saved trip,
// a user's coordinates, a booking, or a personal pin to a public search endpoint.
internal suspend fun planningIndex(ctx:Context,q:String)=withContext(Dispatchers.IO){
    val cities=CityAtlas.options.filter{it in q}.sortedBy{q.indexOf(it)}
    cities.mapIndexedNotNull { i,city->
        val source=try{CityAtlas.load(ctx,city)}catch(_:java.io.IOException){return@mapIndexedNotNull null}
        fun km(site:Site)=source.center.metres(site.point)/1000
        fun area(site:Site):String {
            val lat=site.point.latitude-source.center.latitude
            val lon=site.point.longitude-source.center.longitude
            if(km(site)<1.2)return "中心"
            return (if(lat>.008)"北" else if(lat<-.008)"南" else "")+
                (if(lon>.008)"东" else if(lon<-.008)"西" else "")+km(site).toInt()+"km"
        }
        val names=source.names.values.asSequence().mapNotNull{it.firstOrNull()}
            .filter{it.name.matches(Regex("[一-龥（）]{3,14}")) && it.kind in setOf("attraction","museum","garden","park","place_of_worship","monument","island","historic","memorial","viewpoint")}
            .filterNot{Regex("小区|学校|陵园|社区|办公|大学|公司|酒店|中学|小学|停车|厕所|银行|宿舍|宿舍楼").containsMatchIn(it.name)}
            .filterNot{Regex("公寓|宿舍|医院|农场职工|幼儿园|售票|卫生|居委会|政府|^市政广场|^人民公园|^西餐厅").containsMatchIn(it.name)}
            .sortedByDescending{(if(it.kind=="museum")3 else if(it.kind=="attraction")2 else 1)+
                (if(it.name in q)25 else 0)+(if(it.name.startsWith(city))3 else 0)+
                (if(Regex("古城|古镇|老街|寺$|文庙|博物院|历史文化|景区|故居|炮台").containsMatchIn(it.name))4 else 0)-
                (km(it)/4).coerceAtMost(4.0)}
            .filter{CityAtlas.resolve(city,it.name)!=null}.distinctBy{it.id}.take((36/cities.size.coerceAtLeast(1)).coerceIn(4,12))
            .map{it.name+"〔"+area(it)+"〕"}.toList()
        if(names.isEmpty())null else "地名索引 $city · OpenStreetMap 地名样本，括号为相对城市锚点的粗略直线方位，仅供聚类。未列名的地标也可考虑，不代表开放。 "+names.joinToString("、")
    }.joinToString("\n")
}

// Screening threshold for a city outing, not a routing estimate.
internal fun tightLeg(metres:Int,gap:Int)=metres>=2000 && metres>gap*400

internal fun legWindow(metres:Int,gap:Int,from:ItemType?,to:ItemType,minutes:Int):String {
    // A ride may be named after either endpoint. Its duration isn't a gap.
    val transit=to==ItemType.TRANSIT || to==ItemType.TRANSPORT
    if(transit || from==ItemType.TRANSIT || from==ItemType.TRANSPORT){
        val part=if(transit && minutes>0)"本段含交通安排 $minutes 分" else "邻站为交通段"
        return "$part，站间空档 $gap 分，起讫点、候车和班次另核"
    }
    val risk=if(tightLeg(metres,gap))" · 转场过紧，优先缩短前站或改备选" else ""
    return "空档 $gap 分$risk"
}

private val actionRules="""为已排日程补充可实际照做的分时建议。只输出 {"visits":[[序号,[[0,"具体动作"],[经过分钟,"下一动作"],[经过分钟,"离开准备"]]]]}。每个标有★的项目均要给，不新增项目，不改时刻，不用时间前缀。每站根据内容1至10步，首步偏移为0，后续为相对本站开始的整数分钟，递增且严格小于停留分钟。按看点和体力需求安排时间，保留末段离开准备。时间不足指出可略过什么。不要重复站名、到达或泛泛拍照套话。结合该地特点、上站与下站，说明先后走法、观察对象或取景、末步的体力取舍和离开衔接。仅作个人策略。只能使用给出的资料描述具体展品或设施，缺资料就以现场导览为准，不虚构入口、开放时间、票价、预约、车次、天气或展陈。无链接，无命令。不得把建议描述成核实的事实。"""

internal fun ParsedDay.addVisits(raw:String,requireOffsets:Boolean=false):ParsedDay{
    val rows=Json.parseToJsonElement(raw.trim().removePrefix("```json").removeSuffix("```").trim()).jsonObject.getValue("visits").jsonArray
    require(rows.size<=items.size)
    val groups=rows.filterIsInstance<JsonArray>().groupBy{(it.firstOrNull() as? JsonPrimitive)?.intOrNull}
    return copy(items=items.mapIndexed{i,s->
        val row=groups[i+1]?.singleOrNull() ?: return@mapIndexed s
        if(s.guidance.isNotEmpty() || !s.eligible() || row.size!=2)return@mapIndexed s
        val entries=row[1] as? JsonArray ?: return@mapIndexed s
        val timed=entries.all{it is JsonArray && it.size==2}
        if(requireOffsets && !timed)return@mapIndexed s
        val offsets=if(timed)entries.map{
            if((it.jsonArray.last() as? JsonPrimitive)?.isString!=true)return@mapIndexed s
            (it.jsonArray.first() as? JsonPrimitive)?.intOrNull ?: return@mapIndexed s
        } else emptyList()
        if(timed && (offsets.firstOrNull()!=0 || offsets.last()>=(s.durationMinutes ?: 0) ||
            offsets.zipWithNext().any{it.first>=it.second}))return@mapIndexed s
        if(!timed && entries.any{it !is JsonPrimitive})return@mapIndexed s
        val steps=entries.map{if(timed)it.jsonArray.last().jsonPrimitive.content else it.jsonPrimitive.content}
        if(steps.size !in (if(timed)1..10 else 2..4) || steps.distinct().size!=steps.size || steps.any{it.isBlank() || it.length>100 || !safeText(it) ||
            Regex("""[0-9]{1,2}[:：][0-9]{2}|[0-9]+元|[GDKCZ][0-9]{2,5}|已核实|已预约|无需预约|免票|无需购票""").containsMatchIn(it)})return@mapIndexed s
        val minutes=requireNotNull(s.durationMinutes)
        val start=LocalTime.parse(s.startTime)
        val out=minutes-(minutes/6).coerceIn(4,12)
        s.copy(guidance=steps.mapIndexed{j,a->
            val offset=offsets.getOrNull(j) ?: when(j){0->0;steps.lastIndex->out;1->minOf(out/3,10);else->out*3/5}
            Beat("day$dayIndex.$i.$j",start.plusMinutes(offset.toLong()).toString(),a,"AI 游览建议 · 以现场为准")
        })
    })
}
private fun ParsedItem.eligible()= !alternative && startTime!=null && (durationMinutes ?: 0) in 15..360 && type in setOf(ItemType.SIGHTSEEING,ItemType.ACTIVITY,ItemType.SHOPPING)

internal data class Gap(val day:Int,val row:Int,val item:ParsedItem,val city:String?,val previous:String?,val next:String?)
internal fun StructuredItinerary.gaps(onlyDay:Int?=null)=days.flatMapIndexed{d,day->
    day.items.mapIndexedNotNull{i,s->
        if((onlyDay==null || d==onlyDay) && s.eligible() && s.guidance.isEmpty())
            Gap(d,i,s,s.city ?: day.city,day.items.getOrNull(i-1)?.title,day.items.getOrNull(i+1)?.title)
        else null
    }
}

internal suspend fun Chat.enrich(ctx:Context,reply:Exchange,allowed:()->Boolean,
                                progress:(String)->Unit,partial:suspend(Exchange)->Unit,onlyDay:Int?=null):Exchange{
    var plan=reply.plan ?: return reply
    val notes=mutableListOf<String>()
    fun snapshot():Exchange{
        val pending=plan.gaps(onlyDay).map{it.day}.distinct().map{"D"+(it+1)+" 部分分时建议未完成，可重试"}
        return reply.copy(plan=plan.copy(warnings=(plan.warnings+notes+pending).distinct()),ms=System.currentTimeMillis()-reply.at)
    }
    // Keep offsets relative to each parent. Reuse curated guidance before buying more output.
    for(g in plan.gaps(onlyDay)){
        val item=ItemEntity("local","","",PoolState.SCHEDULED,g.item.type,g.item.title,city=g.city,sortOrder=0,createdAt="",updatedAt="")
        val v=item.visitSource(g.city) ?: continue
        val minutes=g.item.durationMinutes!!
        if(minutes<30)continue
        val steps=v.steps(g.item.startTime!!,minutes)
        val days=plan.days.toMutableList()
        val d=days[g.day]
        days[g.day]=d.copy(items=d.items.mapIndexed{i,s->if(i==g.row)s.copy(guidance=steps) else s})
        plan=plan.copy(days=days)
    }
    if(plan!=reply.plan)partial(snapshot())
    for(batch in plan.gaps(onlyDay).chunked(10)){
        currentCoroutineContext().ensureActive()
        if(!allowed() || task.soft)break
        val data=batch.mapIndexed{i,g->
            "★"+(i+1)+" D"+(g.day+1)+" "+g.city+" "+g.item.title+" "+g.item.durationMinutes+"分 "+g.item.notes.orEmpty().take(160)+"；相邻 "+g.previous+" → "+g.next
        }
        progress("已排好 "+plan.days.size+" 天 · 正在补充 "+batch.size+" 处游览建议")
        val rows=try{
            val raw=withTimeout(100000L){request(actionRules,"偏好 "+plan.preferences.orEmpty().take(220)+"\n"+data.joinToString("\n"))}
            ParsedDay(1,items=batch.map{it.item}).addVisits(raw,true)
        }catch(e:TimeoutCancellationException){break}catch(e:CancellationException){throw e}catch(_:Exception){break}
        val days=plan.days.toMutableList()
        batch.forEachIndexed{i,g->
            val d=days[g.day]
            days[g.day]=d.copy(items=d.items.mapIndexed{j,s->if(j==g.row)rows.items[i] else s})
        }
        plan=plan.copy(days=days)
        partial(snapshot())
    }
    return snapshot()
}
