package com.example.tripexecutor.provider

import android.content.Context
import com.example.tripexecutor.data.*
import com.example.tripexecutor.domain.*
import java.time.LocalDate
import kotlinx.coroutines.*
import kotlinx.serialization.json.*

internal enum class ResearchTool { resolvePoi, getOpenFacts, checkSchedule, getForecast, findLicensedPhotos }

/** Old local imports can predate sourceType. Never infer public origin just
 * because the parser did not attach its name to such a row. */
internal fun ItemEntity.protectedResearchSource():Boolean {
    val origin=sourceType?.substringBefore('｜')?.trim()
    return origin in setOf("手动落点","导入","HTML","LOCAL") ||
        origin.isNullOrBlank() && !sourceText.isNullOrBlank() ||
        sourceVisit!=null || latitude!=null || longitude!=null || purchased==true ||
        boarding!=null || dropoff!=null
}

/** A public name proposed by the model may be a shortened or reformatted
 * version of an imported label. Require independent local evidence for it. */
internal fun Book.protectedResearchNames():Set<String> = items.asSequence()
    .filter{it.protectedResearchSource()}
    .flatMap{listOfNotNull(it.title,it.localName,it.address,it.boarding,it.dropoff,it.service)}
    .map{it.placeKey()}.filter{it.length>=2}.toSet()

internal fun Set<String>.resemblesProtectedName(value:String):Boolean {
    if(isEmpty())return false
    val key=value.placeKey()
    return key.length>=2 && any{key in it || it in key}
}

internal data class ToolPlan(val tools:List<ResearchTool>,val minutes:Int?)
internal fun parseTools(json:String):ToolPlan {
    val o=Json.parseToJsonElement(json).jsonObject
    require(o.keys.all{it=="tools" || it=="minutes"})
    val tools=o.getValue("tools").jsonArray.map{ResearchTool.valueOf(it.jsonPrimitive.content)}
    require(tools.size in 1..5 && tools.distinct()==tools)
    val minutes=o["minutes"]?.jsonPrimitive?.contentOrNull?.toInt()
    require(minutes==null || minutes in 12..240)
    return ToolPlan(tools,minutes)
}

internal fun Book.inspectTiming(focus:ItemEntity?,dayId:String?,minutes:Int?):String {
    if(focus==null){
        val active=route.filter{(dayId==null || it.dayId==dayId) && it.status!=ItemStatus.SKIPPED}
        if(active.isEmpty())return "未找到对应的已安排站点"
        val missing=active.zipWithNext().count{(from,to)->from.dayId==to.dayId && (to.approach==null || gapTo(from,to)==null)}
        val risks=issues().filter{issue->active.any{it.title in issue}}
        return listOfNotNull(
            "共 ${active.size} 站，${active.count{it.protected()}} 站受保护",
            "$missing 段缺完整时刻或路程",
            risks.takeIf{it.isNotEmpty()}?.joinToString("；")?.take(480)
        ).joinToString("。")
    }
    val revised=if(minutes!=null)copy(items=items.map{if(it.id==focus.id)it.copy(durationMinutes=minutes) else it}) else this
    val candidate=revised.stop(focus.id) ?: return "未找到指定站点"
    val active=revised.route.filter{it.status!=ItemStatus.SKIPPED}
    val index=active.indexOfFirst{it.id==candidate.id}
    if(index<0)return "当前站未排入有效路线"
    val adjacent=active.drop(index+1)
    val next=adjacent.firstOrNull()
    val hard=adjacent.firstOrNull{it.protected() || it.actualCostMinor!=null}
    val end=revised.ticketArrive(candidate)
    return buildString{
        append("${candidate.title}，试算结束 ${end ?: "未定"}")
        if(next!=null){
            val link=revised.connectionView(candidate,next)
            append("，下一站 ${next.title} ${next.startLocalTime.orEmpty()}")
            append("，间隔 ${link.gap?.let{"$it 分钟"} ?: "未知"}，实际路程估算 ${next.approach?.let{"$it 分钟"} ?: "未知"}")
            next.gate?.let{append("，进站留 $it 分钟")}
            next.extraMinutes?.let{append("，另留 $it 分钟")}
            val gateUnknown=next.type in setOf(ItemType.TRANSIT,ItemType.TRANSPORT) && next.gate==null
            val slack=link.slack
            when{
                slack==null || gateUnknown->append("，余量尚不能确定")
                slack<0->append("，至少缺 ${-slack} 分钟")
                else->append("，已知用时扣除后余 $slack 分钟")
            }
        }
        if(hard!=null && hard!=next){
            append("。下一硬约束 ${hard.title} ${hard.startLocalTime.orEmpty()}")
            val path=(listOf(candidate)+adjacent.takeWhile{it!=hard}+hard)
            if(path.zipWithNext().any{(a,b)->b.approach==null || revised.gapTo(a,b)==null})
                append("，中间仍有未核实的路程或时刻")
        }
        val impacts=revised.issues().filter{issue->
            candidate.title in issue || next?.let{it.title in issue}==true || hard?.let{it.title in issue}==true
        }
        if(impacts.isNotEmpty())append("。冲突 "+impacts.joinToString("；").take(420))
    }
}

internal suspend fun Chat.research(ctx:Context,b:Book,q:String,target:String?,day:String?,work:ToolPlan,allowOnline:Boolean=true,
    reported:(ForecastResult)->Unit={}):String=withContext(Dispatchers.IO){
    val focus=b.stop(target) ?: b.route.filter{it.title in q}.maxByOrNull{it.title.length}
    val d=b.day(focus?.dayId ?: day)
    val city=CityAtlas.city(focus?.city) ?: CityAtlas.city(d?.primaryCity) ?: CityAtlas.city(b.trip.cities)
    val online=allowOnline && ctx.publicInfoEnabled()
    val results=mutableListOf<String>()
    for(tool in work.tools){
        ensureActive()
        val detail=try{when(tool){
            ResearchTool.resolvePoi,ResearchTool.findLicensedPhotos->focus?.let{s->
                Districts.load(ctx,city)
                if(city!=null && city in CityAtlas.options)CityAtlas.load(ctx,city)
                val id=s.lookupKey(city)
                val point=CityAtlas.resolve(city,s.title)?.point
                val public=!task.hasImages && publicName(s.title) && city?.let(::publicName)==true &&
                    !s.protectedResearchSource() && s.automaticMapLookup(city)!=null
                if(online && public && ctx.publicInfoEnabled() && id!=null && (point==null || tool==ResearchTool.findLicensedPhotos))
                    PublicData.find(ctx,id,point,wanted=if(tool==ResearchTool.findLicensedPhotos)3 else 0)
                val record=PublicData.cached(ctx,id)
                if(tool==ResearchTool.findLicensedPhotos)record?.takeIf{it.image!=null}?.let{"维基共享资源 ${it.entity} ${it.artist} ${it.license}"}
                else (s.landmark(city)?.source ?: CityAtlas.resolve(city,s.title)?.id ?: record?.entity)?.let{"$city · ${s.title} · 地标参考 $it，入口未核实"}
            }
            ResearchTool.getOpenFacts->focus?.let{s->s.visitSource(city)?.let{v->
                val minutes=work.minutes ?: s.durationMinutes ?: 60
                val time=s.startLocalTime ?: "00:00"
                "${v.name}（仅背景，非当日公告）${v.why} ${minutes}分钟建议，未定开始时按相对时间 " +
                    v.steps(time,minutes).joinToString{it.time+" "+it.action}+"。可舍弃 ${v.extra}"+v.entryReference()?.let{"。官网常规须知 "+it.summary+it.checked}.orEmpty()
            }}
            ResearchTool.getForecast->if(online && !task.hasImages && ctx.publicInfoEnabled() &&
                city!=null && publicName(city) && CityAtlas.forecastZone(city)!=null && d?.date!=null)
                task.weather(city,LocalDate.parse(d.date)){town,date,force->PublicData.forecastEvidence(ctx,town,date,force)}
                    ?.takeIf{it.zoneId==CityAtlas.forecastZone(city) && it.date?.toString()==d.date && ctx.publicInfoEnabled()}
                    ?.also(reported)?.let{"Open-Meteo · ${it.text}"} else null
            ResearchTool.checkSchedule->b.inspectTiming(focus,d?.id,work.minutes)
        }}catch(e:CancellationException){throw e}catch(_:Exception){null}
        val label=when(tool){
            ResearchTool.resolvePoi->"地点"
            ResearchTool.getOpenFacts->"看点"
            ResearchTool.checkSchedule->"时段试算"
            ResearchTool.getForecast->"天气"
            ResearchTool.findLicensedPhotos->"图片来源"
        }
        results.add("[R${results.size+1}] $label · "+(detail?.takeIf{safeText(it)} ?: "未核实"))
    }
    results.joinToString("\n")
}
