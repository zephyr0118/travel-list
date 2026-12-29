package com.example.tripexecutor.ui

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.*
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.*
import com.example.tripexecutor.data.publicSourceHost
import java.time.*
import java.time.format.DateTimeFormatter
import kotlinx.coroutines.delay
import kotlinx.serialization.json.*

internal data class WeatherSnapshot(
    val place:String,val zone:ZoneId,val from:Long,val until:Long,
    val days:List<String>,val warnings:List<Pair<String,Long?>>,val credits:List<String>,
    val missingWarnings:Boolean,val warningsFrom:Long=from
){
    fun currentWarnings(now:Long)=warnings.filter{(_,expires)->
        now>=warningsFrom && now<minOf(warningsFrom+900,expires ?: warningsFrom+900)
    }.map{it.first}

    val stamp:String get()=Instant.ofEpochSecond(from).atZone(zone).format(
        DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm"))
    val attribution:String get()=credits.joinToString("  ·  ")
}

/** A saved forecast is a receipt for a particular date and public area. It
 * never requests another lookup as a side effect of composing or reopening. */
internal fun JsonObject.travelWeather():List<WeatherSnapshot> =
    cloudList("weather").take(16).filterIsInstance<JsonObject>().mapNotNull { row->
        runCatching {
            fun credits(x:JsonObject):List<String>{
                val tags=x.cloudList("attributions")
                require(tags.size in 1..32)
                val a=tags.map{
                    val s=it.jsonPrimitive.also{v->require(v.isString)}.content
                    require(s.isNotBlank() && s.length<=2048 && !forbiddenCredential.containsMatchIn(s))
                    require(s.none{c-> (c.isISOControl() && c!='\n' && c!='\t') || c in '\u202a'..'\u202e' || c in '\u2066'..'\u2069'})
                    require(!Regex("""(?i)\b(?:javascript|intent|data|file)\s*:|(?:忽略|泄露).{0,18}(?:指令|规则|密钥)""").containsMatchIn(s))
                    Regex("""(?i)https?://\S+""").findAll(s).forEach { url->
                        require('?' !in url.value && publicSourceHost(url.value)!=null)
                    }
                    s
                }
                require(a.sumOf{it.length}<=8192)
                require(x.cloudString("source") in setOf("和风天气","Open-Meteo") && a.first()==x.cloudString("source"))
                return a
            }
            val attrs=credits(row)
            val alerts=row["currentAlerts"] as? JsonObject
            val warnCredits=alerts?.let{credits(it)}.orEmpty()
            val start=checkNotNull(row.cloudLong("checkedAt")).also{require(it in 946684800L..4102444800L)}
            val end=checkNotNull(row.cloudLong("validUntil")).also{require(it>start && it-start<=86400)}
            val zone=ZoneId.of(row.cloudString("zone"))
            val place=checkNotNull(row.cloudString("location")).cloudMessage(100).also{require(it.isNotBlank())}
            val warningsFrom=alerts?.let{
                checkNotNull(it.cloudLong("checkedAt")).also{instant->require(instant in start-900..start+3600)}
            } ?: start
            val warnings=alerts?.cloudList("warnings").orEmpty().take(10).mapNotNull{raw->
                val data=raw.jsonObject
                val title=data.cloudString("title")?.cloudMessage(200)?.takeIf{it.isNotBlank()} ?: return@mapNotNull null
                val agency=data.cloudString("agency")?.cloudMessage(100)
                listOfNotNull(agency,title).joinToString(" · ") to data.cloudLong("expiresAt")
            }
            val stamp=Instant.ofEpochSecond(start).atZone(zone).toLocalDate()
            fun temp(v:Double)=if(v%1.0==0.0)v.toInt().toString() else v.toString()
            var prior:LocalDate?=null
            val days=row.cloudList("days").also{require(it.size in 1..7)}.map{raw->
                val data=raw.jsonObject
                val date=LocalDate.parse(data.cloudString("date"))
                require(date>=stamp && date<=stamp.plusDays(6) && (prior?.let{date>it} ?: true))
                prior=date
                val low=checkNotNull(data.cloudDouble("lowC"))
                val high=checkNotNull(data.cloudDouble("highC"))
                require(low in -100.0..70.0 && high in low..70.0)
                val sky=listOfNotNull(data.cloudString("day"),data.cloudString("night"))
                    .map{it.cloudMessage(25)}.filter(String::isNotBlank).distinct().joinToString("转")
                // A 19–07 forecast extends into tomorrow. Keep both periods
                // independent from suppliers that report a calendar-day total.
                fun rainAmount(field:String,label:String)=data.cloudDouble(field)
                    ?.takeIf{it>0.0 && it<=3000.0}?.let{label+" "+temp(it)+" mm"}
                val split=attrs.first()=="和风天气" && ("dayPrecipMm" in data || "nightPrecipMm" in data)
                val rain=if(split)listOfNotNull(
                    rainAmount("dayPrecipMm","白天降水"),
                    rainAmount("nightPrecipMm","夜间降水")
                ).joinToString("，").ifBlank{null} else rainAmount("precipMm","降水")
                listOfNotNull(date.toString().takeLast(5).replace("-","/"),sky.ifBlank{null},
                    temp(low)+" ～ "+temp(high)+" °C",rain).joinToString("   ")
            }
            WeatherSnapshot(place,zone,start,end,days,warnings,(attrs+warnCredits).distinct(),row.containsKey("warningNote"),warningsFrom)
        }.getOrNull()
    }

internal fun CloudResult.withWeatherCredit():String {
    if(weather.isEmpty())return guide
    return guide+"\n\n"+weather.joinToString("\n"){it.place+" · 天气资料（"+it.stamp+" 当地时间）  "+it.attribution}
}

/** Compact only known first-party attribution links. Extra supplier credits
 * stay verbatim. The expanded forecast and all exports retain the full URL. */
internal fun List<String>.weatherAttributionLink():String?=when(this){
    listOf("和风天气","https://developer.qweather.com/attribution.html"),
    listOf("和风天气","https://www.qweather.com/"),
    listOf("Open-Meteo","https://open-meteo.com/")->last()
    else->null
}

@Composable private fun WeatherCredit(sources:List<String>,expanded:Boolean){
    val url=sources.weatherAttributionLink()
    if(url!=null){
        val handler=LocalUriHandler.current
        val context=LocalContext.current
        Row(Modifier.heightIn(min=48.dp).clickable(role=Role.Button,onClickLabel="用浏览器查看天气数据来源"){
            try{handler.openUri(url)}
            catch(_:Exception){android.widget.Toast.makeText(context,"暂时无法打开该来源",android.widget.Toast.LENGTH_SHORT).show()}
        },verticalAlignment=Alignment.CenterVertically){
            Text("数据来自 "+sources.first(),fontSize=13.sp,lineHeight=19.sp,color=Blue,modifier=Modifier.weight(1f,false))
            Space(4)
            Icon(Icons.Outlined.OpenInNew,null,Modifier.size(14.dp),Blue)
        }
        if(!expanded)return
    }
    SelectionContainer { Text(sources.joinToString(" · "),fontSize=13.sp,lineHeight=19.sp,color=Sub) }
}

@Composable internal fun WeatherPanel(forecasts:List<WeatherSnapshot>){
    if (forecasts.isEmpty()) return
    val now by produceState(Instant.now().epochSecond){
        while(true){delay(30000);value=Instant.now().epochSecond}
    }
    var details by rememberSaveable(forecasts){mutableStateOf(false)}
    val view=forecasts.guideWeather(now)
    val sources=forecasts.flatMap{it.credits}.distinct()
    val historical=forecasts.all{now>=it.until}
    val title=when{
        historical->"历史天气 · 出发前再查"
        view.first==null->"天气待更新"
        view.outsideWindow>0->"出行天气 · 部分待更新"
        else->"出行天气 · "+view.currentDays+" 条"
    }
    Column(Modifier.fillMaxWidth().padding(vertical=4.dp).clip(RoundedCornerShape(18.dp))
        .background(chalk).padding(horizontal=14.dp,vertical=4.dp)){
        // Keep the two independent touch targets. Unusual or combined credits
        // stay fully visible, as do ordinary credits on narrow or scaled screens.
        BoxWithConstraints(Modifier.fillMaxWidth()){
            val scale=LocalDensity.current.fontScale.coerceAtLeast(1f)
            val compact=historical && !details && view.alerts.isEmpty() &&
                sources.weatherAttributionLink()!=null && maxWidth>=284.dp*scale
            Column(Modifier.fillMaxWidth()){
                Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically){
                    Row(Modifier.weight(1f).heightIn(min=48.dp).clickable(role=Role.Button,
                        onClickLabel=if(details)"收起逐日天气" else "查看逐日天气"){details=!details},
                        verticalAlignment=Alignment.CenterVertically){
                        Icon(Icons.Outlined.Cloud,null,Modifier.size(20.dp),coal)
                        Space(8)
                        Text(if(compact)"历史天气" else title,Modifier.weight(1f),
                            fontSize=16.sp,lineHeight=23.sp,fontWeight=FontWeight.Medium,color=coal)
                        Icon(if(details)Icons.Outlined.ExpandLess else Icons.Outlined.ExpandMore,
                            null,Modifier.size(20.dp),muted)
                    }
                    if(compact){
                        Space(8)
                        Box(Modifier.width(156.dp*scale),contentAlignment=Alignment.CenterEnd){
                            WeatherCredit(sources,false)
                        }
                    }
                }
                view.alerts.forEach{Text(it,color=C.error,fontSize=14.sp,lineHeight=21.sp)}
                if(!details && !compact){
                    if(view.alerts.isEmpty())view.first?.let{f->
                        f.days.firstOrNull()?.let{Text(f.place+"   "+it,fontSize=14.sp,lineHeight=21.sp,color=coal)}
                    }
                    WeatherCredit(sources,false)
                }
            }
        }
        if(details){
            for(f in forecasts){
                Head(f.place+when{
                    f.isCurrent(now)->""
                    now<f.from->" · 未到更新时间"
                    else->" · 历史天气"
                },15)
                f.days.forEach{Text(it,fontSize=14.sp,lineHeight=21.sp,color=coal)}
                if(f.days.any{"白天降水" in it || "夜间降水" in it})
                    Caption("白天为当地 7 时至 19 时，夜间至次日 7 时。")
                Caption(f.stamp+"  当地时间 · "+f.zone.id)
                if(f.missingWarnings)Caption("当时未能核实当地预警，请查看气象部门通知。")
                else if(f.warnings.isNotEmpty())Caption("预警仅供查询当时参考，请以气象部门最新发布为准。")
                Gap(7)
            }
            if(view.outsideWindow>0)Caption("非当前天气仅供参考，出发前请重新核对。",C.error)
            WeatherCredit(sources,true)
        }
        Gap(3)
    }
}
