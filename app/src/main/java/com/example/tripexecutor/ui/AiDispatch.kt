package com.example.tripexecutor.ui

import kotlinx.serialization.json.JsonObject

/** Only show labels we supply. Unknown fields in a receipt must never put
 * request arguments, credentials or arbitrary server text into this view. */
private val providers=mapOf(
    "amap" to "高德地图","baidu_map" to "百度地图","tencent_map" to "腾讯位置服务",
    "heigit_ors" to "openrouteservice","geoapify" to "Geoapify",
    "qweather" to "和风天气","open_meteo" to "Open-Meteo",
    "wikimedia" to "维基媒体","aviationstack" to "Aviationstack","tavily" to "Tavily",
    "atlas" to "沿途资料库","rail" to "12306","notes" to "小红书","source" to "公开网页"
)
private val operations=mapOf(
    "place" to "地点","inside" to "园内走法","facts" to "游览资料","photos" to "实景图",
    "entity" to "地点实体","metadata" to "图片署名","thumbnail" to "实景缩略图",
    "poi" to "地点","gate" to "出入口","district" to "行政区","address" to "地址",
    "route" to "路线","transit" to "公共交通","walk" to "步行","bike" to "骑行",
    "drive" to "驾车","taxi" to "打车","notice" to "公告","fare" to "机票价格",
    "daily" to "天气预报","alerts" to "天气预警","flight" to "航班状态",
    "air_pair" to "航线班次","air_future" to "航班计划",
    "stations" to "铁路车站","timetable" to "列车班次","get_feed_detail" to "笔记详情",
    "compare_selected" to "所选笔记比对","search_feeds" to "笔记检索",
)
private val unitLabels=mapOf("request" to "次请求","credit" to "积分","item" to "项",
    "element" to "个元素","page" to "页","mcp_max" to "次工具操作")

internal data class AiDispatchRow(
    val label:String,
    val attempts:Long=0,
    val uncertain:Long=0,
    val reused:Long=0,
    val joined:Long=0,
    val withheld:Long=0,
    val estimates:Map<String,Long> = emptyMap(),
    val unknownUnits:Boolean=false,
    val local:Long=0,
){
    val summary:String get()=buildList {
        if(attempts>0)add("发起 "+attempts+" 次")
        if(local>0)add("内部处理 "+local+" 次")
        if(uncertain>0)add("其中 "+uncertain+" 次状态未知")
        if(reused>0)add("命中缓存 "+reused+" 次")
        if(joined>0)add("合并 "+joined+" 次")
        if(withheld>0)add("未发起 "+withheld+" 次")
        estimates.forEach{(key,n)->
            val prefix=if(key=="mcp_max")"最多 " else "估计 "
            add(prefix+n+" "+unitLabels.getValue(key))
        }
        if(unknownUnits)add("部分用量未知")
    }.joinToString(" · ")
}

/** Per revision. Dispatch records contain totals, never multiply by attempts.
 * Sent/unsent decisions describe the same attempts and must not be counted twice. */
internal fun JsonObject.aiDispatchReceipt():List<AiDispatchRow>{
    val dispatch=get("dispatch") as? JsonObject ?: return emptyList()
    val rows=linkedMapOf<String,AiDispatchRow>()
    fun row(item:JsonObject):AiDispatchRow{
        val label=listOfNotNull(providers[item.cloudString("provider")] ?: "其他服务",
            operations[item.cloudString("endpoint")]).joinToString(" · ")
        return rows[label] ?: AiDispatchRow(label)
    }
    fun JsonObject.count(name:String)=cloudLong(name)?.takeIf{it in 1L..1_000_000L}
    for(entry in dispatch.cloudList("attempts").take(1024)){
        val item=entry as? JsonObject ?: continue
        val n=item.count("attempts") ?: continue
        val outcome=item.cloudString("outcome")
        val current=row(item)
        val kind=item.cloudString("kind")
        val units=item.count("units")
        rows[current.label]=when{
            outcome=="unsent"->current.copy(withheld=current.withheld+n)
            kind=="local"->current.copy(local=current.local+n)
            else->{
                val count=if(outcome in setOf(null,"","sent","timeout","cancelled","uncertain"))n else 0L
                val valid=kind!=null && kind in unitLabels && units!=null
                val estimates=if(valid)
                    current.estimates+(kind to ((current.estimates[kind] ?: 0L)+units)) else current.estimates
                current.copy(attempts=current.attempts+n,uncertain=current.uncertain+count,
                    estimates=estimates,unknownUnits=current.unknownUnits || !valid)
            }
        }
    }
    for(entry in dispatch.cloudList("decisions").take(1024)){
        val item=entry as? JsonObject ?: continue
        val n=item.count("n") ?: continue
        val current=row(item)
        rows[current.label]=when(item.cloudString("outcome")){
            "hit"->current.copy(reused=current.reused+n)
            "joined"->current.copy(joined=current.joined+n)
            "disabled","uncertain","budget","limited","circuit","busy"->current.copy(withheld=current.withheld+n)
            else->continue
        }
    }
    return rows.values.toList()
}
