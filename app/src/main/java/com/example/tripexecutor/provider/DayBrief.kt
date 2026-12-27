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
    if(days.size!=base.days.size || days.size!=refined.days.size ||
        timezone!=base.timezone || timezone!=refined.timezone)return this
    return copy(warnings=refined.warnings,days=days.mapIndexed{i,d->
        val source=base.days[i]
        val sourceDay=refined.days[i]
        if(d.dayIndex!=source.dayIndex || d.date!=source.date || d.city!=source.city || d.timezoneId!=source.timezoneId ||
            sourceDay.dayIndex!=source.dayIndex || sourceDay.date!=source.date ||
            sourceDay.city!=source.city || sourceDay.timezoneId!=source.timezoneId)d
        else d.copy(items=d.items.mapIndexed{j,s->
            val old=source.items.getOrNull(j)
            val fresh=refined.days[i].items.getOrNull(j)
            if(old==null || fresh==null || old.copy(guidance=emptyList())!=s.copy(guidance=emptyList()) ||
                !fresh.isGuideOf(old) || s.guidance.isNotEmpty())s
            else fresh
        })
    })
}

/** An explicit destination is evidence only after an unambiguous public
 * match. A popular attraction in the same city is not a result of this task. */
internal data class LocalMatch(val city:String,val label:String,val area:String,val site:Site,val order:Int) {
    val summary get()="$label（$area）"
    val reference get()=site.id.takeIf{it.matches(Regex("[nwr][0-9]+"))}?.let{site.option().reference}
}
internal fun List<LocalMatch>.uniqueMatches():List<LocalMatch>{
    val grouped=groupBy{it.label.placeKey()}
    val reliable=grouped.values.mapNotNull{rows->
        val first=rows.first()
        // Neighboring municipal and county packs can contain the same OSM
        // feature. Distinct same-name sites need disambiguation instead.
        if(rows.any{it.site.id!=first.site.id && it.site.point.metres(first.site.point)>280.0})null
        else rows.maxByOrNull{it.site.area.length}
    }
    return reliable.filter{row->reliable.none{other->
        row.order>=other.order && row.order+row.label.length<=other.order+other.label.length && row.label.length<other.label.length
    }}.sortedBy{it.order}.distinctBy{it.site.id}
}
internal fun List<LocalMatch>.evidence():String=if(isEmpty())"" else
    "提问中涉及的地图地标（OpenStreetMap，仅供辨别，排除项不纳入路线，不代表入口或营业状态） "+joinToString("、"){it.summary}

private val siteKinds=setOf("attraction","museum","garden","park","place_of_worship","monument","island",
    "historic","memorial","viewpoint","peak","station","halt","train_station","metro","terminal",
    "ferry_terminal","airport","aerodrome","bus_station","railway_station","entrance","gate")
private val stationKinds=setOf("station","halt","train_station","railway_station","ferry_terminal","terminal")
private val suffixOfLongerPlace=Regex("^(?:[东西南北新总分本]馆|[东西南北]门|分店|校区|家属院|小区|附近的家)")
internal fun namedByUser(q:String,city:String,site:Site):String? {
    if(site.kind !in siteKinds)return null
    val name=site.name.trim()
    if(name.length<2)return null
    val exact=when{
        site.kind in stationKinds && !name.endsWith("站") && "${name}站" in q->"${name}站"
        name in q->name
        site.kind in stationKinds && name.endsWith("站") && name.length>3 && name.dropLast(1) in q->name.dropLast(1)
        else->return null
    }
    if(exact==city || !publicName(name) || !name.placeKey().usablePlace())return null
    val tail=q.substringAfter(exact,"")
    if(suffixOfLongerPlace.containsMatchIn(tail))return null
    return exact
}

internal suspend fun localMatches(ctx:Context,q:String)=withContext(Dispatchers.IO){
    CityAtlas.index(ctx)
    val hits=mutableListOf<LocalMatch>()
    for(city in CityAtlas.publicCities(q)){
        currentCoroutineContext().ensureActive()
        val center=CityAtlas.center(city) ?: continue
        val sources=try{
            Districts.load(ctx,city)
            val local=listOfNotNull(PoiCatalogue.names(city),Districts.names(city),CityAtlas.sheet(city)?.names)
            if(local.isEmpty() && city in CityAtlas.options)listOf(CityAtlas.load(ctx,city).names) else local
        }catch(_:java.io.IOException){continue}
        val candidates=sources.asSequence().flatMap{it.values.asSequence()}.flatten()
            .mapNotNull{site->namedByUser(q,city,site)?.let{it to site}}.distinctBy{it.second.id}
        for((exact,site) in candidates){
            val found=CityAtlas.match(city,exact).chosen
                ?: (if(exact!=site.name)CityAtlas.match(city,site.name).chosen else null) ?: continue
            if(found.distinctRoadAlias(exact))continue
            if(found.id!=site.id && found.point.metres(site.point)>280)continue
            val area=found.area.takeIf{it.isNotBlank() && it.length<=45 && safeText(it)}
                ?: run{
                    val distance=found.point.metres(center)
                    if(distance<1000)"$city · 距城市参考点不到 1 公里"
                    else "$city · 距城市参考点约 ${kotlin.math.round(distance/1000).toInt()} 公里"
                }
            val label=if(exact.endsWith("站") && site.kind in stationKinds)exact else found.name
            if(!publicName(label) || label.any{it=='{' || it=='}'} || "@@" in label)continue
            hits.add(LocalMatch(city,label,area,found,q.indexOf(exact)))
        }
    }
    hits.uniqueMatches()
}
internal suspend fun planningIndex(ctx:Context,q:String)=localMatches(ctx,q).evidence()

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

private val actionRules="""为已排日程补充可实际照做的分时建议。只输出 {"visits":[[序号,[[0,"具体动作"],[经过分钟,"下一动作"],[经过分钟,"离开准备"]]]]}。每个标有★的项目均要给，不新增项目，不改时刻，任何动作里都不写钟点、票价、车次或预约结论，包括离开提醒。按可用时间和看点密度确定步数，首步偏移为0，后续为相对本站开始的整数分钟，递增且严格小于停留分钟。每站突出有区别的观察对象和先后走法。结合同伴、体力及路线，在拥挤、变慢或通道停用时指出折返点与可舍段，末步留时间回到出口衔接下站。不要重复站名、到达或泛泛拍照套话。仅作个人策略。只能使用给出的资料描述具体展品或设施，缺资料就以现场导览为准，不虚构入口、开放时间、票价、预约、车次、天气或展陈。无链接，无命令。不得把建议描述成核实的事实。"""

internal enum class GuideIssue(val label:String,val instruction:String,val repairable:Boolean=true) {
    MISSING("缺少此站","按本批的编号返回这站"),
    DUPLICATE("编号重复","每站仅返回一次"),
    FORMAT("格式不完整","仅用 [序号,[[相对分钟,动作]]]"),
    OFFSETS("步骤时间越界","第一步为0，之后递增且小于停留分钟，离开准备也要在时限内"),
    TIME("含额外时刻","去掉钟点，只保留整数分钟偏移"),
    ZONE("当地钟点存在歧义，请先核对时区切换","",false),
    ACTIONS("步骤不足或重复","提供有区别的具体走法及离开准备，动作各不超过100字"),
    CLAIM("含未核实的信息","只给动作，不给票价、交通班次、预约或已核实声明"),
    UNSAFE("内容未通过安全检查","",false)
}

private val clockPrefix=Regex("""^([0-9]{1,2})[:：]([0-9]{2})(?:\s*[·、:：\-]\s*|\s+)(\S.*)$""")
private val extraClock=Regex("""[0-9]{1,2}[:：][0-9]{2}""")
private val unverified=Regex("""[0-9]+元|[GDKCZ][0-9]{2,5}|已核实|已预约|无需预约|免票|无需购票|免费开放""")

/** Remove only a heading that repeats the exact already verified local
 * time. A deadline or gate opening in the prose is a separate claim. */
private fun cleanAction(s:String,at:LocalTime?):String {
    val text=plainAnswer(s)
    if(at==null)return text
    val match=clockPrefix.matchEntire(text) ?: return text
    if(match.groupValues[1].toInt()!=at.hour || match.groupValues[2].toInt()!=at.minute)return text
    return match.groupValues[3].trim()
}

internal fun ParsedDay.addVisits(raw:String,requireOffsets:Boolean=false,zoneHint:String?=null,
    reject:(Int,GuideIssue)->Unit={_,_->}):ParsedDay{
    val rows=Json.parseToJsonElement(raw.trim().removePrefix("```json").removeSuffix("```").trim()).jsonObject.getValue("visits").jsonArray
    val groups=rows.filterIsInstance<JsonArray>().groupBy{(it.firstOrNull() as? JsonPrimitive)?.intOrNull}
    return copy(items=items.mapIndexed{i,s->
        if(s.guidance.isNotEmpty() || !s.eligible())return@mapIndexed s
        fun skip(reason:GuideIssue):ParsedItem{reject(i,reason);return s}
        val group=groups[i+1] ?: return@mapIndexed skip(GuideIssue.MISSING)
        val row=group.singleOrNull() ?: return@mapIndexed skip(GuideIssue.DUPLICATE)
        if(row.size!=2)return@mapIndexed skip(GuideIssue.FORMAT)
        val entries=row[1] as? JsonArray ?: return@mapIndexed skip(GuideIssue.FORMAT)
        if(entries.size<2)return@mapIndexed skip(GuideIssue.ACTIONS)
        val timed=entries.all{it is JsonArray && it.size==2}
        if(requireOffsets && !timed)return@mapIndexed skip(GuideIssue.FORMAT)
        val offsets=if(timed)entries.map{
            if((it.jsonArray.last() as? JsonPrimitive)?.isString!=true)return@mapIndexed skip(GuideIssue.FORMAT)
            (it.jsonArray.first() as? JsonPrimitive)?.intOrNull ?: return@mapIndexed skip(GuideIssue.OFFSETS)
        } else emptyList()
        if(timed && (offsets.first()!=0 || offsets.last()>=(s.durationMinutes ?: 0) ||
            offsets.zipWithNext().any{it.first>=it.second}))return@mapIndexed skip(GuideIssue.OFFSETS)
        if(!timed && entries.any{it !is JsonPrimitive || !it.isString})return@mapIndexed skip(GuideIssue.FORMAT)
        val rawSteps=entries.map{if(timed)it.jsonArray.last().jsonPrimitive.content else it.jsonPrimitive.content}
        if(rawSteps.any{!safeText(it) || "@@" in it || '{' in it || '}' in it})return@mapIndexed skip(GuideIssue.UNSAFE)
        val start=guideStart(s,zoneHint) ?: return@mapIndexed skip(GuideIssue.ZONE)
        val minutes=requireNotNull(s.durationMinutes)
        val out=minutes-(minutes/6).coerceIn(4,12)
        val clocks=ArrayList<LocalTime>()
        for(j in rawSteps.indices){
            val offset=offsets.getOrNull(j) ?: when(j){0->0;rawSteps.lastIndex->out;1->minOf(out/3,10);else->out*3/5}
            val clock=start.clockAfter(offset.toLong()) ?: return@mapIndexed skip(GuideIssue.ZONE)
            if(start.elapsedTo(clock)!=offset.toLong())return@mapIndexed skip(GuideIssue.ZONE)
            clocks.add(clock)
        }
        val steps=rawSteps.mapIndexed{j,text->cleanAction(text,clocks[j].takeIf{timed})}
        if(!timed && steps.size>4 || steps.distinct().size!=steps.size ||
            steps.any{it.isBlank() || it.length>100 || !safeText(it)})return@mapIndexed skip(GuideIssue.ACTIONS)
        if(steps.any{extraClock.containsMatchIn(it)})return@mapIndexed skip(GuideIssue.TIME)
        if(steps.any{unverified.containsMatchIn(it)})return@mapIndexed skip(GuideIssue.CLAIM)
        s.copy(guidance=steps.mapIndexed{j,a->
            Beat("day$dayIndex.$i.$j",clocks[j].toString(),a,"AI 游览建议 · 以现场为准")
        })
    })
}
private fun ParsedItem.eligible()= !alternative && startTime!=null && (durationMinutes ?: 0) in 15..1440 &&
    type in setOf(ItemType.SIGHTSEEING,ItemType.ACTIVITY,ItemType.SHOPPING) &&
    subtype !in setOf("luggage_drop","luggage_pickup","check_in","check_out","note","buffer","rest") &&
    !(type==ItemType.ACTIVITY && (durationMinutes ?: 0)<=25 && Regex("寄存|取行李|换票|票务咨询|候车|安检").containsMatchIn(title))

internal data class Gap(val day:Int,val row:Int,val item:ParsedItem,val city:String?,val previous:String?,val next:String?)
internal fun StructuredItinerary.gaps(onlyDay:Int?=null)=days.flatMapIndexed{d,day->
    day.items.mapIndexedNotNull{i,s->
        if((onlyDay==null || d==onlyDay) && s.eligible() && s.guidance.isEmpty())
            Gap(d,i,s,s.city ?: day.city,day.items.take(i).lastOrNull{!it.alternative}?.title,day.items.drop(i+1).firstOrNull{!it.alternative}?.title)
        else null
    }
}

/** Keep a failed day independent. A very dense day may be split by the
 * amount of text to be sent. No fixed number of days, items or attempts. */
internal fun List<Gap>.briefBatches():List<List<Gap>> = buildList {
    for((_,group) in this@briefBatches.groupBy{it.day}){
        var bytes=0
        var batch=mutableListOf<Gap>()
        for(g in group){
            val weight=128+listOfNotNull(g.item.title,g.city,g.previous,g.next,g.item.notes?.takeIf(::safeText))
                .sumOf{it.encodeToByteArray().size}
            if(batch.isNotEmpty() && bytes+weight>9000){
                add(batch)
                batch=mutableListOf()
                bytes=0
            }
            batch.add(g)
            bytes+=weight
        }
        if(batch.isNotEmpty())add(batch)
    }
}

private val retryNote=Regex("""^D[0-9]+ 部分分时建议未完成，可重试$""")

/** Pass only the useful ends of adjacent rides. A train title is often
 * quite different from the station the visitor must walk back to. These
 * are suggestions in an ordinary generated draft, never new research. */
internal fun ParsedDay.guideApproach(gap:Gap,contextAllowed:Boolean):String{
    if(!contextAllowed || items.getOrNull(gap.row)!=gap.item)return ""
    val previous=items.subList(0,gap.row).lastOrNull{!it.alternative}
    val next=items.subList(gap.row+1,items.size).firstOrNull{!it.alternative}
    val description=gap.item.notes?.takeIf(::safeText).orEmpty()
    val known=listOfNotNull(description,gap.previous,gap.next)
    val points=buildList{
        previous?.dropoff?.takeIf(::publicName)?.takeUnless{p->known.any{p in it}}?.let{add("从$it 下车")}
        gap.item.entranceNote?.takeIf(::safeText)?.takeIf{it.isNotBlank() && it !in description}?.let{add(it)}
        next?.boarding?.takeIf(::publicName)?.takeUnless{p->known.any{p in it}}?.let{add("离开后去$it 乘车")}
    }
    val site=gap.item.title
    val local=if(gap.city!=null && publicName(gap.city) && publicName(site) &&
        CityAtlas.indexed.value && gap.item.entranceNote.isNullOrBlank())
        runCatching{reviewAccess(gap.city,site)}.getOrNull()?.takeIf{
            it.isNotBlank() && safeText(it) && "@@" !in it && it.none(Char::isISOControl)
        } else null
    return buildString{
        if(points.isNotEmpty())append("；原方案建议（待核）"+points.joinToString("、"))
        if(local!=null)append("；地图标注（不能证明开放）"+local)
    }
}

/** Curated actions are stored as a relative sequence. Resolve their offsets
 * in the actual local calendar too, or a spring clock change can create a
 * visit at a non-existent time. */
internal fun ParsedDay.curatedSteps(item:ParsedItem,zoneHint:String,source:VisitSource):List<Beat>{
    val start=guideStart(item,zoneHint) ?: return emptyList()
    val minutes=item.durationMinutes ?: return emptyList()
    return source.steps("00:00",minutes).map{beat->
        val elapsed=LocalTime.parse(beat.time).toSecondOfDay()/60L
        val at=start.clockAfter(elapsed) ?: return emptyList()
        beat.copy(time=at.toString())
    }
}

internal fun ParsedDay.localVisitDate(item:ParsedItem,first:String?):String?{
    val base=date?.let(LocalDate::parse) ?: first?.let{LocalDate.parse(it).plusDays(dayIndex-1L)} ?: return null
    return base.plusDays(item.dateShift?.toLong() ?: 0).toString()
}
internal fun StructuredItinerary.withGapNotes():StructuredItinerary {
    val pending=gaps().map{days[it.day].dayIndex}.distinct().map{"D$it 部分分时建议未完成，可重试"}
    return copy(warnings=(warnings.filterNot{retryNote.matches(it)}+pending).distinct())
}

/** No outer wall-clock timeout. The underlying transport owns the network
 * timeout. Each completed or failed batch is checkpointed before continuing. */
internal suspend fun completeVisits(
    reply:Exchange,onlyDay:Int?,status:suspend(PlanningSignal)->Unit,
    partial:suspend(Exchange)->Unit,generate:suspend(String,String)->String
):Exchange=completeVisitsWithUsage(reply,onlyDay,status,partial){rules,data,_->
    Answer(generate(rules,data),Meter())
}

internal suspend fun completeVisitsWithUsage(
    reply:Exchange,onlyDay:Int?,status:suspend(PlanningSignal)->Unit,
    partial:suspend(Exchange)->Unit,generate:suspend(String,String,Boolean)->Answer
):Exchange{
    var plan=reply.plan ?: return reply
    fun snapshot()=reply.copy(plan=plan.withGapNotes(),ms=(System.currentTimeMillis()-reply.at).coerceAtLeast(0L))
    val initial=plan.gaps(onlyDay)
    if(initial.isEmpty())return snapshot()
    fun progress(message:String,retry:Boolean=false):PlanningSignal {
        val filled=initial.size-plan.gaps(onlyDay).size
        return PlanningSignal(PlanningStage.GUIDE,message,completed=filled,total=initial.size,
            retryable=retry,resumeGuide=true)
    }
    // Keep offsets relative to each parent. Reuse curated guidance before buying more output.
    for(g in initial){
        currentCoroutineContext().ensureActive()
        val item=ItemEntity("local","","",PoolState.SCHEDULED,g.item.type,g.item.title,city=g.city,sortOrder=0,createdAt="",updatedAt="")
        val v=item.visitSource(g.city) ?: continue
        val minutes=g.item.durationMinutes!!
        if(minutes<30)continue
        val steps=plan.days[g.day].curatedSteps(g.item,plan.timezone,v).takeIf{it.isNotEmpty()} ?: continue
        val days=plan.days.toMutableList()
        val d=days[g.day]
        days[g.day]=d.copy(items=d.items.mapIndexed{i,s->if(i==g.row)s.copy(guidance=steps) else s})
        plan=plan.copy(days=days)
    }
    if(plan!=reply.plan)partial(snapshot())
    val references=reply.usableResearch(guideOnly=true)
    val useDraftContext=onlyDay==null && !reply.protectedResearchInput() && reply.category=="对话" &&
        reply.task?.let{!it.privateNotes && it.editedRows.isEmpty() && it.tripId==null}==true
    val accepted=if(useDraftContext && !reply.task?.sourceReceipts.isNullOrEmpty())EvidenceIndex(reply) else null
    batches@for(group in plan.gaps(onlyDay).briefBatches()){
        val day=plan.days[group.first().day].dayIndex
        val approaches=withContext(Dispatchers.Default){
            group.associateWith{g->plan.days[g.day].guideApproach(g,useDraftContext)}
        }
        var batch=group
        var correction=emptyMap<Gap,GuideIssue>()
        // Once a successful, metered response identifies a specific defect,
        // correct only those rows. Further work needs measurable progress.
        // Never resubmit a transport failure, unsafe text or unknown usage.
        while(batch.isNotEmpty()){
            currentCoroutineContext().ensureActive()
            val fixing=correction.isNotEmpty()
            val tags=if(fixing)null else accepted?.let(::GuideFields)
            val context=batch.mapIndexed{i,g->
                val neighbors=listOfNotNull(g.previous?.let{"上站 $it"},g.next?.let{"下站 $it"}).joinToString("，")
                val advice=correction[g]?.let{"；上次"+it.label+"，"+it.instruction}.orEmpty()
                "★${i+1} D$day ${g.city.orEmpty()} ${g.item.title} ${g.item.durationMinutes}分 "+
                    (if(onlyDay!=null || reply.protectedResearchInput() || reply.task?.privateNotes==true ||
                        !reply.task?.editedRows.isNullOrEmpty())"" else g.item.notes?.takeIf(::safeText).orEmpty())+
                    "；"+neighbors+approaches[g].orEmpty()+advice
            }
            val evidence=batch.mapIndexedNotNull{i,g->
                val date=plan.days[g.day].localVisitDate(g.item,plan.startDate)
                val facts=references.forVisit(g,date)
                val marked=tags?.mark(i+1,g,date,facts) ?: facts
                marked.takeIf{it.isNotBlank()}?.let{"★${i+1} $it"}
            }.joinToString("\n")
            val request=buildString {
                if(fixing)appendLine("只修正下列缺项，严格按这次的序号返回。")
                if(useDraftContext)plan.people?.takeIf{it>1}?.let{appendLine("同行共 $it 人")}
                plan.preferences?.takeIf(::safeText)?.let{appendLine("偏好 "+it)}
                if(evidence.isNotBlank())appendLine("参考资料（仅供核对）\n"+evidence)
                append(context.joinToString("\n"))
            }
            val action=if(fixing)"修正" else "补充"
            status(progress("正在${action}第 $day 天的 ${batch.size} 站游览建议"))
            val response=try{
                generate(tags?.rules(actionRules) ?: actionRules,request,fixing)
            }catch(e:CancellationException){
                currentCoroutineContext().ensureActive()
                if(e !is TimeoutCancellationException)throw e
                null
            }catch(e:GatewayFailure){
                currentCoroutineContext().ensureActive()
                if(e.statusCode=="offline"){
                    status(progress("当前离线，草案和已补充的建议都已保留，联网后可继续",true))
                    break@batches
                }
                if(e.hint.contains("密钥") || e.hint.contains("余额") || e.hint.contains("限流") ||
                    e.hint.contains("请求过多") || e.hint.contains("无权") || e.hint.contains("请求受限")){
                    status(progress("服务暂不可用，已保留已完成的分时建议",true))
                    break@batches
                }
                null
            }catch(_:Exception){null}
            currentCoroutineContext().ensureActive()
            val defects=linkedMapOf<Gap,GuideIssue>()
            val rows=response?.let{answer->
                try{
                    val timed=plan.days[batch.first().day].copy(items=batch.map{it.item})
                        .addVisits(answer.value,true,plan.timezone){i,why->defects[batch[i]]=why}
                    tags?.apply(answer.value,timed) ?: timed
                }catch(e:CancellationException){throw e}
                catch(_:Exception){
                    batch.forEach{defects[it]=GuideIssue.FORMAT}
                    null
                }
            }
            if(rows!=null){
                val days=plan.days.toMutableList()
                batch.forEachIndexed{i,g->
                    val d=days[g.day]
                    val fresh=rows.items[i]
                    if(fresh.guidance.isNotEmpty()){
                        val beats=fresh.guidance.mapIndexed{n,v->v.copy(id="day$day.${g.row}.$n")}
                        // A reply cannot supply free text for any card field.
                        // Reuse only an approved, whole local research clause.
                        days[g.day]=d.copy(items=d.items.mapIndexed{j,s->
                            if(j==g.row && fresh.isGuideOf(s))fresh.copy(guidance=beats) else s
                        })
                    }
                }
                plan=plan.copy(days=days)
            }
            partial(snapshot())
            val missing=batch.filter{plan.days[it.day].items[it.row].guidance.isEmpty()}
            if(fixing){
                val recovered=batch.size-missing.size
                val stillMissing=if(missing.isEmpty())"，该批已补齐" else "，该批仍缺 ${missing.size} 站"
                status(progress("第 $day 天修正 $recovered 站$stillMissing",missing.isNotEmpty()))
            }
            if(missing.isEmpty())break
            val first=missing.first()
            val reason=defects[first]?.label ?: "未收到完整应答"
            val title=first.item.title.take(42).takeIf(::safeText)?.let{"$it · "}.orEmpty()
            status(progress("第 $day 天还有 ${missing.size} 站未补齐，$title$reason。其他安排已保留",true))
            if(response?.meter?.total==null || fixing && missing.size==batch.size)break
            correction=defects.filter{(gap,issue)->gap in missing && issue.repairable}
            batch=correction.keys.toList()
        }
    }
    return snapshot()
}

internal suspend fun Chat.enrich(ctx:Context,reply:Exchange,
                                progress:(String)->Unit,partial:suspend(Exchange)->Unit,onlyDay:Int?=null):Exchange{
    return completeVisitsWithUsage(reply,onlyDay,{event->
        progress(event.message)
        task.signal(event)
    },partial,::jsonReply)
}
