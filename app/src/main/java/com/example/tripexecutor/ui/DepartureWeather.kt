package com.example.tripexecutor.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.Icon
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.example.tripexecutor.data.*
import com.example.tripexecutor.domain.Book
import com.example.tripexecutor.platform.*
import com.example.tripexecutor.provider.*
import java.time.*
import java.time.format.DateTimeFormatter
import kotlinx.coroutines.*

private fun Long.checkedTime(zone:ZoneId=ZoneId.systemDefault()) =
    Instant.ofEpochMilli(this).atZone(zone).format(DateTimeFormatter.ofPattern("MM-dd HH:mm"))

@Composable private fun WeatherByline() {
    val context=LocalContext.current
    Row(Modifier.fillMaxWidth().heightIn(min=44.dp),verticalAlignment=Alignment.CenterVertically) {
        Box(Modifier.weight(1f).clickable{context.openSource("https://open-meteo.com/")}.padding(vertical=12.dp)) {
            Caption("天气数据来自 Open-Meteo",Blue)
        }
        Box(Modifier.clickable{context.openSource("https://creativecommons.org/licenses/by/4.0/")}.padding(10.dp)) {
            Caption("CC BY 4.0",Blue)
        }
    }
}

@Composable internal fun PublicSourceStatus(placesOnly:Boolean=false) {
    val ctx=LocalContext.current.applicationContext
    val sources by produceState(emptyList<PublicSourceHealth>(),ctx,placesOnly) {
        while (isActive) {
            value=withContext(Dispatchers.IO) {
                PublicData.sourceHealth(ctx).filterNot{placesOnly && it.service.contains("open-meteo")}
            }
            delay(30_000L)
        }
    }
    if(sources.isEmpty())return
    Gap(8)
    Head("暂缓查询的来源",16)
    for (source in sources) Caption(source.service+" · "+source.issue.label+"，"+source.retryAt.checkedTime()+" 后可重试")
    Caption("其他可用来源仍会继续查询。时间按本机时区显示。")
    Gap(10)
}

@Composable internal fun DepartureDetails(vm:MainViewModel) {
    val ctx=vm.context
    val stamp by DepartureChecks.changes.collectAsState()
    val last=remember(stamp){DepartureChecks.read(ctx)}
    var busy by remember{mutableStateOf(false)}
    Caption(when {
        last.attempted==0L -> "等待系统安排首次核查。"
        last.wanted==0 -> "上次检查 "+last.attempted.checkedTime()+" · 未来三天暂无可核查的城市。"
        else -> "上次检查 "+last.attempted.checkedTime()+" · 已取得 ${last.obtained}/${last.wanted} 份预报。"
    })
    val now=Instant.now()
    last.forecasts.filter{it.current(now)}.forEach { notice ->
        Gap(7)
        ForecastText(notice)
    }
    if(last.obtained<last.wanted)Caption("部分预报未更新。仅保留 12 小时内的记录，以各城市下方的时间为准。")
    WeatherByline()
    Action(if(busy)"正在核查" else "现在核查",Icons.Outlined.Refresh,enabled=!busy) {
        busy=true
        vm.runAction {
            try {
                val check=DepartureChecks.check(ctx,vm.db.dao()) ?: return@runAction
                vm.report(when {
                    check.wanted==0 -> "近期暂无符合条件的行程"
                    check.obtained==0 -> "暂未取得预报，请稍后重试"
                    else -> "已核查 ${check.obtained} 份城市预报"
                })
            } finally { busy=false }
        }
    }
    Gap()
}

private fun WeatherNotice.summary()=when {
    increasedRisk -> "降水概率由 $previousRain% 升至 $rain%"
    rain>=60 -> "最高降水概率 $rain%"
    high>=35 -> "预报最高 $high°C"
    else -> "预报最低 $low°C"
}

@Composable private fun ForecastText(n:WeatherNotice){
    Caption("${n.city} · ${n.date}  ${n.low}–${n.high} °C  最高降水概率 ${n.rain}%")
    Caption("当地 ${n.checked.checkedTime(ZoneId.of(n.zone))} 核查 · ${n.zone}")
}

@Composable internal fun DepartureWeather(vm:MainViewModel,b:Book,day:String?=null) {
    val ctx=vm.context
    val stamp by DepartureChecks.changes.collectAsState()
    val permitted=remember(stamp,b.trip) {
        DepartureChecks.enabled(ctx) && b.trip.status in setOf(TripStatus.IN_PROGRESS,TripStatus.UPCOMING) &&
            !b.trip.archived && b.trip.guideHash==null && b.trip.guideInfo==null && b.trip.theme!="虚构演练"
    }
    if(!permitted)return
    val indexed by CityAtlas.indexed.collectAsState()
    val matches=remember(b,day,indexed,stamp) {
        val records=DepartureChecks.read(ctx).forecasts
        b.days.mapNotNull { d ->
            if(day!=null && d.id!=day)return@mapNotNull null
            if(b.on(d.id).none{it.status==ItemStatus.PLANNED || it.status==ItemStatus.ACTIVE})return@mapNotNull null
            val town=CityAtlas.localName(d.primaryCity?.trim()) ?: return@mapNotNull null
            val n=records.find { it.city==town && it.date==d.date && it.needsDecision } ?: return@mapNotNull null
            d to n
        }
    }
    if(matches.isEmpty())return
    val now by produceState(Instant.now(),stamp) {
        while (isActive) { value=Instant.now();delay(60_000L) }
    }
    val (d,n)=matches.firstOrNull { it.second.current(now) } ?: return
    var open by remember(n){mutableStateOf(false)}
    Column(Modifier.fillMaxWidth().background(Tint,Curve).padding(horizontal=12.dp)){
        Row(Modifier.fillMaxWidth().heightIn(min=48.dp).clickable{open=!open},verticalAlignment=Alignment.CenterVertically){
            Icon(Icons.Outlined.Cloud,null,Modifier.size(18.dp),Blue)
            Space(8)
            Box(Modifier.weight(1f)){Caption("第 ${d.dayIndex} 天 · ${n.city}  "+n.summary(),Ink)}
            Icon(if(open)Icons.Outlined.ExpandLess else Icons.Outlined.ExpandMore,
                if(open)"收起天气" else "查看天气与来源",Modifier.size(19.dp),Sub)
        }
        if(open){
            ForecastText(n)
            if(n.rain>=60)Caption("可先核对户外路段和室内备选。城市日预报无法确定景点的降雨时段。")
            else Caption("留意户外活动时间和休息点。山区与市区的体感可能不同。")
            WeatherByline()
            Action("查看当天安排") {
                vm.select(d.id);vm.anchor++;vm.go("日程")
            }
            Gap(8)
        }
    }
    Gap(10)
}
