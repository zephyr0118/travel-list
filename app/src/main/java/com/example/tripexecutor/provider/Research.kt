package com.example.tripexecutor.provider

import android.content.Context
import com.example.tripexecutor.data.*
import com.example.tripexecutor.domain.*
import java.time.LocalDate
import kotlinx.coroutines.*
import kotlinx.serialization.json.*

internal enum class ResearchTool { resolvePoi, getOpenFacts, checkSchedule, getForecast, findLicensedPhotos }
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

internal suspend fun Chat.research(ctx:Context,b:Book,q:String,target:String?,day:String?,work:ToolPlan):String=withContext(Dispatchers.IO){
    val focus=b.stop(target) ?: b.route.filter{it.title in q}.maxByOrNull{it.title.length}
    val d=b.day(focus?.dayId ?: day)
    val city=CityAtlas.city(focus?.city) ?: CityAtlas.city(d?.primaryCity) ?: CityAtlas.city(b.trip.cities)
    val online=ctx.publicInfoEnabled()
    val results=mutableListOf<String>()
    for(tool in work.tools){
        ensureActive()
        val detail=try{when(tool){
            ResearchTool.resolvePoi,ResearchTool.findLicensedPhotos->focus?.let{s->
                if(city!=null && city in CityAtlas.options)CityAtlas.load(ctx,city)
                val id=s.lookupKey(city)
                val point=s.confirmedPoint(ctx,city)
                if(online && id!=null && (point==null || tool==ResearchTool.findLicensedPhotos))
                    PublicData.find(ctx,id,point)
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
            ResearchTool.getForecast->if(online && city!=null && d?.date!=null)
                PublicData.forecast(ctx,city,LocalDate.parse(d.date))?.let{"Open-Meteo · 亚洲/上海 $it"} else null
            ResearchTool.checkSchedule->{
                val rows=d?.let{b.on(it.id)}.orEmpty()
                val next=focus?.let{rows.indexOf(it)}?.takeIf{it>=0}?.let{rows.getOrNull(it+1)}
                val end=focus?.copy(durationMinutes=work.minutes ?: focus.durationMinutes)?.finishLabel()
                "试算结束 ${end ?: "未定"}，下一站 ${next?.title ?: "未定"} ${next?.startLocalTime.orEmpty()}，已记录路程分钟 ${next?.approach ?: "未知"}。冲突 ${b.issues().toString().take(400)}"
            }
        }}catch(e:CancellationException){throw e}catch(_:Exception){null}
        results.add("[R${results.size+1}] $tool · "+(detail?.takeIf{safeText(it)} ?: "未核实"))
    }
    results.joinToString("\n")
}
